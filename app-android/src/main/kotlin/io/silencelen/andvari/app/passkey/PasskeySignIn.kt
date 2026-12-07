package io.silencelen.andvari.app.passkey

import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.ProviderGetCredentialRequest
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.autofill.OneUseTokens
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyAuthenticator
import io.silencelen.andvari.core.client.passkey.PasskeyGetOutcome
import io.silencelen.andvari.core.client.passkey.PasskeyGetRequest
import io.silencelen.andvari.core.client.passkey.PasskeyKeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyResponseJson
import io.silencelen.andvari.core.client.passkey.toKeyRecord
import io.silencelen.andvari.core.crypto.passkey.ClientData
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64

/** Which DOM error a refused sign-in is answered with. */
internal enum class PasskeyRefusal {
    /** The request may not be answered from this pick (spent value, no such passkey, a check failed): NotAllowedError. */
    NOT_ALLOWED,

    /** The caller may not speak for the rpId: SecurityError. */
    SECURITY,

    /** The person said no to the person check: the platform's cancel, as when the sheet is dismissed. */
    CANCELLED,
}

internal sealed interface PasskeyStep {
    /** The pick stands and the caller was checked; the person's verification and the signature come next. */
    class Ready internal constructor(
        val itemId: String,
        val credentialId: String,
        val request: PasskeyGetJson,
        val verdict: CallerVerdict,
        callersClientDataHash: ByteArray?,
    ) : PasskeyStep {
        private val hash = callersClientDataHash?.copyOf()
        val callersClientDataHash: ByteArray? get() = hash?.copyOf()
    }

    /** The signed answer, as the caller receives it. */
    class Answer internal constructor(val responseJson: String) : PasskeyStep

    class Refused internal constructor(val error: PasskeyRefusal) : PasskeyStep
}

/**
 * The person pressed an andvari entry: what is checked, in which order, and what is signed (spec 08). Nothing here
 * writes to the vault: it reads the offer list and the one record to sign with, and nothing else.
 */
internal object PasskeySignIn {
    /** What a browser's answer carries for clientDataJSON: the browser builds the real one and signs over its hash. */
    private val BROWSER_CLIENT_DATA = "{}".encodeToByteArray()

    private fun refused(error: PasskeyRefusal = PasskeyRefusal.NOT_ALLOWED) = PasskeyStep.Refused(error)

    /**
     * The pick, before anyone is asked anything: the one-use value baked into the entry is spent first (a spent or
     * unknown one is refused); the request must hold exactly one well-formed passkey option for which the vault offers
     * this entry now, on its allow list when it has one. Only THEN is [check] asked about the caller, at most once: it
     * may ask the rpId's site over the network, which no other step does, and it is never asked for an rpId the vault
     * holds no such passkey for. A browser must have sent a 32-byte clientDataHash.
     */
    fun pick(
        itemId: String?,
        credentialId: String?,
        oneUse: String?,
        tokens: OneUseTokens,
        request: ProviderGetCredentialRequest?,
        content: VaultContent?,
        check: (CallingAppInfo, String) -> CallerVerdict,
    ): PasskeyStep {
        if (!tokens.retire(oneUse)) return refused()
        if (itemId == null || credentialId == null || request == null || content == null) return refused()
        val matches = request.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().mapNotNull { option ->
            val parsed = PasskeyGetJson.parse(option.requestJson) ?: return@mapNotNull null
            val offered = content.offerablePasskeys(parsed.rpId).any {
                it.itemId == itemId && it.credentialId == credentialId && it.rpId == parsed.rpId
            }
            if (offered) option to parsed else null
        }
        val (option, parsed) = matches.singleOrNull() ?: return refused()
        if (!parsed.allows(credentialId)) return refused()
        val verdict = check(request.callingAppInfo, parsed.rpId)
        return when (verdict) {
            is CallerVerdict.Refused -> refused(PasskeyRefusal.SECURITY)
            is CallerVerdict.Browser -> {
                val hash = option.clientDataHash?.takeIf { it.size == 32 } ?: return refused()
                PasskeyStep.Ready(itemId, credentialId, parsed, verdict, hash)
            }
            is CallerVerdict.App -> PasskeyStep.Ready(itemId, credentialId, parsed, verdict, null)
        }
    }

    /**
     * The person check for a [ready] pick. A request whose userVerification is "required" or "preferred" (absent
     * counts as "preferred", WebAuthn's default; an unknown value too) asks [check] exactly once; a request that says
     * "discouraged" asks nobody (null). A check that throws counts as the person's cancel.
     */
    suspend fun askPerson(ready: PasskeyStep.Ready, check: suspend () -> PersonCheck): PersonCheck? {
        if (ready.request.userVerification == "discouraged") return null
        return try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PersonCheck.CANCELLED
        }
    }

    /** [askPerson] asking the sign-in's own check ([PasskeySeams.personCheck]), never the creation one. */
    suspend fun askPerson(ready: PasskeyStep.Ready, activity: FragmentActivity): PersonCheck? =
        askPerson(ready) { PasskeySeams.personCheck.outcome(activity) }

    /**
     * What follows the person check [person] ([askPerson]): a cancel ends the request as cancelled whatever the request
     * said, and nothing is signed; a verified person is signed with UV; a check that could not run, or none asked, is
     * presence only, so a request that requires verification is refused ([sign]).
     */
    fun signAfter(
        ready: PasskeyStep.Ready,
        content: VaultContent,
        person: PersonCheck?,
        keyOf: (PasskeyRecord) -> PasskeyKeyRecord? = { it.toKeyRecord() },
    ): PasskeyStep = when (person) {
        PersonCheck.CANCELLED -> refused(PasskeyRefusal.CANCELLED)
        PersonCheck.VERIFIED -> sign(ready, content, true, keyOf)
        PersonCheck.UNAVAILABLE, null -> sign(ready, content, false, keyOf)
    }

    /** The platform error a refusal is answered with; none carries a text. */
    fun errorFor(refusal: PasskeyRefusal): GetCredentialException = when (refusal) {
        PasskeyRefusal.CANCELLED -> GetCredentialCancellationException()
        PasskeyRefusal.NOT_ALLOWED -> GetPublicKeyCredentialDomException(NotAllowedError())
        PasskeyRefusal.SECURITY -> GetPublicKeyCredentialDomException(SecurityError())
    }

    /**
     * The signature for a [ready] pick. [verifiedNow] is true only when the person was verified for THIS request; an
     * open vault alone is presence, and a request that requires verification is then refused. The record must still
     * be the one the vault would offer, its key readable, its rpId exactly the request's. A browser's own
     * clientDataHash is signed; for an app the clientDataJSON is built here with the app's `android:apk-key-hash:`
     * origin. The key is wiped after use, whatever the outcome.
     */
    fun sign(
        ready: PasskeyStep.Ready,
        content: VaultContent,
        verifiedNow: Boolean,
        keyOf: (PasskeyRecord) -> PasskeyKeyRecord? = { it.toKeyRecord() },
    ): PasskeyStep {
        val request = ready.request
        if (request.userVerification == "required" && !verifiedNow) return refused()
        val record = content.passkeyForSigning(ready.itemId, ready.credentialId) ?: return refused()
        val key = keyOf(record) ?: return refused()
        try {
            if (key.rpId != request.rpId || record.rpId != request.rpId) return refused()
            val clientData: ByteArray
            val hash: ByteArray
            when (val v = ready.verdict) {
                is CallerVerdict.Browser -> {
                    clientData = BROWSER_CLIENT_DATA
                    hash = ready.callersClientDataHash ?: return refused()
                }
                is CallerVerdict.App -> {
                    clientData = appClientData(request, v)
                    hash = ClientData.hash(clientData)
                }
                is CallerVerdict.Refused -> return refused(PasskeyRefusal.SECURITY)
            }
            val outcome = PasskeyAuthenticator.get(PasskeyGetRequest(request.rpId, request.allowCredentials, hash, verifiedNow), key)
            return if (outcome is PasskeyGetOutcome.Signed) PasskeyStep.Answer(PasskeyResponseJson.authentication(outcome, clientData)) else refused()
        } finally {
            key.wipe()
        }
    }

    /** CollectedClientData for an app (WebAuthn's shape, Android's extra member for the package). */
    private fun appClientData(request: PasskeyGetJson, app: CallerVerdict.App): ByteArray = buildJsonObject {
        put("type", "webauthn.get")
        put("challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(request.challenge))
        put("origin", app.origin)
        put("crossOrigin", false)
        put("androidPackageName", app.packageName)
    }.toString().encodeToByteArray()
}
