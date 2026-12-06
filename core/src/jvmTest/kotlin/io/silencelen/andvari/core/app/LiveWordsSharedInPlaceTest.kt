package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.client.Duplicates
import io.silencelen.andvari.core.client.Strength
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Shared lines whose approved words changed on the wording page, byte for byte as the fixture holds them (one line per
 * line put in: its name, a tab, its words; written by the wording tool from the wording page, never retyped).
 */
class LiveWordsSharedInPlaceTest {
    private val rows: List<Pair<String, String>> =
        LiveWordsSharedInPlaceTest::class.java.getResource("/proposed-words-6.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    /**
     * The lines that are constants of their own, not keys. The three passkey lines are named as the wording page
     * names them; their words are still proposed there, so a change to either side turns this test red.
     */
    private val constants: Map<String, String> = mapOf(
        "TRASH_LIST_INCOMPLETE" to ContentCopy.TRASH_LIST_INCOMPLETE,
        "PATTERN_WARNING" to Strength.PATTERN_WARNING,
        "ContentCopy.PASSKEY_STAYS_MOVE" to ContentCopy.PASSKEY_STAYS_MOVE,
        "ContentCopy.PASSKEY_STAYS_COPY" to ContentCopy.PASSKEY_STAYS_COPY,
        "Duplicates.REFUSAL_PASSKEYS" to Duplicates.REFUSAL_PASSKEYS,
    )

    private fun inCode(name: String): String =
        constants[name] ?: CopyKey.entries.single { it.name == name }.english

    @Test
    fun everyLineCarriesThePageWordsByteForByte() {
        assertEquals(209, rows.size, "one fixture row per line put in")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each line once")
        for ((name, words) in rows) {
            val code = inCode(name)
            assertEquals(words, code, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(code.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNotMarkedAsWaitingAndEverySlotIsFilled() {
        for ((name, _) in rows) {
            if (name in constants) continue
            val key = CopyKey.valueOf(name)
            assertFalse(key.awaitingOwner, name)
            val filled = CopyLine.of(key, "a", "b", "c", "d").english
            assertFalse('⟦' in filled || '⟧' in filled, name)
            assertFalse(Regex("\\{[0-9]+}").containsMatchIn(filled), "$name: every slot filled: $filled")
        }
    }

    @Test
    fun aDeletionStoredEarlyCarriesItsCountsWithTheirNoun() {
        assertEquals(CopyKey.COUNT_ITEMS_ONE.english, countedItems(1))
        assertEquals(CopyLine.of(CopyKey.COUNT_ITEMS_MANY, "0").english, countedItems(0))
        assertEquals(CopyLine.of(CopyKey.COUNT_ITEMS_MANY, "3").english, countedItems(3))
        val line = CopyLine.of(CopyKey.MOVE_STORED_OUTSIDE, "Old", "New", countedItems(1), countedItems(2)).english
        assertFalse(Regex("\\b1 items\\b").containsMatchIn(line), line)
        assertTrue(CopyKey.COUNT_ITEMS_ONE.english in line, line)
    }
}
