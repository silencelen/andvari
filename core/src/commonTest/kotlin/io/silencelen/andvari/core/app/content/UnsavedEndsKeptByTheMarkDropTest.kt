package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The record at rest written again with its mark of unshown lines at 0 ([UnsavedAtLock.markAtRestDropped], the drop a
 * yes to deleting those lines makes where no holder is live) keeps every other count as it lies, the notes of an
 * editor's work a close ended ([UnsavedAtLock.AtRest.ends]) among them: the next opening still says them.
 */
class UnsavedEndsKeptByTheMarkDropTest {

    private fun record(ends: String) =
        "{\"saves\":2,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":3,\"editorOpen\":1$ends}"

    @Test
    fun theUnshownMarkDroppedAtRest_keepsTheEditorsEnds_andTheNextHolderStillSaysThem() {
        val store = InMemoryFillSnapshots().also { it.write(record(",\"ends\":[[\"SERVER_END\",2]]").encodeToByteArray()) }
        assertEquals(
            listOf(CloseRoad.SERVER_END to 2),
            assertNotNull(UnsavedAtLock.decode(assertNotNull(store.read())), "the bed: the record reads").ends,
            "the bed: the record holds the editor's note",
        )
        UnsavedAtLock.markAtRestDropped(store)
        val after = assertNotNull(UnsavedAtLock.decode(assertNotNull(store.read(), "the record stays")), "the record still reads")
        assertEquals(0, after.unshown, "the bed: the mark of unshown lines dropped")
        assertEquals(listOf(CloseRoad.SERVER_END to 2), after.ends, "the editor's note stays at rest with the other counts")
        assertTrue(UnsavedAtLock(store).holdsEnd(CloseRoad.SERVER_END), "the next holder still holds the note, to say it")
    }

    @Test
    fun theUnshownMarkDroppedAtRest_withNoEditorsNote_keepsEveryOtherCountAsItLies() {
        val store = InMemoryFillSnapshots().also { it.write(record("").encodeToByteArray()) }
        val before = assertNotNull(UnsavedAtLock.decode(assertNotNull(store.read())), "the bed: the record reads")
        UnsavedAtLock.markAtRestDropped(store)
        val after = assertNotNull(UnsavedAtLock.decode(assertNotNull(store.read(), "the record stays")), "the record still reads")
        assertEquals(0, after.unshown, "the mark of unshown lines dropped")
        assertEquals(
            listOf(before.saves, before.importKept, before.importLost, before.cuts, before.editorOpen, before.ends),
            listOf(after.saves, after.importKept, after.importLost, after.cuts, after.editorOpen, after.ends),
            "every other count as it lay",
        )
    }
}
