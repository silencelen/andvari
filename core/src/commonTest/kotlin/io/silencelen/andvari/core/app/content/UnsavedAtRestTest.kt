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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a lock overtook is kept on the device as kinds and counts beside the holder in memory, so that an app the system
 * ends while it is locked still tells it at the next opening. A "process" here is a [ContentStores] over the device's
 * storage: a new one over the same [Disk] is the app started again; the old one's memory is gone with it.
 */
class UnsavedAtRestTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        /** The record of what a lock overtook, as stored, for [userId] at [origin]; null: none. */
        fun unsaved(crypto: io.silencelen.andvari.core.crypto.CryptoProvider, origin: String, userId: String): String? =
            records[ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED]?.read()?.decodeToString()
    }

    private class TestHost(val r: ItemRig, val origin: String = ORIGIN) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = origin
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun unlock(r: ItemRig, userId: String = r.userId): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** One run of the app over the device's [disk]. */
    private class Process(val r: ItemRig, val disk: Disk) {
        val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
    }

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount)

    private fun open(p: Process, engine: ItemEngine = p.r.restarted()): Opened {
        p.r.server.echo = true
        val account = unlock(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, TestHost(p.r), p.stores.keeping(account, ORIGIN, offlineCacheAllowed = true)), engine, account)
    }

    /** The lock as the engine runs it: what was taken and not reported goes back, the content closes, the keys go. */
    private fun lock(o: Opened) {
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    private fun login(name: String) = LoginInput(name, "me", "a-secret-pw", listOf("https://example.com"), "", "", false)

    private fun record(d: Disk, r: ItemRig): UnsavedAtLock.AtRest? = d.unsaved(r.crypto, ORIGIN, r.userId)?.let { UnsavedAtLock.decode(it.encodeToByteArray()) }

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    /** [call], with a lock landing while the first server call on [route] waits; its answer. */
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

    /** Two saves and a delete a lock overtook in [p]: the delete cut short, then two saves asked for once it had closed. */
    private suspend fun twoSavesAndADelete(p: Process): Opened {
        val o = open(p, p.r.engine)
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login("Bin me"), null))
        val id = o.c.state.items.first { it.name == "Bin me" }.itemId
        assertEquals(ActionResult.NotDone(null), lockedDuring(p.r, o, "push") { o.c.deleteItem(id) })
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Bank of Springfield"), null))
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Mail"), null))
        return o
    }

    /** The kinds and counts an opening tells, in its order. */
    private fun told(c: VaultContent): List<Triple<LockCutKind, Int, Int>> = c.state.lockCut.map { Triple(it.kind, it.done, it.total) }

    private fun assertToldFromCounts(c: VaultContent) {
        assertEquals(ContentNoticeKind.LOCK, c.state.noticeKind)
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 2), Triple(LockCutKind.ITEM_DELETE, 0, 0)), told(c))
        assertTrue(c.state.lockCut.none { it.named || it.name.isNotEmpty() })
        assertEquals(c.state.lockCut.joinToString(" ") { it.line }, c.state.notice)
        assertEquals(ContentCopy.unsavedAtRest(2), c.state.lockCut[0].line)
        val said = c.state.notice!!
        assertFalse(said.contains("Bin me") || said.contains("Bank") || said.contains("Mail") || said.contains("a-secret-pw"), said)
    }

    // ---- attack 1 ----

    @Test
    fun theAppEndedAfterALock_aNewProcessTellsItWithTheSameCounts_andAfterItsReportAThirdTellsNothing() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        twoSavesAndADelete(Process(r, disk))
        // The system ends the app: nothing of that process is used again.
        val second = open(Process(r, disk))
        assertToldFromCounts(second.c)
        second.c.noticeShown(second.c.state.noticeToken!!)
        assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "its report takes it off the device")
        lock(second)
        assertNull(open(Process(r, disk)).c.state.notice, "a third process tells nothing")
    }

    // ---- attack 2 ----

    @Test
    fun theAppEndedAfterTheLineWasToldAndBeforeItsReport_tellsItAgain_andAgainAfterAClose() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val first = Process(r, disk)
        twoSavesAndADelete(first)
        val onScreen = open(first)
        assertEquals(listOf(LockCutKind.SAVE, LockCutKind.SAVE, LockCutKind.ITEM_DELETE), onScreen.c.state.lockCut.map { it.kind })
        // Ended with the line on the screen, before the app reported it.
        val second = Process(r, disk)
        val again = open(second)
        assertToldFromCounts(again.c)
        // That content closes and gives it back; the app is ended once more.
        lock(again)
        assertToldFromCounts(open(Process(r, disk)).c)
        // And in the process that gave it back, the next opening tells it too, once.
        val inSecond = open(second)
        assertToldFromCounts(inSecond.c)
        inSecond.c.noticeShown(inSecond.c.state.noticeToken!!)
        assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
    }

    // ---- attack 3 ----

    @Test
    fun nothingIsCountedTwiceInOneProcess() = bounded {
        run {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val p = Process(r, disk)
            twoSavesAndADelete(p)
            val next = open(p)
            assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 0), Triple(LockCutKind.SAVE, 0, 0), Triple(LockCutKind.ITEM_DELETE, 0, 0)), told(next.c))
            next.c.noticeShown(next.c.state.noticeToken!!)
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId), "a lock, an opening, a report: the record is empty")
        }
        run {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            val p = Process(r, disk)
            twoSavesAndADelete(p)
            val next = open(p)
            val notice = next.c.state.notice
            val cuts = told(next.c)
            assertEquals(3, record(disk, r)!!.saves + record(disk, r)!!.cuts.size, "two saves and a delete, while told")
            lock(next)
            assertEquals(2, record(disk, r)!!.saves, "given back, still two saves")
            val again = open(p)
            assertEquals(notice, again.c.state.notice, "one line, with the same counts")
            assertEquals(cuts, told(again.c))
            again.c.noticeShown(again.c.state.noticeToken!!)
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
        }
    }

    // ---- attack 4 ----

    @Test
    fun aReportTakesAwayExactlyWhatItsNoticeTold() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val p = Process(r, disk)
        val first = twoSavesAndADelete(p)
        val next = open(p)
        val token = next.c.state.noticeToken!!
        // Noted after that notice was built: a save the closed content was still asked for.
        assertEquals(ActionResult.NotDone(null), first.c.saveLogin(null, login("Typed after"), null))
        next.c.noticeShown(token)
        val left = record(disk, r)!!
        assertEquals(1, left.saves)
        assertEquals(emptyList(), left.cuts)
        // The next notice tells it: by its name in this process, by its count in a new one.
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 1)), told(open(Process(r, disk)).c))
        val same = open(p)
        assertEquals(ContentCopy.unsavedAtLock(listOf("Typed after"), 0, 0), same.c.state.notice)
    }

    // ---- attack 5 ----

    @Test
    fun nothingAtRestButKindsAndNumbers() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val p = Process(r, disk)
        val o = open(p, r.engine)
        r.openShared(items = listOf(r.itemRow(r.id(), r.shared, r.sharedKey), r.itemRow(r.id(), r.shared, r.sharedKey)))
        o.c.refresh()
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, login("Bank of Springfield"), null))
        val id = o.c.state.items.first { it.name == "Bank of Springfield" }.itemId
        lockedDuring(r, o, "push") { o.c.moveOrCopyItem(id, r.shared, true) }
        // Saves of a named item by its id, once the content closed.
        o.c.saveLogin(id, login("Bank of Springfield"), null)
        val o2 = open(p)
        o2.c.refresh()
        lockedDuring(r, o2, "push") { o2.c.saveVaultItemsToPersonal(r.shared) }
        val o3 = open(p)
        o3.c.openAttachmentDraft(null)
        val adding = async { o3.c.addAttachment("passport.pdf", ByteArray(4 * 1024 * 1024) { 3 }) }
        yield()
        lock(o3)
        assertEquals(ActionResult.NotDone(null), adding.await())

        // What memory tells, with its names; the record at rest holds it too, and none of those names.
        val shown = open(p)
        val cuts = shown.c.state.lockCut
        assertEquals(setOf(LockCutKind.SAVE, LockCutKind.MOVE, LockCutKind.PERSONAL_COPY, LockCutKind.FILE), cuts.map { it.kind }.toSet())
        val names = (cuts.flatMap { listOf(it.name, it.target) } + listOf("Bank of Springfield", "passport.pdf", id, r.shared, r.personal, r.userId))
            .filter { it.isNotEmpty() }.toSet()
        assertTrue(names.size >= 6, "$names")
        val text = assertNotNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
        for (n in names) assertFalse(text.contains(n), "\"$n\" at rest: $text")
        val words = Regex("\"([^\"]*)\"").findAll(text).map { it.groupValues[1] }.toSet()
        assertTrue((words - setOf("saves", "importKept", "importLost", "cuts") - LockCutKind.entries.map { it.name }.toSet()).isEmpty(), text)
        assertTrue(text.replace(Regex("\"[^\"]*\""), "").all { it in "{}[],:0123456789" }, text)
        val held = assertNotNull(UnsavedAtLock.decode(text.encodeToByteArray()))
        assertEquals(1, held.saves)
    }

    // ---- attack 6 ----

    @Test
    fun theRecordHoldsWhatIsNotedBeforeTheCallReturns() = bounded {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.save("Bank", "item-1")
        assertEquals(1, UnsavedAtLock.decode(store.bytes!!)!!.saves)
        h.import(200, 51)
        UnsavedAtLock.decode(store.bytes!!)!!.let {
            assertEquals(200, it.importKept)
            assertEquals(51, it.importLost)
        }
        h.cut(LockCutKind.VAULT_COPY, "Team", "Personal", 3, 5)
        assertEquals(listOf(Triple(LockCutKind.VAULT_COPY, 3, 5)), UnsavedAtLock.decode(store.bytes!!)!!.cuts)

        // Through the content: the save's call returns with it at rest.
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val o = open(Process(r, disk), r.engine)
        lock(o)
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Locker"), null))
        assertEquals(1, record(disk, r)!!.saves)
    }

    @Test
    fun anImportALockStopped_isKeptAtRestBeforeItsCallReturns_andToldByANewProcess() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val o = open(Process(r, disk), r.engine)
        val rows = (1..251).joinToString("") { "Site $it,https://s$it.test,user$it,pw$it,\n" }
        assertEquals(ActionResult.Ok, o.c.importCsv("name,url,username,password,note\n$rows".encodeToByteArray()))
        val pushEntered = CompletableDeferred<Unit>()
        val pushRelease = CompletableDeferred<Unit>()
        r.server.pushEntered = pushEntered
        r.server.pushRelease = pushRelease
        var answer: ActionResult? = null
        val import = launch { answer = o.c.confirmImport() }
        pushEntered.await()
        lock(o)
        pushRelease.complete(Unit)
        import.join()
        assertEquals(ActionResult.NotDone(null), answer)
        record(disk, r)!!.let {
            assertEquals(200, it.importKept)
            assertEquals(51, it.importLost)
        }
        val next = open(Process(r, disk))
        assertEquals(ContentCopy.unsavedAtLock(emptyList(), 200, 51), next.c.state.notice, "an import's line is true without a name")
    }

    // ---- attack 7 ----

    @Test
    fun aRecordThatCannotBeRead_throwsNothing_andHoldsNothing() = bounded {
        for (bytes in listOf("{not json", "{\"saves\":-1,\"importKept\":0,\"importLost\":0,\"cuts\":[]}", "{\"saves\":1,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"NO_SUCH\",0,0]]}", "[]", "")) {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            disk.record(ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId) + ContentStores.UNSAVED).write(bytes.encodeToByteArray())
            val o = open(Process(r, disk))
            assertNull(o.c.state.notice, bytes)
            assertEquals(ActionResult.Ok, o.c.saveLogin(null, login("Works"), null), "the opening works")
        }
        // A store whose reading throws.
        val r = ItemRig(DurableCache())
        val disk = Disk()
        disk.records[ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId) + ContentStores.UNSAVED] = object : FillSnapshotStore {
            override fun write(bytes: ByteArray) = false
            override fun read(): ByteArray? = error("unreadable")
            override fun delete() = error("unreadable")
        }
        val p = Process(r, disk)
        val o = open(p)
        assertNull(o.c.state.notice)
        lock(o)
        assertEquals(ActionResult.NotDone(null), o.c.saveLogin(null, login("Still told"), null), "a note whose write fails throws nothing")
        val next = open(p)
        assertEquals(ContentCopy.unsavedAtLock(listOf("Still told"), 0, 0), next.c.state.notice, "the holder in memory still tells it")
        next.c.noticeShown(next.c.state.noticeToken!!)
    }

    // ---- attack 8 ----

    @Test
    fun anotherAccountAtTheSameServer_andTheSameAccountAtAnotherServer_neverSeeIt() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        twoSavesAndADelete(Process(r, disk))
        val p = Process(r, disk)
        assertNull(p.stores.keeping(unlock(r, OTHER_USER), ORIGIN, true).unsaved.taken(), "another account at the same server")
        assertNull(p.stores.keeping(unlock(r), OTHER_ORIGIN, true).unsaved.taken(), "the same account at another server")
        val elsewhere = EngineVaultContent(r.restarted(), r.crypto, TestHost(r, OTHER_ORIGIN), p.stores.keeping(unlock(r), OTHER_ORIGIN, true))
        assertNull(elsewhere.state.notice)
        assertNotNull(p.stores.keeping(unlock(r), ORIGIN, true).unsaved.taken(), "its own account at its own server")
    }

    // ---- drop and carry treat it as they treat the holder ----

    @Test
    fun aDropTakesTheRecord_andACarryMovesIt() = bounded {
        run {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            twoSavesAndADelete(Process(r, disk))
            // Dropped by a process that never opened the account, for a forgotten server (a sign-out keeps it).
            Process(r, disk).stores.drop(ORIGIN, r.userId, CopyDeletion.FORGOT_SERVER)
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
            assertNull(open(Process(r, disk)).c.state.notice)
        }
        run {
            val r = ItemRig(DurableCache())
            val disk = Disk()
            twoSavesAndADelete(Process(r, disk))
            val p = Process(r, disk)
            assertTrue(p.stores.carry(ORIGIN, OTHER_ORIGIN, r.userId))
            assertNull(disk.unsaved(r.crypto, ORIGIN, r.userId))
            assertNotNull(disk.unsaved(r.crypto, OTHER_ORIGIN, r.userId))
            val held = Process(r, disk).stores.keeping(unlock(r), OTHER_ORIGIN, true).unsaved.taken()
            assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 2), Triple(LockCutKind.ITEM_DELETE, 0, 0)), held!!.cuts.map { Triple(it.kind, it.done, it.total) })
        }
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_ORIGIN = "https://other.example.com"
        const val OTHER_USER = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    }
}
