package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * A Secure Enclave for tests, which encrypts for real: each tag's key is a sealed-box key pair from the crypto
 * provider, so a record sealed under one key opens under no other. It counts prompts and keys, and records every
 * plaintext buffer it handed back ([handedBack]) and every buffer it was given to encrypt ([encryptedFrom]), as the
 * very arrays, so a test can see they were zeroed.
 *
 * [nextConsent] and [nextDecrypt] script the next prompt's answer: null releases, a number is LocalAuthentication's
 * error code. [faceChange] is what the system does when the enrolled faces change: every key bound to the old set goes.
 */
internal class StandInEnclave(private val crypto: CryptoProvider) : SecureEnclaveCalls {
    private class Key(val publicKey: ByteArray, val privateKey: ByteArray, val generation: Int, val inEnclave: Boolean)

    private val keys = LinkedHashMap<String, Key>()
    private var made = 0

    var biometric = true
    var nextConsent: Long? = null
    var nextDecrypt: Long? = null

    /** The next [makeKey] makes no key (no Secure Enclave, a hardware error). */
    var makeFails = false

    /** [tags] answers null (the Keychain did not list). */
    var listFails = false

    var prompts = 0
    val promptWords = ArrayList<PromptWords>()
    val deleted = ArrayList<String>()
    val handedBack = ArrayList<ByteArray>()
    val encryptedFrom = ArrayList<ByteArray>()

    val keyCount: Int get() = keys.size

    fun hasKey(tag: String): Boolean = tag in keys

    /** Which key [tag] holds now: a new number after every [makeKey]. */
    fun generation(tag: String): Int? = keys[tag]?.generation

    /** A key under [tag] that was not made through [makeKey] (the app of today's, another tag's, or a software key). */
    fun plant(tag: String, inEnclave: Boolean = true) {
        keys[tag] = newKey(inEnclave)
    }

    /** [plain] encrypted under [tag]'s public key, as [encrypt] does, without recording it: a test's own record. */
    fun sealFor(tag: String, plain: ByteArray): ByteArray = crypto.sealTo(keys.getValue(tag).publicKey, plain)

    fun faceChange() {
        keys.clear()
    }

    private fun newKey(inEnclave: Boolean): Key {
        val pair = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        return Key(pair.publicKey, pair.privateKey, ++made, inEnclave)
    }

    override fun biometricUsable(): Boolean = biometric

    override fun makeKey(tag: String): Boolean {
        keys.remove(tag)
        if (makeFails) {
            makeFails = false
            return false
        }
        keys[tag] = newKey(true)
        return true
    }

    override suspend fun consent(words: PromptWords): Consent {
        prompts++
        promptWords += words
        val code = nextConsent.also { nextConsent = null }
        return if (code == null) Consent.Given else Consent.Declined(code)
    }

    override fun encrypt(tag: String, plain: ByteArray): ByteArray? {
        encryptedFrom += plain
        val key = keys[tag] ?: return null
        return crypto.sealTo(key.publicKey, plain)
    }

    override suspend fun decrypt(tag: String, sealed: ByteArray, words: PromptWords): EnclaveDecrypt {
        prompts++
        promptWords += words
        val code = nextDecrypt.also { nextDecrypt = null }
        if (code != null) return EnclaveDecrypt.Declined(code)
        val key = keys[tag] ?: return EnclaveDecrypt.NoKey
        if (!key.inEnclave) return EnclaveDecrypt.NotInSecureEnclave
        val plain = runCatching { crypto.sealOpen(key.publicKey, key.privateKey, sealed) }.getOrNull() ?: return EnclaveDecrypt.Undecryptable
        handedBack += plain
        return EnclaveDecrypt.Plain(plain)
    }

    override fun deleteKey(tag: String): Boolean {
        deleted += tag
        keys.remove(tag)
        return true
    }

    override fun tags(): List<String>? = if (listFails) null else keys.keys.toList()
}

/** A test's words for each prompt: each one different, so a test can see which prompt was shown. */
internal fun standInWords(prompt: FaceIdPrompt): PromptWords = when (prompt) {
    FaceIdPrompt.Consent -> PromptWords("test consent", "")
    FaceIdPrompt.Unlock -> PromptWords("test unlock", "test password")
    is FaceIdPrompt.Confirm -> PromptWords("test confirm: " + prompt.reason, "test password")
    FaceIdPrompt.ConfirmWithoutReason -> PromptWords("test confirm", "test password")
}
