package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.session.BiometricOutcome
import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.KeyWrapPrepared
import io.silencelen.andvari.core.client.session.LocalAuthenticationCodes
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The few calls of the iPhone's Secure Enclave and Face ID prompt that quick unlock needs, one key per tag, all in the
 * new path's Keychain group. Everything else (the frame, the tag rule, what each answer means) is decided in shared
 * code ([FaceIdKeyWrap]), so it runs and is tested on every platform; the iPhone's implementation holds only the calls.
 */
internal interface SecureEnclaveCalls {
    /** A strong biometric (Face ID or Touch ID) is enrolled and usable now. */
    fun biometricUsable(): Boolean

    /**
     * A fresh key for [tag], replacing any key it had: on a device a Secure Enclave P-256 key bound to the current
     * biometric set and a set passcode. False when none could be made, or (outside the simulator) the key made is not
     * the Secure Enclave's; then no key is left for [tag].
     */
    fun makeKey(tag: String): Boolean

    /** The consent prompt, with [words]: [Consent.Given] when the person consented. */
    suspend fun consent(words: PromptWords): Consent

    /** [plain] encrypted with [tag]'s public key (no prompt); null when there is no key or the encryption failed. */
    fun encrypt(tag: String, plain: ByteArray): ByteArray?

    /** The prompt, with [words], then [sealed] decrypted with [tag]'s private key behind it. */
    suspend fun decrypt(tag: String, sealed: ByteArray, words: PromptWords): EnclaveDecrypt

    /** [tag]'s key goes. True when it is gone or was never there. */
    fun deleteKey(tag: String): Boolean

    /** The tags of the keys in the new path's Keychain group, or null when they could not be listed. */
    fun tags(): List<String>?
}

/** What the consent prompt came to. */
internal sealed class Consent {
    data object Given : Consent()

    /** Not given: [code] is LocalAuthentication's error code ([LocalAuthenticationCodes]). */
    class Declined(val code: Long) : Consent()
}

/** What a decryption behind the prompt came to. */
internal sealed class EnclaveDecrypt {
    /** The decrypted bytes, in a buffer the receiver zeroes (the enclave's own copies are zeroed already). */
    class Plain(val bytes: ByteArray) : EnclaveDecrypt()

    /** The tag has no key (never made, deleted, or removed by the system when the biometric set changed). */
    data object NoKey : EnclaveDecrypt()

    /** The tag's key is not the Secure Enclave's, outside the simulator. */
    data object NotInSecureEnclave : EnclaveDecrypt()

    /** The prompt did not release: [code] is LocalAuthentication's error code ([LocalAuthenticationCodes]). */
    class Declined(val code: Long) : EnclaveDecrypt()

    /** The key was found and the prompt released, but the bytes did not decrypt under it. */
    data object Undecryptable : EnclaveDecrypt()

    /** The Keychain did not answer with the key now (an error other than "not found"). */
    data object Unavailable : EnclaveDecrypt()
}

/**
 * Which prompt is shown. The words of each are not decided here: the wrap's builder hands them over
 * ([FaceIdKeyWrap.words]); the app passes [IosHostChoices.faceIdWords], the Android app's own words.
 */
internal sealed class FaceIdPrompt {
    /** The consent at enrolment (turning quick unlock on). */
    data object Consent : FaceIdPrompt()

    /** A quick unlock. */
    data object Unlock : FaceIdPrompt()

    /** A confirmation of the person's presence, for what the engine names in [reason] (a device link's new device). */
    class Confirm(val reason: String) : FaceIdPrompt()

    /** A confirmation of the person's presence for which the engine named nothing. */
    data object ConfirmWithoutReason : FaceIdPrompt()
}

/**
 * The words one prompt shows: [reason] under the system's Face ID sheet (never blank: the system refuses a blank
 * reason, so a blank one shows no prompt), and [fallbackButton] on the button that gives up on Face ID for the master
 * password (empty: the system shows no such button).
 */
internal class PromptWords(val reason: String, val fallbackButton: String)

/** Which Keychain tags are the new path's Face ID keys. */
internal object FaceIdTags {
    /**
     * A tag the quick-unlock keeper names a slot by (`andvari.ovh.<32 hex>.qk`). Never the app of today's
     * (`io.silencelen.andvari.quickunlock.…`), nor any other.
     */
    fun isNewPath(tag: String): Boolean {
        if (tag.length != PREFIX.length + HEX_CHARS + SUFFIX.length || !tag.startsWith(PREFIX) || !tag.endsWith(SUFFIX)) return false
        return tag.substring(PREFIX.length, PREFIX.length + HEX_CHARS).all { it in '0'..'9' || it in 'a'..'f' }
    }

    private const val PREFIX = "andvari.ovh."
    private const val SUFFIX = ".qk"

    /** The first 16 bytes of a SHA-256, in lowercase hex (`QuickUnlockKeeper`'s slot). */
    private const val HEX_CHARS = 32
}

/**
 * The iPhone's [PlatformKeyWrap]: the account's key sealed under a Secure Enclave key that Face ID releases, one key
 * per slot, its tag the slot. What is sealed is a [FaceIdFrame], so the associated data is bound to the record although
 * Apple's ECIES takes none.
 *
 * - [prepare] makes a fresh key for the slot first, then shows the consent prompt; a prompt that is not consented, or
 *   anything that goes wrong, leaves no key. Its sealer seals once, at once, and keeps nothing of the lent secret.
 *   Preparations of one slot may overlap (a second enrolment while the first one's prompt is up): a clean-up deletes
 *   only the key its own preparation made, so an older one never deletes the key a newer one made, and none deletes a
 *   key that another preparation has sealed a record under since.
 * - [open] and [openToConfirm]: no key, a key outside the Secure Enclave (outside the simulator), or a record that does
 *   not open to a frame bound to this associated data is [KeyWrapOpen.Invalidated]; the prompt's answers map through
 *   [LocalAuthenticationCodes.outcome], and a lockout never destroys the key. Nothing is destroyed here: that is the
 *   keeper's to decide.
 * - [destroy] deletes that slot's key only, and only a tag of [FaceIdTags.isNewPath].
 * - Until [earlierInstallGone] says the keys an earlier install left are known to be gone ([FirstStart]),
 *   [strongBiometric] is false (quick unlock is not offered), [prepare] fails before any key is made and before any
 *   prompt, and [open] and [openToConfirm] are refused before any prompt, with nothing destroyed; [destroy] still destroys.
 *
 * [words] gives the words of each prompt ([FaceIdPrompt]); the app passes [IosHostChoices.faceIdWords].
 */
internal class FaceIdKeyWrap(
    private val enclave: SecureEnclaveCalls,
    private val crypto: CryptoProvider,
    private val earlierInstallGone: () -> Boolean,
    private val words: (FaceIdPrompt) -> PromptWords,
) : PlatformKeyWrap {
    /** No while an earlier install's keys are not known to be gone: turning quick unlock on could only fail then, so it is not offered. */
    override fun strongBiometric(): Boolean = earlierInstallGone() && enclave.biometricUsable()

    override suspend fun prepare(slot: String, aad: ByteArray): KeyWrapPrepare {
        // A tag outside the rule is never made, so nothing of another tag is replaced.
        if (!FaceIdTags.isNewPath(slot)) return KeyWrapPrepare.Failed
        // An earlier install's keys not yet known to be gone: no key is made, so the first start's retry can never take one of this install's.
        if (!earlierInstallGone()) return KeyWrapPrepare.Failed
        val consentWords = words(FaceIdPrompt.Consent)
        if (consentWords.reason.isBlank()) return KeyWrapPrepare.Failed
        val digest = FaceIdFrame.digest(crypto, aad)
        val mine = begin(slot)
        try {
            if (!enclave.makeKey(slot)) {
                if (holds(slot, mine)) enclave.deleteKey(slot)
                return KeyWrapPrepare.Failed
            }
            synchronized(preparing) { made[slot] = mine }
            return when (val c = enclave.consent(consentWords)) {
                Consent.Given -> KeyWrapPrepare.Prepared(Sealer(slot, digest, mine))
                is Consent.Declined -> {
                    // Not consented: the fresh key goes, whatever the reason, unless a newer preparation made the slot's key since or sealed under it.
                    if (holds(slot, mine)) enclave.deleteKey(slot)
                    if (LocalAuthenticationCodes.outcome(c.code) == BiometricOutcome.CANCELLED) KeyWrapPrepare.Cancelled else KeyWrapPrepare.Failed
                }
            }
        } catch (t: Throwable) {
            // A cancelled wait or anything thrown: no key is left behind either, unless it is a newer preparation's.
            runCatching { if (holds(slot, mine)) enclave.deleteKey(slot) }
            throw t
        }
    }

    private val preparing = SynchronizedObject()

    /** How many preparations of each slot have begun. Read and written under [preparing], as are the two below. */
    private val begun = HashMap<String, Int>()

    /** The last preparation of each slot whose key maker made the key. */
    private val made = HashMap<String, Int>()

    /** The preparation of each slot whose clean-up may delete the slot's present key ([holds]). */
    private val holder = HashMap<String, Int>()

    /** A preparation of [slot] begins: its number. It holds the slot's key from now on, since it makes the key anew. */
    private fun begin(slot: String): Int = synchronized(preparing) { ((begun[slot] ?: 0) + 1).also { begun[slot] = it; holder[slot] = it } }

    /**
     * No newer preparation of [slot] has begun since [mine], and none has sealed under the key since: its clean-up may
     * delete the slot's key, which is then the one it made. A newer one made the key anew, and a record sealed under the
     * key is another preparation's: the clean-up must not take either.
     */
    private fun holds(slot: String, mine: Int): Boolean = synchronized(preparing) { holder[slot] == mine }

    /** Seals once; holds the slot, the digest of the associated data and its preparation's number, never a secret. */
    private inner class Sealer(private val slot: String, private val digest: ByteArray, private val mine: Int) : KeyWrapPrepared {
        private var used = false

        override fun seal(secret: ByteArray): ByteArray? {
            if (used) return null
            used = true
            // The lent buffer is only read, into a frame of this wrap's own, which is zeroed once the enclave has read it.
            val frame = FaceIdFrame.frame(digest, secret) ?: return null
            try {
                // Sealed under the key the newest preparation made: that key is now this record's, and no other clean-up takes it.
                return synchronized(preparing) { enclave.encrypt(slot, frame)?.also { if (made[slot] == begun[slot]) holder[slot] = mine } }
            } finally {
                frame.fill(0)
            }
        }

        override fun discard() {
            used = true
        }
    }

    override suspend fun open(slot: String, sealed: ByteArray, aad: ByteArray): KeyWrapOpen =
        opened(slot, sealed, aad, FaceIdPrompt.Unlock)

    override suspend fun openToConfirm(slot: String, sealed: ByteArray, aad: ByteArray, reason: String?): KeyWrapOpen =
        opened(slot, sealed, aad, reason?.takeIf { it.isNotBlank() }?.let { FaceIdPrompt.Confirm(it) } ?: FaceIdPrompt.ConfirmWithoutReason)

    private suspend fun opened(slot: String, sealed: ByteArray, aad: ByteArray, prompt: FaceIdPrompt): KeyWrapOpen {
        // A tag outside the rule is never opened: no such key is this wrap's.
        if (!FaceIdTags.isNewPath(slot)) return KeyWrapOpen.Invalidated
        // Nor is any key opened then: a key from before this install opens nothing, and nothing is destroyed for it.
        if (!earlierInstallGone()) return KeyWrapOpen.Refused
        val promptWords = words(prompt)
        if (promptWords.reason.isBlank()) return KeyWrapOpen.Refused
        return when (val d = enclave.decrypt(slot, sealed, promptWords)) {
            is EnclaveDecrypt.Plain -> FaceIdFrame.unframe(crypto, d.bytes, aad)?.let { KeyWrapOpen.Opened(it) } ?: KeyWrapOpen.Invalidated
            EnclaveDecrypt.NoKey, EnclaveDecrypt.NotInSecureEnclave, EnclaveDecrypt.Undecryptable -> KeyWrapOpen.Invalidated
            is EnclaveDecrypt.Declined -> answer(LocalAuthenticationCodes.outcome(d.code))
            EnclaveDecrypt.Unavailable -> KeyWrapOpen.Refused
        }
    }

    override fun destroy(slot: String) {
        if (!FaceIdTags.isNewPath(slot)) return
        runCatching { enclave.deleteKey(slot) }
    }

    private companion object {
        /** A prompt that did not release, as the contract reads it: only an invalidated set is a wipe; a lockout keeps the key. */
        fun answer(outcome: BiometricOutcome): KeyWrapOpen = when (outcome) {
            BiometricOutcome.CANCELLED -> KeyWrapOpen.Cancelled
            BiometricOutcome.LOCKED_OUT, BiometricOutcome.DEVICE_ERROR -> KeyWrapOpen.Refused
            BiometricOutcome.INVALIDATED -> KeyWrapOpen.Invalidated
        }
    }
}

/**
 * The first start of an install: the Face ID keys an earlier install of the new path left (the Keychain outlives an
 * uninstall) go. Only tags of [FaceIdTags.isNewPath] are deleted; a key of any other tag is never touched.
 */
internal object FaceIdEarlierInstall {
    /** True when no key of the new path's tags is left (or there was none); false when one could not be listed or deleted. */
    fun deleteKeys(enclave: SecureEnclaveCalls): Boolean = runCatching {
        val ours = enclave.tags()?.filter(FaceIdTags::isNewPath) ?: return false
        var deleted = true
        for (tag in ours) if (!enclave.deleteKey(tag)) deleted = false
        val left = enclave.tags() ?: return false
        deleted && left.none(FaceIdTags::isNewPath)
    }.getOrDefault(false)
}
