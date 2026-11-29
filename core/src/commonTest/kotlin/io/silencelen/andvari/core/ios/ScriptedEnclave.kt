package io.silencelen.andvari.core.ios

import kotlinx.coroutines.CompletableDeferred

/**
 * [StandInEnclave] with the failures a real Keychain and prompt can show: a consent that throws ([consentThrows]), a
 * consent prompt that stays up until the test answers or cancels it ([holdConsents], [held]), a key maker that throws
 * after making the key ([makeThrows]), an encryption that throws ([encryptThrows]) and a decryption that answers what the
 * test sets ([nextAnswer]). It records which tags were made ([made]), decrypted ([decrypted]) and asked to go ([asked]).
 */
internal class ScriptedEnclave(val inner: StandInEnclave) : SecureEnclaveCalls by inner {
    val made = ArrayList<String>()
    val decrypted = ArrayList<String>()
    val asked = ArrayList<String>()

    var consentThrows: Throwable? = null
    var makeThrows = false
    var encryptThrows = false

    /** The frame the throwing encryption was handed, as the very array. */
    var encryptSaw: ByteArray? = null

    /** What the next decryption answers instead of the stand-in's own. */
    var nextAnswer: EnclaveDecrypt? = null

    /** How many of the next consent prompts stay up until the test answers them through [held]. */
    var holdConsents = 0

    /** Each consent prompt that is up, oldest first: complete it to answer, or cancel the preparation that waits on it. */
    val held = ArrayList<CompletableDeferred<Consent>>()

    /** Every prompt shown, the held ones included. */
    val prompts: Int get() = inner.prompts + held.size

    override fun makeKey(tag: String): Boolean {
        made += tag
        val r = inner.makeKey(tag)
        if (makeThrows) throw IllegalStateException("the key maker threw after making the key")
        return r
    }

    override suspend fun consent(words: PromptWords): Consent {
        consentThrows?.let { throw it }
        if (holdConsents > 0) {
            holdConsents--
            val answer = CompletableDeferred<Consent>()
            held += answer
            return answer.await()
        }
        return inner.consent(words)
    }

    override fun encrypt(tag: String, plain: ByteArray): ByteArray? {
        if (encryptThrows) {
            encryptSaw = plain
            throw IllegalStateException("the encryption threw")
        }
        return inner.encrypt(tag, plain)
    }

    override suspend fun decrypt(tag: String, sealed: ByteArray, words: PromptWords): EnclaveDecrypt {
        decrypted += tag
        nextAnswer?.let {
            nextAnswer = null
            return it
        }
        return inner.decrypt(tag, sealed, words)
    }

    override fun deleteKey(tag: String): Boolean {
        asked += tag
        return inner.deleteKey(tag)
    }
}
