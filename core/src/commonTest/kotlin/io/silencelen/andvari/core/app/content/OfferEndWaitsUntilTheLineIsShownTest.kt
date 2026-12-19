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
 * The weak-password offer's end, settled while the content is open, in the same sync as a line of another kind (a kept
 * save given up; the queue's records line).
 *
 * The app counts a notice as seen only once its screens drew it long enough, and says so through
 * [VaultContent.noticeShown]. Published is not enough: a line replaced moments after it went out is never drawn that
 * long. So no published state tells the offer's end before the line's notice is reported shown, unless the first state
 * that tells the end carries the line's text too, so that both are read under one token. Once the line is reported
 * shown, the end is told by exactly one token, and never twice. If the content closes before the line is reported
 * shown, the end is told once at the next opening.
 *
 * Every scene stands on [Bed]: [EditorDraftBed]'s account over the real item engine and the real content, the app's own
 * stores over a [Disk], and this device's engine talking to the rig's fake server through [LateAnswerWire]. Every state
 * the content publishes is collected, in order.
 */
class OfferEndWaitsUntilTheLineIsShownTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(120_000) { block() } }

    /**
     * PROVES: a kept save given up and a lost answer's settle in ONE sync: no published state tells the offer's end before
     * the given-up line's notice is reported shown (unless the first one that tells it carries the line too); then the
     * end is told once.
     */
    @Test
    fun aKeptSaveGivenUpAndAnOfferSettledInOneSync_noStateTellsTheEndBeforeTheLineIsShown_thenTheEndIsToldOnce() = scene {
        val b = Bed(durable = true)
        val login = b.serveLogin()
        val givenUp = aKeptSaveJudgedAtTheNextSync(b)
        loseTheAnswer(b, login)
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the one sync")
        b.c.dismissError()
        val shown = b.states.drop(from)

        val lineAt = shown.indexOfFirst { it.carries(givenUp) }
        assertTrue(lineAt >= 0, "the given-up line is in a published state: ${notices(shown)}")
        val endAt = shown.indexOfFirst { it.tellsAnEnd() }
        assertTrue(endAt < 0 || shown[endAt].carries(givenUp), "no published state tells the offer's end before the given-up line's notice is reported shown, unless that state carries the line too: line $lineAt, end $endAt: ${notices(shown)}")
        thenToldOnceAfterTheLineIsShown(b, from, givenUp)
    }

    /**
     * PROVES: the queue's records line (a caught login removed for its age) and a lost answer's settle in ONE sync: no
     * published state tells the offer's end before the records line's notice is reported shown (unless the first one that
     * tells it carries the line too); then the end is told once.
     */
    @Test
    fun theQueuesRecordsLineAndAnOfferSettledInOneSync_noStateTellsTheEndBeforeTheLineIsShown_thenTheEndIsToldOnce() = scene {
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

        // The records line's text: as its own notice says it, or, when no state carries it alone, as the queue words it.
        val line = shown.firstOrNull { it.noticeKind == ContentNoticeKind.RECORDS }?.notice ?: ContentSaves.removedLines(unread = 0, old = 1)
        val lineAt = shown.indexOfFirst { it.carries(line) }
        assertTrue(lineAt >= 0, "the queue's records line is in a published state: ${notices(shown)}")
        val endAt = shown.indexOfFirst { it.tellsAnEnd() }
        assertTrue(endAt < 0 || shown[endAt].carries(line), "no published state tells the offer's end before the records line's notice is reported shown, unless that state carries the line too: line $lineAt, end $endAt: ${notices(shown)}")
        thenToldOnceAfterTheLineIsShown(b, from, line)
    }

    /**
     * PROVES: a kept save given up and a lost answer's settle in ONE sync, and the content closes before any notice of it
     * is reported shown: at the next opening the given-up line is told again first, and the offer's end waits for its
     * report; then the end is told once, and never twice.
     */
    @Test
    fun aKeptSaveGivenUpAndAnOfferSettledInOneSync_theContentClosesBeforeTheLineIsShown_theEndIsToldOnceAtTheNextOpening() = scene {
        val b = Bed(durable = true)
        val login = b.serveLogin()
        val givenUp = aKeptSaveJudgedAtTheNextSync(b)
        loseTheAnswer(b, login)
        val from = b.states.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the one sync")
        b.c.dismissError()
        val shown = b.states.drop(from)
        assertTrue(shown.any { it.carries(givenUp) }, "bed: the given-up line is in a published state: ${notices(shown)}")

        // The content closes before any notice of this opening is reported shown.
        b.lock()
        val next = b.states.size
        b.unlockAt(ORIGIN)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync at the next opening")
        b.c.dismissError()
        val opened = b.states.drop(next)
        assertTrue(opened.any { it.carries(givenUp) }, "at the next opening the given-up line, never shown, is told again: ${notices(opened)}")
        assertEquals(emptyList(), tellings(opened, ENDS), "no state tells the offer's end before that line is reported shown: ${notices(opened)}")
        thenToldOnceAfterTheLineIsShown(b, next, givenUp)
    }

    /**
     * The app reports shown the last notice before the report that carried [line] (the line's own, or one that carries it
     * beside the end), and one more build runs: the offer's end is told, by exactly one token, over the states from
     * [from]. The app reports that notice shown and the next sync runs: no other token tells it.
     */
    private suspend fun thenToldOnceAfterTheLineIsShown(b: Bed, from: Int, line: String) {
        val shown = b.states.drop(from)
        val lineToken = assertNotNull(shown.last { it.carries(line) }.noticeToken, "bed: the line's notice has a token: ${notices(shown)}")
        b.c.noticeShown(lineToken)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: one more build")
        b.c.dismissError()
        val built = b.states.drop(from)
        val told = tellings(built, ENDS)
        assertEquals(1, told.size, "once the line is reported shown, the offer's end is told, by exactly one token: ${notices(built)}")
        b.c.noticeShown(told.single())
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the next sync")
        b.c.dismissError()
        val all = b.states.drop(from)
        assertEquals(told, tellings(all, ENDS), "the end is never told twice: ${notices(all)}")
    }

    /**
     * A save with a file is kept, its change is refused for good, and a second save with a file of the same item waits,
     * so the first is judged, and given up, at the sync where the second lands. The given-up line's text.
     */
    private suspend fun aKeptSaveJudgedAtTheNextSync(b: Bed): String {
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
        return givenUp
    }

    /** This state's notice carries [text]: alone, or beside other lines under the same token. */
    private fun ContentState.carries(text: String): Boolean = notice?.contains(text) == true

    /** This state's notice tells an end of the offer. */
    private fun ContentState.tellsAnEnd(): Boolean = lockCut.any { it.kind in ENDS }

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

        /**
         * The lock as the app interface runs it (EngineVault's lock road): the open editor noted, what the opening took to
         * say and was never reported shown given back, the content closed, the engine, the keys wiped.
         */
        fun lock() {
            c.editorAtLock()
            c.giveBackUnseen()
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
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        val ENDS = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN)
    }
}
