package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The approved words of the server's end over an open editor, byte for byte. */
internal object SignedOutWords {
    const val EDIT = "This device was signed out while you were editing “{0}”, so the changes you hadn't saved weren't kept."
    const val NEW_ITEM = "This device was signed out while you were adding an item, so it wasn't saved."
    const val NEW_ITEMS = "This device was signed out while you were adding {0} items, so they weren't saved."
    const val AT_REST_ONE = "Before andvari was last closed, this device was signed out while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    const val AT_REST_MANY = "Before andvari was last closed, this device was signed out while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."
}

/**
 * The note of an editor that a close other than a lock ended ([UnsavedAtLock.editorEnd]) at rest: the one optional key
 * `ends`, roads and counts only. A record without it is byte for byte as before; the decoder of the build before it
 * ([oldDecode], copied here as it was) reads a record with it without a rejection and with the same fields; this build
 * skips an entry it does not know and keeps the rest.
 */
class UnsavedEndsAtRestTest {

    /** The record as the build before `ends` read it: [UnsavedAtLock.decode] then, word for word, its fields as a list. */
    private fun oldDecode(bytes: ByteArray): List<Any>? = runCatching {
        val o = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
        fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }
        val cuts = (o["cuts"] as JsonArray).map { e ->
            val a = e as JsonArray
            require(a.size == 3)
            val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
            Triple(LockCutKind.entries.first { it.name == kind }, count(a[1]), count(a[2]))
        }
        val unshown = if (o.containsKey("unshown")) count(o["unshown"]) else 0
        val editorOpen = if (o.containsKey("editorOpen")) count(o["editorOpen"]) else 0
        listOf(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts, unshown, editorOpen)
    }.getOrNull()

    private fun fields(r: UnsavedAtLock.AtRest): List<Any> = listOf(r.saves, r.importKept, r.importLost, r.cuts, r.unshown, r.editorOpen)

    private val withEnds =
        "{\"saves\":2,\"importKept\":1,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4,\"editorOpen\":1,\"ends\":[[\"SERVER_END\",2]]}"

    @Test
    fun aServerEndIsWrittenAsTheRoadAndACount_andTheEditorsMarkGoesInTheSameWrite() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.editorOpen(true)
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"editorOpen\":1}", store.read()?.decodeToString(), "it could: the mark first")
        val end = h.editorEnd(CloseRoad.SERVER_END, "Bank")
        assertEquals("Bank", end.name)
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"SERVER_END\",1]]}", store.read()?.decodeToString())
        assertEquals(Pair(0, 0), h.editorMarks(), "the at-rest 'editor lost' line never tells it twice")
    }

    @Test
    fun aRecordWithEndsDecodesWithTheNewRules_andANewProcessSaysItByACount() {
        val r = assertNotNull(UnsavedAtLock.decode(withEnds.encodeToByteArray()))
        assertEquals(listOf(2, 1, 3, listOf(Triple(LockCutKind.EDIT, 0, 1)), 4, 1), fields(r))
        assertEquals(listOf(CloseRoad.SERVER_END to 2), r.ends)
        val store = InMemoryFillSnapshots().also { it.write("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"SERVER_END\",1]]}".encodeToByteArray()) }
        val h = UnsavedAtLock(store)
        assertTrue(h.holdsAny())
        assertTrue(h.holdsEnd(CloseRoad.SERVER_END))
        val t = assertNotNull(h.taken())
        val e = t.ends.single()
        assertEquals(CloseRoad.SERVER_END, e.road)
        assertNull(e.name)
        assertEquals(1, e.count)
        assertTrue(e.atRest)
        assertTrue(t.cuts.isEmpty(), "never a lock's cut")
        assertEquals(SignedOutWords.AT_REST_ONE, t.text, "a new process: the at-rest line, by its count")
    }

    @Test
    fun theLinesAreTheWordsByteForByte() {
        assertEquals(SignedOutWords.EDIT, CopyKey.SIGNED_OUT_EDIT.english)
        assertEquals(SignedOutWords.NEW_ITEM, CopyKey.SIGNED_OUT_NEW_ITEM.english)
        assertEquals(SignedOutWords.NEW_ITEMS, CopyKey.SIGNED_OUT_NEW_ITEMS.english)
        assertEquals(SignedOutWords.AT_REST_ONE, CopyKey.SIGNED_OUT_EDIT_AT_REST_ONE.english)
        assertEquals(SignedOutWords.AT_REST_MANY, CopyKey.SIGNED_OUT_EDIT_AT_REST.english)
    }

    @Test
    fun inTheProcessThatMadeTheNoteAnEndIsSaidByItsName_neverInTheAtRestForm() {
        val h = UnsavedAtLock(InMemoryFillSnapshots())
        h.editorEnd(CloseRoad.SERVER_END, "Bank")
        val t = assertNotNull(h.taken())
        val named = SignedOutWords.EDIT.replace("{0}", "Bank")
        assertEquals(named, t.text)
        assertEquals(named, t.endsSaid.single().line)
        // Given back unseen, the same process still holds the name.
        h.giveBack(t)
        assertEquals(named, assertNotNull(h.taken()).text, "given back: still named")
        // A new item's editor: no name, and never the at-rest form.
        val one = UnsavedAtLock(InMemoryFillSnapshots())
        one.editorEnd(CloseRoad.SERVER_END, null)
        assertEquals(SignedOutWords.NEW_ITEM, assertNotNull(one.taken()).text)
        // Two new items' editors (the desktop): one line with their count; kept and given back as noted.
        val two = UnsavedAtLock(InMemoryFillSnapshots())
        two.editorEnd(CloseRoad.SERVER_END, null)
        two.editorEnd(CloseRoad.SERVER_END, null)
        val t2 = assertNotNull(two.taken())
        assertEquals(SignedOutWords.NEW_ITEMS.replace("{0}", "2"), t2.text)
        assertEquals(listOf(2), t2.endsSaid.map { it.count })
        assertEquals(2, t2.ends.size)
    }

    @Test
    fun aBlankNameIsSaidAsTheLocksEditLineSaysIt() {
        val end = UnsavedAtLock(InMemoryFillSnapshots())
        end.editorEnd(CloseRoad.SERVER_END, "")
        assertEquals(
            "This device was signed out while you were editing an item with no name, so the changes you hadn't saved weren't kept.",
            assertNotNull(end.taken()).text,
        )
        val lock = UnsavedAtLock(InMemoryFillSnapshots())
        lock.editor(LockCutKind.EDIT, "")
        assertEquals("andvari locked while you were editing an item with no name, so the changes you hadn't saved weren't kept.", assertNotNull(lock.taken()).text)
    }

    @Test
    fun onlyAfterAProcessStartIsAnEndSaidInTheAtRestForm_byItsCount() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.editorEnd(CloseRoad.SERVER_END, "Bank")
        assertEquals(SignedOutWords.EDIT.replace("{0}", "Bank"), assertNotNull(h.taken()).text, "the process that made it: named")
        // Taken and never reported shown: a new process over the same record says it without a name.
        val restarted = assertNotNull(UnsavedAtLock(store).taken())
        assertEquals(SignedOutWords.AT_REST_ONE, restarted.text)
        assertFalse(restarted.text.contains("Bank"), restarted.text)
        // Many, an item's and a new item's: not told apart at rest, one line with their count.
        val many = InMemoryFillSnapshots()
        UnsavedAtLock(many).let {
            it.editorEnd(CloseRoad.SERVER_END, "Bank")
            it.editorEnd(CloseRoad.SERVER_END, null)
        }
        assertEquals(SignedOutWords.AT_REST_MANY.replace("{0}", "2"), assertNotNull(UnsavedAtLock(many).taken()).text)
    }

    @Test
    fun aLocksCutAndAServerEndInOneNoticeAreBothSaid_theLocksFirst() {
        // Neither list keeps when it was noted beside the other: the lock's line comes first, whichever came first.
        for (lockFirst in listOf(true, false)) {
            val h = UnsavedAtLock(InMemoryFillSnapshots())
            if (lockFirst) h.editor(LockCutKind.EDIT, "Mail")
            h.editorEnd(CloseRoad.SERVER_END, "Bank")
            if (!lockFirst) h.editor(LockCutKind.EDIT, "Mail")
            val lockLine = "andvari locked while you were editing “Mail”, so the changes you hadn't saved weren't kept."
            assertEquals(lockLine + " " + SignedOutWords.EDIT.replace("{0}", "Bank"), assertNotNull(h.taken()).text, "lock noted first: $lockFirst")
        }
    }

    @Test
    fun onlyTheServersEndHasALine() {
        assertEquals("", EditorEnd(CloseRoad.LOCK, "Bank").line)
        assertEquals("", EditorEnd(CloseRoad.LOCK, null, 2, atRest = true).line)
        assertEquals(SignedOutWords.EDIT.replace("{0}", "Bank"), EditorEnd(CloseRoad.SERVER_END, "Bank").line)
    }

    @Test
    fun theSameBytesReadByTheOldRulesGiveTheOldFieldsWithNoRejection() {
        val bytes = withEnds.encodeToByteArray()
        val old = assertNotNull(oldDecode(bytes), "the build before reads it")
        assertEquals(fields(assertNotNull(UnsavedAtLock.decode(bytes))), old, "the same fields under both rules")
        // A record written by this build reads the same under the old rules.
        val written = UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, listOf(Triple(LockCutKind.SAVE, 0, 0)), 0, 0, listOf(CloseRoad.SERVER_END to 3)))
        assertEquals(listOf(1, 0, 0, listOf(Triple(LockCutKind.SAVE, 0, 0)), 0, 0), oldDecode(written))
        assertFalse(oldDecode(written).toString().contains("SERVER_END"), "the old rules never say it as a lock's cut")
    }

    @Test
    fun aRecordWithoutEndsIsByteForByteAsBefore() {
        val r = UnsavedAtLock.AtRest(1, 2, 3, listOf(Triple(LockCutKind.EDIT, 0, 1)), 4, 1)
        assertEquals("{\"saves\":1,\"importKept\":2,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4,\"editorOpen\":1}", UnsavedAtLock.encode(r).decodeToString())
        val zero = UnsavedAtLock.AtRest(0, 0, 0, emptyList(), 0, 0, listOf(CloseRoad.SERVER_END to 0))
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[]}", UnsavedAtLock.encode(zero).decodeToString(), "a count of 0 writes no key")
        // The lock's note of an editor is written as it always was.
        val store = InMemoryFillSnapshots()
        UnsavedAtLock(store).editor(LockCutKind.EDIT, "Bank")
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"EDIT\",0,1]]}", store.read()?.decodeToString())
    }

    @Test
    fun anEntryThisBuildDoesNotKnowIsSkipped_andTheRecordStaysReadable() {
        val later = "{\"saves\":1,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"A_LATER_ROAD\",2],[\"SERVER_END\",1],[\"LOCK\",1],[\"SERVER_END\",\"x\"],[\"SERVER_END\",0],5]}"
        val r = assertNotNull(UnsavedAtLock.decode(later.encodeToByteArray()), "never rejected for its ends")
        assertEquals(1, r.saves)
        assertEquals(listOf(CloseRoad.SERVER_END to 1), r.ends)
        val notAList = assertNotNull(UnsavedAtLock.decode("{\"saves\":1,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":5}".encodeToByteArray()))
        assertTrue(notAList.ends.isEmpty())
        assertEquals(1, notAList.saves)
    }

    @Test
    fun shownItGoes_givenBackItWaitsAgain_andTheSignOutTakesIt() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.editorEnd(CloseRoad.SERVER_END, null)
        val t = assertNotNull(h.taken())
        assertNotNull(store.read(), "taken, not shown: still at rest")
        h.giveBack(t)
        assertTrue(h.holdsEnd(CloseRoad.SERVER_END), "given back")
        val again = assertNotNull(h.taken())
        h.shown(again)
        assertNull(store.read(), "shown: gone")
        h.editorEnd(CloseRoad.SERVER_END, "Bank")
        assertTrue(h.endsShown(CloseRoad.SERVER_END), "the lock screen said it")
        assertNull(store.read())
        assertNull(h.taken(), "never said again")
        h.editorEnd(CloseRoad.SERVER_END, "Bank")
        h.dropEditors()
        assertFalse(h.holdsAny(), "the sign-out took it")
        assertNull(store.read())
    }

    @Test
    fun aSaveOfTheSameEditorPressedAsTheEndCameIsToldAlone() {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        val end = h.editorEnd(CloseRoad.SERVER_END, "Bank")
        h.forgetEnd(end)
        assertFalse(h.holdsEnd(CloseRoad.SERVER_END))
        assertNull(store.read())
    }
}
