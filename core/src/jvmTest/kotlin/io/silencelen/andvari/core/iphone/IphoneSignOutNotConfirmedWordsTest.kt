package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The first screen's notice after a sign-out its server did not confirm, on the iPhone: its line holds the approved words
 * of the fixture byte for byte, and the first screen with that notice draws them in its notice row. Each new entry is
 * read by its name.
 */
class IphoneSignOutNotConfirmedWordsTest {
    private val name = "NOTICE_SIGN_OUT_NOT_CONFIRMED"

    /** The fixture's one row: the line's name and its words. */
    private fun given(): Pair<String, String> {
        val text = assertNotNull(IphoneSignOutNotConfirmedWordsTest::class.java.getResource(FIXTURE), "the fixture $FIXTURE").readText(Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        assertEquals(listOf("name", "words"), lines.first().split("\t"), "the fixture's header")
        assertEquals(2, lines.size, "the fixture's one row")
        val cells = lines[1].split("\t")
        assertEquals(2, cells.size, "two cells: ${lines[1]}")
        return cells[0] to cells[1]
    }

    /** Attack: the line missing, or one byte of its words other than the fixture's. */
    @Test
    fun theLineHoldsTheFixturesWordsByteForByte() {
        val (n, words) = given()
        assertEquals(name, n, "the fixture's name")
        val line = assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == n }, "an entry of the iPhone's lines: $n")
        val held = assertNotNull(line.words, "$n: words")
        assertEquals(words, held, n)
        assertTrue(words.encodeToByteArray().contentEquals(held.encodeToByteArray()), "$n: the same bytes")
    }

    /** Attack: the notice drawn in other words, in another tone, without its close, or not announced. */
    @Test
    fun theFirstScreenWithTheNoticeDrawsItsWords() {
        val (_, words) = given()
        val kind = assertNotNull(FirstRunNotice.entries.firstOrNull { it.name == "SIGN_OUT_NOT_CONFIRMED" }, "the first screen's notice SIGN_OUT_NOT_CONFIRMED")
        val b = RowsBed(FakeScene.FIRST_RUN)
        b.api.fake.entryFlow.reset(kind, null, null, false)
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen")
        val row = b.row<IphoneRow.Notice>(b.screens.rows, "firstRun.notice")
        assertEquals(name, assertIs<IphoneText.Ph>(row.text, "its line").placeholder.name, "its line's name")
        assertEquals(words, row.text.shown(), "its words")
        assertEquals(IphoneTone.PLAIN, row.tone, "plain")
        assertEquals("firstRun.notice.dismiss", assertNotNull(row.dismiss, "a close").id, "its close")
        assertTrue(row.announce, "announced")
        b.crashes.none()
    }

    private companion object {
        const val FIXTURE = "/iphone-proposed-words-11.tsv"
    }
}
