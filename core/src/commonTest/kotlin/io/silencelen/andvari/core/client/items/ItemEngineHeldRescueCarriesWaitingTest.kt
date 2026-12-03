package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * "Save items elsewhere" on a held vault ([ItemEngine.rescueHeldToPersonal]) copies what the person last had: each held
 * item with the change of theirs that was still waiting when the vault went (parked with the held copy) applied. A
 * waiting edit is copied as edited, a waiting deletion is not copied, a waiting new item is copied. The copied changes
 * then count as saved; a change the copy did not carry stays parked and is counted. Nothing goes to the old vault.
 */
class ItemEngineHeldRescueCarriesWaitingTest {
    /** A shared vault open here for writing, serving one item per name; answers the item ids, in order. The queue is durable. */
    private fun rig(vararg names: String): Pair<ItemRig, List<String>> {
        val r = ItemRig(DurableCache())
        val ids = names.map { r.id() }
        r.openShared(items = ids.zip(names).map { (id, n) -> r.itemRow(id, r.shared, r.sharedKey, r.doc.copy(name = n)) })
        return r to ids
    }

    /**
     * The changes [made] are made with no answer from the server, so they wait; back online their push is denied, and
     * the same sync says the vault is gone for [why]: the changes are parked with the held copy.
     */
    private fun waitThenGo(r: ItemRig, why: VaultDeparture, made: suspend () -> Unit) = runBlocking {
        r.server.offline = true
        made()
        r.server.offline = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, why, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        r.engine.sync()
        assertEquals(why.code, r.engine.heldVaults().single().reason)
    }

    private fun parked(r: ItemRig): List<Mutation> = ItemStore(r.cache).getHeld(r.shared)?.parked ?: emptyList()

    private fun inPersonal(r: ItemRig): List<String> = r.engine.items().filter { it.vaultId == r.personal }.map { it.doc.name }.sorted()

    private fun sentSince(r: ItemRig, from: Int): List<Mutation> = r.server.pushes.drop(from).flatten()

    private fun edited(r: ItemRig, id: String, name: String) = runBlocking { assertEquals(Written.QUEUED, r.engine.save(id, r.doc.copy(name = name), vaultId = r.shared).ok().outcome) }

    @Test
    fun aWaitingEdit_isCopiedAsEdited_whenThePersonWasRemoved() = runBlocking<Unit> {
        val (r, ids) = rig("Router")
        waitThenGo(r, VaultDeparture.REMOVED) { edited(r, ids[0], "Router (edited)") }
        assertEquals(1, r.engine.heldVaults().single().parkedCount)
        val from = r.server.pushes.size
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1, report.copied)
        assertEquals(listOf("Router (edited)"), inPersonal(r))
        assertTrue(sentSince(r, from).none { it.vaultId == r.shared }, "nothing is sent to the vault the person left")
        assertEquals(0, r.engine.heldVaults().single().parkedCount, "the copied change counts as saved")
    }

    @Test
    fun aWaitingEdit_isCopiedAsEdited_whenTheOwnerDeletedTheVault() = runBlocking<Unit> {
        val (r, ids) = rig("Router")
        waitThenGo(r, VaultDeparture.DELETED) { edited(r, ids[0], "Router (edited)") }
        val from = r.server.pushes.size
        r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(listOf("Router (edited)"), inPersonal(r))
        assertTrue(sentSince(r, from).none { it.vaultId == r.shared })
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
    }

    @Test
    fun aWaitingDeletion_isNotCopied() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) { assertEquals(Written.QUEUED, r.engine.remove(ids[0]).ok()) }
        val from = r.server.pushes.size
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1, report.copied)
        assertEquals(listOf("Printer"), inPersonal(r), "the item the person deleted is not brought back")
        assertTrue(sentSince(r, from).none { it.vaultId == r.shared })
        assertEquals(0, r.engine.heldVaults().single().parkedCount, "the deletion is carried: nothing is left waiting")
    }

    @Test
    fun aWaitingNewItem_thatNeverReachedTheServer_isCopied() = runBlocking<Unit> {
        val (r, _) = rig("Router")
        waitThenGo(r, VaultDeparture.REMOVED) {
            assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Bank"), vaultId = r.shared).ok().outcome)
        }
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(2, report.copied)
        assertEquals(listOf("Bank", "Router"), inPersonal(r))
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
    }

    @Test
    fun twoWaitingEditsOfOneItem_copyTheNewerText_once() = runBlocking<Unit> {
        val (r, ids) = rig("Router")
        waitThenGo(r, VaultDeparture.REMOVED) {
            edited(r, ids[0], "Router (first edit)")
            // Saved from the revision it was edited from: a put of its own, not folded into the first.
            r.engine.save(ids[0], r.doc.copy(name = "Router (second edit)"), vaultId = r.shared, baseItemRev = 6).ok()
        }
        assertEquals(2, parked(r).count { it.itemId == ids[0] && it.op == MutationOp.PUT }, "two puts wait")
        val from = r.server.pushes.size
        r.engine.rescueHeldToPersonal(r.shared).ok()
        val puts = sentSince(r, from).filter { it.vaultId == r.personal && it.op == MutationOp.PUT }
        assertEquals(1, puts.size, "one copy")
        assertEquals("Router (second edit)", r.pushedDoc(puts.single()).name)
        assertEquals(listOf("Router (second edit)"), inPersonal(r))
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
    }

    @Test
    fun nothingWaiting_copiesExactlyTheServedRows() = runBlocking<Unit> {
        val (r, _) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) { }
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
        val from = r.server.pushes.size
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(2, report.copied)
        val puts = sentSince(r, from).filter { it.vaultId == r.personal }
        assertEquals(listOf("Printer", "Router"), puts.map { r.pushedDoc(it).name }.sorted())
        assertEquals(listOf("Printer", "Router"), inPersonal(r))
    }

    @Test
    fun afterTheCopy_removeFromDevice_losesNothingThePersonTyped() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) {
            edited(r, ids[0], "Router (edited)")
            assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Bank"), vaultId = r.shared).ok().outcome)
        }
        val typed = parked(r).filter { it.op == MutationOp.PUT }.map { m ->
            val up = m.item!!
            r.codec.open(r.sharedKey, SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)).name
        }
        assertEquals(setOf("Router (edited)", "Bank"), typed.toSet())
        r.engine.rescueHeldToPersonal(r.shared).ok()
        r.engine.removeFromDevice(r.shared).ok()
        assertTrue(r.engine.heldVaults().isEmpty())
        assertTrue(inPersonal(r).containsAll(typed), "every waiting change is in the personal vault")
        assertEquals(listOf("Bank", "Printer", "Router (edited)"), inPersonal(r))
    }

    @Test
    fun aWaitingEditOfAnItemWithFiles_carriesTheEditAndBothFiles() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val id = r.id()
        val refs = (1..2).map { n ->
            val key = r.crypto.randomBytes(32)
            val enc = Attachments.encrypt(r.crypto, key, ByteArray(10) { n.toByte() })
            val fileId = r.id()
            r.server.attachments[fileId] = enc.header + enc.ciphertext
            AttachmentRef(fileId, "f$n.txt", 10, Bytes.toB64(key))
        }
        r.openShared(items = listOf(r.itemRow(id, r.shared, r.sharedKey, r.doc.copy(attachments = refs))))
        waitThenGo(r, VaultDeparture.DELETED) {
            assertEquals(Written.QUEUED, r.engine.save(id, r.doc.copy(name = "Router (edited)", attachments = refs), vaultId = r.shared).ok().outcome)
        }
        val from = r.server.pushes.size
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1 to 0, report.copied to report.filesLeftOut)
        val doc = r.pushedDoc(sentSince(r, from).single { it.vaultId == r.personal })
        assertEquals("Router (edited)", doc.name)
        assertEquals(listOf("f1.txt", "f2.txt"), doc.attachments.map { it.name })
        assertTrue(doc.attachments.none { a -> refs.any { it.id == a.id } }, "fresh file ids")
        assertEquals(0, r.engine.heldVaults().single().parkedCount)
    }

    @Test
    fun aCopyThatFailsHalfWay_keepsTheChangesItDidNotCopyParked() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) {
            edited(r, ids[0], "Router (edited)")
            edited(r, ids[1], "Printer (edited)")
        }
        assertEquals(2, r.engine.heldVaults().single().parkedCount)
        val from = r.server.pushes.size
        // The first copy is answered; then the server answers nothing more.
        r.server.offlineAfterNextPush = true
        assertTrue(r.engine.rescueHeldToPersonal(r.shared) is ItemResult.Failed)
        val made = sentSince(r, from).filter { it.vaultId == r.personal }
        assertEquals(1, made.size)
        val copiedName = r.pushedDoc(made.single()).name
        val copiedId = if (copiedName.startsWith("Router")) ids[0] else ids[1]
        val left = parked(r)
        assertEquals(1, r.engine.heldVaults().single().parkedCount, "the change not copied is still counted")
        assertTrue(left.none { it.itemId == copiedId }, "the copied change counts as saved")
        assertEquals(setOf(ids.single { it != copiedId }), left.mapTo(HashSet()) { it.itemId })
        assertTrue(sentSince(r, from).none { it.vaultId == r.shared })
    }

    /** The names of the copies the server took into the personal vault since push [from], sorted. */
    private fun madeSince(r: ItemRig, from: Int): List<String> =
        sentSince(r, from).filter { it.vaultId == r.personal && it.op == MutationOp.PUT }.map { r.pushedDoc(it).name }.sorted()

    /**
     * Two served items, each with an edit waiting, parked with the held copy; a first copy is cut short after one. Answers
     * the pushes made before that copy (the denied edits to the old vault are before it).
     */
    private fun cutShortAfterOne(r: ItemRig, ids: List<String>): Int = runBlocking {
        waitThenGo(r, VaultDeparture.REMOVED) {
            edited(r, ids[0], "Router (edited)")
            edited(r, ids[1], "Printer (edited)")
        }
        val gone = r.server.pushes.size
        r.server.offlineAfterNextPush = true
        assertTrue(r.engine.rescueHeldToPersonal(r.shared) is ItemResult.Failed)
        r.server.offline = false
        gone
    }

    @Test
    fun aSecondCopy_afterOneCutShort_copiesOnlyWhatIsLeft_andAThirdCopiesNothing() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        val start = r.server.pushes.size
        val gone = cutShortAfterOne(r, ids)
        assertEquals(1, madeSince(r, start).size)
        val held = r.engine.heldVaults().single()
        assertEquals(1 to 1, held.itemCount to held.parkedCount, "what is still unsaved: one item, one change")
        val totals = ArrayList<Int>()
        val second = r.engine.rescueHeldToPersonal(r.shared) { _, total -> totals.add(total) }.ok()
        assertEquals(1, second.copied, "only the item not copied before")
        assertEquals(listOf(1), totals)
        assertEquals(listOf("Printer (edited)", "Router (edited)"), madeSince(r, start), "each item once, as edited")
        assertEquals(listOf("Printer (edited)", "Router (edited)"), inPersonal(r))
        val third = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(0, third.copied, "nothing left to copy")
        assertEquals(listOf("Printer (edited)", "Router (edited)"), madeSince(r, start))
        val after = r.engine.heldVaults().single()
        assertEquals(0 to 0, after.itemCount to after.parkedCount)
        assertTrue(sentSince(r, gone).none { it.vaultId == r.shared }, "nothing sent to the vault the person left")
    }

    /** The personal vault's copy named [name]. */
    private fun copyNamed(r: ItemRig, name: String): String = r.engine.items().single { it.vaultId == r.personal && it.doc.name == name }.itemId

    @Test
    fun aCopyThePersonDeleted_isCopiedAgain_andACopyThatStandsIsNot() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) { edited(r, ids[0], "Router (edited)") }
        assertEquals(2, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        r.engine.remove(copyNamed(r, "Printer")).ok()
        assertEquals(1, r.engine.heldVaults().single().itemCount, "the item whose copy was deleted is unsaved again")
        val from = r.server.pushes.size
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(listOf("Printer"), madeSince(r, from), "only the item whose copy was deleted")
        assertEquals(listOf("Printer", "Router (edited)"), inPersonal(r))
        // And across a restart: the copy deleted again, copied again; the one that stands is not.
        r.engine.remove(copyNamed(r, "Printer")).ok()
        val next = r.restarted()
        val again = r.server.pushes.size
        assertEquals(1, next.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(listOf("Printer"), madeSince(r, again))
        assertEquals(0, next.rescueHeldToPersonal(r.shared).ok().copied, "and nothing once every copy stands")
    }

    @Test
    fun aCopyThePersonDeleted_isCopiedAgainAsANewItem_withANewMutationId() = runBlocking<Unit> {
        val (r, _) = rig("Router")
        waitThenGo(r, VaultDeparture.REMOVED) {}
        val start = r.server.pushes.size
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        val first = sentSince(r, start).single { it.vaultId == r.personal && it.op == MutationOp.PUT }
        r.engine.remove(copyNamed(r, "Router")).ok()
        val again = r.server.pushes.size
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        val second = sentSince(r, again).single { it.vaultId == r.personal && it.op == MutationOp.PUT }
        assertTrue(second.itemId != first.itemId, "a new item id, not the first copy's")
        assertTrue(second.mutationId != first.mutationId, "a new mutation id, not a replay of the first")
        assertEquals(listOf("Router"), inPersonal(r), "one copy stored")
        assertEquals(second.itemId, copyNamed(r, "Router"))
    }

    @Test
    fun aCopyHeldAnew_copiesEverythingAgain_onlyOnce() = runBlocking<Unit> {
        val (r, _) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) {}
        assertEquals(2, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(0, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        // The person leaves the vault they were removed from (a decline signed since): the copy is held anew.
        r.keys.depart(r.shared, VaultDeparture.LEFT, keepKey = true)
        assertEquals(2, r.engine.heldVaults().single().itemCount)
        val from = r.server.pushes.size
        assertEquals(2, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(listOf("Printer", "Router"), madeSince(r, from))
        assertEquals(0, r.restarted().rescueHeldToPersonal(r.shared).ok().copied, "once per holding, a restart too")
    }

    @Test
    fun aSecondCopy_afterOneCutShort_andARestart_copiesOnlyWhatIsLeft() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        val start = r.server.pushes.size
        cutShortAfterOne(r, ids)
        val engine = r.restarted()
        val held = engine.heldVaults().single()
        assertEquals(1 to 1, held.itemCount to held.parkedCount)
        assertEquals(1, engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(listOf("Printer (edited)", "Router (edited)"), madeSince(r, start), "each item once, as edited")
        assertEquals(0, engine.rescueHeldToPersonal(r.shared).ok().copied)
        val again = r.restarted()
        assertEquals(0, again.rescueHeldToPersonal(r.shared).ok().copied, "after a second restart too")
        assertEquals(listOf("Printer (edited)", "Router (edited)"), madeSince(r, start))
    }

    @Test
    fun theCountAndTheProgress_areTheItemsTheCopyMakes() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer")
        waitThenGo(r, VaultDeparture.REMOVED) {
            assertEquals(Written.QUEUED, r.engine.remove(ids[0]).ok())
            assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Bank"), vaultId = r.shared).ok().outcome)
            assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Shop"), vaultId = r.shared).ok().outcome)
        }
        assertEquals(3, r.engine.heldVaults().single().itemCount, "two served rows, one deleted, two new")
        val totals = ArrayList<Int>()
        val start = r.server.pushes.size
        val report = r.engine.rescueHeldToPersonal(r.shared) { _, total -> totals.add(total) }.ok()
        assertEquals(3, report.copied)
        assertEquals(listOf(3, 3, 3), totals)
        assertEquals(listOf("Bank", "Printer", "Shop"), madeSince(r, start))
        assertEquals(0, r.engine.heldVaults().single().itemCount)
    }

    @Test
    fun aSecondCopy_afterOneThatCopiedEverything_copiesNothing() = runBlocking<Unit> {
        val (r, ids) = rig("Router", "Printer", "Shop")
        waitThenGo(r, VaultDeparture.DELETED) {
            edited(r, ids[0], "Router (edited)")
            assertEquals(Written.QUEUED, r.engine.remove(ids[1]).ok())
        }
        val start = r.server.pushes.size
        assertEquals(2, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertEquals(listOf("Router (edited)", "Shop"), madeSince(r, start))
        val from = r.server.pushes.size
        assertEquals(0, r.engine.rescueHeldToPersonal(r.shared).ok().copied)
        assertTrue(sentSince(r, from).isEmpty(), "nothing sent")
        assertEquals(listOf("Router (edited)", "Shop"), inPersonal(r), "the deleted item does not come back")
    }

    @Test
    fun aWaitingEditThatCannotBeRead_staysParkedAndCounted_andTheServedRowIsCopied() = runBlocking<Unit> {
        val (r, ids) = rig("Router")
        waitThenGo(r, VaultDeparture.REMOVED) { }
        // A waiting put of the item sealed under a key that is not the vault's: this device cannot open it.
        val store = ItemStore(r.cache)
        val h = store.getHeld(r.shared)!!
        val unreadable = Mutation(r.id(), MutationOp.PUT, ids[0], r.shared, 6, r.codec.seal(ByteArray(32) { 3 }, r.shared, ids[0], r.doc.copy(name = "Router (edited)")))
        store.putHeld(HeldVault(h.vault, h.grant, h.items, h.reason, listOf(unreadable), h.expungeAt))
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1, report.copied)
        assertEquals(listOf("Router"), inPersonal(r))
        assertEquals(listOf(unreadable.mutationId), parked(r).map { it.mutationId }, "not copied, so still parked")
        assertEquals(1, r.engine.heldVaults().single().parkedCount)
    }
}
