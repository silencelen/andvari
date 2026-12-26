package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A kept-save record this version cannot read is removed only while it is still the record that was read.
 *
 * A read of the kept saves takes no lock. When the record it read cannot be read as saves, it removes it. A Save may
 * keep its record in between: under the kept-saves lock it removes the same bad record and writes its own. The read's
 * removal then finds a record other than the one it read and leaves it, so the Save is not lost, and it is finished
 * after the next unlock.
 *
 * The record's store hands the race over in a fixed order, with no waits on time: the reading thread's read takes the
 * bad bytes, lets a second thread run the whole Save, waits for it on a latch, and only then hands the bad bytes back.
 * That needs a real second thread, so these tests are JVM tests.
 */
class BadKeptRecordRemovedOnlyWhileUnchangedTest {
    /**
     * The kept-save record. A block given to [onNextRead] runs once, inside a read made on the given thread, after the
     * bytes that read hands back were taken, and after [skip] such reads went by without it.
     */
    private class HandOverRecord : FillSnapshotStore {
        val inner = InMemoryFillSnapshots()

        @Volatile
        private var thread: Thread? = null

        @Volatile
        private var then: (() -> Unit)? = null

        @Volatile
        private var skip = 0

        var bytes: ByteArray?
            get() = inner.bytes
            set(value) {
                inner.bytes = value
            }

        fun onNextRead(on: Thread, skip: Int = 0, block: () -> Unit) {
            this.skip = skip
            then = block
            thread = on
        }

        override fun write(bytes: ByteArray): Boolean = inner.write(bytes)

        override fun read(): ByteArray? {
            val read = inner.read()
            if (Thread.currentThread() === thread) {
                if (skip > 0) {
                    skip--
                } else {
                    val block = then
                    thread = null
                    then = null
                    block?.invoke()
                }
            }
            return read
        }

        override fun delete() = inner.delete()
    }

    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = HandOverRecord()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun content(r: ItemRig, s: Stores): EngineVaultContent {
        r.server.echo = true
        r.server.journal = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    /** The app opened again over the same copy and stores: the editor is gone. */
    private fun reopened(r: ItemRig, s: Stores, old: EngineVaultContent): EngineVaultContent {
        old.close()
        return EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /** A kept-saves record this account sealed, whose text is no list of saves: one this version cannot read. */
    private fun badRecord(r: ItemRig, text: String): ByteArray =
        assertNotNull(LocalRecords(unlock(r), r.crypto).seal(LocalRecords.KEPT_SAVES, text.encodeToByteArray()), "bed: the bad record is sealed")

    @Test
    fun aSaveKeptWhileAReadHeldABadRecord_keepsItsRecord_andIsFinishedAfterTheNextUnlock() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val s = Stores()
        var a = content(r, s)
        assertEquals(ActionResult.Ok, a.saveLogin(null, login("Bank"), null), "bed: Bank is saved")
        val id = a.state.items.single { it.name == "Bank" }.itemId
        // The Save to come has a new file and the server cannot be reached: it is kept to finish.
        r.server.offline = true
        a.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, a.addAttachment("a.txt", "file a".encodeToByteArray()))
        val fileA = assertNotNull(a.state.attachmentDraft).added.single().id
        val bad = badRecord(r, "[not saves")
        s.keptSaves.bytes = bad

        val content = a
        var saved: ActionResult? = null
        var failed: Throwable? = null
        var handedOver = false
        // This thread's read takes the bad record; the Save runs to its end on a second thread; then the read goes on.
        s.keptSaves.onNextRead(Thread.currentThread()) {
            handedOver = true
            val done = CountDownLatch(1)
            Thread {
                try {
                    saved = runBlocking { content.saveLogin(id, login("Bank kept"), null) }
                } catch (t: Throwable) {
                    failed = t
                } finally {
                    done.countDown()
                }
            }.start()
            assertTrue(done.await(120, TimeUnit.SECONDS), "the Save on the second thread ran to its end")
        }
        val waiting = a.keptSavesWaiting()
        failed?.let { throw it }
        assertTrue(handedOver, "presence: the read held the bad record while the Save ran")
        assertNotEquals(ActionResult.Ok, saved, "bed: the Save cannot reach the server, so it is kept to finish (then: $saved)")
        val left = assertNotNull(s.keptSaves.bytes, "the Save's record is still there after the read judged the bad one")
        assertFalse(left.contentEquals(bad), "and it is the Save's record, not the bad one")
        assertEquals(1, waiting, "the read found the Save kept")
        assertEquals(1, a.keptSavesWaiting(), "the Save stays kept to finish")
        assertTrue(fileA in s.files.ids(), "with its file A set aside")

        // The next unlock is online: the Save is finished.
        a = reopened(r, s, a)
        r.server.offline = false
        assertEquals(1, a.keptSavesWaiting(), "the next unlock finds the Save kept")
        assertEquals(ActionResult.Ok, a.syncQuietly())
        assertEquals(ActionResult.Ok, a.syncQuietly())
        val row = r.server.itemRows.values.single { !it.deleted && it.itemId == id }
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals("Bank kept", doc.name, "the Save is finished")
        assertEquals(listOf(fileA), row.attachmentIds, "with its file A on the item")
        assertEquals(0, a.keptSavesWaiting(), "nothing stays kept")
    }

    @Test
    fun aBadRecordWithNoSaveInBetween_isStillRemoved() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val s = Stores()
        val a = content(r, s)
        s.keptSaves.bytes = badRecord(r, "[not saves")
        assertEquals(0, a.keptSavesWaiting(), "the bad record holds no save")
        assertNull(s.keptSaves.bytes, "and it is removed")
        assertEquals(0, a.keptSavesWaiting(), "nothing is kept after it")
    }

    @Test
    fun aBadRecordThatChangesAgainBeforeTheSecondRemoval_isLeft_andIsNotToldNow() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val s = Stores()
        val a = content(r, s)
        val first = badRecord(r, "[not saves 1")
        val second = badRecord(r, "[not saves 2")
        val third = badRecord(r, "[not saves 3")
        s.keptSaves.bytes = first
        val me = Thread.currentThread()
        var changes = 0
        // The read takes the first record and it changes; its removal looks (one read, left: changed) and reads again,
        // which takes the second record, and it changes once more before that removal looks.
        s.keptSaves.onNextRead(me) {
            changes++
            s.keptSaves.bytes = second
            s.keptSaves.onNextRead(me, skip = 1) {
                changes++
                s.keptSaves.bytes = third
            }
        }
        assertNull(a.keptSavesWaiting(), "a record that changed under both reads is not told now")
        assertEquals(2, changes, "presence: both reads took a record that changed after them")
        val left = assertNotNull(s.keptSaves.bytes, "the record at rest is left")
        assertTrue(left.contentEquals(third), "as the last change wrote it")
    }
}
