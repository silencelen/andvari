package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Lines whose words were changed again on the wording page, carrying the new words byte for byte as the fixture holds
 * them (one line per name: `Placeholder.` or `CopyKey.` and the name, a tab, its words; written by the wording tool
 * from the page, never retyped), and the quick unlock's own line when the account's details didn't check out.
 */
class LiveWordsInPlace2Test {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-7.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private val table: Map<String, String> =
        File("src/test/resources/outcome-words-1.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.associate {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun bytes(s: String?) = s?.toByteArray(Charsets.UTF_8)

    @Test
    fun everyChangedLineCarriesThePagesWordsByteForByte() {
        assertEquals(17, rows.size, "one fixture row per line put in")
        for ((name, words) in rows) {
            val kind = name.substringBefore('.')
            val key = name.substringAfter('.')
            val inCode = when (kind) {
                "Placeholder" -> Placeholder.valueOf(key).words
                "CopyKey" -> UiText.of(CopyKey.valueOf(key)).shown()
                else -> error(name)
            }
            assertTrue(bytes(words).contentEquals(bytes(inCode)), "$name: $inCode")
            if (kind == "Placeholder") assertFalse(UiText.ph(Placeholder.valueOf(key)).isPlaceholder, name)
        }
    }

    @Test
    fun aQuickUnlockWhoseDetailsDidNotCheckOutSaysItsOwnLine() {
        val own = assertNotNull(table["QuickUnlockResult.IDENTITY_FAULT"])
        assertNotEquals(table["VaultUnlockResult.IDENTITY_FAULT"], own, "the quick unlock's line is not the password unlock's")
        // The lock screen and the autofill unlock both say what quickUnlockWords gives.
        val shown = assertNotNull(quickUnlockWords(QuickUnlockResult.IDENTITY_FAULT, 0))
        assertFalse(shown.isPlaceholder)
        assertTrue(bytes(own).contentEquals(bytes(shown.shown())), shown.shown())
        assertEquals(table["VaultUnlockResult.IDENTITY_FAULT"], UiText.forResult(VaultUnlockResult.IDENTITY_FAULT, 0)?.shown())
    }
}
