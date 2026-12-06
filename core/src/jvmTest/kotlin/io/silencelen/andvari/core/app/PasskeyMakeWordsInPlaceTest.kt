package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shared lines of making a passkey on the iPhone carry the page's words byte for byte, as the fixture holds them
 * (one line per line put in: its name, a tab, its words; written by the wording tool, never retyped). A row whose name
 * is not a key of the shared code is the app's own and is held elsewhere.
 */
class PasskeyMakeWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        PasskeyMakeWordsInPlaceTest::class.java.getResource("/iphone-proposed-words-8.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    @Test
    fun everySharedKeyRowCarriesThePageWordsByteForByte() {
        val keyed = rows.filter { (name, _) -> CopyKey.entries.any { it.name == name } }
        assertEquals(
            setOf(CopyKey.PASSKEY_MAKE_UNLOCK, CopyKey.PASSKEY_NOT_MADE_EXCLUDED, CopyKey.PASSKEY_NOT_MADE_NOT_SUPPORTED, CopyKey.PASSKEY_NOT_MADE_NOT_KEPT).map { it.name }.toSet(),
            keyed.map { it.first }.toSet(),
        )
        assertEquals(keyed.size, keyed.map { it.first }.toSet().size, "each line once")
        for ((name, words) in keyed) {
            val code = CopyKey.valueOf(name).english
            assertEquals(words, code, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(code.toByteArray(Charsets.UTF_8)), name)
        }
    }
}
