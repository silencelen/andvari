package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.app.fromOffer
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The bed of this set (no placeholder): one account on this device, the real item engine under the real content
 * ([EngineVaultContent]), over a fake server that takes every put it is sent ([ItemRig]). The host's stores are the
 * app's own ([ContentStores]): what the content keeps across a lock (saves with new files, what a lock cut short) lives
 * there, so the next unlock's content finds it.
 *
 * [durable]: the copy is kept at rest (a durable queue: a put the server does not answer waits in it), and the policy
 * allows it. Otherwise the copy dies with the session and the policy forbids keeping data on this device: a put the
 * server does not answer fails and leaves the queue, while the host keeps the content's records in its memory.
 */
internal class EditorDraftBed(val durable: Boolean) {
    val r: ItemRig = if (durable) ItemRig(DurableCache()) else ItemRig()
    private val stores = ContentStores(r.crypto, null, InMemorySaveQueue())
    private var account = unlock()
    var c: EngineVaultContent

    init {
        r.server.echo = true
        r.server.journal = true
        c = content(r.engine)
    }

    private inner class Host : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = durable
    }

    /** One unlock of the same account: the same keys, a new object. */
    private fun unlock(): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private fun content(engine: ItemEngine): EngineVaultContent =
        EngineVaultContent(engine.also { it.sendDevice = { DEVICE_ID } }, r.crypto, Host(), stores.keeping(account, ORIGIN, offlineCacheAllowed = durable)).also { it.gate = TestOnlyOpenGate }

    /**
     * The lock as the app interface runs it: an open editor that holds work not saved is noted, the content closes, then
     * the item engine, then the account's keys are wiped.
     */
    fun lock() {
        c.editorAtLock()
        c.close()
        r.engine.close()
        account.wipe()
    }

    /** The next unlock: the account's keys again, and the engine started anew over the same copy and the same stores. */
    fun unlockAgain() {
        account = unlock()
        c = content(r.restarted())
    }

    /**
     * A login [NAME] the server holds and this device takes at a sync: [OLD_PASSWORD], with [passkey] where given and,
     * with [storedFile], one stored file [STORED]. Its id.
     */
    suspend fun serveLogin(passkey: PasskeyRecord? = null, storedFile: Boolean = false): String {
        val id = r.id()
        val files = if (storedFile) listOf(AttachmentRef(r.id(), STORED, 6, Bytes.toB64(r.crypto.randomBytes(32)))) else emptyList()
        val doc = ItemDoc(
            type = "login", name = NAME,
            login = LoginData(username = USERNAME, password = OLD_PASSWORD, uris = listOf(SITE), passkey = passkey),
            attachments = files,
        )
        r.server.itemRows[id] = r.itemRow(id, r.personal, r.personalKey, doc, rev = ++r.server.rev)
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs")
        assertEquals(NAME, c.itemDetail(id)?.name, "bed: this device holds the login")
        return id
    }

    /**
     * The login's editor opens as the Android and desktop editors open it: its kept form, then its file draft. A file
     * [ADDED] is added; with [removeStored], the stored file [STORED] is taken off; the editor reports work not saved.
     * Answers the kept form the editor opened with.
     */
    suspend fun openEditor(itemId: String, removeStored: Boolean = false): LoginInput {
        val form = assertNotNull(c.keptLoginForm(itemId), "bed: the editor's kept form opens")
        c.openAttachmentDraft(itemId)
        assertEquals(ActionResult.Ok, c.addAttachment(ADDED, "added here".encodeToByteArray()), "bed: the editor adds a file")
        if (removeStored) {
            val stored = assertNotNull(c.state.attachmentDraft?.kept?.singleOrNull { it.name == STORED }, "bed: the editor lists the stored file")
            c.removeAttachment(stored.id)
        }
        c.editorUnsaved(true)
        assertEquals(listOf(ADDED), draftAdded(), "bed: the editor's draft holds the added file")
        if (removeStored) assertTrue(draftKept().none { it == STORED }, "bed: the editor's draft has the stored file taken off")
        return form
    }

    /** The names of the files the open editor's draft adds; empty where no draft is open. */
    fun draftAdded(): List<String> = c.state.attachmentDraft?.added?.map { it.name }.orEmpty()

    /** The names of the stored files the open editor's draft keeps; empty where no draft is open. */
    fun draftKept(): List<String> = c.state.attachmentDraft?.kept?.map { it.name }.orEmpty()

    /**
     * What the Android and desktop editors' Save hands the content for an edit opened with [form] (their saveTyped and
     * keeping: a field still kept is left out, every other field is what the editor shows), with [username] typed.
     */
    fun typed(form: LoginInput, username: String = form.username): LoginInput =
        form.edited(form.name, username, form.uris, form.favorite, password = null, notes = "", totp = "")

    /** The login as the server holds it now. */
    fun serverDoc(itemId: String): ItemDoc {
        val row = assertNotNull(r.server.itemRows[itemId], "the server holds the login")
        return r.codec.open(r.personalKey, row)
    }

    /** The names of the files of the login as the server holds it now. */
    fun serverFiles(itemId: String): List<String> = serverDoc(itemId).attachments.map { it.name }

    companion object {
        const val ORIGIN = "https://vault.example.com"
        const val NAME = "Bank"
        const val USERNAME = "ana"
        const val TYPED_USERNAME = "ana.home"
        const val OLD_PASSWORD = "Old-pw1"
        const val SITE = "https://bank.example.com"
        const val STORED = "kept.txt"
        const val ADDED = "added.txt"

        /** The device id this device's session holds on the server, the same at every unlock. */
        const val DEVICE_ID = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"

        /** The changed-elsewhere refusal of a save, as the content answers it. */
        val changedElsewhere: ActionResult = ActionResult.Failed(ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE))

        /** Every case runs under a bound: nothing here waits on anything that does not come, so a longer wait is a fault. */
        fun bounded(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

        /**
         * The weak-password offer's content calls as the Android and desktop apps make them (their takeNewPasswordOffer),
         * in their order: the offer answered, vault health closed, the login read, a password made with the standard
         * settings, the login's kept form opened, and the login saved through [VaultContent.saveLogin] with that form
         * edited with the made password and marked at the call as the offer's (`fromOffer()`: no editor's draft, sent
         * first), into the vault the login is in. Answers the made password and the save's answer. (The screen's own
         * reads around the save are left out: they write nothing.)
         */
        suspend fun takeNewPasswordOffer(c: VaultContent, itemId: String): Pair<String, ActionResult> {
            c.answerBadOffer(true)
            c.closeHealth()
            val d = assertNotNull(c.itemDetail(itemId), "bed: the offer reads the login")
            val made = c.generatePassword(GeneratorSettings.standard)
            val form = assertNotNull(c.keptLoginForm(itemId), "bed: the offer's kept form opens")
            assertTrue(made.isNotBlank(), "bed: a password is made")
            return made to c.saveLogin(itemId, form.edited(password = made).fromOffer(), d.vaultId)
        }
    }
}
