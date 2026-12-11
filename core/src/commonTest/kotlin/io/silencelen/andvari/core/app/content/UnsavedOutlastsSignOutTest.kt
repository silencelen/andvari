package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a lock overtook outlasts the person's sign-out and a policy's removal of the copy: the holder and its record of
 * kinds and counts stay, so that the next opening of the same account at the same server still tells it. Forgetting the
 * server or the account, or the account's deletion, takes them. A "process" is a [ContentStores] over the device's
 * storage: a new one over the same [Disk] is the app started again.
 */
class UnsavedOutlastsSignOutTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        fun unsaved(crypto: io.silencelen.andvari.core.crypto.CryptoProvider, origin: String, userId: String): String? =
            records[ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED]?.read()?.decodeToString()

        /** The names that hold something: records with bytes, file sets with a file. */
        fun holds(): List<String> =
            (records.filterValues { it.read() != null }.keys + blobSets.filterValues { it.ids().isNotEmpty() }.keys).sorted()
    }

    private class TestHost(val r: ItemRig, val allowed: Boolean) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = allowed
    }

    private fun unlock(r: ItemRig, userId: String = r.userId): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** One run of the app over the device's [disk]; null: a platform with no disk. */
    private class Process(val r: ItemRig, val disk: KeptStorage?) {
        val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
    }

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount)

    private fun open(p: Process, engine: ItemEngine = p.r.restarted(), allowed: Boolean = true): Opened {
        p.r.server.echo = true
        val account = unlock(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, TestHost(p.r, allowed), p.stores.keeping(account, ORIGIN, allowed)), engine, account)
    }

    private fun lock(o: Opened) {
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    private fun login(name: String) = LoginInput(name, "me", "a-secret-pw", listOf("https://example.com"), "", "", false)

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    private suspend fun lockedDuring(r: ItemRig, o: Opened, route: String, call: suspend () -> ActionResult): ActionResult = kotlinx.coroutines.coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var held = false
        r.server.hold = { which ->
            if (which == route && !held) {
                held = true
                entered.complete(Unit)
                release.await()
            }
        }
        val run = async { call() }
        entered.await()
        lock(o)
        release.complete(Unit)
        run.await().also { r.server.hold = null }
    }

    /** Two saves and a delete a lock overtook in [p]. */
    private suspend fun twoSavesAndADelete(p: Process) {
        val o = open(p, p.r.engine)
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login("Bin me"), null))
        val id = o.c.state.items.first { it.name == "Bin me" }.itemId
        assertEquals(ActionResult.NotDone(null), lockedDuring(p.r, o, "push") { o.c.deleteItem(id) })
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Bank of Springfield"), null))
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Mail"), null))
    }

    private fun told(c: VaultContent): List<Triple<LockCutKind, Int, Int>> = c.state.lockCut.map { Triple(it.kind, it.done, it.total) }

    /** Told by the process that noted it: each save by itself, then the delete. */
    private fun assertToldWithNames(c: VaultContent) {
        assertEquals(ContentNoticeKind.LOCK, c.state.noticeKind)
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 0), Triple(LockCutKind.SAVE, 0, 0), Triple(LockCutKind.ITEM_DELETE, 0, 0)), told(c))
    }

    /** Told by a new process from the counts alone. */
    private fun assertToldFromCounts(c: VaultContent) {
        assertEquals(ContentNoticeKind.LOCK, c.state.noticeKind)
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 2), Triple(LockCutKind.ITEM_DELETE, 0, 0)), told(c))
        assertTrue(c.state.lockCut.none { it.named || it.name.isNotEmpty() })
    }

    private fun report(o: Opened) = o.c.noticeShown(o.c.state.noticeToken!!)

    // ---- attack 1: a sign-out ----

    @Test
    fun aSignOutBeforeTheLineWasTold_theSameAccountHearsIt_inANewProcessAndInTheSame_andAfterItsReportNothing() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        first.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
        assertNotNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "the record outlasts the sign-out")
        // Signed in again after the app was ended.
        val fresh = open(Process(r, disk))
        assertToldFromCounts(fresh.c)
        lock(fresh)
        // Signed in again in the process that signed out.
        val same = open(first)
        assertToldWithNames(same.c)
        report(same)
        assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "its report takes it off the device")
        lock(same)
        assertNull(open(first).c.state.notice, "the same process tells nothing more")
        assertNull(open(Process(r, disk)).c.state.notice, "a new process tells nothing more")
    }

    @Test
    fun aSignOutAfterTheLineWasToldAndNotReported_tellsItAgainWithTheSameCounts() = bounded {
        run {
            // The opening that told it closes for the sign-out (an ending vault gives back what it took).
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val first = Process(r, disk)
            twoSavesAndADelete(first)
            val onScreen = open(first)
            assertToldWithNames(onScreen.c)
            lock(onScreen)
            first.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
            val fresh = open(Process(r, disk))
            assertToldFromCounts(fresh.c)
            lock(fresh)
            val same = open(first)
            assertToldWithNames(same.c)
            report(same)
            lock(same)
            assertNull(open(first).c.state.notice)
            assertNull(open(Process(r, disk)).c.state.notice)
        }
        run {
            // The app was ended with the line on the screen; the next run signs out before any opening.
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val first = Process(r, disk)
            twoSavesAndADelete(first)
            assertToldWithNames(open(first).c)
            val second = Process(r, disk)
            second.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
            val again = open(second)
            assertToldFromCounts(again.c)
            report(again)
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
            lock(again)
            assertNull(open(second).c.state.notice)
            assertNull(open(Process(r, disk)).c.state.notice)
        }
    }

    // ---- attack 2: a policy's removal ----

    @Test
    fun aPolicysRemoval_takesTheCopy_keepsTheRecord_andTheContentMadeAgainTellsIt() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        val prefix = ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId)
        disk.record(prefix + ContentStores.MOVES).write(byteArrayOf(1))
        first.stores.drop(ORIGIN, r.userId, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertNull(disk.record(prefix + ContentStores.MOVES).read(), "the copy goes")
        assertNotNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "the record stays")
        // The content made again in the same process, under the policy.
        val again = open(first, allowed = false)
        assertToldWithNames(again.c)
        lock(again)
        // And in a new one.
        val fresh = open(Process(r, disk), allowed = false)
        assertToldFromCounts(fresh.c)
        report(fresh)
        assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
        lock(fresh)
        assertNull(open(Process(r, disk), allowed = false).c.state.notice)
    }

    // ---- attack 3: what lies on the device ----

    @Test
    fun afterASignOutOrAPolicysRemoval_theDeviceHoldsOneNameMoreThanAForgetting_theRecords() = bounded {
        suspend fun after(why: CopyDeletion): Pair<List<String>, Boolean> {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val p = Process(r, disk)
            twoSavesAndADelete(p)
            val prefix = ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId)
            disk.record(prefix + ContentStores.MOVES).write(byteArrayOf(1))
            disk.record(prefix + ContentStores.KEPT_SAVES).write(byteArrayOf(2))
            disk.record(prefix + ContentStores.APPLIED).write(byteArrayOf(3))
            disk.blobs(prefix + ContentStores.FILES).put("f1", byteArrayOf(4))
            p.stores.drop(ORIGIN, r.userId, why)
            return disk.holds().map { it.removePrefix(prefix) } to p.stores.inMemory(ORIGIN, r.userId)
        }
        // A forgetting leaves what every removal left before: nothing.
        assertEquals(emptyList<String>() to false, after(CopyDeletion.FORGOT_SERVER))
        assertEquals(emptyList<String>() to false, after(CopyDeletion.ACCOUNT_DELETED))
        assertEquals(listOf(ContentStores.UNSAVED) to false, after(CopyDeletion.SIGNED_OUT))
        // A policy's removal moves the list of automatic saves into memory, as before; on disk only the record.
        assertEquals(listOf(ContentStores.UNSAVED) to true, after(CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY))
    }

    // ---- attack 4: forgetting the server, a deleted account ----

    @Test
    fun forgettingTheServerOrADeletedAccount_takesTheRecordAndTheHolder() = bounded {
        for (why in listOf(CopyDeletion.FORGOT_SERVER, CopyDeletion.ACCOUNT_DELETED)) {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val first = Process(r, disk)
            twoSavesAndADelete(first)
            first.stores.drop(ORIGIN, r.userId, why)
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "$why")
            assertNull(open(first).c.state.notice, "$why: the same process")
            assertNull(open(Process(r, disk)).c.state.notice, "$why: a new process")
        }
    }

    // ---- attack 5: another account at the same server ----

    @Test
    fun anotherAccountAtTheSameServer_signingInAfterTheFirstSignedOut_neverSeesIt() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        first.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
        assertNull(first.stores.keeping(unlock(r, OTHER_USER), ORIGIN, true).unsaved.taken(), "in the same process")
        val fresh = Process(r, disk)
        assertNull(fresh.stores.keeping(unlock(r, OTHER_USER), ORIGIN, true).unsaved.taken(), "in a new process")
        assertNull(disk.unsaved(r.crypto, ORIGIN, OTHER_USER))
        assertNotNull(fresh.stores.keeping(unlock(r), ORIGIN, true).unsaved.taken(), "its own account still hears it")
    }

    // ---- attack 6: no disk, and records in memory for the run ----

    @Test
    fun withoutADisk_aSignOutThrowsNothing_andTheSameRunTellsIt_aNewRunNothing() = bounded {
        run {
            val r = ItemRig(DurableCache())
            val first = Process(r, null)
            twoSavesAndADelete(first)
            first.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
            val same = open(first)
            assertToldWithNames(same.c)
            report(same)
            lock(same)
            assertNull(open(first).c.state.notice)
            assertNull(open(Process(r, null)).c.state.notice, "a new run holds nothing of it")
        }
        run {
            val r = ItemRig(DurableCache())
            val first = Process(r, null)
            twoSavesAndADelete(first)
            first.stores.drop(ORIGIN, r.userId, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
            assertToldWithNames(open(first, allowed = false).c)
        }
        run {
            val r = ItemRig(DurableCache())
            val first = Process(r, null)
            twoSavesAndADelete(first)
            first.stores.drop(ORIGIN, r.userId, CopyDeletion.FORGOT_SERVER)
            assertNull(open(first).c.state.notice)
        }
    }

    @Test
    fun recordsInMemoryForTheRun_aSignOutThrowsNothing_andTheSameRunTellsIt_aNewRunNothing() = bounded {
        // The computer without "Keep me signed in": each record lives in memory for the run, and a new run starts empty.
        val r = ItemRig(DurableCache())
        val first = Process(r, Disk())
        twoSavesAndADelete(first)
        first.stores.drop(ORIGIN, r.userId, CopyDeletion.SIGNED_OUT)
        val same = open(first)
        assertToldWithNames(same.c)
        lock(same)
        assertNull(open(Process(r, Disk())).c.state.notice)
        assertFalse(open(first).c.state.notice.isNullOrEmpty(), "given back, the same run tells it again")
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_USER = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    }
}
