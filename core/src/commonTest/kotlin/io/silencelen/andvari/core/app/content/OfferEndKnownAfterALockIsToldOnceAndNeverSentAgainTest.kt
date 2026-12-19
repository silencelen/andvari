package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ORIGIN
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.SITE
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferSaveEndSeam.End
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.FakeItemServer
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's save whose end becomes known at its call only after the device locked: its put never left
 * this device, the server refused its put for good, or the lock came before its put was sent. By then the lock has wiped
 * the keys, so the content can neither mark nor remove the save's sealed record at the call. Each such end is told
 * exactly once, as not saved, and the put is never sent after the lock.
 */
class OfferEndKnownAfterALockIsToldOnceAndNeverSentAgainTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * PROVES: an offer's put held at the server when the lock comes, answered after the lock as never having left this
     * device, ends not saved; the process then ends, and a new one opens the account over the same storage at rest. After
     * the unlock no sync sends the put, the end is told exactly once as not saved, and never as saved.
     *
     * RED TODAY: the end is known at the call with the keys wiped (ContentController.kt:1283), so the record of the send
     * can be neither removed nor marked (:1291-1292, ContentOfferSends.kt:117-135); it stays at rest, sent, with its put.
     * The new process holds no end in memory, and the settle of its first sync finds the record (ContentController.kt
     * :3402) and sends the put again under its change id (ContentSource.kt:274-283): the server takes it.
     *
     * GREEN: at the call, the end is marked at rest with no key (the change id and the end's kind only); the settle reads
     * the marks first and never sends a marked record; the next opening tells the marked end once, then removes the mark
     * and the record together once the keys are back.
     */
    @Test
    fun anOfferPutThatNeverLeftAfterALock_isNeverSentAfterAProcessEndAndTheUnlock_andIsToldNotSavedOnce() = scene {
        val b = StorageAtRestBed()
        val login = b.serveLogin()
        b.c.openHealth()
        b.c.checkLogin(login)
        assertFalse(b.offerRecordAtRest(), "bed: no record of an offer's send is at rest before the offer")

        val outcome = offerHeldAtItsPutWhileTheLockComes(b.r.server, b.c, login, b::lock) { b.r.server.noConnection = true }
        b.r.server.noConnection = false
        notABedFailure(outcome)
        val atTheLock = putsOf(b.r.server, login)
        assertEquals(emptyList(), atTheLock, "bed: the push answered that the put never left: the server recorded no put of the login")
        assertTrue(b.offerRecordAtRest(), "bed: the record of the offer's send is at rest when the process ends")

        b.endTheProcess()
        val t = unlockThenSync(b.r.server, b::unlockAgain) { b.c }

        val sentAfter = putsOf(b.r.server, login).drop(atTheLock.size)
        assertEquals(emptyList(), sentAfter, "the offer's put, which never left before the lock, was sent after the process end and the unlock; the tellings: $t")
        assertEquals(1, t.count(End.NOT_SAVED), "the offer's end is told other than once as not saved: $t")
        assertEquals(0, t.count(End.SAVED), "the offer's end is told as saved: $t")
    }

    /**
     * PROVES: an offer's put held at the server when the lock comes, and refused by the server for good after the lock,
     * is told exactly once as not saved, and is never sent again.
     *
     * RED TODAY: the refusal ends the save not saved at its call (ContentController.kt:1281, :1283), but with the keys
     * wiped the record of the send can be neither removed nor marked (:1291-1292); it stays, sent, with its put. The
     * settle of the first sync after the unlock (:3402) sends that put again under its change id (ContentSource.kt
     * :274-283); the server refuses it again, and its end is told a second time.
     *
     * GREEN: the refusal's end is marked at rest at the call; the settle never sends a marked record, and the next
     * opening tells the end once.
     */
    @Test
    fun anOfferPutRefusedForGoodAfterALock_isToldNotSavedOnce_andIsNeverSentAgain() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.c.openHealth()
        b.c.checkLogin(login)

        val outcome = offerHeldAtItsPutWhileTheLockComes(b.r.server, b.c, login, b::lock) {
            b.r.server.rejectIf = { m -> if (m.itemId == login) WireErrors.ITEM_TOO_LARGE else null }
        }
        notABedFailure(outcome)
        val refused = putsOf(b.r.server, login)
        assertEquals(1, refused.size, "bed: the server was sent the offer's put once, after the lock: it recorded $refused")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the server refused the put: the login keeps its password")

        val t = unlockThenSync(b.r.server, b::unlockAgain) { b.c }

        assertEquals(1, t.count(End.NOT_SAVED), "the refusal after the lock is told other than once as not saved: $t")
        assertEquals(emptyList(), putsOf(b.r.server, login).drop(refused.size), "the refused put ($refused) was sent again after the unlock; the tellings: $t")
    }

    /**
     * PROVES: an offer's save whose call has begun, and whose put waits behind a sync when the lock comes, ends at its call
     * as not saved: it is told exactly once, and nothing of it is ever sent.
     *
     * RED TODAY: the save's record is kept at its call, not sent (ContentController.kt:1270); its put waits for the
     * engine's sync (ItemEngine.kt:4011), and once that sync ends after the lock the closed engine stops the save before
     * any seal or send (:4013). The call ends not saved (ContentController.kt:1273-1274), but with the keys wiped the
     * record can be neither removed nor marked (:1291-1292). The settle of the first sync after the unlock (:3402) finds
     * that record and tells its end a second time.
     *
     * GREEN: the end is marked at rest at the call; the next opening tells it once and removes the mark and the record
     * together; the settle never tells a marked end.
     */
    @Test
    fun anOfferSaveLockedBeforeItsPutWasSent_isToldNotSavedOnce_andSendsNothing() = scene {
        val b = StorageAtRestBed()
        val login = b.serveLogin()
        b.c.openHealth()
        b.c.checkLogin(login)

        val calls = ArrayList<String>()
        val pullEntered = CompletableDeferred<Unit>()
        val pullRelease = CompletableDeferred<Unit>()
        b.r.server.hold = { route ->
            calls += route
            if (route == "pull" && pullEntered.complete(Unit)) pullRelease.await()
        }
        val sync = async { runCatching { b.c.syncQuietly() } }
        waitFor("a sync to reach the server") { pullEntered.await() }
        assertFalse(b.offerRecordAtRest(), "bed: no record of an offer's send is at rest before the offer")
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login) } }
        waitFor("the offer's call to keep its record") { while (!b.offerRecordAtRest() && !offer.isCompleted) yield() }
        if (offer.isCompleted) fail("bed: the offer's save ended while the sync held the engine: ${offer.await()}")
        assertEquals(emptyList(), calls.filter { it == "push" }, "bed: no put was handed to the server before the lock: the calls were $calls")
        b.lock()
        assertFalse(offer.isCompleted, "bed: the lock came while the offer's save waited to send its put")
        b.r.server.noConnection = true
        pullRelease.complete(Unit)
        waitFor("the held sync to end after the lock") { sync.await() }
        val outcome = waitFor("the offer's save to end after the lock") { offer.await() }
        b.r.server.hold = null
        b.r.server.noConnection = false
        notABedFailure(outcome)
        assertEquals(emptyList(), putsOf(b.r.server, login), "bed: the server recorded no put of the login")

        val t = unlockThenSync(b.r.server, b::unlockAgain) { b.c }

        assertEquals(1, t.count(End.NOT_SAVED), "the offer's end, locked before its put was sent, is told other than once as not saved: $t")
        assertEquals(emptyList(), putsOf(b.r.server, login), "a sync after the unlock sent a put of the login, which no send had reached the server with; the tellings: $t")
    }

    /**
     * The offer's save of [login] started through [c] and held at its put to the server; there the lock comes ([lock]),
     * then [answer] sets how the server answers the put, and the put goes on. Answers what the save answered, or threw.
     */
    private suspend fun CoroutineScope.offerHeldAtItsPutWhileTheLockComes(
        server: FakeItemServer,
        c: EngineVaultContent,
        login: String,
        lock: () -> Unit,
        answer: () -> Unit,
    ): Result<Pair<String, ActionResult>> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server.hold = { route -> if (route == "push" && entered.complete(Unit)) release.await() }
        val offer = async { runCatching { takeNewPasswordOffer(c, login) } }
        val reached = waitFor("the offer's put to reach the server") { select<Boolean> { entered.onAwait { true }; offer.onAwait { false } } }
        if (!reached) fail("bed: the offer's save ended before its put reached the server: ${offer.await()}")
        lock()
        assertFalse(offer.isCompleted, "bed: the lock came while the offer's put waited at the server")
        answer()
        release.complete(Unit)
        val outcome = waitFor("the offer's save to end after the lock") { offer.await() }
        server.hold = null
        return outcome
    }

    /** The offer's own steps ran: what its save answered, or threw, is the content's, never a failed step of the bed's. */
    private fun notABedFailure(outcome: Result<Pair<String, ActionResult>>) {
        val thrown = outcome.exceptionOrNull()
        if (thrown is AssertionError) fail("bed: a step of the offer itself failed: $thrown")
    }

    /**
     * The next unlock ([unlock]), then two syncs that reach the server, each through the content [c] gives then. At each
     * stage, once the content settles, the tellings of the offer's end it shows are read.
     */
    private suspend fun unlockThenSync(server: FakeItemServer, unlock: () -> Unit, c: () -> EngineVaultContent): Tellings {
        val t = Tellings()
        unlock()
        c().settled()
        t.read("the unlock", c().state)
        for (stage in listOf("the first sync", "the second sync")) {
            val pulls = server.syncs
            val answer = c().syncQuietly()
            assertTrue(server.syncs > pulls, "bed: $stage after the unlock reached the server: it answered $answer")
            c().settled()
            t.read(stage, c().state)
        }
        return t
    }

    /** The change ids of every put of [itemId] the server was sent, in order. */
    private fun putsOf(server: FakeItemServer, itemId: String): List<String> = server.pushes.flatten().filter { it.itemId == itemId }.map { it.mutationId }

    /** The tellings of the offer's end of the login [NAME] the content showed at each stage read, in order. */
    private class Tellings {
        private val byStage = LinkedHashMap<String, List<OfferSaveEndSeam.Told>>()

        fun read(stage: String, state: ContentState) {
            byStage[stage] = OfferSaveEndSeam.toldNamedOrNameless(state, NAME)
        }

        /** How many tellings of [end] were shown: a telling shown at several reads, under one key, counts once. */
        fun count(end: End): Int = byStage.values.flatten().filter { it.end == end }.map { it.key }.distinct().size

        override fun toString(): String = byStage.entries.joinToString(", ", "{", "}") { (stage, told) -> "$stage=${told.map { "${it.end} (${it.key})" }}" }
    }

    /** App-private storage that outlives the process: one record, or one set of files, per name, made when first written. */
    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * [EditorDraftBed]'s bed with storage at rest that outlives the process: the copy is kept at rest and the policy allows
     * it, and the host's kept records are files of [disk] instead of this process's memory. [endTheProcess] ends the
     * process: the content, its stores, the item engine and the opened account go; only [disk], the extensions' queue, the
     * rig's copy ([DurableCache]) and the server stay. This device's session holds one device id in every process.
     */
    private class StorageAtRestBed {
        val r: ItemRig = ItemRig(DurableCache())
        private val disk = Disk()
        private val queue = InMemorySaveQueue()
        private val deviceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
        private var stores = ContentStores(r.crypto, disk, queue)
        private var account = unlock()
        private var engine: ItemEngine = withTheSessionsDeviceId(r.engine)
        var c: EngineVaultContent

        init {
            r.server.echo = true
            r.server.journal = true
            c = content(engine)
        }

        private inner class Host : ContentHost {
            override fun wallMs(): Long = r.now
            override fun attachmentLimits() = AttachmentRules.limits(null, null)
            override fun origin(): String = ORIGIN
            override fun userId(): String = r.userId
            override fun accountId(): String = "0123456789abcdef0123456789abcdef"
            override fun backupKdfParams(): KdfParams? = null
            override fun offlineCacheAllowed(): Boolean = true
        }

        /** One unlock of the same account: the same keys, a new object. */
        private fun unlock(): OpenedAccount {
            val seed = ByteArray(32) { 4 }
            val identity = r.crypto.boxKeypairFromSeed(seed)
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
            return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
        }

        /** [e], sending under the device id this device's session holds on the server. */
        private fun withTheSessionsDeviceId(e: ItemEngine): ItemEngine = e.also { it.sendDevice = { deviceId } }

        private fun content(e: ItemEngine): EngineVaultContent =
            EngineVaultContent(e, r.crypto, Host(), stores.keeping(account, ORIGIN, offlineCacheAllowed = true)).also { it.gate = TestOnlyOpenGate }

        /**
         * The lock as the app interface runs it: an open editor that holds work not saved is noted, the content closes, then
         * the item engine of this unlock, then the account's keys are wiped.
         */
        fun lock() {
            c.editorAtLock()
            c.close()
            engine.close()
            account.wipe()
        }

        /** The process ends after the lock: nothing in its memory is kept, and the next process opens new stores over [disk]. */
        fun endTheProcess() {
            stores = ContentStores(r.crypto, disk, queue)
        }

        /** The next unlock: the account's keys again, and the engine started anew over the same copy and the current stores. */
        fun unlockAgain() {
            account = unlock()
            engine = withTheSessionsDeviceId(r.restarted())
            c = content(engine)
        }

        /** A login [NAME] the server holds and this device takes at a sync: [OLD_PASSWORD]. Its id. */
        suspend fun serveLogin(): String {
            val id = r.id()
            val doc = ItemDoc(type = "login", name = NAME, login = LoginData(username = USERNAME, password = OLD_PASSWORD, uris = listOf(SITE)))
            r.server.itemRows[id] = r.itemRow(id, r.personal, r.personalKey, doc, rev = ++r.server.rev)
            assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs")
            assertEquals(NAME, c.itemDetail(id)?.name, "bed: this device holds the login")
            return id
        }

        /** Whether [disk] holds a record of the offer's first sends that is not empty. */
        fun offerRecordAtRest(): Boolean = disk.records.any { (name, store) -> name.endsWith(ContentStores.OFFER_SENDS) && store.read() != null }
    }
}
