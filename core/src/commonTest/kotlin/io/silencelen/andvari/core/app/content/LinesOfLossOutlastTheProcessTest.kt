package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.ConflictFilesRig
import io.silencelen.andvari.core.client.items.ConflictShape
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.FILE_LEASE
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.playConflict
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A line of loss that was said and never reported shown, and a conflict copy's notice that is said once and was not put
 * away, outlast the end of the app's process: the next opening of the same account at the same server, in a new
 * process, says each of them once, carried as it was, whether the process ended after a lock or while the vault stood
 * open. A report (or a Close) ends it for good, and so does a sign-out. A record under that name that does not open as
 * this account's is never read as lines: one plain notice is said once, and then the record is gone. Where the account's
 * policy forbids an offline copy, the opening's records are kept in memory only: the next process says one plain line
 * that earlier messages could not be shown, once, and no item's name lies on the device. A "process" is a
 * [ContentStores] over the device's storage: a new one over the same [Disk] is the app started again, and the old one's
 * memory is gone with it.
 */
class LinesOfLossOutlastTheProcessTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        /** The bytes stored under [name]; null: none. */
        fun bytes(name: String): ByteArray? = records[name]?.read()

        /** The names of the records whose stored bytes hold [text]'s UTF-8 bytes, in order. */
        fun holding(text: String): List<String> {
            val needle = text.encodeToByteArray()
            return records.filter { (_, store) -> store.read()?.let { has(it, needle) } == true }.keys.sorted()
        }

        private fun has(hay: ByteArray, needle: ByteArray): Boolean =
            (0..hay.size - needle.size).any { at -> needle.indices.all { hay[at + it] == needle[it] } }
    }

    /**
     * A record the host's storage cannot read while [broken]: its read throws, as a host's store does for a record it
     * could not read, a write is refused and a removal does nothing, so it stays as it is. Once [broken] is false, an
     * ordinary record that holds nothing until something is written.
     */
    private class UnreadableRecord : FillSnapshotStore {
        private val held = InMemoryFillSnapshots()
        var broken = true
        var reads = 0

        override fun read(): ByteArray? {
            reads++
            if (broken) throw IllegalStateException("the host's storage could not read the record")
            return held.read()
        }

        override fun write(bytes: ByteArray): Boolean = !broken && held.write(bytes)

        override fun delete() {
            if (!broken) held.delete()
        }
    }

    /** The app's host; [offline]: the account's policy allows an offline copy on this device; [at]: the server's address. */
    private class TestHost(val r: ItemRig, val offline: Boolean = true, val at: String = ORIGIN) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = at
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = offline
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

    /**
     * An opening in [p]; [offline]: the account's policy, as read, allows an offline copy on this device; [origin]: the
     * server's address it opens at.
     */
    private fun open(p: Process, engine: ItemEngine = p.r.restarted(), offline: Boolean = true, origin: String = ORIGIN): Opened {
        p.r.server.echo = true
        val account = unlock(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, TestHost(p.r, offline, origin), p.stores.keeping(account, origin, offlineCacheAllowed = offline)), engine, account)
    }

    /** The lock as the app's lock road runs it: the open editor is noted, what was not shown goes back, then the content, the engine and the keys go. */
    private fun lock(o: Opened) {
        o.c.editorAtLock()
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    /** The person's sign-out: the vault's close (no editor is noted), then every kept record of the account goes. */
    private fun signOut(p: Process, o: Opened) {
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
        p.stores.drop(ORIGIN, p.r.userId, CopyDeletion.SIGNED_OUT)
    }

    private fun login(name: String) = LoginInput(name, "me", "a-secret-pw", listOf("https://example.com"), "", "", false)

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    private fun prefix(r: ItemRig, origin: String = ORIGIN): String = ItemCacheNames.keptPrefix(r.crypto, origin, r.userId)

    /** The app's part: the notice that stands is reported shown, and so is any that stands new after a report, until none is new. */
    private fun showAll(c: VaultContent) {
        repeat(16) {
            val token = c.state.noticeToken ?: return
            c.noticeShown(token)
            if (c.state.noticeToken == token) return
        }
    }

    private class Said(val o: Opened, val line: String)

    /**
     * In [p], over the rig's own engine: a save with a file that the server answers "for now" (its change waits and the
     * save stays kept at rest), then a save of another item that drains the queue, where the server refuses the kept
     * save's change for good. The next sync lets the kept save go and says so; that line stands, not reported shown.
     * Every line said on the way before it is reported shown, as the app does. [offline]: the account's policy allows an
     * offline copy; where it does not, the opening keeps its records in memory, the kept save among them. [origin]: the
     * server's address the opening is at.
     */
    private suspend fun givenUpAndSaid(p: Process, cache: DurableCache, offline: Boolean = true, origin: String = ORIGIN): Said {
        val r = p.r
        r.server.journal = true
        val o = open(p, r.engine, offline, origin)
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login(KEPT_NAME), null))
        showAll(o.c)
        val id = o.c.state.items.single { it.name == KEPT_NAME }.itemId
        o.c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, o.c.addAttachment("file0.pdf", "page 0".encodeToByteArray()))
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, o.c.saveLogin(id, login(KEPT_NAME), null))
        r.server.refuseWith = null
        showAll(o.c)
        if (offline) assertNotNull(p.disk.bytes(prefix(r, origin) + ContentStores.KEPT_SAVES), "bed: the save with a file is kept at rest")
        else assertNull(p.disk.bytes(prefix(r, origin) + ContentStores.KEPT_SAVES), "bed: no offline copy: the save with a file is kept in memory, not at rest")

        r.server.rejectItems[id] = "item_too_large"
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login(OTHER_NAME), null))
        assertTrue(cache.pending().none { it.itemId == id }, "bed: the refused change left the queue")
        r.server.rejectItems.remove(id)
        showAll(o.c)

        assertEquals(ActionResult.Ok, o.c.syncQuietly())
        val lost = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        val line = ContentCopy.keptSaveGivenUp(KEPT_NAME, newItem = false, files = 1, why = lost)
        assertEquals(line, o.c.state.notice, "bed: the kept save is let go and said")
        return Said(o, line)
    }

    /** [line] once in the first notice of [o]'s opening. */
    private fun assertToldOnce(o: Opened, line: String, scene: String) {
        val text = assertNotNull(o.c.state.notice, "$scene: the opening in the new process says the line of loss; it says nothing")
        assertTrue(line in text, "$scene: the opening in the new process says the line of loss: $text")
        assertEquals(text.indexOf(line), text.lastIndexOf(line), "$scene: once in its text: $text")
    }

    /**
     * S1: a kept save given up and said, never reported shown; the lock's road; the process ends. A new process opens
     * the same account: its first notice holds the given-up line exactly once. After a report of that notice, a third
     * process (after a lock and an end) says no such line.
     */
    @Test
    fun s1_aGivenUpLineNeverShown_thenALockAndTheProcessEnds_theNextProcessSaysItOnce_andNotAfterItsReport() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache)
        lock(said.o)
        // The system ends the app: nothing of that process is used again.
        val second = open(Process(r, disk))
        assertToldOnce(second, said.line, "S1")
        second.c.noticeShown(assertNotNull(second.c.state.noticeToken))
        lock(second)

        val third = open(Process(r, disk))
        assertTrue(third.c.state.notice?.contains(said.line) != true, "S1: once reported shown, a third process does not say it: ${third.c.state.notice}")
        lock(third)
    }

    /** How many of the opening's vault notices are [n], by its id and in its words. */
    private fun said(o: Opened, n: ItemNotice): Int = o.c.state.vaultNotices.count { it.id == n.id && it.text == ContentCopy.notice(n).let { (text, _) -> text } }

    /** A conflict copy whose file the server no longer grants lands without it: the files left out, a notice said once. */
    private fun filesLeftOut(): ConflictFilesRig {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 403 to WireErrors.NO_GRANT else null }
        }
        p.rig.settle()
        return p.rig
    }

    /**
     * S2: a conflict copy's notice of a kind said once (its files left out), said in an opening and not put away; the
     * lock's road; the process ends. A new process opens the same account: the notice is said again, once, in the same
     * words. Once the person puts it away, a third process (after a lock and an end) does not say it.
     */
    @Test
    fun s2_aCopyNoticeNotPutAway_thenALockAndTheProcessEnds_theNextProcessSaysItOnce_andNotAfterItsClose() {
        val rig = filesLeftOut()
        val disk = Disk()
        val n = rig.engine.notices().single { it.kind == ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT }
        val first = open(Process(rig.r, disk), rig.engine)
        assertEquals(1, said(first, n), "bed: said in the opening: ${first.c.state.vaultNotices}")
        lock(first)

        // The system ends the app: a new engine over the same cache, a new process over the same disk.
        rig.restart()
        val second = open(Process(rig.r, disk), rig.engine)
        assertEquals(1, said(second, n), "S2: the opening in the new process says the copy's notice again, once: ${second.c.state.vaultNotices}")
        second.c.dismissVaultNotice(n.id)
        lock(second)

        rig.restart()
        val third = open(Process(rig.r, disk), rig.engine)
        assertTrue(third.c.state.vaultNotices.none { it.id == n.id }, "S2: once put away, a third process does not say it: ${third.c.state.vaultNotices}")
        lock(third)
    }

    /**
     * S3: a kept save given up and said, never reported shown; no lock: the process is killed while the vault stands
     * open. A new process opens the same account: its first notice holds the line exactly once. After a report of that
     * notice, a third process (after a lock and an end) says no such line.
     */
    @Test
    fun s3_aGivenUpLineNeverShown_theProcessKilledWhileOpen_theNextProcessSaysItOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache)
        // No lock: the system kills the app with the vault open and the line on the screen, before any report.
        val second = open(Process(r, disk))
        assertToldOnce(second, said.line, "S3")
        second.c.noticeShown(assertNotNull(second.c.state.noticeToken))
        lock(second)

        val third = open(Process(r, disk))
        assertTrue(third.c.state.notice?.contains(said.line) != true, "S3: once reported shown, a third process does not say it: ${third.c.state.notice}")
        lock(third)
    }

    /**
     * S4 (control): a kept save given up and said, never reported shown, then the person signs out. The next sign-in of
     * the same account says no such line, in the same process and after the process ends.
     */
    @Test
    fun s4_aGivenUpLineNeverShown_thenASignOut_theNextSignInSaysNoSuchLine() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val p = Process(r, disk)
        val said = givenUpAndSaid(p, cache)
        signOut(p, said.o)

        val again = open(p)
        assertTrue(again.c.state.notice?.contains(said.line) != true, "S4: the next sign-in in the same process does not say it: ${again.c.state.notice}")
        lock(again)

        val next = open(Process(r, disk))
        assertTrue(next.c.state.notice?.contains(said.line) != true, "S4: the next sign-in in a new process does not say it: ${next.c.state.notice}")
        lock(next)
    }

    /**
     * S5 (control): a kept save given up and said, and its notice reported shown before the lock; the lock's road; the
     * process ends. The next opening, in a new process, says no such line.
     */
    @Test
    fun s5_aGivenUpLineReportedShown_thenALockAndTheProcessEnds_theNextProcessSaysNoSuchLine() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache)
        said.o.c.noticeShown(assertNotNull(said.o.c.state.noticeToken))
        lock(said.o)

        val next = open(Process(r, disk))
        assertTrue(next.c.state.notice?.contains(said.line) != true, "S5: a line reported shown is not said by the next process: ${next.c.state.notice}")
        lock(next)
    }

    /**
     * S6: before the opening, bytes that do not open as this account's lines lie under the account's record of unshown
     * lines: the account's own seal, made for its kept saves (another purpose). The opening is never read as lines from
     * them: it says a notice that holds none of their text. After that notice is reported shown, the next opening (after
     * a lock and an end) says nothing, and the record is gone from the device.
     */
    @Test
    fun s6_aRecordThatIsNotOurs_isNeverReadAsLines_aPlainNoticeIsSaidOnce_andTheRecordGoes() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val name = prefix(r) + UNSHOWN_LINES
        val sealer = unlock(r)
        val records = LocalRecords(sealer, r.crypto)
        val planted = assertNotNull(records.sealed(LocalRecords.KEPT_SAVES, PLANTED), "bed: sealed for the kept saves")
        assertSame(Unsealed.NotOurs, records.open(UNSHOWN_PURPOSE, planted), "bed: the bytes do not open as unshown lines")
        sealer.wipe()
        assertTrue(disk.record(name).write(planted), "bed: written under the account's record of unshown lines")

        val first = open(Process(r, disk), r.engine)
        val text = assertNotNull(first.c.state.notice, "S6: a record under that name that is not ours is said as one plain notice; the opening says nothing")
        for (piece in listOf(PLANTED, PLANTED_LINE, "Larkspur", "Lockbox")) assertFalse(piece in text, "S6: the notice holds none of the record's text ($piece): $text")
        first.c.noticeShown(assertNotNull(first.c.state.noticeToken))
        lock(first)

        val second = open(Process(r, disk))
        assertNull(second.c.state.notice, "S6: once reported shown, the next opening says nothing of it")
        lock(second)
        assertNull(disk.bytes(name), "S6: the record is gone from the device")
    }

    /** No record on [disk] holds an item name of these scenes in plain bytes. */
    private fun assertNoNameAtRest(disk: Disk, scene: String) {
        for (name in listOf(KEPT_NAME, OTHER_NAME)) assertEquals(emptyList<String>(), disk.holding(name), "$scene: no record on the device holds the name $name in plain bytes")
    }

    /**
     * S7: the account's policy forbids an offline copy, so the opening keeps its records in memory, its unshown lines
     * among them. A kept save (kept in that memory) given up and said, never reported shown; the lock's road; the process
     * ends. A new process opens the same account under the same policy: its first notice holds the plain line that
     * earlier messages could not be shown, exactly once, and no record on the device holds an item's name in plain
     * bytes. After a report of that notice, a third process (after a lock and an end) says neither the plain line nor
     * the given-up line.
     */
    @Test
    fun s7_noOfflineCopy_aGivenUpLineNeverShown_thenALockAndTheProcessEnds_theNextProcessSaysThePlainLineOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache, offline = false)
        lock(said.o)
        // The system ends the app: nothing of that process is used again, its memory included.
        val plain = ContentCopy.unshownLinesUnreadable()
        val second = open(Process(r, disk), offline = false)
        assertToldOnce(second, plain, "S7")
        assertNoNameAtRest(disk, "S7")
        second.c.noticeShown(assertNotNull(second.c.state.noticeToken))
        lock(second)

        val third = open(Process(r, disk), offline = false)
        val text = third.c.state.notice
        assertTrue(text?.contains(plain) != true, "S7: once reported shown, a third process does not say the plain line: $text")
        assertTrue(text?.contains(said.line) != true, "S7: nor the given-up line: $text")
        lock(third)
        assertNoNameAtRest(disk, "S7")
    }

    /**
     * S8 (control): as S7, the account's policy forbids an offline copy, but the given-up line is reported shown before
     * the lock. The next opening, in a new process under the same policy, says neither the line nor the plain line, and
     * no record on the device holds an item's name in plain bytes.
     */
    @Test
    fun s8_noOfflineCopy_aGivenUpLineReportedShown_thenALockAndTheProcessEnds_theNextProcessSaysNeither() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache, offline = false)
        said.o.c.noticeShown(assertNotNull(said.o.c.state.noticeToken))
        lock(said.o)

        val next = open(Process(r, disk), offline = false)
        val text = next.c.state.notice
        assertTrue(text?.contains(said.line) != true, "S8: a line reported shown is not said by the next process: $text")
        assertTrue(text?.contains(ContentCopy.unshownLinesUnreadable()) != true, "S8: nor the plain line: $text")
        lock(next)
        assertNoNameAtRest(disk, "S8")
    }

    /**
     * S9: an earlier opening, under a policy that forbade an offline copy, left the mark of a line of loss never shown in
     * the account's plain record of what a lock overtook. The next opening keeps its records at rest, but the host's
     * storage cannot read the account's sealed record of unshown lines (its read throws, so the opening finds it unknown
     * and leaves it as it is): the opening says, from the mark, the plain line that earlier messages could not be shown;
     * the lock's road; the process ends before any report. A new process, whose storage reads that record again (it
     * holds nothing), opens the same account: its first notice holds the plain line exactly once. After a report of that
     * notice, a third process (after a lock and an end) says no such line.
     */
    @Test
    fun s9_anOpeningAtRestThatCannotReadItsRecord_saysThePlainLine_thenTheProcessEnds_theNextProcessSaysItOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache, offline = false)
        lock(said.o)
        assertNotNull(disk.bytes(prefix(r) + UNSAVED), "bed: the earlier opening left its mark in the account's plain record")
        val record = UnreadableRecord()
        disk.records[prefix(r) + UNSHOWN_LINES] = record

        val plain = ContentCopy.unshownLinesUnreadable()
        val first = open(Process(r, disk))
        assertTrue(record.reads > 0, "bed: the opening at rest read its record of unshown lines, and the read failed")
        assertToldOnce(first, plain, "bed (S9)")
        lock(first)
        // The system ends the app before any report. The host's storage reads the record again.
        record.broken = false

        val second = open(Process(r, disk))
        assertToldOnce(second, plain, "S9")
        second.c.noticeShown(assertNotNull(second.c.state.noticeToken))
        lock(second)

        val third = open(Process(r, disk))
        val text = third.c.state.notice
        assertTrue(text?.contains(plain) != true, "S9: once reported shown, a third process does not say the plain line: $text")
        assertTrue(text?.contains(said.line) != true, "S9: nor the given-up line: $text")
        lock(third)
    }

    /**
     * S10: an earlier opening of the account at a new address, under a policy that forbade an offline copy, left the mark
     * of a line of loss never shown in the plain record there, and nothing else; the lock's road; the process ends. The
     * account's records at its old address hold no mark of their own (nothing a lock overtook, no line). In a new process
     * the account's records move from the old address to the new one, and the opening at the new address that follows
     * says the plain line that earlier messages could not be shown, exactly once: the mark at the new address is the only
     * one that can make it, and the move keeps it. After a report of that notice, a later process (after a lock and an
     * end) says no such line.
     */
    @Test
    fun s10_aMoveOntoAnAddressWhoseRecordHoldsOnlyAMark_theOpeningThereSaysThePlainLineOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        val said = givenUpAndSaid(Process(r, disk), cache, offline = false, origin = MOVED_ORIGIN)
        lock(said.o)
        // The system ends the app: nothing of that process is used again, its memory included.
        val target = prefix(r, MOVED_ORIGIN) + UNSAVED
        assertNotNull(disk.bytes(target), "bed: the opening at the new address left its mark in the plain record there")
        assertFalse(UnsavedAtLock(disk.record(target)).holdsAny(), "bed: the record at the new address holds the mark only")
        assertNull(disk.bytes(prefix(r) + UNSAVED), "bed: the old address holds no record of what a lock overtook, so no mark of its own")

        val p = Process(r, disk)
        assertTrue(p.stores.carry(ORIGIN, MOVED_ORIGIN, r.userId), "bed: the account's records move to the new address")
        val plain = ContentCopy.unshownLinesUnreadable()
        val moved = open(p, origin = MOVED_ORIGIN)
        val text = assertNotNull(moved.c.state.notice, "S10: the opening at the new address after the move says the plain line, from the mark kept there; it says nothing")
        assertTrue(plain in text, "S10: the opening at the new address after the move says the plain line: $text")
        assertEquals(text.indexOf(plain), text.lastIndexOf(plain), "S10: once in its text: $text")
        moved.c.noticeShown(assertNotNull(moved.c.state.noticeToken))
        lock(moved)

        val later = open(Process(r, disk), origin = MOVED_ORIGIN)
        val after = later.c.state.notice
        assertTrue(after?.contains(plain) != true, "S10: once reported shown, a later process does not say the plain line: $after")
        assertTrue(after?.contains(said.line) != true, "S10: nor the given-up line: $after")
        lock(later)
    }

    companion object {
        const val ORIGIN = "https://vault.example.com"
        const val MOVED_ORIGIN = "https://moved.example.com"

        /** The account's plain record of what a lock overtook, after its kept prefix. */
        const val UNSAVED = "-unsaved"
        const val KEPT_NAME = "Quillon Ledger"
        const val OTHER_NAME = "Fennwick Notes"

        /** The account's record of unshown lines, after its kept prefix, and its seal's purpose. */
        const val UNSHOWN_LINES = "-unshown-lines"
        const val UNSHOWN_PURPOSE = "unshown-lines"

        const val PLANTED_LINE = "Larkspur Lockbox could not be saved, and is lost."
        const val PLANTED = "{\"lines\":[\"$PLANTED_LINE\"],\"kind\":\"SYNC\"}"
    }
}
