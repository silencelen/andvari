package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Hkdf

/**
 * The notes word index: how a search looks inside notes while the notes stay closed. Each note's text is cut into
 * whole words ([words]) and each word is kept only as its keyed mark ([mark]) under a key derived from the account's
 * UVK ([key]); a search's words are marked the same way and compared. No part of a word matches. The key and the
 * index live in memory for one unlock and are dropped at the lock. The web vault does the same, and
 * spec/test-vectors/note-words.json pins the key, the words and the marks for every engine.
 */
object NoteWords {
    /**
     * The HKDF-SHA-256 info label of the index key: its own, used for nothing else, in the `andvari/v2|` namespace of
     * every label (spec 01 §5.5). The web vault derives the same key with the same label.
     */
    const val INFO = "andvari/v2|note-words"

    /** The index key: HKDF-SHA-256 of [uvk] with an empty salt under [INFO], 32 bytes, used as an HMAC-SHA-256 key. */
    fun key(crypto: CryptoProvider, uvk: ByteArray): ByteArray =
        Hkdf.sha256(crypto, ikm = uvk, salt = ByteArray(0), info = INFO.encodeToByteArray(), length = 32)

    /**
     * The whole words of [text]: Unicode NFKC, then lower case, then cut at every character that is not a letter, a
     * combining mark or a digit (Unicode classes L, M and N); each distinct word once, in first-seen order.
     */
    fun words(text: String): List<String> {
        val s = nfkcText(text).lowercase()
        val out = LinkedHashSet<String>()
        val word = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val pair = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
            val cp = if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) else c.code
            val n = if (pair) 2 else 1
            if (isWordCodePoint(cp)) {
                word.appendRange(s, i, i + n)
            } else if (word.isNotEmpty()) {
                out.add(word.toString())
                word.clear()
            }
            i += n
        }
        if (word.isNotEmpty()) out.add(word.toString())
        return out.toList()
    }

    /** The mark of one word of [words] under [key]: HMAC-SHA-256 of its UTF-8 bytes, in lower-case hex. */
    fun mark(crypto: CryptoProvider, key: ByteArray, word: String): String {
        val bytes = word.encodeToByteArray()
        try {
            return Bytes.toHexLower(crypto.hmacSha256(key, bytes))
        } finally {
            bytes.fill(0)
        }
    }
}

/** [text] in Unicode normalization form NFKC. */
internal expect fun nfkcText(text: String): String

/** Whether the code point [cp] is a letter, a combining mark or a digit (Unicode general classes L, M and N). */
internal expect fun isWordCodePoint(cp: Int): Boolean
