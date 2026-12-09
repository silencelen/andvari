package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.VaultItem
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A closed form is never sealed, so sizing one must not fail: it is left out of the size (an action on it then refuses
 * it as changed). And a closed form that somehow carries a field the closed form never keeps is closed again before it is
 * kept: the cache never holds such a field, while the facts the list reads stay as they were.
 */
class ClosedFormNeverSizedOrCachedWholeTest {
    @Test
    fun sizingAClosedForm_neverFails_andLeavesItOut() {
        val r = ItemRig()
        val whole = r.doc.copy(name = "Gate")
        val closed = ItemClosed.close(r.doc.copy(name = "Yard"))
        val size = runCatching { ItemEngine.sizeOf(r.codec, listOf(whole, closed), ItemEngine.DEFAULT_FILE_MAX_BYTES, null) }
        val counted = assertNotNull(size.getOrNull(), "sizing does not fail: ${size.exceptionOrNull()}")
        val alone = ItemEngine.sizeOf(r.codec, listOf(whole), ItemEngine.DEFAULT_FILE_MAX_BYTES, null)
        assertEquals(1L, counted.items, "the closed form is not counted")
        assertEquals(alone.bytes, counted.bytes)
    }

    @Test
    fun aClosedFormGivenAClosedField_isClosedAgain_keepingItsFacts() {
        val r = ItemRig()
        val closed = ItemClosed.close(r.doc.copy(notes = "note-a"))
        assertSame(closed, ItemClosed.close(closed), "a closed form that holds nothing closed is kept as it is")
        val tainted = closed.copy(
            notes = "note-b",
            login = closed.login?.copy(password = PW_LATE),
            extras = closed.extras + ("custom" to JsonPrimitive("field-x")),
        )
        assertTrue(ItemClosed.isClosed(tainted), "a copy of a closed form stays closed")
        for (again in listOf(ItemClosed.close(tainted), cached(r, tainted))) {
            assertTrue(ItemClosed.isClosed(again), "it stays closed")
            assertTrue(again.login?.password.isNullOrEmpty(), "no password is kept")
            assertTrue(again.notes.isNullOrEmpty(), "no notes are kept")
            assertFalse("custom" in again.extras, "no unknown field is kept")
            assertTrue(ItemClosed.hasPassword(again), "the facts are those of the item as it was closed")
            assertTrue(ItemClosed.hasNotes(again))
            assertEquals(closed.login?.username, again.login?.username)
        }
    }

    /** [doc] kept by the cache's own store, as a pull keeps an item, and read back. */
    private fun cached(r: ItemRig, doc: io.silencelen.andvari.core.client.ItemDoc): io.silencelen.andvari.core.client.ItemDoc {
        val store = ItemStore(InMemoryVaultCache())
        val id = r.id()
        store.upsertItem(r.itemRow(id, r.personal, r.personalKey), VaultItem(id, r.personal, 6, r.now, doc))
        return assertNotNull(store.getItem(id)).doc
    }

    private companion object {
        const val PW_LATE = "pw-la1"
    }
}
