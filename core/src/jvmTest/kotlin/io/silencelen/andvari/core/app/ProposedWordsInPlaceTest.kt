package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.client.items.Written
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Shared lines that waited for words and now carry the proposed words, byte for byte as the fixture holds them (one line
 * per key: its name, a tab, its words; written by the wording tool from the wording page, never retyped).
 */
class ProposedWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        ProposedWordsInPlaceTest::class.java.getResource("/proposed-words-2.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    @Test
    fun everyLineCarriesTheProposedWordsByteForByte() {
        assertEquals(214, rows.size, "one fixture row per line put in")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each key once")
        for ((name, words) in rows) {
            val key = CopyKey.valueOf(name)
            assertEquals(words, key.english, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNoLongerMarkedAsWaiting() {
        for ((name, _) in rows) {
            val key = CopyKey.valueOf(name)
            assertFalse(key.awaitingOwner, name)
            val filled = CopyLine.of(key, "a", "b", "c", "d").english
            assertFalse('⟦' in filled || '⟧' in filled, name)
            assertFalse(Regex("\\{[0-9]+}").containsMatchIn(filled), "$name: every slot filled: $filled")
        }
    }

    @Test
    fun aCountOfOneIsNeverSaidWithAPluralNoun() {
        val plural = Regex("(?<![0-9])1 (changes|items|edits|moves|copies|seconds|files|vaults)\\b")
        val lines = mutableListOf<String>()
        for (unsure in 0..2) for (moves in 0..2) for (cannotTell in listOf(false, true)) {
            lines += PolicyWipeNotice.of("https://example.org", "Example", notSent = 1, unsure = unsure, cannotTell = cannotTell,
                unfinishedMoves = moves).lines.map { it.english }
        }
        lines += ContentCopy.unsavedAtRest(1)
        lines += listOfNotNull(ContentCopy.importStopped(1, 1, null), ContentCopy.importStopped(1, 3, null), ContentCopy.importStopped(3, 1, null))
        lines += ContentCopy.importDoneListedLater(1, "Home")
        lines += ContentCopy.importKept(1, Written.KEPT_SESSION_ENDED)
        lines += ContentCopy.importKept(1, Written.QUEUED)
        lines += ContentCopy.keptSaveGivenUp("Bank", newItem = true, files = 1, why = "Why.")
        lines += ContentCopy.writeDenied(1, "Bank", "Home")
        assertTrue(lines.size >= 30, "every case drawn: ${lines.size}")
        for (line in lines) assertFalse(plural.containsMatchIn(line), line)
    }
}
