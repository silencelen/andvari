package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CredentialIdentity
import io.silencelen.andvari.core.app.PasskeyOffer
import io.silencelen.andvari.core.crypto.Bytes
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * What the system's list of logins (the suggestions iOS offers above the keyboard) should hold now
 * ([IphoneTrustModel.systemLogins]). It names hosts and usernames only, never a password.
 */
sealed class IphoneSystemLogins {
    /** Nobody is signed in on this device: the system's list is emptied. */
    data object Forget : IphoneSystemLogins()

    /**
     * Somebody is signed in but no vault content is open, or it cannot be read just now: the system's list stays as it
     * is, as it does on the lock screen.
     */
    data object Leave : IphoneSystemLogins()

    /**
     * The open vault's logins, one entry per web address (empty where there are none or none may be offered), and
     * [passkeys], the personal vault's passkeys it may offer. [round] grows whenever the same lists must be handed to the
     * system again: the phone's AutoFill provider was switched on, or a write was not taken
     * ([IphoneTrustModel.systemLoginsWritten]); the phone hands the lists when they or the round differ from what it
     * handed last.
     */
    data class Hold(
        val list: List<CredentialIdentity>,
        val passkeys: List<IphonePasskeyIdentity> = emptyList(),
        val round: Int = 0,
    ) : IphoneSystemLogins()
}

/**
 * One passkey for the system's list: the site, the user name, and the credential id and the account's handle at the
 * site as STANDARD base64 with padding, which the phone decodes with its plain call. It holds no key.
 */
data class IphonePasskeyIdentity(val itemId: String, val rpId: String, val userName: String, val credentialId: String, val userHandle: String) {
    /** The item and the site only: the credential id and the account's handle at the site stay out of any log line. */
    override fun toString(): String = "IphonePasskeyIdentity(itemId=$itemId, rpId=$rpId)"
}

@OptIn(ExperimentalEncodingApi::class)
private val standardB64 = Base64.Default

/**
 * [offer] for the system's list, its two base64url values turned into the standard padded form; null where either does
 * not decode strictly or decodes to no bytes, so that such a record is left out and nothing is thrown.
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun iphonePasskeyIdentity(offer: PasskeyOffer): IphonePasskeyIdentity? {
    val credentialId = Bytes.fromB64Canonical(offer.credentialId)?.takeIf { it.isNotEmpty() } ?: return null
    val userHandle = Bytes.fromB64Canonical(offer.userHandle)?.takeIf { it.isNotEmpty() } ?: return null
    return IphonePasskeyIdentity(offer.itemId, offer.rpId, offer.userName, standardB64.encode(credentialId), standardB64.encode(userHandle))
}
