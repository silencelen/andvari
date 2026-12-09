package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Search looks inside notes by whole words, through a keyed index of each note's words made at the unlock: the note's
 * text stays closed, the index holds only keyed marks, a part of a word finds nothing, and a lock drops the index and
 * its key. Names, user names and web addresses keep their matching on any part. Over the real content and item engine.
 */
class NotesWordSearchTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
        override fun noteWordKey(): ByteArray = ByteArray(32) { (it + 1).toByte() }
    }

    private val noteText = "The gate code is 4471"

    private fun rig(): Pair<ItemRig, EngineVaultContent> = runBlocking {
        val r = ItemRig(keepClosed = true)
        r.server.echo = true
        val first = EngineVaultContent(r.engine, r.crypto, Host(r))
        first.syncQuietly()
        assertEquals(ActionResult.Ok, first.saveNote(null, NoteInput("Diary", noteText, false), null))
        assertEquals(ActionResult.Ok, first.saveLogin(null, LoginInput("Shop", "shopper", "pw-shop", listOf("https://shop.test"), "Locker at the back", "", false), null))
        first.close()
        // The next unlock: a new content over the same engine, which makes its index anew.
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        c.syncQuietly()
        r to c
    }

    private fun found(c: EngineVaultContent, query: String): Set<String> {
        c.setQuery(query)
        return c.state.items.mapTo(LinkedHashSet()) { it.name }
    }

    @Test
    fun aWholeWordOfANote_findsItsItem_inAnyCase_andEveryWordMustBeThere() {
        val (_, c) = rig()
        assertEquals(setOf("Diary"), found(c, "gate"))
        assertEquals(setOf("Diary"), found(c, "GATE"))
        assertEquals(setOf("Diary"), found(c, "4471"))
        assertEquals(setOf("Diary"), found(c, "code gate"))
        assertEquals(setOf("Shop"), found(c, "locker"))
        assertEquals(emptySet(), found(c, "gate locker"), "every word of the search is in one note, or the note is not found")
    }

    @Test
    fun aPartOfAWordInANote_findsNothing() {
        val (_, c) = rig()
        assertEquals(emptySet(), found(c, "gat"))
        assertEquals(emptySet(), found(c, "447"))
        assertEquals(emptySet(), found(c, "ocker"))
    }

    @Test
    fun namesUserNamesAndAddresses_stillMatchOnAnyPart() {
        val (_, c) = rig()
        assertEquals(setOf("Diary"), found(c, "iar"))
        assertEquals(setOf("Shop"), found(c, "hopp"))
        assertEquals(setOf("Shop"), found(c, "shop.te"))
    }

    @Test
    fun nothingOfTheNotesText_isKept_onlyKeyedMarks() {
        val (r, c) = rig()
        assertEquals(setOf("Diary"), found(c, "gate"))
        assertTrue(c.noteWordsHeld, "the index has its key while the content is open")
        val marks = c.heldNoteMarks.flatten()
        assertTrue(marks.isNotEmpty(), "the index holds the notes' words")
        val hex = Regex("^[0-9a-f]{64}$")
        for (m in marks) assertTrue(hex.matches(m), "an index entry is a keyed mark: $m")
        val words = listOf("the", "gate", "code", "4471", "locker", "back")
        for (m in marks) for (w in words) assertFalse(m.contains(w), "no entry holds a word of a note")
        for (i in r.engine.items() + r.cache.allItems()) {
            assertTrue(ItemClosed.isClosed(i.doc), "${i.doc.name} stays closed")
            assertEquals(null, i.doc.notes, "${i.doc.name} keeps no note")
            assertFalse(i.doc.toString().contains("4471"), "nothing held keeps the note's text")
        }
    }

    @Test
    fun aLock_dropsTheIndexAndItsKey() {
        val (_, c) = rig()
        assertEquals(setOf("Diary"), found(c, "gate"))
        c.close()
        assertFalse(c.noteWordsHeld, "a lock drops the key of the index")
        assertTrue(c.heldNoteMarks.isEmpty(), "a lock drops the index")
    }

    @Test
    fun aChangedNote_isIndexedAgain() = runBlocking<Unit> {
        val (_, c) = rig()
        val diary = c.state.items.single { it.name == "Diary" }.itemId
        assertEquals(ActionResult.Ok, c.saveNote(diary, NoteInput("Diary", "The door code is 9902", false), null))
        assertEquals(emptySet(), found(c, "gate"), "the old word is gone")
        assertEquals(setOf("Diary"), found(c, "door"))
    }
}
