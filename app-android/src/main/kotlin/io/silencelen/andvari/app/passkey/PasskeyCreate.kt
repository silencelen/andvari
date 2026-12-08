package io.silencelen.andvari.app.passkey

import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import androidx.annotation.RequiresApi
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.ProviderCreateCredentialRequest
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.FillLog
import io.silencelen.andvari.app.autofill.OneUseTokens
import io.silencelen.andvari.app.trust.AndroidKeyWrap
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyAuthenticator
import io.silencelen.andvari.core.client.passkey.PasskeyCreateOutcome
import io.silencelen.andvari.core.client.passkey.PasskeyCreateRequest
import io.silencelen.andvari.core.client.passkey.PasskeyResponseJson
import io.silencelen.andvari.core.client.passkey.PublicKeyCredentialParam
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.passkey.ClientData
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Base64

/**
 * The parts of a creation request (WebAuthn PublicKeyCredentialCreationOptions as JSON) that andvari acts on, read
 * strictly: a request that is not this shape is not answered at all.
 */
internal class PasskeyCreateJson private constructor(
    val rpId: String,
    val rpName: String?,
    userId: ByteArray,
    val userName: String,
    val userDisplayName: String?,
    challenge: ByteArray,
    /** The algorithms of the request's `public-key` parameters, in its order. */
    val algs: List<Long>,
    excludeCredentials: List<ByteArray>,
    /** "required", "preferred", "discouraged", or null when the request does not say. */
    val userVerification: String?,
) {
    private val user = userId.copyOf()
    private val challengeBytes = challenge.copyOf()
    private val exclude = excludeCredentials.map { it.copyOf() }

    val userId: ByteArray get() = user.copyOf()
    val challenge: ByteArray get() = challengeBytes.copyOf()
    val excludeCredentials: List<ByteArray> get() = exclude.map { it.copyOf() }

    /** ES256 is the one algorithm andvari makes keys for; a request that does not offer it is declined. */
    val offersEs256: Boolean get() = PasskeyAuthenticator.ALG_ES256 in algs

    companion object {
        /**
         * The request, or null when it is not a JSON object with a base64url `challenge`; an `rp` object whose `id` is
         * a host name andvari would sign for ([CallerOrigin.validRpId]) and whose `name` is absent or a string; a
         * `user` object with a base64url `id` of 1 to 64 bytes, a string `name` and a `displayName` absent or a string;
         * a `pubKeyCredParams` list of objects with a string `type` and an integer `alg`; an `excludeCredentials`
         * absent or a list of objects with a string `type` and, for each `public-key` one, a base64url `id`; an
         * `authenticatorSelection` absent or an object whose `userVerification` is absent or a string. An rpId the
         * request leaves out is not guessed: such a request is not answered.
         */
        fun parse(json: String?): PasskeyCreateJson? = try {
            val o = Json.parseToJsonElement(json ?: return null) as? JsonObject ?: return null
            val challenge = o.string("challenge")?.let(PasskeyGetJson::b64url) ?: return null
            val rp = o["rp"] as? JsonObject ?: return null
            val rpId = rp.string("id") ?: return null
            if (!CallerOrigin.validRpId(rpId)) return null
            val rpName = rp.optionalString("name") ?: return null
            val user = o["user"] as? JsonObject ?: return null
            val userId = user.string("id")?.let(PasskeyGetJson::b64url) ?: return null
            if (userId.size !in 1..PasskeyAuthenticator.MAX_USER_HANDLE) return null
            val userName = user.string("name") ?: return null
            val displayName = user.optionalString("displayName") ?: return null
            val params = o["pubKeyCredParams"] as? JsonArray ?: return null
            val algs = params.map { e ->
                val p = e as? JsonObject ?: return null
                val type = p.string("type") ?: return null
                val alg = (p["alg"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return null
                if (type == "public-key") alg else null
            }.filterNotNull()
            val exclude = when (val a = o["excludeCredentials"]) {
                null, JsonNull -> emptyList()
                is JsonArray -> a.map { e ->
                    val entry = e as? JsonObject ?: return null
                    val type = entry.string("type") ?: return null
                    if (type != "public-key") null else entry.string("id")?.let(PasskeyGetJson::b64url) ?: return null
                }.filterNotNull()
                else -> return null
            }
            val uv = when (val sel = o["authenticatorSelection"]) {
                null, JsonNull -> null
                is JsonObject -> (sel.optionalString("userVerification") ?: return null).value
                else -> return null
            }
            PasskeyCreateJson(rpId, rpName.value, userId, userName, displayName.value, challenge, algs, exclude, uv)
        } catch (e: Exception) {
            null
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** A key that may be absent or null ([Optional.value] null) or a string; null for any other value. */
        private class Optional(val value: String?)

        private fun JsonObject.optionalString(key: String): Optional? = when (val v = this[key]) {
            null, JsonNull -> Optional(null)
            else -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { Optional(it.content) }
        }
    }
}

/**
 * The first answer to a creation request: fast, with no screen and no network. Only a request that reads as a
 * well-formed creation request offering ES256 ([PasskeyCreateJson]) is answered; any other gets no place to create.
 * - Signed out: nothing.
 * - Locked: one place, titled with the fill window's own unlock line ([AndroidKeyWrap.UNLOCK_TITLE]); its screen
 *   unlocks first ([PasskeyCreateActivity]).
 * - Open: one place, the personal vault, under the name the app shows for it; with no personal vault, nothing (a
 *   passkey is made only there). The caller is not checked here: that check may ask the site over the network, so it
 *   waits for the person's pick.
 */
@RequiresApi(34)
internal object PasskeyCreateEntries {

    fun answer(context: Context, request: BeginCreateCredentialRequest, access: ContentFillSession.Access): BeginCreateCredentialResponse {
        val publicKey = request as? BeginCreatePublicKeyCredentialRequest ?: return BeginCreateCredentialResponse()
        val parsed = PasskeyCreateJson.parse(publicKey.requestJson) ?: return BeginCreateCredentialResponse()
        if (!parsed.offersEs256) return BeginCreateCredentialResponse()
        val title: String = when (access) {
            ContentFillSession.Access.SignedOut -> return BeginCreateCredentialResponse()
            ContentFillSession.Access.Locked -> AndroidKeyWrap.UNLOCK_TITLE
            is ContentFillSession.Access.Open ->
                access.content.vaultsForNewItems().firstOrNull { it.personal }?.name?.takeIf { it.isNotEmpty() }
                    ?: return BeginCreateCredentialResponse()
        }
        return BeginCreateCredentialResponse(listOf(CreateEntry.Builder(title, createIntent(context)).build()), null)
    }

    /** The one-use value in the base intent; mutable so the system adds the request. */
    private fun createIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        PasskeyEntries.requestCodes.next(),
        PasskeyTokens.bake(Intent(context, PasskeyCreateActivity::class.java), PasskeyTokens.creates),
        PasskeyEntries.FLAGS,
    )
}

/** Which DOM error a refused creation is answered with. */
internal enum class CreateRefusal {
    /** The request may not be answered from this pick (spent value, a check failed, the person not verified). */
    NOT_ALLOWED,

    /** The caller may not speak for the rpId: SecurityError. */
    SECURITY,

    /** The vault already holds a passkey on the request's exclude list: InvalidStateError. */
    INVALID_STATE,

    /** The request does not offer ES256: NotSupportedError. */
    NOT_SUPPORTED,

    /** The passkey could not be kept in the vault: UnknownError, and the site holds no passkey. */
    NOT_KEPT,

    /** The person cancelled the check: the creation ends as cancelled, with no key made and nothing saved. */
    CANCELLED,
}

internal sealed interface CreateStep {
    /** The value was spent and the request reads well; the vault and the caller come next. */
    class Picked internal constructor(val request: PasskeyCreateJson, val caller: CallingAppInfo, callersClientDataHash: ByteArray?) : CreateStep {
        private val hash = callersClientDataHash?.copyOf()
        val callersClientDataHash: ByteArray? get() = hash?.copyOf()
    }

    /** The caller was checked and the exclude list passed; the person's verification and the key come next. */
    class Ready internal constructor(val request: PasskeyCreateJson, val verdict: CallerVerdict, callersClientDataHash: ByteArray?) : CreateStep {
        private val hash = callersClientDataHash?.copyOf()
        val callersClientDataHash: ByteArray? get() = hash?.copyOf()
    }

    /** The new passkey, as the caller receives it; given only after the vault kept it. */
    class Answer internal constructor(val responseJson: String) : CreateStep

    class Refused internal constructor(val error: CreateRefusal) : CreateStep
}

/**
 * The person picked andvari's place to create a passkey: what is checked, in which order, and what is written (spec
 * 08). The one write is [VaultContent.savePasskey]; the site is answered only after it said [ActionResult.Ok].
 */
internal object PasskeyCreation {
    /** What a browser's answer carries for clientDataJSON: the browser builds the real one and hashed it itself. */
    private val BROWSER_CLIENT_DATA = "{}".encodeToByteArray()
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    private fun refused(error: CreateRefusal = CreateRefusal.NOT_ALLOWED) = CreateStep.Refused(error)

    /**
     * The pick, before anything else: the one-use value baked into the entry is spent first (a spent or unknown one is
     * refused, and a value is spent even when the request cannot be read); then the request is read again, strictly.
     * Nobody is asked anything here, and the vault is not read.
     */
    fun open(oneUse: String?, tokens: OneUseTokens, request: ProviderCreateCredentialRequest?): CreateStep {
        if (!tokens.retire(oneUse)) return refused()
        val calling = request?.callingRequest as? CreatePublicKeyCredentialRequest ?: return refused()
        val parsed = PasskeyCreateJson.parse(calling.requestJson) ?: return refused()
        if (!parsed.offersEs256) return refused(CreateRefusal.NOT_SUPPORTED)
        return CreateStep.Picked(parsed, request.callingAppInfo, calling.clientDataHash)
    }

    /**
     * The caller, then the exclude list. [check] is asked once, about the request's rpId: it may ask the site over the
     * network, which no earlier step does. A refused caller is logged once, by the refusal's name and its package
     * only ([FillLog]). A browser must have sent a 32-byte clientDataHash. Only for a caller that
     * may speak for the rpId is the vault asked which passkeys it holds there ([VaultContent.passkeyExcludes]); one of
     * them on the request's exclude list declines the creation with nothing made.
     */
    fun vet(picked: CreateStep.Picked, content: VaultContent, check: (CallingAppInfo, String) -> CallerVerdict): CreateStep {
        val request = picked.request
        val verdict = check(picked.caller, request.rpId)
        val hash = when (verdict) {
            is CallerVerdict.Refused -> {
                FillLog.passkeyCreateRefused(picked.caller.packageName, verdict.reason)
                return refused(CreateRefusal.SECURITY)
            }
            is CallerVerdict.Browser -> picked.callersClientDataHash?.takeIf { it.size == 32 } ?: return refused()
            is CallerVerdict.App -> null
        }
        val held = content.passkeyExcludes(request.rpId).mapNotNull(PasskeyGetJson::b64url)
        if (request.excludeCredentials.any { ex -> held.any { it.contentEquals(ex) } }) return refused(CreateRefusal.INVALID_STATE)
        return CreateStep.Ready(request, verdict, hash)
    }

    /**
     * The person's answer for this creation, as for a sign-in ([PasskeySignIn.askPerson]): a request that says
     * "discouraged" asks nobody (null); any other value, absent and unknown included, asks [check] exactly once. A
     * check that throws after it was asked counts as [PersonCheck.CANCELLED].
     */
    suspend fun personCheck(ready: CreateStep.Ready, check: suspend () -> PersonCheck): PersonCheck? {
        if (ready.request.userVerification == "discouraged") return null
        return try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PersonCheck.CANCELLED
        }
    }

    /** [personCheck] asking the creation's own check ([PasskeySeams.createPersonCheck]), never the sign-in one. */
    suspend fun personCheck(ready: CreateStep.Ready, activity: FragmentActivity): PersonCheck? =
        personCheck(ready) { PasskeySeams.createPersonCheck.outcome(activity) }

    /**
     * The client data JSON the answer carries and the hash the new key's request is made over: a browser's own hash
     * (with a placeholder JSON, the browser puts in the real one); for an app, a JSON built here with type
     * `webauthn.create`, the request's challenge and the app's `android:apk-key-hash:` origin, and its SHA-256.
     */
    fun clientData(ready: CreateStep.Ready): Pair<ByteArray, ByteArray> = when (val v = ready.verdict) {
        is CallerVerdict.App -> {
            val json = buildJsonObject {
                put("type", "webauthn.create")
                put("challenge", b64.encodeToString(ready.request.challenge))
                put("origin", v.origin)
                put("crossOrigin", false)
                put("androidPackageName", v.packageName)
            }.toString().encodeToByteArray()
            json to ClientData.hash(json)
        }
        else -> BROWSER_CLIENT_DATA to (ready.callersClientDataHash ?: ByteArray(0))
    }

    /**
     * The steps after the pick, in their one order: the caller is checked ([vet]), then the person ([check]), then the
     * passkey is made and saved, and the answer built only after the save held ([make]). A step that does not go on ends
     * the creation with its own answer, and nothing after it runs.
     */
    suspend fun proceed(
        picked: CreateStep.Picked,
        vet: suspend (CreateStep.Picked) -> CreateStep,
        check: suspend (CreateStep.Ready) -> PersonCheck?,
        make: suspend (CreateStep.Ready, PersonCheck?) -> CreateStep,
    ): CreateStep {
        val vetted = vet(picked)
        if (vetted !is CreateStep.Ready) return vetted
        val person = check(vetted)
        return make(vetted, person)
    }

    /**
     * Makes the passkey for a [ready] pick and keeps it, in that order. [person] is the answer of [personCheck] for
     * THIS request (null: nobody was asked). A cancelled check ends the creation as cancelled before any key is made
     * or anything is saved; a request that requires verification is refused unless the person was verified; otherwise
     * the key carries the UV flag only for [PersonCheck.VERIFIED]. The new record goes to [VaultContent.savePasskey] with the browser's origin as its address (an app gives none),
     * in the mode that must reach the server; only after [ActionResult.Ok], so only once the server took it, is the answer built. Any other answer, or a thrown error, is a refusal, and no answer
     * is built. The key's bytes are wiped whatever the outcome.
     */
    suspend fun make(
        ready: CreateStep.Ready,
        content: VaultContent,
        person: PersonCheck?,
        nowMs: Long,
        crypto: CryptoProvider,
        authenticator: (PasskeyCreateRequest) -> PasskeyCreateOutcome = { PasskeyAuthenticator.create(crypto, it, emptyList()) },
        respond: (PasskeyCreateOutcome.Created, ByteArray) -> String = PasskeyResponseJson::registration,
    ): CreateStep {
        val request = ready.request
        if (person == PersonCheck.CANCELLED) return refused(CreateRefusal.CANCELLED)
        val verifiedNow = person == PersonCheck.VERIFIED
        if (request.userVerification == "required" && !verifiedNow) return refused()
        val siteUrl = when (val v = ready.verdict) {
            is CallerVerdict.Browser -> v.origin
            is CallerVerdict.App -> null
            is CallerVerdict.Refused -> return refused(CreateRefusal.SECURITY)
        }
        val (clientJson, hash) = clientData(ready)
        // The exclude list was checked against the vault in [vet]; the authenticator gets no records of its own.
        val outcome = authenticator(
            PasskeyCreateRequest(
                request.rpId, request.rpName, request.userId, request.userName, request.userDisplayName,
                request.algs.map { PublicKeyCredentialParam("public-key", it) }, request.excludeCredentials, hash, verifiedNow,
            ),
        )
        val created = when (outcome) {
            is PasskeyCreateOutcome.Created -> outcome
            PasskeyCreateOutcome.NotSupported -> return refused(CreateRefusal.NOT_SUPPORTED)
            PasskeyCreateOutcome.Excluded -> return refused(CreateRefusal.INVALID_STATE)
            is PasskeyCreateOutcome.Invalid -> return refused()
        }
        try {
            val key = created.record.privateKeyPkcs8()
            val record = try {
                PasskeyRecord(
                    credentialId = b64.encodeToString(created.record.credentialId),
                    rpId = request.rpId,
                    rpName = request.rpName,
                    userHandle = b64.encodeToString(created.record.userHandle),
                    userName = request.userName,
                    userDisplayName = request.userDisplayName,
                    alg = PasskeyAuthenticator.ALG_ES256,
                    privateKey = b64.encodeToString(key),
                    createdAt = nowMs,
                )
            } finally {
                key.fill(0)
            }
            val saved = try {
                // The site gets the passkey only once the server holds it: a save that would only wait is a failure.
                content.savePasskey(record, siteUrl, mustReachServer = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return refused(CreateRefusal.NOT_KEPT)
            }
            if (saved != ActionResult.Ok) return refused(CreateRefusal.NOT_KEPT)
            return CreateStep.Answer(respond(created, clientJson))
        } finally {
            created.record.wipe()
        }
    }
}
