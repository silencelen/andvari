package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The copy run that a held save leaves going stays on the thread of the scene that started it, as the apps keep the
 * engine and its copy runs on their one main thread. Each scene runs inside ONE `runBlocking`
 * (`fun ... = runBlocking<Unit> {`), as the copy-run tests do, so every `runBlocking` inside it shares that one event
 * loop of the test's thread, and the run's changes to the cache after the release come from that thread. A scene whose
 * own `runBlocking` ended while its run was still going would see the run go on on another thread, beside the test's
 * next sync, over a cache with no lock: every change to the cache is kept with its thread and checked here.
 *
 * In jvmTest: it reads [Thread], which the common tests do not use.
 */
class ConflictCopyRunStaysOnItsThreadTest {
    /**
     * The engine's cache behind a wrapper that keeps, for every call that changes it, the call and the thread it came
     * from. The cache's own helpers run here with this wrapper as their cache, so the changes they make are kept too.
     */
    private class ThreadKeepingCache(private val inner: VaultCache) : VaultCache by inner {
        /** Each change, in order: the call and the thread it came from. */
        val changes = ConcurrentLinkedQueue<Pair<String, Thread>>()

        /** Completed when a conflict-copy job's record is dropped, once [armJobEnd] made it. */
        @Volatile
        private var jobEnd: CompletableDeferred<Unit>? = null

        /** A signal for the next drop of a conflict-copy job's record. */
        fun armJobEnd(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { jobEnd = it }

        private fun kept(call: String) {
            changes.add(call to Thread.currentThread())
        }

        override fun setCursor(rev: Long) { kept("setCursor"); inner.setCursor(rev) }
        override fun upsertItem(wire: WireItem, item: VaultItem?) { kept("upsertItem"); inner.upsertItem(wire, item) }
        override fun deleteItem(itemId: String) { kept("deleteItem"); inner.deleteItem(itemId) }
        override fun upsertGrant(grant: WireGrant) { kept("upsertGrant"); inner.upsertGrant(grant) }
        override fun upsertVault(vault: WireVault) { kept("upsertVault"); inner.upsertVault(vault) }
        override fun dropVault(vaultId: String) { kept("dropVault"); inner.dropVault(vaultId) }
        override fun clear() { kept("clear"); inner.clear() }
        override fun evictDecrypted() { kept("evictDecrypted"); inner.evictDecrypted() }
        override fun enqueue(mutation: Mutation) { kept("enqueue"); inner.enqueue(mutation) }
        override fun dequeue(mutationId: String) { kept("dequeue"); inner.dequeue(mutationId) }
        override fun dropPending(vaultId: String) { kept("dropPending"); inner.dropPending(vaultId) }
        override fun markStagedDenied(mutationId: String) { kept("markStagedDenied"); inner.markStagedDenied(mutationId) }
        override fun putHeld(held: HeldVaultRecord) { kept("putHeld"); inner.putHeld(held) }
        override fun removeHeld(vaultId: String) { kept("removeHeld"); inner.removeHeld(vaultId) }
        override fun addConsumedDeleteId(deleteId: String) { kept("addConsumedDeleteId"); inner.addConsumedDeleteId(deleteId) }
        override fun clearClientStates(prefix: String) { kept("clearClientStates"); inner.clearClientStates(prefix) }
        override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long) { kept("setLastVerifiedTransferSeq"); inner.setLastVerifiedTransferSeq(vaultId, seq) }

        override fun setClientState(key: String, value: String?) {
            kept("setClientState")
            inner.setClientState(key, value)
            if (value == null && key.startsWith(ItemStore.CC_JOB_PREFIX)) jobEnd?.complete(Unit)
        }

        // The cache's own helpers, run here so that each change they make goes through the calls above.
        override fun dropParked(vaultId: String, mutationIds: Set<String>) = super<VaultCache>.dropParked(vaultId, mutationIds)
        override fun dropInPlaceItem(vaultId: String, itemId: String) = super<VaultCache>.dropInPlaceItem(vaultId, itemId)
        override fun addConsumedNonce(vaultId: String, nonce: String, issuedAt: Long) = super<VaultCache>.addConsumedNonce(vaultId, nonce, issuedAt)
        override fun setLiveSince(vaultId: String, at: Long?) = super<VaultCache>.setLiveSince(vaultId, at)
        override fun setItemHome(itemId: String, vaultId: String) = super<VaultCache>.setItemHome(itemId, vaultId)
        override fun setItemMark(itemId: String, value: String?) = super<VaultCache>.setItemMark(itemId, value)
        override fun setItemAside(itemId: String, wire: WireItem?) = super<VaultCache>.setItemAside(itemId, wire)
        override fun setItemKeptDeleted(itemId: String, wire: WireItem?) = super<VaultCache>.setItemKeptDeleted(itemId, wire)
        override fun setItemCopySource(itemId: String, wire: WireItem?) = super<VaultCache>.setItemCopySource(itemId, wire)
        override fun keepItemCopySource(markId: String, wire: WireItem) = super<VaultCache>.keepItemCopySource(markId, wire)
        override fun dropItemCopySource(key: String) = super<VaultCache>.dropItemCopySource(key)
        override fun moveItemCopySources(markIdOf: (WireItem) -> String): Int = super<VaultCache>.moveItemCopySources(markIdOf)
        override fun setItemUnjudged(itemId: String, wire: WireItem?) = super<VaultCache>.setItemUnjudged(itemId, wire)
        override fun dropItemsUnjudgedIn(vaultId: String) = super<VaultCache>.dropItemsUnjudgedIn(vaultId)
        override fun setItemReplacedFlagged(itemId: String, wire: WireItem) = super<VaultCache>.setItemReplacedFlagged(itemId, wire)
        override fun dropItemReplacedFlagged(itemId: String, rev: Long) = super<VaultCache>.dropItemReplacedFlagged(itemId, rev)
        override fun setHeldCopyLanding(copyId: String, itemId: String, version: String, state: String) =
            super<VaultCache>.setHeldCopyLanding(copyId, itemId, version, state)
        override fun setHeldCopyGivenUp(copyId: String, itemId: String, version: String) = super<VaultCache>.setHeldCopyGivenUp(copyId, itemId, version)
        override fun dropHeldCopyRecords(itemId: String, keep: Set<String>) = super<VaultCache>.dropHeldCopyRecords(itemId, keep)
        override fun setNewItemCopySource(itemId: String, markId: String, wire: WireItem, keep: Set<String>) =
            super<VaultCache>.setNewItemCopySource(itemId, markId, wire, keep)
        override fun setHeldCopyId(key: String, rev: Long, copyId: String) = super<VaultCache>.setHeldCopyId(key, rev, copyId)
        override fun dropHeldCopyId(key: String) = super<VaultCache>.dropHeldCopyId(key)
        override fun quarantine(wire: WireItem) = super<VaultCache>.quarantine(wire)
    }

    /**
     * [ConflictFilesRig] as it is built, line for line, with its durable cache behind a [ThreadKeepingCache]: the same
     * engine over the same server, from its first sync on.
     */
    private class Rig {
        val cache = ThreadKeepingCache(DurableCache())
        val r = ItemRig(cache, firstPull = false)
        val server = BoundFilesServer(r.server)
        val engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
        val shared: String get() = r.shared

        init {
            r.server.echo = true
            r.server.journal = true
            r.server.queue.add(r.response(5, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)))
            runBlocking { engine.sync().ok() }
            r.keys.put(r.shared, r.sharedKey, "writer", VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared, "writer"))))
            runBlocking { engine.sync().ok() }
        }

        fun peerFile(itemId: String, plain: ConflictFile, ageMs: Long = 2 * ConflictFilesRig.DAY_MS): AttachmentRef {
            val key = r.crypto.randomBytes(32)
            val id = r.id()
            val enc = Attachments.encrypt(r.crypto, key, plain.bytes.copyOf())
            r.server.attachments[id] = enc.header + enc.ciphertext
            r.server.uploadedAt[id] = r.now - ageMs
            server.bound[id] = BoundFilesServer.Bound(itemId, r.shared)
            return AttachmentRef(id, plain.name, plain.bytes.size.toLong(), Bytes.toB64(key))
        }

        fun peerWrites(itemId: String, doc: ItemDoc, conflict: Boolean = false): SyncItem {
            val rev = r.server.rev + 1
            r.server.rev = rev
            r.server.itemRows[itemId]?.let { prev ->
                prev.blob?.let { r.server.versions.getOrPut(itemId) { ArrayList() }.add(0, ItemVersion(prev.rev, it, prev.formatVersion, rev)) }
            }
            val row = r.itemRow(itemId, r.shared, r.sharedKey, doc, rev = rev, conflict = conflict)
            r.server.itemRows[itemId] = row
            return row
        }

        fun settle(times: Int = 2) {
            repeat(times) { runBlocking { engine.sync() } }
        }

        fun liveRows(): List<SyncItem> = kotlinx.atomicfu.locks.synchronized(r.server.rowsLock) { r.server.itemRows.values.filter { !it.deleted && it.vaultId == r.shared } }

        fun open(row: SyncItem): ItemDoc = r.codec.open(r.sharedKey, row)
    }

    private fun copies(rig: Rig, x: String) = rig.liveRows().filter { it.itemId != x && runCatching { carriesLosingText(rig.open(it)) }.getOrDefault(false) }

    /** Asserts that every change the cache kept so far came from [thread], naming each other thread a change came from. */
    private fun assertEveryChangeOn(thread: Thread, rig: Rig, at: String) {
        val elsewhere = rig.cache.changes.filter { it.second !== thread }
        assertTrue(
            elsewhere.isEmpty(),
            "$at: every change to the cache comes from the test's own thread \"${thread.name}\", but ${elsewhere.size} came from another: " +
                elsewhere.map { "${it.first} on \"${it.second.name}\"" }.distinct(),
        )
    }

    private class Held(val rig: Rig, val x: String, val release: CompletableDeferred<Unit>)

    /** The copy-run tests' held save, step for step: answered past its bound while its copy run waits at its first upload. */
    private fun heldPastTheBound(): Held {
        val rig = Rig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(rig.peerFile(x, FILE_RECEIPT))))
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var once = true
        rig.r.server.hold = { route ->
            if (route == "upload" && once) {
                once = false
                atUpload.complete(Unit)
                release.await()
            }
        }
        runBlocking {
            val save = async { rig.engine.save(x, WINNING_DOC, rig.shared) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "rig: the save's copy run reached its first upload")
            rig.r.now += 6_000L
            val saved = withTimeoutOrNull(TEST_BOUND_MS) { save.await() }
            assertNotNull(saved, "rig: the save is answered while its copy run still goes")
            assertTrue(copies(rig, x).isEmpty(), "rig: the copy had not landed when the save was answered")
        }
        return Held(rig, x, release)
    }

    /**
     * Waits, as the copy-run tests do, a bounded number of turns until the copy is on the server; then for the run's
     * own drop of its job, which it makes once the copy lands, so that the run's changes are all kept before they are
     * read. [jobEnd] was made before the release; the wait for it is bounded by the tests' own bound against a hang.
     */
    private suspend fun landed(rig: Rig, x: String, jobEnd: CompletableDeferred<Unit>) {
        var turns = 0
        while (turns < MAX_TURNS && copies(rig, x).isEmpty()) {
            turns++
            yield()
        }
        assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { jobEnd.await() }, "rig: the copy run ended its job once its copy landed")
    }

    /**
     * PROVES: a save answered past its bound, a sync while its copy run is held, then the release and the sync after the
     * landing: every change to the cache, the run's own after the release among them, comes from the test's thread.
     */
    @Test
    fun aSyncWhileASavesCopyRunStillGoes_everyChangeToTheCacheComesFromTheTestsThread() = runBlocking<Unit> {
        val testThread = Thread.currentThread()
        val h = heldPastTheBound()
        lateinit var jobEnd: CompletableDeferred<Unit>
        try {
            val synced = runBlocking { withTimeoutOrNull(TEST_BOUND_MS) { h.rig.engine.sync() } }
            assertNotNull(synced, "the sync is answered while the copy run still goes")
        } finally {
            jobEnd = h.rig.cache.armJobEnd()
            h.release.complete(Unit)
        }
        runBlocking {
            landed(h.rig, h.x, jobEnd)
            assertEveryChangeOn(testThread, h.rig, "once the copy run landed")
            h.rig.settle()
            assertEquals(1, copies(h.rig, h.x).size, "the copy landed, once")
        }
        assertEveryChangeOn(testThread, h.rig, "after the sync")
    }

    /**
     * PROVES: a save answered past its bound and a sync at once, the held run let go inside the wait for its landing,
     * then a sync: the job runs once, and every change to the cache comes from the test's thread.
     */
    @Test
    fun aSavePastItsBound_andASyncAtOnce_everyChangeToTheCacheComesFromTheTestsThread() = runBlocking<Unit> {
        val testThread = Thread.currentThread()
        val h = heldPastTheBound()
        val rig = h.rig
        try {
            val synced = runBlocking { withTimeoutOrNull(TEST_BOUND_MS) { rig.engine.sync() } }
            assertNotNull(synced, "rig: the sync is answered while the copy run still goes")
        } finally {
            runBlocking {
                val jobEnd = rig.cache.armJobEnd()
                h.release.complete(Unit)
                landed(rig, h.x, jobEnd)
            }
        }
        assertEveryChangeOn(testThread, rig, "once the copy run landed")
        rig.settle()
        assertEquals(1, copies(rig, h.x).size, "the copy landed, once: ${rig.server.trail}")
        val copyUploads = rig.server.trail.filter { it.startsWith("upload:") }.filter { it.substringAfterLast(':') != h.x }
        assertEquals(1, copyUploads.size, "the copy's one file went up once, so the job ran once: ${rig.server.trail}")
        assertFalse(rig.engine.notices().any { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }, "nothing given up")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "no job is left waiting")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "the job ended once its copy landed")
        assertEveryChangeOn(testThread, rig, "after the sync")
    }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L

        /** The most turns a test yields while a released run lands. */
        const val MAX_TURNS = 10_000
    }
}
