package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.DEVICE_ID
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ORIGIN
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.SITE
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's end, settled while the content is open, beside two other roads of the same account.
 *
 * A line said earlier in the same sync (a kept save given up; the queue's records line) is never replaced before it is
 * published: the line goes out in a state of its own, and the offer's end is told once afterwards, never lost and never
 * twice.
 *
 * A lost answer's record, then a followed move of the server ([ContentStores.carry]), then a sync at the new origin: the
 * end is told once, as unknown; nothing of the record is sent, and nothing of it stays under the old name. On disk the
 * scene ends with a sign-out at the new origin that leaves nothing of the offer under either prefix; held in memory, the
 * holder can go to rest after.
 *
 * Every scene stands on [Bed]: [EditorDraftBed]'s account over the real item engine and the real content, the app's own
 * stores over a [Disk], and this device's engine talking to the rig's fake server through [LateAnswerWire].
 */
class OfferEndToldOnceBesideASameSyncLineAndAcrossAMoveTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(120_000) { block() } }

    /**
     * PROVES: a kept save given up and a lost answer's settle in ONE sync: the given-up line is in a published state, and
     * the offer's end is told once, after it.
     */
    @Test
    fun aKeptSaveGivenUpAndAnOfferSettledInOneSync_theLineIsPublished_thenTheEndIsToldOnce() = scene {
        val b = Bed(durable = true)
        val login = b.serveLogin()
        // KeptRefusalAcrossLockTest's walk, steps 1 to 4, with no lock: a save with a file is kept, its change is refused
        // for good, and a second save with a file of the same item waits, so the first is judged at the sync where the
        // second lands.
        assertEquals(ActionResult.Ok, b.c.saveLogin(null, input("Passport"), null), "bed: Passport is saved")
        val id = b.c.state.items.single { it.name == "Passport" }.itemId
        b.c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, b.c.addAttachment("first.pdf", "one".encodeToByteArray()), "bed: the first file")
        b.r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, b.c.saveLogin(id, input("Passport"), null), "bed: the first save with a file is kept")
        b.r.server.refuseWith = null
        b.r.server.rejectItems[id] = "item_too_large"
        assertEquals(ActionResult.Ok, b.c.saveLogin(null, input("Bank"), null), "bed: a save of another item drains the queue")
        b.r.server.rejectItems.remove(id)
        b.c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, b.c.addAttachment("second.pdf", "two".encodeToByteArray()), "bed: the second file")
        b.r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, b.c.saveLogin(id, input("Passport"), null), "bed: the second save with a file is kept")
        b.r.server.refuseWith = null
        b.r.server.emptyResultsVaults += b.r.personal
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync whose push has no result for the second change")
        b.r.server.emptyResultsVaults.clear()
        val why = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        val givenUp = ContentCopy.keptSaveGivenUp("Passport", newItem = false, files = 1, why = why)
        assertTrue(b.states.none { it.notice == givenUp }, "bed: the first save is not judged while a change of its item waits")

        loseTheAnswer(b, login)
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the one sync")
        b.c.dismissError()
        val shown = b.states.drop(from)

        val lineAt = shown.indexOfFirst { it.notice == givenUp }
        assertTrue(lineAt >= 0, "the given-up line is in a published state: ${notices(shown)}")
        thenToldOnce(b, from, lineAt, ENDS)
    }

    /**
     * PROVES: the queue's records line (a caught login removed for its age) and a lost answer's settle in ONE sync: the
     * records line is in a published state, and the offer's end is told once, after it.
     */
    @Test
    fun theQueuesRecordsLineAndAnOfferSettledInOneSync_theLineIsPublished_thenTheEndIsToldOnce() = scene {
        val b = Bed(durable = true)
        val login = b.serveLogin()
        loseTheAnswer(b, login)
        // A login caught for this account now, 31 days old at the sync: the queue's read removes it and says so.
        val before = b.queue.map.keys.toSet()
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(b.queue, b.r.crypto, "https://shop.test/login", "ana", "pw-ana", b.r.now, "safari"), "bed: a login is caught")
        val caught = (b.queue.map.keys - before).single()
        b.r.now += 31 * DAY
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the one sync")
        b.c.dismissError()
        assertFalse(caught in b.queue.map, "control: the caught login of 31 days left the queue at this sync")
        val shown = b.states.drop(from)

        val lineAt = shown.indexOfFirst { it.noticeKind == ContentNoticeKind.RECORDS }
        assertTrue(lineAt >= 0, "the queue's records line is in a published state: ${notices(shown)}")
        thenToldOnce(b, from, lineAt, ENDS)
    }

    /**
     * PROVES: on a copy kept at rest, a lost answer, a followed move and a sync at the new origin: the end is told once,
     * as unknown; nothing is sent; nothing of the record stays under the old name; and after a sign-out at the new origin
     * nothing of the offer stays under either prefix.
     */
    @Test
    fun aLostAnswerThenAFollowedMove_onDisk_theEndIsToldOnceAsUnknown_andNothingStaysUnderEitherName() = scene {
        val b = Bed(durable = true)
        val login = b.serveLogin()
        loseTheAnswer(b, login)
        val old = b.offerNames()
        assertTrue(old.isNotEmpty(), "bed: the lost answer's record lies at rest under the old name: ${b.disk.holds()}")
        b.lock()
        assertTrue(b.stores.carry(ORIGIN, MOVED, b.r.userId), "bed: the followed move is carried")
        b.unlockAt(MOVED)
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync at the new origin")
        b.c.dismissError()
        val shown = b.states.drop(from)

        assertEquals(1, tellings(shown, UNKNOWN).size, "the end is told once, as unknown: ${notices(shown)}")
        assertEquals(emptyList(), tellings(shown, ENDS - UNKNOWN), "no other end is told: ${notices(shown)}")
        thenToldOnce(b, from, -1, UNKNOWN)
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "nothing is sent: the server keeps the old password")
        assertEquals(emptyList(), old.filter { b.disk.records[it]?.bytes != null }, "nothing stays under the old name: ${b.disk.holds()}")

        b.lock()
        b.stores.drop(MOVED, b.r.userId, CopyDeletion.SIGNED_OUT)
        assertEquals(emptyList(), b.offerNames(), "after a sign-out at the new origin nothing of the offer stays under either prefix: ${b.disk.holds()}")
    }

    /**
     * PROVES: with the account's records held in memory, a lost answer, a followed move and a sync at the new origin: the
     * end is told once, as unknown; nothing is sent; and the holder goes to rest once the copy may be kept.
     */
    @Test
    fun aLostAnswerThenAFollowedMove_heldInMemory_theEndIsToldOnceAsUnknown_andTheHolderGoesToRest() = scene {
        val b = Bed(durable = false)
        val login = b.serveLogin()
        loseTheAnswer(b, login)
        assertTrue(b.stores.inMemory(ORIGIN, b.r.userId), "bed: the account's records are held in memory")
        assertEquals(emptyList(), b.offerNames(), "bed: nothing of the offer lies at rest: ${b.disk.holds()}")
        b.lock()
        assertTrue(b.stores.carry(ORIGIN, MOVED, b.r.userId), "bed: the followed move is carried")
        assertTrue(b.stores.inMemory(MOVED, b.r.userId) && !b.stores.inMemory(ORIGIN, b.r.userId), "bed: the holder moved whole")
        b.unlockAt(MOVED)
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync at the new origin")
        b.c.dismissError()
        val shown = b.states.drop(from)

        assertEquals(1, tellings(shown, UNKNOWN).size, "the end is told once, as unknown: ${notices(shown)}")
        assertEquals(emptyList(), tellings(shown, ENDS - UNKNOWN), "no other end is told: ${notices(shown)}")
        thenToldOnce(b, from, -1, UNKNOWN)
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "nothing is sent: the server keeps the old password")

        b.lock()
        b.stores.keeping(b.unlock(), MOVED, offlineCacheAllowed = true)
        assertFalse(b.stores.inMemory(MOVED, b.r.userId), "the holder goes to rest once the copy may be kept: ${b.disk.holds()}")
    }

    /**
     * The offer's end of [kinds] waits for the line at [lineAt] (an index into the states from [from]; -1 for none): no
     * state tells it until the app reports the notice carrying that line shown. Then it is told once, after the line:
     * one notice token carries it. The app reports that notice shown, the next sync runs, and no other token carries it.
     */
    private suspend fun thenToldOnce(b: Bed, from: Int, lineAt: Int, kinds: Set<LockCutKind>) {
        if (lineAt >= 0) {
            val before = b.states.drop(from)
            assertEquals(emptyList(), tellings(before, kinds), "no state tells the end before the line is reported shown: ${notices(before)}")
            val line = checkNotNull(before[lineAt].notice) { "bed: the line's state has a notice" }
            val standing = before.last()
            assertTrue(standing.notice?.contains(line) == true, "bed: the standing notice carries the line: ${notices(before)}")
            b.c.noticeShown(checkNotNull(standing.noticeToken) { "bed: the line's notice has a token" })
        }
        val shown = b.states.drop(from)
        val told = tellings(shown, kinds)
        assertEquals(1, told.size, "the offer's end is told once: ${notices(shown)}")
        val endAt = shown.indexOfFirst { s -> s.lockCut.any { it.kind in kinds } }
        assertTrue(endAt > lineAt, "the end is told after the line went out: line $lineAt, end $endAt: ${notices(shown)}")
        b.c.noticeShown(told.single())
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the next sync")
        b.c.dismissError()
        val all = b.states.drop(from)
        assertEquals(told, tellings(all, kinds), "the end is never told twice: ${notices(all)}")
    }

    /** The distinct notice tokens of the states whose notice carries a cut of [kinds]. */
    private fun tellings(states: List<ContentState>, kinds: Set<LockCutKind>): List<Long> =
        states.filter { s -> s.lockCut.any { it.kind in kinds } }.mapNotNull { it.noticeToken }.distinct()

    private fun notices(states: List<ContentState>): List<String> =
        states.map { s -> "${s.noticeKind}/${s.noticeToken}/${s.lockCut.map { it.kind }}/${s.notice}" }.distinct()

    private fun input(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /**
     * The weak-password offer of [login] is taken, and its push is held at the wire and timed out: the save answers
     * NotDone with no message, and its record stays for the settle.
     */
    private suspend fun CoroutineScope.loseTheAnswer(b: Bed, login: String) {
        b.c.openHealth()
        b.c.checkLogin(login)
        b.wire.arm(login)
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login).second } }
        val held = waitFor("the offer's push to be held at the wire") { select<Boolean> { b.wire.held.onAwait { true }; offer.onAwait { false } } }
        if (!held) fail("bed: the offer's save ended before its push was held at the wire: ${offer.await()}")
        b.wire.timeOut()
        val answer = waitFor("the offer's save to end after its timeout") { offer.await() }.getOrElse { fail("bed: the offer threw: $it") }
        assertTrue(b.wire.timedOut, "bed: the client of the held push got its timeout; the save answered $answer")
        assertEquals(ActionResult.NotDone(null), answer, "bed: the save whose answer was lost answers NotDone with no message")
        b.c.settled()
    }

    /** App-private storage: one record, or one set of files, per name, made when first written. */
    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
        fun holds(): List<String> = records.filterValues { it.bytes != null }.keys.sorted() + blobSets.filterValues { it.ids().isNotEmpty() }.keys.sorted()
    }

    /**
     * [EditorDraftBed]'s account on this device with the real item engine under the real content, the app's own stores
     * over [disk] and [queue], and this device's engine talking to the rig's fake server through [wire]. [durable]: the
     * copy is kept at rest and the policy allows it; otherwise the policy forbids it and the host keeps the account's
     * records in its memory. Every state the contents publish is kept in [states], in order.
     */
    private class Bed(val durable: Boolean) {
        val r: ItemRig = if (durable) ItemRig(DurableCache()) else ItemRig()
        val wire = LateAnswerWire(r.server)
        val disk = Disk()
        val queue = InMemorySaveQueue()
        val stores = ContentStores(r.crypto, disk, queue)
        val states = ArrayList<ContentState>()
        private var account = unlock()
        private var engine: ItemEngine = engineOverTheWire()
        var c: EngineVaultContent

        init {
            r.server.echo = true
            r.server.journal = true
            c = content(ORIGIN)
        }

        private inner class Host(val at: String) : ContentHost {
            override fun wallMs(): Long = r.now
            override fun attachmentLimits() = AttachmentRules.limits(null, null)
            override fun origin(): String = at
            override fun userId(): String = r.userId
            override fun accountId(): String = "0123456789abcdef0123456789abcdef"
            override fun backupKdfParams(): KdfParams? = null
            override fun offlineCacheAllowed(): Boolean = durable
        }

        /** One unlock of the same account: the same keys, a new object. */
        fun unlock(): OpenedAccount {
            val seed = ByteArray(32) { 4 }
            val identity = r.crypto.boxKeypairFromSeed(seed)
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
            return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
        }

        private fun engineOverTheWire(): ItemEngine =
            ItemEngine(wire, r.source, r.gate, r.cache, r.userId, r.crypto, { r.now }).also { it.sendDevice = { DEVICE_ID } }

        private fun content(at: String): EngineVaultContent =
            EngineVaultContent(engine, r.crypto, Host(at), stores.keeping(account, at, offlineCacheAllowed = durable)).also {
                it.gate = TestOnlyOpenGate
                it.observe { s -> states += s }
            }

        /** The lock as the app interface runs it: the open editor noted, the content closed, the engine, the keys wiped. */
        fun lock() {
            c.editorAtLock()
            c.close()
            engine.close()
            account.wipe()
        }

        /** The next unlock, with the host at [at]: the account's keys again, a new engine over the same copy and stores. */
        fun unlockAt(at: String) {
            account = unlock()
            engine = engineOverTheWire()
            c = content(at)
        }

        /** A login named [NAME] the server holds and this device takes at a sync: [OLD_PASSWORD]. Its id. */
        suspend fun serveLogin(): String {
            val id = r.id()
            val doc = ItemDoc(type = "login", name = NAME, login = LoginData(username = USERNAME, password = OLD_PASSWORD, uris = listOf(SITE)))
            r.server.itemRows[id] = r.itemRow(id, r.personal, r.personalKey, doc, rev = ++r.server.rev)
            assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs")
            assertEquals(NAME, c.itemDetail(id)?.name, "bed: this device holds the login")
            return id
        }

        /** The login as the server holds it now. */
        fun serverDoc(itemId: String): ItemDoc {
            val row = assertNotNull(r.server.itemRows[itemId], "the server holds the login")
            return r.codec.open(r.personalKey, row)
        }

        /** The names on [disk] of the offer's send records and their marks that hold something, under any prefix. */
        fun offerNames(): List<String> =
            disk.records.filter { (name, rec) -> rec.bytes != null && (name.endsWith(ContentStores.OFFER_SENDS) || name.endsWith(ContentStores.OFFER_MARKS)) }.keys.sorted()
    }

    private companion object {
        const val MOVED = "https://moved.example.com"
        const val DAY = 24L * 60 * 60 * 1000
        val ENDS = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN)
        val UNKNOWN = setOf(LockCutKind.OFFER_UNKNOWN)
    }
}
