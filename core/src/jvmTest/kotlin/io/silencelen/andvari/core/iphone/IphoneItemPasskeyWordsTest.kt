package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lines of a login's passkey on its page carry the wording page's words byte for byte as the fixture holds them
 * (one line per name: `IphonePlaceholder.` and the name, a tab, its words; written by the wording tool from the page,
 * never retyped).
 */
class IphoneItemPasskeyWordsTest {
    private val rows: List<Pair<String, String>> by lazy {
        assertNotNull(IphoneItemPasskeyWordsTest::class.java.getResource(FIXTURE), FIXTURE).readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }
    }

    private fun bytes(s: String?) = s?.encodeToByteArray()

    @Test
    fun theLinesCarryThePagesWordsByteForByte() {
        assertEquals(3, rows.size, "one fixture row per line")
        for ((name, words) in rows) {
            val entry = IphonePlaceholder.valueOf(name.removePrefix("IphonePlaceholder."))
            assertTrue(bytes(words).contentEquals(bytes(entry.words)), "$name: ${entry.words}")
            val shown = IphoneText.ph(entry)
            assertFalse(shown.isPlaceholder, name)
            assertTrue(bytes(words).contentEquals(bytes(shown.shown())), "$name: ${shown.shown()}")
        }
    }

    private companion object {
        const val FIXTURE = "/iphone-proposed-words-7.tsv"
    }
}
