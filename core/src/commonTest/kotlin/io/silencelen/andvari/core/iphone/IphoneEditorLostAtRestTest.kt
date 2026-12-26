package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone bridge's roads of the mark "an item's editor holds work not saved", over a real engine whose account's plain
 * record outlives each process. A change in an item's editor, or in a new item's editor, then the leave question's yes
 * (Leave): nothing of an editor lies at rest, and a kill and a new start say nothing. The app's own close leaves the key
 * at rest, since that is a road the line is for. A change turned back is still marked: the bridge holds no typed text,
 * so it cannot see the change undone.
 */
class IphoneEditorLostAtRestTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val secret = "pw-bank-very-secret"

    /** The line the next opening says when the process ended while an editor held typed work and no lock came first. */
    private val lostLine =
        "When andvari was last closed, you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."

    /** The key the account's plain record keeps while an editor holds typed work. */
    private val mark = "\"editorOpen\":1"

    /** Copies kept at rest, one durable cache per file. */
    private class KeptFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
        override fun rename(from: String, to: String): Boolean {
            caches.remove(from)?.let { caches[to] = it }
            return true
        }
    }

    /** The platform's files of the content's kept records, and their files, outliving each process. */
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    /** Items in each account's personal vault; every other route is the instance's own. */
    private class ItemServer(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var account: String = "alice@example.com"
        private var rev = 1L
        private val items = ArrayList<SyncItem>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val vault = instance.accounts[account]?.personalWrap?.vaultId
                    val vaults = vault?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since && it.vaultId == vault }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    /** One device: its state, files and kept records outlive each process ([start]). */
    private inner class Device {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val files = KeptFiles()
        val disk = Disk()
        lateinit var app: EngineAppApi

        /** A process of the app over this device. */
        fun start(): EngineAppApi = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = ContentStores(crypto, disk), keepsAtRest = { true }),
        ).also {
            it.start()
            app = it
        }

        fun unsavedName(origin: String, userId: String) = ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED

        /** The text of the account's plain record of what a lock overtook; null: none. */
        fun atRest(origin: String, userId: String): String? = disk.records[unsavedName(origin, userId)]?.read()?.decodeToString()

        /** The text of the signed-in account's plain record now. */
        fun atRestNow(): String? {
            val s = assertNotNull(app.keeper.session, "the bed: a session")
            return atRest(s.origin, s.userId)
        }
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Sign-up of [email], kit, and opened again with the server's policy read: the vault takes saves. */
    private suspend fun signUp(d: Device, email: String) {
        val a = d.app
        d.server.account = email
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        if (a.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        a.lock()
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked), strong))
        assertNotNull(a.content)
    }

    /** A new process over the same device, unlocked. The one before is never used again: it was closed, or the system ended it. */
    private suspend fun unlockedAfresh(d: Device): VaultContent {
        val again = d.start()
        assertEquals(VaultUnlockResult.DONE, again.unlock(assertNotNull(again.snapshot.locked), strong))
        return assertNotNull(again.content)
    }

    private fun bankLogin(password: String) = LoginInput("Bank", "alice-at-bank", password, listOf("https://bank.example"), "safe box 12", "", false)

    /** Alice's open vault with the login Bank, drawn by the iPhone's bridge over this process: the bridge and the item's id. */
    private suspend fun vaultWithBank(d: Device): Pair<IphoneTrustModel, String> {
        d.start()
        signUp(d, "alice@example.com")
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, bankLogin(secret), null))
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }).itemId
        val m = model(d.app)
        m.onSnapshot(d.app.snapshot)
        return m to id
    }

    /** Bank's page and its editor, opened in the bridge, and one change in it: the editor's number. */
    private fun itemEditorChanged(d: Device, m: IphoneTrustModel, id: String): Long {
        m.openItem(id)
        assertEquals(id, m.itemOnShow.value?.itemId, "the bed: Bank's page")
        m.openItemEditor(id)
        val n = assertNotNull(m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number
        m.editorChanged(n)
        assertTrue(d.atRestNow()?.contains(mark) == true, "the bed: the change is marked at rest: ${d.atRestNow()}")
        return n
    }

    private fun assertNoMarkAtRest(text: String?, what: String) {
        assertFalse(text?.contains("editorOpen") == true, "$what: no editor's key at rest: $text")
    }

    private fun assertNothingSaid(c: VaultContent, what: String) {
        assertNull(c.state.notice, "$what: ${c.state.notice}")
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, what)
    }

    /** The line, alone, as a notice of the vault's records, and not as a cut a lock noted. */
    private fun assertLineSaid(c: VaultContent, what: String) {
        assertEquals(lostLine, c.state.notice, "$what: the opening says the line")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind, what)
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, "$what: not a lock's cut")
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(120_000) { body() } }

    @Test
    fun anItemsEditor_aChange_theLeaveQuestionsYes_nothingAtRest_andAKillSaysNothing() = bounded {
        val d = Device()
        val (m, id) = vaultWithBank(d)
        val n = itemEditorChanged(d, m, id)
        m.askLeaveItemEditor(id, n)
        assertTrue(m.itemOnShow.value?.editor?.leaveAsked == true, "the bed: the leave question stands")
        m.leaveItemEditor(id, n)
        assertNull(m.itemOnShow.value?.editor, "the bed: the editor went")
        assertNoMarkAtRest(d.atRestNow(), "the person left the editor")
        assertNothingSaid(unlockedAfresh(d), "a kill after the person left the editor, then a new start")
    }

    @Test
    fun aNewItemsEditor_aChange_theLeaveQuestionsYes_nothingAtRest_andAKillSaysNothing() = bounded {
        val d = Device()
        val (m, _) = vaultWithBank(d)
        m.openAddingItem("login")
        val n = assertNotNull(m.addingItem, "the bed: the new item's editor stands").number
        m.editorChanged(n)
        assertTrue(d.atRestNow()?.contains(mark) == true, "the bed: the change is marked at rest: ${d.atRestNow()}")
        m.askLeaveAddingItem(n)
        assertTrue(m.addingItem?.leaveAsked == true, "the bed: the leave question stands")
        m.leaveAddingItem(n)
        assertNull(m.addingItem, "the bed: the new item's editor went")
        assertNoMarkAtRest(d.atRestNow(), "the person left the new item's editor")
        assertNothingSaid(unlockedAfresh(d), "a kill after the person left the new item's editor, then a new start")
    }

    @Test
    fun control_aChange_thenTheAppsClose_theKeyStaysAtRest_andTheNextStartSaysTheLineOnce() = bounded {
        val d = Device()
        val (m, id) = vaultWithBank(d)
        itemEditorChanged(d, m, id)
        val s = assertNotNull(d.app.keeper.session)
        m.close()
        assertTrue(d.atRest(s.origin, s.userId)?.contains(mark) == true, "the app's close: the key stays at rest: ${d.atRest(s.origin, s.userId)}")
        assertLineSaid(unlockedAfresh(d), "the next start after the app's close")
    }

    @Test
    fun control_aChangeTurnedBack_isStillMarked_andAKillSaysTheLine() = bounded {
        val d = Device()
        val (m, id) = vaultWithBank(d)
        val n = itemEditorChanged(d, m, id)
        // Swift tells every real change, the one that turns the text back too, and never the text: the bridge cannot tell.
        m.editorChanged(n)
        assertTrue(d.atRestNow()?.contains(mark) == true, "a change turned back: still marked: ${d.atRestNow()}")
        assertLineSaid(unlockedAfresh(d), "a kill after a change turned back, then a new start")
    }
}
