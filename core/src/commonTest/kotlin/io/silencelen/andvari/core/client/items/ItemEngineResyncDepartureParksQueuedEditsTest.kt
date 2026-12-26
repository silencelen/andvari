package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.VaultCache
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A 410 answered with a whole snapshot that no longer lists a shared vault, while edits of its items wait on this device.
 * With the device's leaving verified by the trust engine, the edits are parked with the vault's copy in Recently
 * removed, the person is told how many changes are kept, and the copy is never expired while it holds a change. With no
 * verified reason, nothing is parked or dropped: the edits stay waiting until a departure is verified.
 */
class ItemEngineResyncDepartureParksQueuedEditsTest {
    private class Run(val r: ItemRig, val a: String, val b: String)

    /** The shared vault open on this device with two items. */
    private fun openTwo(): Run {
        val r = ItemRig(DurableCache())
        val a = r.id()
        val b = r.id()
        r.openShared(items = listOf(r.itemRow(a, r.shared, r.sharedKey), r.itemRow(b, r.shared, r.sharedKey, r.doc.copy(name = "Printer"))))
        return Run(r, a, b)
    }

    /** An edit of each item, made offline: both wait in the queue. */
    private suspend fun editBothOffline(x: Run) {
        x.r.server.offline = true
        x.r.engine.save(x.a, x.r.doc.copy(name = "Router edited"), x.r.shared).ok()
        x.r.engine.save(x.b, x.r.doc.copy(name = "Printer edited"), x.r.shared).ok()
        x.r.server.offline = false
        assertEquals(2, x.r.cache.pending().size, "two edits wait to be sent")
    }

    /** The next pull answers 410; the whole snapshot then served lists the personal vault only. */
    private suspend fun resyncDroppingShared(r: ItemRig, verified: Boolean) {
        r.server.denyVaults.add(r.shared)
        if (verified) r.keys.onServed = { if (r.shared in it.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED) }
        r.server.goneOnce = true
        r.server.queue.add(r.response(40, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)))
        val pullsBefore = r.server.pullsSince.size
        r.engine.sync().ok()
        assertTrue(0L in r.server.pullsSince.drop(pullsBefore), "the 410 was followed by a pull from the start")
        assertEquals(setOf(r.shared), r.keys.reports.last().lostAccess, "the snapshot dropped the shared vault")
    }

    /** What a sign-out of this device would count as not sent, read as the engine's sign-out check reads the cache. */
    private fun unsentHere(c: VaultCache): Int =
        (c.pending() + c.stagedDenied() + c.heldVaults().flatMap { it.parked }).distinctBy { it.mutationId }.size

    @Test
    fun aResyncThatDropsAVaultWithAVerifiedDeparture_parksItsQueuedEdits_saysTheCount_andTheCopyOutlivesItsExpiry() = runBlocking<Unit> {
        val x = openTwo()
        val r = x.r
        editBothOffline(x)
        resyncDroppingShared(r, verified = true)

        // Parked, with the edits themselves, and told.
        val held = r.engine.heldVaults().single()
        assertEquals("removed", held.reason)
        assertEquals(2, held.parkedCount)
        assertEquals(setOf(x.a, x.b), r.engine.heldItems(r.shared).map { it.itemId }.toSet(), "the held copy holds both items")
        val parked = r.cache.heldVaults().single().parked
        assertEquals(setOf(x.a, x.b), parked.map { it.itemId }.toSet(), "the parked changes are the two edits")
        assertTrue(parked.all { it.op == "put" && it.item != null }, "each with its edited item")
        val notices = r.engine.notices().toList()
        assertEquals(1, notices.size, "one notice; these came: ${notices.map { "${it.kind}/${it.count}" }}")
        val told = notices.single()
        assertEquals(ItemNotice.REMOVED, told.kind)
        assertEquals(2, told.count, "N changes kept")
        // Moved, not copied; the vault left the live view.
        assertTrue(r.cache.pending().isEmpty() && r.cache.stagedDenied().isEmpty())
        assertNull(r.engine.item(x.a))
        assertNull(r.engine.item(x.b))
        assertEquals(2, unsentHere(r.cache), "no change lost")

        // Past the copy's expiry: it stays while it holds a change.
        r.now = held.expungeAt + 1
        r.engine.sync().ok()
        assertEquals(2, r.engine.heldVaults().single().parkedCount, "never expired while it holds a change")

        // CONTROL: the same run with no edits. Its copy holds no change and is gone at the same clock.
        val y = openTwo()
        resyncDroppingShared(y.r, verified = true)
        val bare = y.r.engine.heldVaults().single()
        assertEquals("removed", bare.reason)
        assertEquals(0, bare.parkedCount)
        assertEquals(held.expungeAt, bare.expungeAt, "the same expiry")
        y.r.now = bare.expungeAt + 1
        y.r.engine.sync().ok()
        assertTrue(y.r.engine.heldVaults().isEmpty(), "a copy with no change expires at this clock")
    }

    @Test
    fun aResyncThatDropsAVaultWithNoVerifiedReason_keepsItsQueuedEdits_andDropsNothing() = runBlocking<Unit> {
        val x = openTwo()
        val r = x.r
        editBothOffline(x)
        resyncDroppingShared(r, verified = false)

        // Kept as they were: still waiting, the items still read, nothing parked or told as removed.
        assertEquals(2, unsentHere(r.cache), "both edits still wait on this device")
        assertNotNull(r.engine.item(x.a))
        assertNotNull(r.engine.item(x.b))
        assertTrue(r.engine.heldVaults().isEmpty(), "no verified reason: nothing parked")
        assertTrue(r.engine.notices().none { it.kind == ItemNotice.REMOVED || it.count != null })

        // CONTROL: the departure verified on the next pull parks both and says so.
        r.keys.onServed = { r.keys.depart(r.shared, VaultDeparture.REMOVED) }
        r.server.queue.add(r.response(41, removed = listOf(r.shared)))
        r.engine.sync().ok()
        val held = r.engine.heldVaults().single()
        assertEquals("removed", held.reason)
        assertEquals(2, held.parkedCount)
        val told = r.engine.notices().single { it.kind == ItemNotice.REMOVED }
        assertEquals(2, told.count)
        assertNull(r.engine.item(x.a))
        assertNull(r.engine.item(x.b))
        assertEquals(2, unsentHere(r.cache), "moved, none lost")
    }
}
