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
import io.silencelen.andvari.core.client.items.ItemFailure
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
import kotlin.test.assertTrue

/**
 * A line of loss said while the account's record of unshown lines read fine at the opening, and whose writing into that
 * record the host's storage then refused (a full disk, a folder that turned read-only), still outlasts the end of the
 * app's process: the next opening of the account says it once, as the line itself or as the plain line that earlier
 * messages could not be shown. A line the person was shown, whose removal from that record the storage refused, is not
 * said again as new. A "process" is a [ContentStores] over the device's storage: a new one over the same [Disk] is the
 * app started again, and the old one's memory is gone with it.
 */
class LinesOfLossOutlastARefusedWriteTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        /** The bytes stored under [name]; null: none. */
        fun bytes(name: String): ByteArray? = records[name]?.read()
    }

    /**
     * The account's record of unshown lines on a host whose storage reads it fine and, from a moment the scene chooses,
     * refuses to change it: while [refuseWrites], a write returns false and changes nothing (a full disk); while
     * [refuseRemovals], a removal does nothing, so the record stays as it was. It never throws, as the store's contract
     * says.
     */
    private class RefusingRecord : FillSnapshotStore {
        private val held = InMemoryFillSnapshots()
        var refuseWrites = false
        var refuseRemovals = false
        var reads = 0
        var refusedWrites = 0

        override fun read(): ByteArray? {
            reads++
            return held.read()
        }

        override fun write(bytes: ByteArray): Boolean {
            if (refuseWrites) {
                refusedWrites++
                return false
            }
            return held.write(bytes)
        }

        override fun delete() {
            if (!refuseRemovals) held.delete()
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

    private fun prefix(r: ItemRig): String = ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId)

    /** The app's part: the notice that stands is reported shown, and so is any that stands new after a report, until none is new. */
    private fun showAll(c: VaultContent) {
        repeat(16) {
            val token = c.state.noticeToken ?: return
            c.noticeShown(token)
            if (c.state.noticeToken == token) return
        }
    }

    private fun plain(): String = ContentCopy.unshownLinesUnreadable()

    /**
     * In [o]'s opening in [p], over the rig's own engine: a save of [name] with a file that the server answers "for now"
     * (its change waits and the save stays kept at rest), then a save of [drain], a new item, that drains the queue, where
     * the server refuses the kept save's change for good. Every line said on the way is reported shown, as the app does.
     * Then [beforeTheLine] runs, and the next sync lets the kept save go and says so; that line stands, not reported
     * shown. Gives back that line.
     */
    private suspend fun givenUpAndSaid(p: Process, o: Opened, cache: DurableCache, name: String, drain: String, beforeTheLine: () -> Unit = {}): String {
        val r = p.r
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login(name), null))
        showAll(o.c)
        val id = o.c.state.items.single { it.name == name }.itemId
        o.c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, o.c.addAttachment("file0.pdf", "page 0".encodeToByteArray()))
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, o.c.saveLogin(id, login(name), null))
        r.server.refuseWith = null
        showAll(o.c)
        assertNotNull(p.disk.bytes(prefix(r) + ContentStores.KEPT_SAVES), "bed: the save with a file is kept at rest")

        r.server.rejectItems[id] = "item_too_large"
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login(drain), null))
        assertTrue(cache.pending().none { it.itemId == id }, "bed: the refused change left the queue")
        r.server.rejectItems.remove(id)
        showAll(o.c)

        beforeTheLine()
        assertEquals(ActionResult.Ok, o.c.syncQuietly())
        val lost = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        val line = ContentCopy.keptSaveGivenUp(name, newItem = false, files = 1, why = lost)
        val text = assertNotNull(o.c.state.notice, "bed: the kept save is let go and said; nothing is said")
        assertTrue(line in text, "bed: the kept save is let go and said: $text")
        return line
    }

    /**
     * [line] said once in the first notice of [o]'s opening: as the line itself, or as the plain line that earlier
     * messages could not be shown, one of the two and not both.
     */
    private fun assertToldOnce(o: Opened, line: String, scene: String) {
        val text = assertNotNull(o.c.state.notice, "$scene: the opening in the new process says the line of loss, or the plain line; it says nothing")
        val told = listOf(line, plain()).filter { it in text }
        assertEquals(1, told.size, "$scene: the opening in the new process says the line of loss or the plain line, one of the two: $text")
        val said = told.single()
        assertEquals(text.indexOf(said), text.lastIndexOf(said), "$scene: once in its text: $text")
    }

    /** The lines [record] holds for the account, opened with the account's seal; empty when it holds none. */
    private fun heldLines(r: ItemRig, record: FillSnapshotStore): List<String> {
        val account = unlock(r)
        try {
            val read = ContentUnshownLines(record, LocalRecords(account, r.crypto)).read()
            return (read as? ContentUnshownLines.Read.Lines)?.lines.orEmpty()
        } finally {
            account.wipe()
        }
    }

    /**
     * r1: the opening at rest reads the account's record of unshown lines, which holds nothing. A kept save given up and
     * said, never reported shown, where the host's storage refuses every write of that record from just before the line
     * is said; the lock's road; the process ends. A new process, whose storage takes writes again, opens the same
     * account: its first notice says the line once, as the line itself or as the plain line. After a report of that
     * notice, a third process (after a lock and an end) says neither.
     */
    @Test
    fun r1_aLineSaidWhileItsRecordRefusesWrites_thenALockAndTheProcessEnds_theNextProcessSaysItOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val record = RefusingRecord()
        disk.records[prefix(r) + ContentStores.UNSHOWN_LINES] = record
        r.server.journal = true
        val p = Process(r, disk)
        val first = open(p, r.engine)
        assertTrue(record.reads > 0, "bed: the opening at rest read its record of unshown lines")
        val line = givenUpAndSaid(p, first, cache, KEPT_NAME, OTHER_NAME) { record.refuseWrites = true }
        assertTrue(record.refusedWrites > 0, "bed: the host's storage refused to write the line into the record")
        lock(first)
        // The system ends the app before any report. The host's storage takes writes again.
        record.mend()

        val second = open(Process(r, disk))
        assertToldOnce(second, line, "r1")
        second.c.noticeShown(assertNotNull(second.c.state.noticeToken))
        lock(second)

        val third = open(Process(r, disk))
        val text = third.c.state.notice
        assertTrue(text?.contains(line) != true, "r1: once reported shown, a third process does not say the line: $text")
        assertTrue(text?.contains(plain()) != true, "r1: nor the plain line: $text")
        lock(third)
    }

    /**
     * r2: the opening at rest reads the account's record of unshown lines, which holds nothing. A kept save given up and
     * said: the record now holds that earlier line. From then on the host's storage refuses to change the record, both a
     * write and a removal. The earlier line is reported shown (its removal from the record is refused, so the record
     * still holds it), and then a second kept save is given up and said, never reported shown (its write is refused);
     * the lock's road; the process ends. A new process, whose storage takes changes again, opens the same account: it
     * does not say the earlier line again as new, and its first notice says the later line once, as the line itself or
     * as the plain line. After a report of that notice, a third process (after a lock and an end) says none of them.
     */
    @Test
    fun r2_aShownLineWhoseRemovalWasRefused_isNotSaidAgain_andALaterLineWhoseWriteWasRefusedIsSaidOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val record = RefusingRecord()
        disk.records[prefix(r) + ContentStores.UNSHOWN_LINES] = record
        r.server.journal = true
        val p = Process(r, disk)
        val first = open(p, r.engine)
        assertTrue(record.reads > 0, "bed: the opening at rest read its record of unshown lines")
        val earlier = givenUpAndSaid(p, first, cache, KEPT_NAME, OTHER_NAME)
        assertTrue(earlier in heldLines(r, record), "bed: the record holds the earlier line")

        // From here the host's storage refuses to change the record: neither a write nor a removal takes.
        record.refuseWrites = true
        record.refuseRemovals = true
        // The report covers the carried line; the notice's text may stay on the state until the next change, so the
        // record is what tells the removal was refused.
        showAll(first.c)
        assertTrue(earlier in heldLines(r, record), "bed: the earlier line was reported shown and its removal refused: the record still holds it")
        val later = givenUpAndSaid(p, first, cache, LATER_NAME, LATER_DRAIN)
        assertTrue(record.refusedWrites > 0, "bed: the host's storage refused to write the later line into the record")
        lock(first)
        // The system ends the app before any report of the later line. The host's storage takes changes again.
        record.mend()
        val stale = heldLines(r, record)
        assertTrue(earlier in stale && later !in stale, "bed: the record still holds the earlier line, shown, and not the later one: $stale")

        val second = open(Process(r, disk))
        val said = second.c.state.notice
        assertTrue(said?.contains(earlier) != true, "r2: a line reported shown, whose removal the storage refused, is not said again as new: $said")
        assertToldOnce(second, later, "r2")
        showAll(second.c)
        lock(second)

        val third = open(Process(r, disk))
        val text = third.c.state.notice
        assertTrue(text?.contains(earlier) != true, "r2: a third process does not say the earlier line: $text")
        assertTrue(text?.contains(later) != true, "r2: once reported shown, a third process does not say the later line: $text")
        assertTrue(text?.contains(plain()) != true, "r2: nor the plain line: $text")
        lock(third)
    }

    companion object {
        const val ORIGIN = "https://vault.example.com"
        const val KEPT_NAME = "Quillon Ledger"
        const val OTHER_NAME = "Fennwick Notes"
        const val LATER_NAME = "Brindle Atlas"
        const val LATER_DRAIN = "Corvane Diary"
    }
}
