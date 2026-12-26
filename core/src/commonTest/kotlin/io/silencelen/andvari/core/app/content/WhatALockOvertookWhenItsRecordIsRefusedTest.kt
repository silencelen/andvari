package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a lock overtook, where the host's storage refuses to change the holder's plain record of kinds and counts (a full
 * disk, a folder that turned read-only). The holder in memory still tells it in the same process. Across an end of the
 * app's process only what reached the device is told: a cut whose record was refused is told by no later process, and a
 * told cut whose removal was refused is told again, from its counts, by the next process. Nothing else carries it: the
 * cut is noted after the lock, when nothing can be sealed, and the plain record is its only place at rest. A "process"
 * is a [ContentStores] over the device's storage: a new one over the same [Disk] is the app started again, and the old
 * one's memory is gone with it.
 */
class WhatALockOvertookWhenItsRecordIsRefusedTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * The holder's plain record on a host whose storage reads it fine and, while [refuseWrites], refuses a write (false,
     * nothing changed) and, while [refuseRemovals], does nothing on a removal. It never throws, as the store's contract
     * says.
     */
    private class RefusingRecord : FillSnapshotStore {
        private val held = InMemoryFillSnapshots()
        var refuseWrites = false
        var refuseRemovals = false
        var refusedWrites = 0
        var refusedRemovals = 0

        override fun read(): ByteArray? = held.read()

        override fun write(bytes: ByteArray): Boolean {
            if (refuseWrites) {
                refusedWrites++
                return false
            }
            return held.write(bytes)
        }

        override fun delete() {
            if (refuseRemovals) refusedRemovals++ else held.delete()
        }

        /** The host's storage takes writes and removals again. */
        fun mend() {
            refuseWrites = false
            refuseRemovals = false
        }
    }

    /** The app's host: an offline copy is allowed on this device, at [ORIGIN]. */
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** One run of the app over the device's [disk]. */
    private class Process(val r: ItemRig, val disk: Disk) {
        val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
    }

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount)

    /** An opening in [p], at [ORIGIN], whose records are kept at rest. */
    private fun open(p: Process, engine: ItemEngine = p.r.restarted()): Opened {
        p.r.server.echo = true
        val account = unlock(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, TestHost(p.r), p.stores.keeping(account, ORIGIN, offlineCacheAllowed = true)), engine, account)
    }

    /** The lock as the app's lock road runs it: the open editor is noted, what was not shown goes back, then the content, the engine and the keys go. */
    private fun lock(o: Opened) {
        o.c.editorAtLock()
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    private fun login(name: String) = LoginInput(name, "me", "a-secret-pw", listOf("https://example.com"), "", "", false)

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    /** [call], with a lock of [o] while the server holds its [route]. */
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

    /** The holder's plain record for the rig's account, put on [disk] before any process opens the account. */
    private fun refusing(r: ItemRig, disk: Disk): RefusingRecord =
        RefusingRecord().also { disk.records[ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId) + ContentStores.UNSAVED] = it }

    @Test
    fun control_aCutWhoseRecordWasKept_isToldByANewProcessFromItsCounts() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val record = refusing(r, disk)
        twoSavesAndADelete(Process(r, disk))
        assertNotNull(record.read(), "the holder's record reached the device")
        val fresh = open(Process(r, disk))
        assertToldFromCounts(fresh.c)
        lock(fresh)
    }

    @Test
    fun aCutWhoseRecordWasRefused_isToldInTheSameProcess_andByNoNewProcess_asToday() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val record = refusing(r, disk).also { it.refuseWrites = true }
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        assertTrue(record.refusedWrites > 0, "the holder tried to keep the cut at rest, and the storage refused it")
        assertNull(record.read(), "nothing of the cut reached the device")
        // The app ended while locked, and the storage takes writes again.
        record.mend()
        val fresh = open(Process(r, disk))
        assertNull(fresh.c.state.notice, "a new process tells nothing of a cut whose record was refused")
        lock(fresh)
        // The process that noted the cut tells it with the names: its holder kept it in memory.
        val same = open(first)
        assertToldWithNames(same.c)
        lock(same)
    }

    @Test
    fun aToldCutWhoseRecordsRemovalWasRefused_isToldAgainByTheNextProcess_fromItsCounts_asToday() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val record = refusing(r, disk)
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        assertNotNull(record.read(), "the holder's record reached the device")
        // From here the storage refuses every change, as a folder that turned read-only.
        record.refuseWrites = true
        record.refuseRemovals = true
        val same = open(first)
        assertToldWithNames(same.c)
        report(same)
        assertTrue(record.refusedRemovals > 0, "the report asked the storage to take the record off the device, and it refused")
        assertNotNull(record.read(), "the record stays on the device")
        lock(same)
        open(first).also {
            assertNull(it.c.state.notice, "the same process tells nothing more: its holder knows the cut was shown")
            lock(it)
        }
        // The app ended, and the storage takes changes again.
        record.mend()
        val fresh = open(Process(r, disk))
        assertToldFromCounts(fresh.c)
        lock(fresh)
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
    }
}
