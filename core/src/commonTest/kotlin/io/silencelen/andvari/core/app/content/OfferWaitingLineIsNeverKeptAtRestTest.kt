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
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Meaning
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's waiting line is never kept at rest: said while the vault stays open, it lives in the
 * content's memory alone, so the record of what a lock overtook ([UnsavedAtLock], its record [ContentStores.UNSAVED])
 * never holds it. The scene stands on a bed of its own where the host's kept records are files of a [Disk], so the
 * record is read as it lies at rest.
 */
class OfferWaitingLineIsNeverKeptAtRestTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * PROVES: on a copy kept at rest, the waiting line said once at a lost answer while the vault is open is not in the
     * record at rest after the lock: that record, read and decoded as the content decodes it, holds no cut of the waiting
     * line's kind.
     *
     * This cannot be red on the base: the waiting line did not exist there, and no guard mutant is allowed. Two controls
     * carry the proof instead. The first binds the waiting line said once before the lock, so that its absence at rest is
     * not absence alone. The second binds the record read: as the lock comes, an editor of a second login stands open
     * with work typed and not saved, and the lock notes it in the record at rest as the cut (EDIT, 0, 1). So the record
     * read is the one the lock wrote, and it decodes. The record holds kinds and numbers only, never a name, so the setup
     * binds that editor to the second login before the lock: it is the only editor open in the scene.
     */
    @Test
    fun theWaitingLineSaidWhileTheVaultIsOpen_isNotInTheRecordAtRestAfterTheLock() = scene {
        val b = AtRestBed()
        val login = b.serveLogin()
        // Served before the wire is armed: a sync of it after that could settle the offer.
        val second = b.serveLogin(SECOND_NAME, SECOND_PASSWORD, SECOND_SITE)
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

        val waiting = OfferLateAnswerSeam.waitingTold(b.c.state, NAME)
        assertEquals(listOf(Meaning.WAITING), waiting.map { it.meaning }, "control: the waiting line is said once before the lock: $waiting")

        assertEquals(second, b.openEditorWithNoFile(second), "bed: the only editor open before the lock is the second login's")

        b.lock()

        val records = b.unsavedAtRest()
        val atRest = records.values.singleOrNull()?.let { UnsavedAtLock.decode(it) }
        val read = "records ${records.mapValues { it.value?.decodeToString() }}, cuts ${atRest?.cuts}"
        assertTrue(
            atRest != null && Triple(LockCutKind.EDIT, 0, 1) in atRest.cuts,
            "control: this record was written by the lock and decodes: it holds the open editor's cut (EDIT, 0, 1): $read",
        )
        assertEquals(emptyList(), atRest?.cuts.orEmpty().filter { it.first == LockCutKind.OFFER_WAITING }, "the record at rest holds the waiting line: $read")
    }

    /** App-private storage: one record, or one set of files, per name, made when first written. */
    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * [EditorDraftBed]'s bed with the host's kept records as files of [disk]: the copy is kept at rest and the policy
     * allows it. This device's engine talks to the rig's fake server through [wire] ([LateAnswerWire]), so the offer's
     * push can be held there and timed out.
     */
    private class AtRestBed {
        val r: ItemRig = ItemRig(DurableCache())

        /** What stands between this device's engine and the rig's fake server. */
        val wire = LateAnswerWire(r.server)
        private val disk = Disk()
        private val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
        private val account = unlock()
        private val engine: ItemEngine = ItemEngine(wire, r.source, r.gate, r.cache, r.userId, r.crypto, { r.now }).also { it.sendDevice = { DEVICE_ID } }
        val c: EngineVaultContent

        init {
            r.server.echo = true
            r.server.journal = true
            c = EngineVaultContent(engine, r.crypto, Host(), stores.keeping(account, ORIGIN, offlineCacheAllowed = true)).also { it.gate = TestOnlyOpenGate }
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

        /** One unlock of the account. */
        private fun unlock(): OpenedAccount {
            val seed = ByteArray(32) { 4 }
            val identity = r.crypto.boxKeypairFromSeed(seed)
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
            return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
        }

        /**
         * The lock as the app interface runs it: an open editor that holds work not saved is noted, the content closes, then
         * the item engine, then the account's keys are wiped.
         */
        fun lock() {
            c.editorAtLock()
            c.close()
            engine.close()
            account.wipe()
        }

        /** A login [name] the server holds and this device takes at a sync: [password], for [site]. Its id. */
        suspend fun serveLogin(name: String = NAME, password: String = OLD_PASSWORD, site: String = SITE): String {
            val id = r.id()
            val doc = ItemDoc(type = "login", name = name, login = LoginData(username = USERNAME, password = password, uris = listOf(site)))
            r.server.itemRows[id] = r.itemRow(id, r.personal, r.personalKey, doc, rev = ++r.server.rev)
            assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs")
            assertEquals(name, c.itemDetail(id)?.name, "bed: this device holds the login")
            return id
        }

        /**
         * The login [itemId]'s editor opened as the apps open it, its kept form then its file draft, with work typed and
         * not saved, and no file added. The item the editor opened on, as the content records it in the kept form.
         */
        fun openEditorWithNoFile(itemId: String): String? {
            val form = assertNotNull(c.keptLoginForm(itemId), "bed: the editor's kept form opens")
            c.openAttachmentDraft(itemId)
            c.editorUnsaved(true)
            val draft = assertNotNull(c.state.attachmentDraft, "bed: the editor's file draft is open")
            assertEquals(emptyList(), draft.added, "bed: the editor's draft adds no file")
            return form.openedItemId
        }

        /** The records of [disk] whose name ends in [ContentStores.UNSAVED], each as it is read now: read only, nothing written. */
        fun unsavedAtRest(): Map<String, ByteArray?> = disk.records.filterKeys { it.endsWith(ContentStores.UNSAVED) }.mapValues { it.value.read() }
    }

    private companion object {
        /** The second login: its editor is the one open as the lock comes. */
        const val SECOND_NAME = "Mail"
        const val SECOND_PASSWORD = "Mail-p2"
        const val SECOND_SITE = "https://mail.example.com"
    }
}
