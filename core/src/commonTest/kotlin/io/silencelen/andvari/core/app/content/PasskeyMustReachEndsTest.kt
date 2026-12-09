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
import kotlin.test.assertTrue

/**
 * A passkey save that must reach the server, on a device whose copy keeps a durable queue, when the copy closes while
 * the save is on its way: the server ends the session (a refused refresh after a 401), or the app locks. The copy then
 * keeps no waiting change of that save, the earlier passkey of the account stands, and nothing of the save lands when
 * the account opens again. A save over a login whose changes still wait is refused at once. A save the server
 * refuses for good keeps nothing either: no refused change holding the key. The ordinary save still waits.
 */
class PasskeyMustReachEndsTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /**
     * A durable cache that, once closed, refuses its queue as a closed database file does, and keeps what it held for
     * the next opening ([reopen]).
     */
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
        val held: List<Mutation> get() = d.pending()
        val heldRefused: List<Mutation> get() = d.stagedDenied()
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val newCred = "bmV3LWNyZWQtc2l4dGVlbg"
    private val thirdCred = "dGhpcmQtY3JlZC1zaXh0ZWVu"
    private val handle = "dXNlci1oYW5kbGU"

    private fun record(id: String = cred, at: Long = 1_000L) = PasskeyRecord(
        credentialId = id, rpId = "example.com", rpName = "Example", userHandle = handle, userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE", createdAt = at,
    )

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

    /** The copy closes while the next push is on its way: the server ends the session, or the app locks. */
    private fun closeAtPush(b: Bed, sessionEnd: Boolean) {
        b.r.server.hold = { route ->
            if (route == "push") {
                b.r.server.hold = null
                b.c.close()
                b.r.engine.close()
                if (sessionEnd) b.r.server.refuseWith = 401 to "unauthorized" else b.r.server.offline = true
            }
        }
    }

    /** The account opens again on this device and syncs: what the copy kept is sent. */
    private suspend fun openedAgain(b: Bed): List<Pair<String, PasskeyRecord?>> {
        b.r.server.refuseWith = null
        b.r.server.offline = false
        b.cache.reopen()
        val again = b.r.restarted()
        again.hydrate()
        check(again.sync() is ItemResult.Ok)
        return again.items().map { it.itemId to again.open(it.itemId)?.doc?.login?.passkey }.sortedBy { it.first }
    }

    private suspend fun aMustReachSaveWhileTheCopyCloses(sessionEnd: Boolean) {
        val b = bed()
        val pushes = b.r.server.pushes.size
        closeAtPush(b, sessionEnd)
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(emptyList(), b.cache.held.map { it.mutationId }, "no change of the save waits in the kept copy")
        assertEquals(emptyList(), b.cache.heldRefused)
        assertEquals(pushes, b.r.server.pushes.size, "the server took nothing")
        assertEquals(listOf(b.id!! to record()), openedAgain(b), "the earlier passkey stands, and nothing lands later")
        assertEquals(pushes, b.r.server.pushes.size)
    }

    @Test
    fun aMustReachSave_whoseSessionTheServerEndsOnItsWay_leavesNothingWaiting_andNothingLandsLater() = runBlocking<Unit> {
        aMustReachSaveWhileTheCopyCloses(sessionEnd = true)
    }

    @Test
    fun aMustReachSave_thatALockCutsOnItsWay_leavesNothingWaiting_andNothingLandsLater() = runBlocking<Unit> {
        aMustReachSaveWhileTheCopyCloses(sessionEnd = false)
    }

    @Test
    fun aMustReachSave_overAPasskeyThatStillWaits_isRefusedAtOnce_andTheWaitingChangeStaysAsItWas() = runBlocking<Unit> {
        val b = bed(earlier = false)
        b.r.server.offline = true
        assertEquals(ActionResult.Ok, b.c.savePasskey(record(id = newCred), null, mustReachServer = false))
        val waited = b.cache.held.map { it.mutationId }
        assertEquals(1, waited.size)
        b.r.server.offline = false
        val pushes = b.r.server.pushes.size
        assertNotEquals(ActionResult.Ok, b.c.savePasskey(record(id = thirdCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(pushes, b.r.server.pushes.size, "nothing was sent")
        assertEquals(waited, b.cache.held.map { it.mutationId }, "the earlier waiting change is as it was")
        val landed = openedAgain(b)
        assertEquals(listOf(record(id = newCred)), landed.map { it.second }, "only the earlier change lands")
    }

    @Test
    fun aMustReachSave_thatTheServerRejectsForGood_keepsNoRefusedChangeWithTheKey() = runBlocking<Unit> {
        val b = bed()
        b.r.server.rejectIf = { "invalid_item" }
        assertTrue(b.c.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true) is ActionResult.Failed)
        b.r.server.rejectIf = null
        assertEquals(emptyList(), b.cache.held, "nothing waits")
        assertEquals(emptyList(), b.cache.heldRefused, "no refused change is kept")
        assertEquals(emptyList(), b.r.engine.refusedChanges())
        assertEquals(record(), b.r.engine.open(b.id!!)?.doc?.login?.passkey, "the earlier passkey stands")
    }

    @Test
    fun theOrdinarySave_stillWaitsInTheKeptCopy_whenTheCopyClosesOnItsWay() = runBlocking<Unit> {
        for (sessionEnd in listOf(true, false)) {
            val b = bed()
            closeAtPush(b, sessionEnd)
            b.c.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = false)
            assertEquals(1, b.cache.held.size, "the save waits, to be sent at the next opening ($sessionEnd)")
            assertEquals(listOf(b.id!! to record(id = newCred, at = 2_000L)), openedAgain(b), "$sessionEnd")
        }
    }

    // ---- the fake content answers as the engine does, on each road ----

    @Test
    fun theFake_aMustReachSave_whoseSessionTheServerEnds_keepsNothing() = runBlocking<Unit> {
        val f = FakeVaultContent()
        f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login(record()))
        assertEquals(ActionResult.Ok, f.refresh())
        f.endSessionAtNextSend { f.endedByServer() }
        assertNotEquals(ActionResult.Ok, f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        val again = f.signedInAgain()
        assertEquals(ActionResult.Ok, again.refresh())
        assertEquals(listOf(cred), again.passkeyExcludes("example.com"), "nothing lands later")
        assertEquals(1, again.state.items.size)
    }

    @Test
    fun theFake_aMustReachSave_thatALockCuts_keepsNothing() = runBlocking<Unit> {
        val f = FakeVaultContent()
        f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login(record()))
        assertEquals(ActionResult.Ok, f.refresh())
        f.endSessionAtNextSend { f.close() }
        assertNotEquals(ActionResult.Ok, f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true))
        val again = f.reopened()
        assertEquals(emptySet(), again.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(ActionResult.Ok, again.refresh())
        assertEquals(listOf(cred), again.passkeyExcludes("example.com"), "nothing lands later")
    }

    @Test
    fun theFake_aMustReachSave_thatTheServerRejectsForGood_keepsNothing() = runBlocking<Unit> {
        val f = FakeVaultContent()
        f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login(record()))
        assertEquals(ActionResult.Ok, f.refresh())
        f.failNextWith(ItemFailure.Refused("invalid_item", 400))
        assertTrue(f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true) is ActionResult.Failed)
        assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(listOf(cred), f.passkeyExcludes("example.com"))
    }
}
