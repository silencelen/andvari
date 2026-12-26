package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A change the server refuses for good is told with the reason the server gave, and kept on this device with the
 * person's text, whatever the reason: too large, over quota, deleted forever, not valid, or a whole request refused as
 * too large. A change sent beside it in the same sync that the server takes lands as usual and is not kept.
 */
class ItemEngineRejectedForEachReasonKeptTest {

    /** A shared vault this account writes, holding two items at rev 6 on both sides. */
    private fun rig(): Triple<ItemRig, String, String> {
        val s = ItemRig(DurableCache())
        val id = s.id()
        val sibling = s.id()
        val one = s.itemRow(id, s.shared, s.sharedKey, s.doc.copy(name = "Router"), rev = 6)
        val two = s.itemRow(sibling, s.shared, s.sharedKey, s.doc.copy(name = "Printer"), rev = 6)
        s.server.itemRows[id] = one
        s.server.itemRows[sibling] = two
        s.server.rev = 6
        s.openShared("writer", items = listOf(one, two))
        assertEquals("Router", s.engine.item(id)?.doc?.name)
        assertEquals("Printer", s.engine.item(sibling)?.doc?.name)
        return Triple(s, id, sibling)
    }

    private class Sent(val s: ItemRig, val id: String, val sibling: String, val typed: ItemDoc)

    private fun kept(s: ItemRig, itemId: String) = s.engine.refusedChanges().firstOrNull { it.itemId == itemId }

    private fun told(s: ItemRig) = s.engine.notices().filter { it.kind == ItemNotice.WRITE_REJECTED }

    /** Both items edited out of reach; [refuse] makes the server refuse the first one's change; one sync sends both. */
    private suspend fun bothEditedThenSent(notes: String?, refuse: (ItemRig, String) -> Unit): Sent {
        val (s, id, sibling) = rig()
        val typed = if (notes == null) s.doc.copy(name = "Router (typed offline)") else s.doc.copy(name = "Router (typed offline)", notes = notes)
        s.server.offline = true
        assertEquals(Written.QUEUED, s.engine.save(id, typed, s.shared).ok().outcome)
        assertEquals(Written.QUEUED, s.engine.save(sibling, s.doc.copy(name = "Printer (typed offline)"), s.shared).ok().outcome)
        assertTrue(s.cache.pending().any { it.itemId == id }, "the change waits to be sent")
        refuse(s, id)
        s.server.offline = false
        s.engine.sync()
        return Sent(s, id, sibling, typed)
    }

    /** The refused change is told once with [reason] and kept with the typed text; the change beside it landed. */
    private suspend fun assertToldAndKept(t: Sent, reason: String) {
        val s = t.s
        // Control: the change sent beside it is not refused: it lands with its text, and is not kept.
        val landed = s.server.pushes.flatten().filter { it.itemId == t.sibling }
        assertEquals(1, landed.size, "the other change went out once")
        assertTrue(t.sibling in s.server.applied(), "the other change landed")
        assertEquals("Printer (typed offline)", s.pushedDoc(landed.single(), s.sharedKey).name)
        // Told: one notice, with the server's reason, for one change.
        val notice = told(s).singleOrNull() ?: throw AssertionError("one notice expected, came: ${s.engine.notices()}")
        assertEquals(reason, notice.reason)
        assertEquals(1, notice.count)
        // Kept: the person's text is readable, and the change left the send queue.
        val held = assertNotNull(kept(s, t.id), "the person's change is listed as kept")
        assertEquals(t.typed.name, held.doc.name)
        // The list holds closed forms, like every list of items; the whole text is read opened, for one use.
        val whole = assertNotNull(s.engine.openRefusedChanges().firstOrNull { it.itemId == t.id }, "the person's whole text is kept")
        assertEquals(t.typed.name, whole.doc.name)
        assertEquals(t.typed.notes, whole.doc.notes)
        assertEquals(t.typed.login?.password, whole.doc.login?.password)
        assertNull(kept(s, t.sibling), "the change the server took is not kept")
        assertTrue(s.cache.pending().none { it.itemId == t.id }, "the refused change left the send queue")
        // Three more syncs: nothing more is sent, it stays kept, and nothing is told again.
        var pushCalls = 0
        s.server.hold = { route -> if (route == "push") pushCalls++ }
        repeat(3) { s.engine.sync() }
        s.server.hold = null
        assertEquals(0, pushCalls, "nothing is sent again")
        assertEquals(t.typed.name, kept(s, t.id)?.doc?.name)
        assertEquals(1, told(s).size, "nothing is told again")
    }

    private fun rejectedFor(reason: String) = runBlocking<Unit> {
        val t = bothEditedThenSent(null) { s, id -> s.server.rejectItems[id] = reason }
        assertEquals(1, t.s.server.pushes.flatten().count { it.itemId == t.id }, "the refused change went out once")
        assertToldAndKept(t, reason)
    }

    @Test fun anItemTooLarge_isToldWithItsReason_andKept() = rejectedFor(WireErrors.ITEM_TOO_LARGE)

    @Test fun aBodyTooLargeForOneItem_isToldWithItsReason_andKept() = rejectedFor(WireErrors.BODY_TOO_LARGE)

    @Test fun aQuotaExceeded_isToldWithItsReason_andKept() = rejectedFor(WireErrors.QUOTA_EXCEEDED)

    @Test fun anItemAttachmentQuota_isToldWithItsReason_andKept() = rejectedFor(WireErrors.ITEM_ATTACHMENT_QUOTA)

    @Test fun anItemDeletedForever_isToldWithItsReason_andKept() = rejectedFor(WireErrors.ITEM_PURGED)

    @Test fun aFormatVersionDowngrade_isToldWithItsReason_andKept() = rejectedFor(WireErrors.FV_DOWNGRADE)

    @Test fun tooManyAttachments_isToldWithItsReason_andKept() = rejectedFor(WireErrors.TOO_MANY_ATTACHMENTS)

    /** A real 413: the whole request is refused as too large; the engine splits it, and the large change alone is refused. */
    @Test fun aRequestRefusedAsTooLarge_isSplit_andItsLargeChangeIsToldAndKept() = runBlocking<Unit> {
        val t = bothEditedThenSent("x".repeat(30_000)) { s, _ -> s.server.refuseBodyOverBytes = 20_000 }
        assertToldAndKept(t, WireErrors.BODY_TOO_LARGE)
        assertTrue(t.s.server.pushes.flatten().none { it.itemId == t.id }, "the server never took the large change")
    }
}
