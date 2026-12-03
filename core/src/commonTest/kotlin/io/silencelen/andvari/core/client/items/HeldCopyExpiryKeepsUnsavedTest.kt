package io.silencelen.andvari.core.client.items

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The 30 days a held vault is kept ([ItemEngine.HOLDING_MS]) end it only when nothing of the person's waits in it unsaved:
 * a held copy with a change of theirs parked (one not sent, or one the server refused for good and this device kept) stays
 * past the date, whatever the device's clock says, until the person removes it from this device or saves its items
 * elsewhere. A held copy with nothing waiting ends after 30 days as before.
 */
class HeldCopyExpiryKeepsUnsavedTest {
    private val year = 365L * 86_400_000L

    /** A shared vault open here for writing with one served item; answers the item id. The queue is durable. */
    private fun rig(): Pair<ItemRig, String> {
        val r = ItemRig(DurableCache())
        val id = r.id()
        r.openShared(items = listOf(r.itemRow(id, r.shared, r.sharedKey, r.doc.copy(name = "Router"))))
        return r to id
    }

    /**
     * The changes [made] are made with no answer from the server, so they wait; back online their push is denied and the
     * same sync says the person was removed: the changes are parked with the held copy.
     */
    private fun waitThenGo(r: ItemRig, made: suspend () -> Unit) = runBlocking {
        r.server.offline = true
        made()
        r.server.offline = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        r.engine.sync()
        assertEquals(VaultDeparture.REMOVED.code, r.engine.heldVaults().single().reason)
    }

    /** One edit of the served item waits, parked with the held copy. */
    private fun oneParkedEdit(): Pair<ItemRig, String> {
        val (r, id) = rig()
        waitThenGo(r) { assertEquals(Written.QUEUED, r.engine.save(id, r.doc.copy(name = "Router (edited)"), vaultId = r.shared).ok().outcome) }
        assertEquals(1, r.engine.heldVaults().single().parkedCount)
        return r to id
    }

    private fun parkedIds(r: ItemRig): List<String> = ItemStore(r.cache).getHeld(r.shared)?.parked?.map { it.itemId } ?: emptyList()

    @Test
    fun aHeldCopyWithAParkedChange_staysPastThirtyDays_withTheChange() = runBlocking<Unit> {
        val (r, id) = oneParkedEdit()
        r.now += ItemEngine.HOLDING_MS + 1
        r.engine.sync()
        val held = assertNotNull(r.engine.heldVaults().singleOrNull { it.vaultId == r.shared }, "the held copy is still here")
        assertEquals(1, held.parkedCount, "and still counts the change that waits")
        assertEquals(listOf(id), parkedIds(r))
        // A restart reads the same: the held copy stays.
        val again = r.restarted()
        again.sync()
        assertEquals(1, again.heldVaults().single { it.vaultId == r.shared }.parkedCount)
    }

    @Test
    fun aClockThatJumpsAYearAhead_removesNoParkedChange() = runBlocking<Unit> {
        val (r, id) = oneParkedEdit()
        r.now += year
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().single { it.vaultId == r.shared }.parkedCount)
        assertEquals(listOf(id), parkedIds(r))
    }

    @Test
    fun aHeldCopyWithNothingWaiting_endsAfterThirtyDays() = runBlocking<Unit> {
        val (r, _) = rig()
        waitThenGo(r) { }
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
        r.now += ItemEngine.HOLDING_MS - 1
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().size, "kept until the date")
        r.now += 2
        r.engine.sync()
        assertTrue(r.engine.heldVaults().isEmpty(), "nothing waits: the held copy ends on the date")
        assertNull(ItemStore(r.cache).getHeld(r.shared))
    }

    @Test
    fun onceItsItemsAreSavedElsewhere_theHeldCopyEndsAfterTheDate() = runBlocking<Unit> {
        val (r, _) = oneParkedEdit()
        r.now += ItemEngine.HOLDING_MS + 1
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().size)
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertTrue(r.engine.items().any { it.vaultId == r.personal && it.doc.name == "Router (edited)" }, "saved elsewhere")
        r.engine.sync()
        assertTrue(r.engine.heldVaults().isEmpty(), "nothing waits any more: the date ends it")
        assertNull(ItemStore(r.cache).getHeld(r.shared))
    }

    @Test
    fun removeFromThisDevice_removesAHeldCopyWithAParkedChange() = runBlocking<Unit> {
        val (r, _) = oneParkedEdit()
        r.now += ItemEngine.HOLDING_MS + 1
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().size)
        r.engine.removeFromDevice(r.shared).ok()
        assertTrue(r.engine.heldVaults().isEmpty(), "the person's own act removes it")
        assertNull(ItemStore(r.cache).getHeld(r.shared))
    }

    @Test
    fun aHeldCopyHoldingOnlyAKeptRefusedChange_staysPastTheDate() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val id = r.id()
        val row = r.itemRow(id, r.shared, r.sharedKey, r.doc.copy(name = "Router"), rev = 6)
        r.server.itemRows[id] = row
        r.server.rev = 6
        r.openShared("writer", items = listOf(row))
        r.server.offline = true
        r.engine.save(id, r.doc.copy(name = "Router (typed offline)"), r.shared).ok()
        r.server.rejectItems[id] = "quota_exceeded"
        r.server.offline = false
        r.engine.sync()
        assertEquals(id, r.engine.refusedChanges().single().itemId, "refused for good and kept")
        assertTrue(r.cache.pending().none { it.itemId == id }, "nothing of it is queued")

        r.keys.depart(r.shared, VaultDeparture.REMOVED)
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().single { it.vaultId == r.shared }.parkedCount)
        r.now += year
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().single { it.vaultId == r.shared }.parkedCount, "the kept change stays")
        assertEquals(listOf(id), parkedIds(r))
    }
}
