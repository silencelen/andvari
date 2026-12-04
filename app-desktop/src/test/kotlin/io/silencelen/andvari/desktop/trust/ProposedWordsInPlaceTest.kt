package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lines that waited for words and now carry the proposed words, byte for byte as the fixture holds them (one line
 * per placeholder: its name, a tab, its words; written by the wording tool from the wording page, never retyped).
 */
class ProposedWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-1.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    @Test
    fun everyLineCarriesTheProposedWordsByteForByte() {
        assertEquals(26, rows.size, "one fixture row per line put in")
        for ((name, words) in rows) {
            val p = Placeholder.valueOf(name)
            assertEquals(words, p.words, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words!!.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNoLongerShownAsAPlaceholder() {
        for ((name, _) in rows) {
            val shown = UiText.ph(Placeholder.valueOf(name), "a", "b", "c")
            assertFalse(shown.isPlaceholder, name)
            assertFalse('⟦' in shown.shown(), name)
        }
    }

    @Test
    fun thePreparingLineGetsTheBarePercentSoThePercentSignIsSaidOnce() {
        val words = rows.single { it.first == "PROVING_WORK" }.second
        assertTrue(words.endsWith("{0}%"), words)
        assertEquals(words.replace("{0}", "40"), UiText.ph(Placeholder.PROVING_WORK, "40").shown())
        val screens = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/AccountEntryScreens.kt").readText()
        assertFalse("workPercent}%\"" in screens, "the screen passes the number alone")
    }
}
