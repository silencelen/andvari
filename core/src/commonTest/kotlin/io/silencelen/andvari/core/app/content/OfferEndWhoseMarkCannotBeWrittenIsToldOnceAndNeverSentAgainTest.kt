package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.DEVICE_ID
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
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's save whose end becomes known at its call only after the device locked, when the record of
 * its send can be neither removed (the lock wiped the keys) nor marked ended (the write of the marks fails, as on a full
 * disk). The process goes on: the next unlock opens the same stores. The end is told exactly once, and nothing of the
 * put is sent, and nothing more is told, after it.
 */
class OfferEndWhoseMarkCannotBeWrittenIsToldOnceAndNeverSentAgainTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * PROVES: an offer's put held at the server when the lock comes, answered after the lock as never having left this
     * device, ends not saved at its call; the record of its send can be neither removed nor marked, since the marks'
     * write fails. After the next unlock in the same process, and two syncs that reach the server, the end is told
     * exactly once, as not saved, and no put of the login is sent.
     *
     * RED TODAY: the end is told at the call (ContentController.kt:1327), but offerEnded drops mark()'s answer (:1326,
     * ContentOfferSends.kt:192), so the record stays at rest, SENT and unmarked, and nothing in the process holds the
     * end. The settle of the first sync after the unlock reads no mark (ContentController.kt:3440), finds the record
     * (:3441) and sends its put again under its change id (:3482): the server takes the put told not saved, and saved is
     * told after it.
     *
     * GREEN: where the record can be neither removed nor marked, the change id goes into the account's in-process set of
     * ended sends; the settle reads it with the marks, and sends and tells nothing of it.
     */
    @Test
    fun anOfferEndKnownAfterALock_whoseMarkCannotBeWritten_isToldOnce_andNothingIsSentOrToldAfterIt() = scene {
        val b = MarksRefusedBed()
        val login = b.serveLogin()
        b.c.openHealth()
        b.c.checkLogin(login)
        assertFalse(b.offerRecordAtRest(), "bed: no record of an offer's send is at rest before the offer")

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route -> if (route == "push" && entered.complete(Unit)) release.await() }
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login) } }
        val reached = waitFor("the offer's put to reach the server") { select<Boolean> { entered.onAwait { true }; offer.onAwait { false } } }
        if (!reached) fail("bed: the offer's save ended before its put reached the server: ${offer.await()}")
        b.lock()
        assertFalse(offer.isCompleted, "bed: the lock came while the offer's put waited at the server")
        b.r.server.noConnection = true
        release.complete(Unit)
        val outcome = waitFor("the offer's save to end after the lock") { offer.await() }
        b.r.server.hold = null
        b.r.server.noConnection = false
        val thrown = outcome.exceptionOrNull()
        if (thrown is AssertionError) fail("bed: a step of the offer itself failed: $thrown")
        assertEquals(emptyList(), putsOf(b.r.server, login), "bed: the push answered that the put never left: the server recorded no put of the login")
        assertTrue(b.marks.tried > 0, "bed: the offer's end was to be marked after the lock ($outcome)")
        assertNull(b.marks.read(), "bed: the marks' write failed: no mark is held")
        assertTrue(b.offerRecordAtRest(), "bed: the record of the offer's send stays at rest, neither removed nor marked")

        val t = Tellings()
        b.unlockAgain()
        b.c.settled()
        t.read("the unlock", b.c.state)
        for (stage in listOf("the first sync", "the second sync")) {
            val pulls = b.r.server.syncs
            val answer = b.c.syncQuietly()
            assertTrue(b.r.server.syncs > pulls, "bed: $stage after the unlock reached the server: it answered $answer")
            b.c.settled()
            t.read(stage, b.c.state)
        }
        val sentAfter = putsOf(b.r.server, login)

        assertEquals(
            listOf(End.NOT_SAVED) to emptyList<String>(),
            t.ends() to sentAfter,
            "the offer's end, whose mark could not be written after the lock, is told once as not saved, and no put of the login is sent after it (the ends told, then the change ids sent); the tellings: $t",
        )
    }

    /** The change ids of every put of [itemId] the server was sent, in order. */
    private fun putsOf(server: FakeItemServer, itemId: String): List<String> = server.pushes.flatten().filter { it.itemId == itemId }.map { it.mutationId }

    /** The tellings of the offer's end of the login [NAME] the content showed at each stage read, in order. */
    private class Tellings {
        private val byStage = LinkedHashMap<String, List<OfferSaveEndSeam.Told>>()

        fun read(stage: String, state: ContentState) {
            byStage[stage] = OfferSaveEndSeam.toldNamedOrNameless(state, NAME)
        }

        /** The ends told, in order: a telling shown at several reads, under one key, counts once. */
        fun ends(): List<End> = byStage.values.flatten().distinctBy { it.key }.map { it.end }

        override fun toString(): String = byStage.entries.joinToString(", ", "{", "}") { (stage, told) -> "$stage=${told.map { "${it.end} (${it.key})" }}" }
    }

    /** The record of the marks, whose every write fails and changes nothing ([InMemoryFillSnapshots.refuse]). */
    private class RefusedMarks(private val inner: InMemoryFillSnapshots = InMemoryFillSnapshots().also { it.refuse = true }) : FillSnapshotStore by inner {
        /** The writes asked of it. */
        var tried = 0
            private set

        override fun write(bytes: ByteArray): Boolean = inner.write(bytes).also { tried++ }
    }

    /** App-private storage: one record, or one set of files, per name, made when first written; the marks' record is [marks]. */
    private class Disk(val marks: RefusedMarks) : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore =
            if (name.endsWith(ContentStores.OFFER_MARKS)) marks else records.getOrPut(name) { InMemoryFillSnapshots() }

        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * [EditorDraftBed]'s bed with the host's kept records as files of [disk]: the copy is kept at rest and the policy
     * allows it. Every write of the offer's marks fails ([marks]). The process does not end: each unlock opens the same
     * stores over the same [disk].
     */
    private class MarksRefusedBed {
        val r: ItemRig = ItemRig(DurableCache())
        val marks = RefusedMarks()
        private val disk = Disk(marks)
        private val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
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
        private fun withTheSessionsDeviceId(e: ItemEngine): ItemEngine = e.also { it.sendDevice = { DEVICE_ID } }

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

        /** The next unlock in the same process: the account's keys again, the engine started anew, the same stores. */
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
