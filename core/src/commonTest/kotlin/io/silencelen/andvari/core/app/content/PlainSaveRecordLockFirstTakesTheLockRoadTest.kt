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
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A plain Save whose record at the press is not written because a lock came first is no refused write: it keeps its
 * road. The Save goes on, the lock ends it at the engine, and the lock's notice names it in the same process. Three
 * places the lock can come: after the press and before the record is kept (the keys are gone when the record is to be
 * kept), and while the record is kept, with no record at rest (the sealing finds the keys gone) and with an earlier one
 * at rest (its reading finds the account locked).
 */
class PlainSaveRecordLockFirstTakesTheLockRoadTest {
    /** The kept-save record: counts reads and writes, and at its next read runs [atRead] once. */
    private class KeptRecord : FillSnapshotStore {
        val inner = InMemoryFillSnapshots()
        var reads = 0
        var writes = 0
        var lastWritten: ByteArray? = null
        var atRead: (() -> Unit)? = null

        override fun read(): ByteArray? {
            reads++
            atRead?.let {
                atRead = null
                it()
            }
            return inner.read()
        }

        override fun write(bytes: ByteArray): Boolean {
            writes++
            lastWritten = bytes.copyOf()
            return inner.write(bytes)
        }

        override fun delete() = inner.delete()
    }

    private class Disk : KeptStorage {
        val kept = KeptRecord()
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore =
            if (name.endsWith(ContentStores.KEPT_SAVES)) kept else records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /** The app's host. [beforeTheRecord] runs once at the next ask whether the keys are wiped, and answers it. */
    private class TestHost(val r: ItemRig) : ContentHost {
        var beforeTheRecord: (() -> Boolean)? = null
        override fun keysWiped(): Boolean = beforeTheRecord?.let {
            beforeTheRecord = null
            it()
        } ?: false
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

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount, val host: TestHost)

    private fun open(p: Process, engine: ItemEngine = p.r.restarted()): Opened {
        p.r.server.echo = true
        val account = unlock(p.r)
        val host = TestHost(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, host, p.stores.keeping(account, ORIGIN, offlineCacheAllowed = true)), engine, account, host)
    }

    /** The lock as the app's lock road runs it. */
    private fun lock(o: Opened) {
        o.c.editorAtLock()
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    /** A process whose first opening made one ordinary Save, which landed. */
    private suspend fun bed(): Pair<Process, Opened> {
        val p = Process(ItemRig(DurableCache()), Disk())
        val o = open(p, p.r.engine)
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login("Bin me"), null), "bed: an ordinary Save lands")
        assertNull(p.disk.kept.inner.read(), "bed: its record went once it was queued")
        return p to o
    }

    /** The next opening in the same process tells the lock's cut, naming [name]. */
    private fun namedByTheLockNotice(p: Process, name: String) {
        val same = open(p)
        assertEquals(ContentNoticeKind.LOCK, same.c.state.noticeKind, "the lock's notice is told: ${same.c.state.lockCut}")
        assertEquals(listOf(LockCutKind.SAVE to name), same.c.state.lockCut.map { it.kind to it.name }, "and names the Save the lock ended")
        lock(same)
    }

    @Test
    fun keysGoneWhenTheRecordIsToBeKept_theLockEndsTheSave_andItsNoticeNamesIt() = bounded {
        val (p, o) = bed()
        val reads = p.disk.kept.reads
        val writes = p.disk.kept.writes
        o.host.beforeTheRecord = {
            lock(o)
            true
        }
        val answer = o.c.saveLogin(null, login("Mail"), null)
        assertNull(o.host.beforeTheRecord, "presence: the lock came inside the Save (then: $answer)")
        assertEquals(reads, p.disk.kept.reads, "the record was not even read: the keys were gone when it was to be kept")
        assertEquals(writes, p.disk.kept.writes, "nothing of the Save's record was written")
        assertEquals(ActionResult.NotDone(null), answer, "the lock ends the Save")
        namedByTheLockNotice(p, "Mail")
    }

    @Test
    fun keysWipedWhileTheRecordIsKept_noRecordAtRest_theLockEndsTheSave_andItsNoticeNamesIt() = bounded {
        val (p, o) = bed()
        val writes = p.disk.kept.writes
        p.disk.kept.atRead = { lock(o) }
        val answer = o.c.saveLogin(null, login("Mail"), null)
        assertNull(p.disk.kept.atRead, "presence: the lock came while the Save's record was kept (then: $answer)")
        assertEquals(writes, p.disk.kept.writes, "nothing was written: the sealing found the keys gone")
        assertNull(p.disk.kept.inner.read(), "no record of the Save is at rest")
        assertEquals(ActionResult.NotDone(null), answer, "the lock ends the Save")
        namedByTheLockNotice(p, "Mail")
    }

    @Test
    fun keysWipedWhileTheRecordIsKept_anEarlierRecordAtRest_theLockEndsTheSave_andItsNoticeNamesIt() = bounded {
        val (p, o) = bed()
        val earlier = assertNotNull(p.disk.kept.lastWritten, "bed: the ordinary Save's record was written at its press")
        val writes = p.disk.kept.writes
        p.disk.kept.atRead = {
            // An earlier kept save's record is at rest, so the reading opens it, and finds the account locked.
            p.disk.kept.inner.write(earlier)
            lock(o)
        }
        val answer = o.c.saveLogin(null, login("Mail"), null)
        assertNull(p.disk.kept.atRead, "presence: the lock came while the Save's record was kept (then: $answer)")
        assertEquals(writes, p.disk.kept.writes, "nothing was written: the reading found the account locked")
        assertEquals(earlier.toList(), p.disk.kept.inner.read()?.toList(), "the earlier record is at rest as it was")
        assertEquals(ActionResult.NotDone(null), answer, "the lock ends the Save")
        // The earlier record is taken off before the next opening, which then tells the lock's cut alone.
        p.disk.kept.inner.delete()
        namedByTheLockNotice(p, "Mail")
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
    }
}
