package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One read of a shared vault's history that shows this account removed and then added again closes the vault on this
 * device while the later add waits for the person's answer: its rows stay as ciphertext and the person's unsent changes
 * stay in the queue. When the vault then ends for this account by a verified departure (the person declines the add, or
 * the owner removes them again), what is the person's is kept as it is kept for a vault that was open: the rows and the
 * unsent changes go to the holding area, with the departure's own notice, once. A vault this device never read, with no
 * key held for it, is dropped without a word as before. A server that only takes the rows back drops nothing.
 *
 * Real: the item engine over a durable cache and the trust engine on a stand-in log server ([TrustBed]). Stand-in: the
 * item server.
 */
class ItemEngineKeepsWhatWaitsForALaterAddTest {

    private class Bed(val bed: TrustBed, val s: TrustBed.Shared, var engine: ItemEngine) {
        val r: ItemRig get() = bed.rig
        val v: String get() = s.vaultId

        fun notices(): List<String> = engine.notices().filter { it.vaultId == v }.map { it.kind }

        /** The kept copy as the person sees it: its reason, its items, how many changes are parked, which items they are. */
        fun kept(): List<Any?> {
            val held = engine.heldVaults().singleOrNull { it.vaultId == v } ?: return listOf("nothing kept")
            return listOf(held.reason, engine.heldItems(v).map { it.doc.name }.sorted(), held.parkedCount, engine.waitingChanges(v).size)
        }
    }

    /** A change of the person's to [v], sealed and queued while the item server cannot be reached. */
    private fun ItemRig.queuedChange(v: String) = runBlocking {
        server.offline = true
        val saved = engine.save(null, doc.copy(name = "mine"), v)
        server.offline = false
        check(engine.waitingChanges(v).size == 1) { "the change waits in the queue: $saved, ${engine.waitingChanges(v)}, ${source.access(v)}" }
    }

    private fun TrustBed.ownerDoes(v: String, action: LogAction) = runBlocking {
        rig.now += 1000
        check(owner.append(v, action) is AppendOutcome.Appended)
    }

    /**
     * Shared with `wifi` and open here; [change]: a change of the person's waits in the queue. The owner removes the person
     * and adds them again; one read shows both; the next pull of the item engine closes the vault while the add waits.
     */
    private fun waitingAfterOneRead(change: Boolean = true): Bed = runBlocking {
        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        if (change) r.queuedChange(s.vaultId)
        bed.ownerDoes(s.vaultId, LogAction.Remove(r.userId))
        bed.ownerDoes(s.vaultId, LogAction.Add(r.userId, "writer"))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        check(bed.logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
        r.engine.sync().ok()
        check(r.engine.vaults().none { it.vaultId == s.vaultId }) { "the vault is closed while the add waits" }
        check(r.engine.heldVaults().isEmpty()) { "nothing is held yet" }
        Bed(bed, s, r.engine)
    }

    /** The person declines the later add; the server's next answer says the grant ended. */
    private fun Bed.declined() = runBlocking {
        val ask = bed.logs.adoption(v) as Adoption.AskAccept
        check(bed.logs.answerIncoming(ask, accept = false) is Adoption.Declined)
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(v)))
        engine.sync().ok()
    }

    /** The owner removes the person again; the server's next answer says the grant ended. */
    private fun Bed.removedAgain() = runBlocking {
        bed.removeMe(s)
        engine.sync().ok()
    }

    @Test
    fun aDeclineAfterOneReadKeepsTheRowsAndTheChangeWithTheDeparturesNotice() {
        val b = waitingAfterOneRead()
        b.declined()
        // The decline ends the wait the owner's removal began: the removal is the reason.
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the departure's notice, once")
    }

    @Test
    fun aSecondRemovalAfterOneReadKeepsTheRowsAndTheChange() {
        val b = waitingAfterOneRead()
        b.removedAgain()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the departure's notice, once")
    }

    @Test
    fun oneReadEndsAsTwoReadsEnd() = runBlocking<Unit> {
        val one = waitingAfterOneRead()
        one.removedAgain()

        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        r.queuedChange(s.vaultId)
        bed.ownerDoes(s.vaultId, LogAction.Remove(r.userId))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        bed.rig.server.queue.add(r.response(r.server.rev + 1, removed = listOf(s.vaultId)))
        r.engine.sync().ok()
        bed.ownerDoes(s.vaultId, LogAction.Add(r.userId, "writer"))
        bed.logs.refresh(s.vaultId, null, null, force = true)
        check(bed.logs.adoption(s.vaultId) is Adoption.AskAccept) { "the later add is asked" }
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
        r.engine.sync().ok()
        val two = Bed(bed, s, r.engine)
        two.removedAgain()

        assertEquals(listOf(two.kept(), two.notices()), listOf(one.kept(), one.notices()), "the same kept copy and the same notice")
        assertEquals(listOf(VaultDeparture.REMOVED.code), one.notices())
    }

    @Test
    fun rowsAloneAreKeptAndTheKeptCopyOpens() {
        val b = waitingAfterOneRead(change = false)
        b.declined()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 0, 0), b.kept(), "the kept copy")
        assertTrue(b.engine.heldVaults().single { it.vaultId == b.v }.readable, "the kept copy opens")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices())
    }

    @Test
    fun anInvitationDeclinedBeforeAnythingWasReadLeavesNothingAndSaysNothing() = runBlocking<Unit> {
        val bed = TrustBed(DurableCache())
        val r = bed.rig
        val made = bed.owner.append(null, LogAction.Create("Family")) as AppendOutcome.Appended
        val v = made.state.vaultId
        bed.ownerDoes(v, LogAction.Add(r.userId, "writer"))
        val s = TrustBed.Shared(v, bed.owner.withKey(v) { KeyCopy(it.copyOf()) }!!.bytes)
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s)), items = listOf(bed.row(s, r.id(), "wifi", 7))))
        r.engine.sync().ok()
        check(bed.logs.adoption(v) is Adoption.AskAccept) { "the add is asked" }
        val b = Bed(bed, s, r.engine)
        b.declined()
        assertEquals(listOf("nothing kept"), b.kept())
        assertEquals(emptyList(), b.notices())
        assertTrue(r.engine.envelopes().none { it.vaultId == v }, "the rows it could never read are gone, as before")
    }

    @Test
    fun rowsTakenBackWhileTheAddWaitsDropNothing() {
        val b = waitingAfterOneRead()
        b.r.server.queue.add(b.r.response(b.r.server.rev + 1, removed = listOf(b.v)))
        runBlocking { b.engine.sync().ok() }
        assertEquals(null, b.r.source.departure(b.v), "no verified departure")
        assertEquals(listOf("nothing kept"), b.kept())
        assertEquals(1, b.engine.waitingChanges(b.v).size, "the change still waits")
        assertEquals(1, b.engine.envelopes().count { it.vaultId == b.v }, "the rows stay")
        assertEquals(emptyList(), b.notices())
    }

    @Test
    fun anAcceptAfterOneReadSendsTheChangeAndParksNothing() = runBlocking<Unit> {
        val b = waitingAfterOneRead()
        val waiting = b.engine.waitingChanges(b.v).single()
        val ask = b.bed.logs.adoption(b.v) as Adoption.AskAccept
        check(b.bed.logs.answerIncoming(ask, accept = true) is Adoption.Adopted)
        b.r.server.queue.add(b.r.response(b.r.server.rev + 1, vaults = listOf(b.bed.vaultRow(b.s)), grants = listOf(b.bed.grantRow(b.s))))
        b.engine.sync().ok()
        assertEquals(1, b.r.server.pushes.flatten().count { it.itemId == waiting }, "the change is sent, once")
        assertEquals(emptySet(), b.engine.waitingChanges(b.v))
        assertEquals(listOf("nothing kept"), b.kept())
        assertEquals(emptyList(), b.notices())
    }

    @Test
    fun aRestartBetweenTheReadAndTheDeclineKeepsTheRowsAndTheChange() {
        val b = waitingAfterOneRead()
        b.engine = b.r.restarted()
        b.declined()
        assertEquals(listOf(VaultDeparture.REMOVED.code, listOf("wifi"), 1, 1), b.kept(), "the kept copy")
        assertEquals(listOf(VaultDeparture.REMOVED.code), b.notices(), "the departure's notice, once")
    }
}
