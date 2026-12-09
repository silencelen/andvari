package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * A passkey save that must reach the server is sent first and stored after: at no moment does the durable copy hold it
 * as a change that waits, so nothing that reads, keeps, carries or sends the copy's queue can hold it. The login is
 * written into the copy only from the server's OK, as a row the server holds; every other answer, and every close of
 * the copy while it is out, leaves nothing of it in any table. A save over a login whose changes still wait is refused
 * at once and sends nothing. The ordinary save still waits and lands.
 */
class PasskeySendFirstTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** A durable cache that, once closed, refuses its queue and its rows as a closed database file does. */
    private class ClosingCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        var open = true
        override val durable: Boolean get() = true
        private fun live() = check(open) { "the cache is closed" }
        override fun close() { open = false }
        override fun atomically(block: () -> Unit) { live(); d.atomically(block) }
        override fun enqueue(mutation: Mutation) { live(); d.enqueue(mutation) }
        override fun pending(): List<Mutation> { live(); return d.pending() }
        override fun dequeue(mutationId: String) { live(); d.dequeue(mutationId) }
        override fun stagedDenied(): List<Mutation> { live(); return d.stagedDenied() }
        fun reopen() { open = true }

        /** Every row of the queue, waiting or staged: what a carry of the copy's queue reads. */
        val queueRows: List<Mutation> get() = d.pending() + d.stagedDenied()
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val newCred = "bmV3LWNyZWQtc2l4dGVlbg"
    private val thirdCred = "dGhpcmQtY3JlZC1zaXh0ZWVu"
    private val handle = "dXNlci1oYW5kbGU"
    private val newKey = "TkVXLUtFWS1OT1QtUFJJTlRFRA"

    private fun record(id: String = cred, at: Long = 1_000L, key: String = "S0VZLUJZVEVTLU5PVC1QUklOVEVE") = PasskeyRecord(
        credentialId = id, rpId = "example.com", rpName = "Example", userHandle = handle, userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = key, createdAt = at,
    )

    private fun fresh() = record(id = newCred, at = 2_000L, key = newKey)

    private fun login(pk: PasskeyRecord) = ItemDoc(
        type = "login", name = "Example", notes = "n",
        login = LoginData(username = "ana", password = "pw-1", uris = listOf("https://example.com"), passkey = pk),
    )

    private class Bed(val r: ItemRig, val cache: ClosingCache, val c: EngineVaultContent, val id: String?)

    /** A device's copy (durable queue), with an earlier passkey of the account on the server when [earlier]. */
    private fun bed(earlier: Boolean = true): Bed {
        val cache = ClosingCache()
        val r = ItemRig(cache)
        val id = if (earlier) r.id() else null
        val rows: List<SyncItem> = if (id != null) listOf(r.itemRow(id, r.personal, r.personalKey, login(record()), rev = 20)) else emptyList()
        for (row in rows) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = rows))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        runBlocking { c.syncQuietly() }
        return Bed(r, cache, c, id)
    }

    /** What the copy holds, read by a new engine over it with nothing sent: its queue, refused changes and passkeys. */
    private class Held(val queue: List<String>, val refused: Int, val passkeys: List<PasskeyRecord?>)

    private suspend fun held(b: Bed): Held {
        b.cache.reopen()
        val e = b.r.restarted()
        e.hydrate()
        return Held(
            b.cache.queueRows.map { it.mutationId },
            e.refusedChanges().size + e.keptRefusedChanges().size,
            e.items().map { e.open(it.itemId)?.doc?.login?.passkey }.sortedBy { it?.credentialId },
        )
    }

    /** Nothing of the new passkey in any table of the copy: no row waits, nothing refused is kept, the earlier one stands. */
    private suspend fun assertNothingKept(b: Bed, why: String) {
        val h = held(b)
        assertEquals(emptyList(), h.queue, "no change waits in the copy ($why)")
        assertEquals(0, h.refused, "no refused change is kept ($why)")
        assertEquals(listOf<PasskeyRecord?>(record()), h.passkeys, "only the earlier passkey is in the copy ($why)")
    }

    /** The account opens again on this device and syncs: what the server holds is read. */
    private suspend fun openedAgain(b: Bed): List<PasskeyRecord?> {
        b.r.server.refuseWith = null
        b.r.server.offline = false
        b.r.server.denyIf = null
        b.r.server.rejectIf = null
        b.cache.reopen()
        val again = b.r.restarted()
        again.hydrate()
        check(again.sync() is ItemResult.Ok)
        return again.items().map { again.open(it.itemId)?.doc?.login?.passkey }
    }

    @Test
    fun aMustReachSave_thatTheServerDenies_leavesNothingInTheCopy() = runBlocking<Unit> {
        val b = bed()
        b.r.server.denyIf = { true }
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        assertNothingKept(b, "denied")
        assertEquals(listOf<PasskeyRecord?>(record()), openedAgain(b), "nothing lands later")
    }

    @Test
    fun aMustReachSave_thatTheServerRejects_leavesNothingInTheCopy() = runBlocking<Unit> {
        val b = bed()
        b.r.server.rejectIf = { "invalid_item" }
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        assertNothingKept(b, "rejected")
        assertEquals(listOf<PasskeyRecord?>(record()), openedAgain(b), "nothing lands later")
    }

    /**
     * While the save is out, a road reads the copy's queue to carry or send it, as a composition switched over (the
     * offline copy turned off, an update required), a followed move to a new server address and the policy's wipe each
     * do, and then the copy closes. The queue read holds nothing of the save, and the copy keeps nothing of it.
     */
    private suspend fun aRoadThatCarriesTheQueue_duringTheSend(why: String, halts: Boolean) {
        val b = bed()
        var carried: List<String>? = null
        var held: List<String>? = null
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                if (halts) b.r.engine.halt()
                carried = b.cache.queueRows.map { it.mutationId }
                held = b.cache.heldVaults().map { it.vault.vaultId }
                b.c.close()
                b.r.engine.close()
                b.r.server.offline = true
            }
        }
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true), why)
        assertEquals(emptyList(), assertNotNull(carried, "the save was sent ($why)"), "the carried queue holds nothing of it ($why)")
        assertEquals(emptyList(), held, why)
        assertNothingKept(b, why)
        assertEquals(listOf<PasskeyRecord?>(record()), openedAgain(b), "nothing lands later ($why)")
    }

    @Test
    fun aMustReachSave_whileTheOfflineCopyIsSwitchedOff_isInNoCarriedQueue() = runBlocking<Unit> {
        aRoadThatCarriesTheQueue_duringTheSend("offline copy switched off", halts = false)
    }

    @Test
    fun aMustReachSave_whileAMoveToANewAddressIsFollowed_isInNoCarriedQueue() = runBlocking<Unit> {
        aRoadThatCarriesTheQueue_duringTheSend("move followed", halts = false)
    }

    @Test
    fun aMustReachSave_whileThePolicyWipes_isInNoQueueTheWipeSends() = runBlocking<Unit> {
        aRoadThatCarriesTheQueue_duringTheSend("policy wipe", halts = true)
    }

    @Test
    fun aMustReachSave_whoseProcessDiesDuringTheSend_leavesNothingInTheStore() = runBlocking<Unit> {
        val b = bed()
        var atDeath: Held? = null
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                // The store as a process that died here leaves it: read by a new engine, with nothing sent.
                atDeath = held(b)
                b.r.server.offline = true
            }
        }
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        val h = assertNotNull(atDeath, "the save was sent")
        assertEquals(emptyList(), h.queue, "no change waits in the store")
        assertEquals(listOf<PasskeyRecord?>(record()), h.passkeys)
        assertNothingKept(b, "after the send")
        assertEquals(listOf<PasskeyRecord?>(record()), openedAgain(b), "nothing lands at the next start")
    }

    @Test
    fun aMustReachSave_thatALockCutsDuringTheSend_writesNothing_evenWhenTheServerTookIt() = runBlocking<Unit> {
        val b = bed()
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                b.c.close()
                b.r.engine.close()
            }
        }
        val pushes = b.r.server.pushes.size
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        assertEquals(pushes + 1, b.r.server.pushes.size, "the server took it, and its answer came after the lock")
        assertNothingKept(b, "lock")
        assertEquals(listOf<PasskeyRecord?>(fresh()), openedAgain(b), "the next read brings what the server holds")
    }

    @Test
    fun aMustReachSave_whoseSessionTheServerEndsDuringTheSend_leavesNothingInTheCopy() = runBlocking<Unit> {
        val b = bed()
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                b.c.close()
                b.r.engine.close()
                b.r.server.refuseWith = 401 to "unauthorized"
            }
        }
        val pushes = b.r.server.pushes.size
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        assertEquals(pushes, b.r.server.pushes.size, "the server took nothing")
        assertNothingKept(b, "session ended")
        assertEquals(listOf<PasskeyRecord?>(record()), openedAgain(b), "nothing lands later")
    }

    @Test
    fun aMustReachSave_overALoginWhoseChangesWait_isRefusedAtOnce_andSendsNothing() = runBlocking<Unit> {
        val b = bed(earlier = false)
        b.r.server.offline = true
        assertEquals(ActionResult.Ok, b.c.savePasskey(record(id = newCred), null, mustReachServer = false))
        val waiting = b.cache.queueRows
        assertEquals(1, waiting.size)
        b.r.server.offline = false
        val pushes = b.r.server.pushes.size
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(record(id = thirdCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(pushes, b.r.server.pushes.size, "nothing was sent")
        assertEquals(waiting, b.cache.queueRows, "the waiting change is as it was: nothing folded")
        assertEquals(listOf<PasskeyRecord?>(record(id = newCred)), openedAgain(b), "only the earlier change lands")
    }

    @Test
    fun aMustReachSave_thatTheServerTakes_isWrittenAsTheServersRow_andNeverWaits() = runBlocking<Unit> {
        val b = bed()
        var queuedAtSend: List<Mutation>? = null
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                queuedAtSend = b.cache.queueRows
            }
        }
        assertEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = true))
        assertEquals(emptyList(), assertNotNull(queuedAtSend, "the save was sent"), "nothing waited while it was out")
        assertEquals(emptyList(), b.cache.queueRows)
        val served = assertNotNull(b.r.server.itemRows[b.id!!])
        val row = b.cache.envelopes().single { it.itemId == b.id }
        assertEquals(served.rev, row.rev, "the copy holds the server's row, at the server's revision")
        assertEquals(served.blob, row.blob)
        assertEquals(fresh(), b.r.engine.open(b.id)?.doc?.login?.passkey)
    }

    @Test
    fun theOrdinarySave_stillWaits_andLands() = runBlocking<Unit> {
        val b = bed()
        b.r.server.offline = true
        assertEquals(ActionResult.Ok, b.c.savePasskey(fresh(), null, mustReachServer = false))
        assertEquals(1, b.cache.queueRows.size, "the save waits")
        assertEquals(listOf<PasskeyRecord?>(fresh()), openedAgain(b), "and lands at the next sync")
    }

    // ---- the fake content answers as the engine does ----

    private fun fake(): FakeVaultContent {
        val f = FakeVaultContent()
        f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login(record()))
        check(runBlocking { f.refresh() } == ActionResult.Ok)
        return f
    }

    @Test
    fun theFake_aMustReachSave_overALoginWhoseChangesWait_isRefusedAtOnce_andSendsNothing() = runBlocking<Unit> {
        val f = fake()
        f.setOffline(true)
        assertEquals(ActionResult.Ok, f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = false))
        f.setOffline(false)
        val waiting = f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID)
        assertEquals(1, waiting.size)
        assertNotEquals(ActionResult.Ok, f.savePasskey(fresh().copy(credentialId = thirdCred, createdAt = 3_000L), null, mustReachServer = true))
        assertEquals(waiting, f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID), "the waiting change is as it was: nothing was sent")
        assertEquals(listOf(newCred), f.passkeyExcludes("example.com"), "nothing of the refused save is written")
        assertEquals(ActionResult.Ok, f.refresh())
        assertEquals(listOf(newCred), f.passkeyExcludes("example.com"), "only the earlier change lands")
    }

    @Test
    fun theFake_aMustReachSave_thatTheServerDenies_keepsNothing() = runBlocking<Unit> {
        val f = fake()
        f.failNextWith(ItemFailure.Denied(1))
        assertNotEquals(ActionResult.Ok, f.savePasskey(fresh(), null, mustReachServer = true))
        assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(listOf(cred), f.passkeyExcludes("example.com"))
        assertEquals(ActionResult.Ok, f.refresh())
        assertEquals(listOf(cred), f.passkeyExcludes("example.com"), "nothing lands later")
    }

    @Test
    fun theFake_aMustReachSave_thatALockCutsDuringTheSend_keepsNothing() = runBlocking<Unit> {
        val f = fake()
        f.endSessionAtNextSend { f.close() }
        assertNotEquals(ActionResult.Ok, f.savePasskey(fresh(), null, mustReachServer = true))
        val again = f.reopened()
        assertEquals(emptySet(), again.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(ActionResult.Ok, again.refresh())
        assertEquals(listOf(cred), again.passkeyExcludes("example.com"), "nothing lands later")
    }
}
