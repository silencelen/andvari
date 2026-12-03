package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A change the server refuses for good (`denied`: the person may no longer write the vault; `rejected`: quota, size or a
 * file reference) leaves the send queue and is kept on this device with the person's text: never sent again to the vault
 * that refused it, counted with the changes not sent, and readable ([ItemEngine.refusedChanges]).
 */
class ItemEngineRefusedChangeKeptTest {

    private enum class Refusal { DENIED, REJECTED }

    /** A shared vault this account writes, holding one item at rev 6 on both sides. */
    private fun rig(): Pair<ItemRig, String> {
        val s = ItemRig(DurableCache())
        val id = s.id()
        val row = s.itemRow(id, s.shared, s.sharedKey, s.doc.copy(name = "Router"), rev = 6)
        s.server.itemRows[id] = row
        s.server.rev = 6
        s.openShared("writer", items = listOf(row))
        assertEquals("Router", s.engine.item(id)?.doc?.name)
        return s to id
    }

    /** Make the server refuse [itemId]'s change in the shared vault as [how] says. */
    private fun ItemRig.refuse(how: Refusal, itemId: String) {
        when (how) {
            Refusal.DENIED -> {
                keys.open.getValue(shared).role = VaultAccess.ROLE_READER
                server.denyVaults.add(shared)
            }
            Refusal.REJECTED -> server.rejectItems[itemId] = "quota_exceeded"
        }
    }

    private fun noticeKind(how: Refusal) = if (how == Refusal.DENIED) ItemNotice.WRITE_DENIED else ItemNotice.WRITE_REJECTED

    /** What a sign-out of this device would count as not sent, read as the engine's sign-out check reads the cache. */
    private fun unsentHere(c: VaultCache): Int =
        (c.pending() + c.stagedDenied() + c.heldVaults().flatMap { it.parked }).distinctBy { it.mutationId }.size

    private fun pushedOf(s: ItemRig, itemId: String) = s.server.pushes.flatten().count { it.itemId == itemId }

    private fun kept(s: ItemRig, itemId: String): VaultItem? = s.engine.refusedChanges().firstOrNull { it.itemId == itemId }

    // ---- case 1 and case 6: an edit is kept, said once, and never sent again ----

    private fun editIsKept(how: Refusal) = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        assertEquals(Written.QUEUED, s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok().outcome)
        s.refuse(how, id)
        s.server.offline = false

        s.engine.sync()

        assertEquals(1, pushedOf(s, id), "the change went out once")
        assertTrue(s.cache.pending().none { it.itemId == id }, "the refused change left the send queue")
        assertEquals("Router (typed offline)", assertNotNull(kept(s, id), "the person's text is kept").doc.name)
        assertEquals(1, s.engine.notices().count { it.kind == noticeKind(how) }, "the refusal is said once")
        // Three more syncs: nothing more is sent for the change, it stays kept, and nothing is said again.
        repeat(3) { s.engine.sync() }
        assertEquals(1, pushedOf(s, id), "never sent again to the vault that refused it")
        assertEquals("Router (typed offline)", kept(s, id)?.doc?.name)
        assertEquals(1, s.engine.notices().count { it.kind == noticeKind(how) })
        assertTrue(unsentHere(s.cache) >= 1)
    }

    @Test fun aDeniedEdit_isKeptOutOfTheQueue_saidOnce_andNeverResent() = editIsKept(Refusal.DENIED)

    @Test fun aRejectedEdit_isKeptOutOfTheQueue_saidOnce_andNeverResent() = editIsKept(Refusal.REJECTED)

    // ---- case 2: a new item is kept; a refused deletion leaves the item as it is ----

    private fun newItemIsKept(how: Refusal) = runBlocking<Unit> {
        val (s, _) = rig()
        val fresh = s.id()
        s.server.offline = true
        assertEquals(Written.QUEUED, s.engine.save(null, s.doc.copy(name = "Garage door"), s.shared, draftItemId = fresh).ok().outcome)
        s.refuse(how, fresh)
        s.server.offline = false

        repeat(4) { s.engine.sync() }

        assertEquals(1, pushedOf(s, fresh))
        assertEquals("Garage door", assertNotNull(kept(s, fresh), "the new item's content is kept").doc.name)
        assertEquals(1, s.engine.notices().count { it.kind == noticeKind(how) })
        assertTrue(unsentHere(s.cache) >= 1)
    }

    @Test fun aDeniedNewItem_isKept() = newItemIsKept(Refusal.DENIED)

    @Test fun aRejectedNewItem_isKept() = newItemIsKept(Refusal.REJECTED)

    private fun deletionKeepsTheItem(how: Refusal) = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        assertEquals(Written.QUEUED, s.engine.remove(id).ok())
        s.refuse(how, id)
        s.server.offline = false

        repeat(4) { s.engine.sync() }

        assertEquals(1, pushedOf(s, id), "a refused deletion is not sent again")
        assertEquals("Router", s.engine.item(id)?.doc?.name, "the item stays as the server keeps it")
        assertTrue(s.cache.pending().none { it.itemId == id })
    }

    @Test fun aDeniedDeletion_keepsTheItem_andIsNotResent() = deletionKeepsTheItem(Refusal.DENIED)

    @Test fun aRejectedDeletion_keepsTheItem_andIsNotResent() = deletionKeepsTheItem(Refusal.REJECTED)

    // ---- case 3: the kept change is counted, across a restart and a departure of the vault ----

    private fun keptIsCounted(how: Refusal) = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok()
        s.refuse(how, id)
        s.server.offline = false
        s.engine.sync()
        assertEquals(1, unsentHere(s.cache), "the sign-out check counts the kept change")

        // After a restart: still kept, still counted, not sent, and not said again.
        val again = s.restarted()
        repeat(2) { again.sync() }
        assertEquals(1, pushedOf(s, id))
        assertEquals(1, unsentHere(s.cache))
        assertEquals("Router (typed offline)", again.refusedChanges().single { it.itemId == id }.doc.name)
        assertTrue(again.notices().none { it.kind == noticeKind(how) }, "a restart does not judge the kept change again")

        // The vault then leaves this device: the kept change is parked with its held copy, counted there.
        s.keys.depart(s.shared, VaultDeparture.REMOVED)
        again.sync()
        assertEquals(1, unsentHere(s.cache), "counted while held")
        assertEquals(1, again.heldVaults().single { it.vaultId == s.shared }.parkedCount)
        assertEquals(1, pushedOf(s, id))
    }

    @Test fun aDeniedKeptChange_isCounted_acrossARestartAndADeparture() = keptIsCounted(Refusal.DENIED)

    @Test fun aRejectedKeptChange_isCounted_acrossARestartAndADeparture() = keptIsCounted(Refusal.REJECTED)

    // ---- case 4: a role that comes back to writer sends once and keeps nothing ----

    @Test
    fun aPutAfterTheRoleCameBackToWriter_isSentOnce_andNothingIsKept() = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok()
        s.keys.open.getValue(s.shared).role = VaultAccess.ROLE_READER
        s.keys.open.getValue(s.shared).role = VaultAccess.ROLE_WRITER
        s.server.offline = false

        repeat(3) { s.engine.sync().ok() }

        assertEquals(1, pushedOf(s, id))
        assertTrue(s.cache.pending().isEmpty() && s.cache.stagedDenied().isEmpty(), "nothing is kept")
        assertTrue(s.engine.refusedChanges().isEmpty())
        assertEquals(0, unsentHere(s.cache))
        assertTrue(s.engine.notices().none { it.kind == ItemNotice.WRITE_DENIED })
    }

    @Test
    fun aKeptChange_isNotResentWhenTheRoleComesBack_whileANewPutGoesOnce() = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok()
        s.refuse(Refusal.DENIED, id)
        s.server.offline = false
        s.engine.sync()
        s.keys.open.getValue(s.shared).role = VaultAccess.ROLE_WRITER
        s.server.denyVaults.clear()
        val other = s.id()

        s.engine.save(null, s.doc.copy(name = "Garage door"), s.shared, draftItemId = other).ok()
        repeat(3) { s.engine.sync() }

        assertEquals(1, pushedOf(s, other), "the new put went once")
        assertEquals(1, pushedOf(s, id), "the kept change is not sent on its own")
        assertEquals("Router (typed offline)", kept(s, id)?.doc?.name)
        assertEquals(1, s.engine.notices().count { it.kind == ItemNotice.WRITE_DENIED })
    }

    // ---- case 5: a conflict is not a refusal: it behaves as before and keeps nothing ----

    @Test
    fun aConflict_keepsNothingAside() = runBlocking<Unit> {
        val (s, id) = rig()
        s.server.offline = true
        s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok()
        // Someone else changed the item meanwhile: the put lands over a newer rev as a conflict.
        s.server.itemRows[id] = s.itemRow(id, s.shared, s.sharedKey, s.doc.copy(name = "Router (theirs)"), rev = 8)
        s.server.rev = 8
        s.server.offline = false

        s.engine.sync()

        assertTrue(s.cache.stagedDenied().isEmpty(), "a conflict is settled, never kept aside")
        assertTrue(s.engine.refusedChanges().isEmpty())
        assertTrue(s.engine.notices().none { it.kind == ItemNotice.WRITE_DENIED || it.kind == ItemNotice.WRITE_REJECTED })
    }

    // ---- the role changing while the batch is on its way, and the other rows of the batch ----

    @Test
    fun aReaderRoleSetWhileTheBatchIsOut_keepsTheChange_andTheBatchsOtherRowsLand() = runBlocking<Unit> {
        val (s, id) = rig()
        val second = s.id()
        val mine = s.id()
        s.server.offline = true
        s.engine.save(id, s.doc.copy(name = "Router (typed offline)"), s.shared).ok()
        s.engine.save(null, s.doc.copy(name = "Own note"), s.personal, draftItemId = mine).ok()
        s.engine.save(null, s.doc.copy(name = "Garage door"), s.shared, draftItemId = second).ok()
        s.server.offline = false
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        s.server.pushEntered = entered
        s.server.pushRelease = release

        val run = async { s.engine.sync() }
        entered.await()
        s.refuse(Refusal.DENIED, id)
        release.complete(Unit)
        run.await()
        repeat(3) { s.engine.sync() }

        assertEquals(listOf(id, mine, second), s.server.pushes.first().map { it.itemId }, "one batch, in the order made")
        assertEquals(3, s.server.pushes.flatten().size, "nothing was sent twice")
        assertTrue(s.cache.pending().isEmpty())
        assertEquals("Own note", s.engine.item(mine)?.doc?.name, "the personal row landed")
        assertEquals(listOf(id, second), s.cache.stagedDenied().map { it.itemId }, "both refused rows kept, in their order")
        assertEquals(setOf("Router (typed offline)", "Garage door"), s.engine.refusedChanges().mapTo(HashSet()) { it.doc.name })
        assertEquals(1, s.engine.notices().count { it.kind == ItemNotice.WRITE_DENIED }, "one notice for the vault")
        assertEquals(2, unsentHere(s.cache))
    }
}
