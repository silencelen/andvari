package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
 * Typed work in an item's editor when the app's process ends with no lock first: the app's own close, or the system
 * ending the process (a new process over the same device's storage). The account's plain record of what a lock overtook
 * keeps one key for it, `"editorOpen":1`, and nothing of the item, and the next opening says one nameless line, once.
 * A lock first says only the lock's own nameless line; work turned back, discarded or kept, a sign-out, a switch of
 * account, forgetting the server and the policy's removal of the copy say nothing. Every writer of that record keeps
 * the key until the line is said.
 */
class EditorWorkLostAtRestTest {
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

    /**
     * Items in each account's personal vault; the policy as [forbids] says (null: the instance's own). With [hold] set,
     * the next push is taken in and its answer waits on it ([sent] turns true); that hold is used once.
     */
    private class ItemServer(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var account: String = "alice@example.com"
        var forbids: Boolean? = null
        var hold: CompletableDeferred<Unit>? = null
        var sent = false

        /** While set, every push is refused with this status and code, and nothing is stored. */
        var refusePush: Pair<Int, String>? = null
        private var rev = 1L
        private val items = ArrayList<SyncItem>()

        private fun policy(forbid: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbid, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> forbids?.let { WireResult.Ok(decode(policy(it)), 200) } ?: instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val vault = instance.accounts[account]?.personalWrap?.vaultId
                    val vaults = vault?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since && it.vaultId == vault }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> refusePush?.let { (status, code) -> WireResult.Refused(status, WireError(code, code)) } ?: run {
                    hold?.let { gate ->
                        hold = null
                        sent = true
                        gate.await()
                    }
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
        lockAndUnlock(d)
    }

    private suspend fun lockAndUnlock(d: Device): VaultContent {
        d.app.lock()
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, d.app.unlock(assertNotNull(d.app.snapshot.locked), strong))
        return assertNotNull(d.app.content)
    }

    /** A new process over the same device, unlocked. The one before is never used again: it was closed, or the system ended it. */
    private suspend fun unlockedAfresh(d: Device): VaultContent {
        val again = d.start()
        assertEquals(VaultUnlockResult.DONE, again.unlock(assertNotNull(again.snapshot.locked), strong))
        return assertNotNull(again.content)
    }

    private fun bankLogin(password: String) = LoginInput("Bank", "alice-at-bank", password, listOf("https://bank.example"), "safe box 12", "", false)

    /** Alice's open vault with the login Bank, and Bank's editor open holding unsaved work: the item's id. */
    private suspend fun editing(d: Device): String {
        signUp(d, "alice@example.com")
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, bankLogin(secret), null))
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }).itemId
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        return id
    }

    private fun assertNothingSaid(c: VaultContent, what: String) {
        assertNull(c.state.notice, "$what: ${c.state.notice}")
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, what)
    }

    /** The key at rest, and nothing of the item: outside quotes only digits and punctuation, inside them only plain keys and kinds. */
    private fun assertMarkAtRest(text: String?, what: String, vararg gone: String) {
        assertTrue(text?.contains(mark) == true, "$what: the account's plain record holds $mark; it holds: $text")
        val t = text.orEmpty()
        for (g in gone) assertFalse(t.contains(g), "$what: \"$g\" at rest: $t")
        assertTrue(t.replace(Regex("\"[^\"]*\""), "").all { it in "{}[],:0123456789" }, "$what: outside quotes: $t")
        assertTrue(Regex("\"([^\"]*)\"").findAll(t).all { m -> m.groupValues[1].all { it in 'a'..'z' || it in 'A'..'Z' || it == '_' } }, "$what: inside quotes: $t")
    }

    private fun assertNoMarkAtRest(text: String?, what: String) {
        assertFalse(text?.contains("editorOpen") == true, "$what: no editor's key at rest: $text")
    }

    /** The line, alone, as a notice of the vault's records, and not as a cut a lock noted. */
    private fun assertLineSaid(c: VaultContent, what: String) {
        assertEquals(lostLine, c.state.notice, "$what: the opening says the line")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind, what)
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, "$what: not a lock's cut")
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(120_000) { body() } }

    // An opening over the item rig, for the road of lines of loss: the account's policy forbids an offline copy, so the
    // opening's lines live in memory and their count is kept in the account's plain record.

    /** The app's host for an opening over the item rig, under a policy that forbids an offline copy. */
    private class LossHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = LOSS_ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = false
    }

    /** One run of the app over the device's [disk]. */
    private class LossProcess(val r: ItemRig, val disk: Disk) {
        val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
    }

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount)

    private fun lossAccount(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private fun openLoss(p: LossProcess, engine: ItemEngine = p.r.restarted()): Opened {
        p.r.server.echo = true
        val account = lossAccount(p.r)
        return Opened(EngineVaultContent(engine, p.r.crypto, LossHost(p.r), p.stores.keeping(account, LOSS_ORIGIN, offlineCacheAllowed = false)), engine, account)
    }

    private fun lossLogin(name: String) = LoginInput(name, "me", "a-secret-pw", listOf("https://example.com"), "", "", false)

    /** The app's part: the notice that stands is reported shown, and so is any that stands new after a report, until none is new. */
    private fun showAll(c: VaultContent) {
        repeat(16) {
            val token = c.state.noticeToken ?: return
            c.noticeShown(token)
            if (c.state.noticeToken == token) return
        }
    }

    private fun lossRecord(disk: Disk, r: ItemRig): String? =
        disk.records[ItemCacheNames.keptPrefix(r.crypto, LOSS_ORIGIN, r.userId) + ContentStores.UNSAVED]?.read()?.decodeToString()

    // ---- The new line: each of these fails today. ----

    @Test
    fun anEditorsTypedWork_theAppsOwnClose_theNextUnlockSaysTheLineOnce_andOnlyTheKeyLiesAtRest() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val gone = arrayOf("Bank", id, secret, "alice-at-bank", "safe box", "bank.example")
        assertMarkAtRest(d.atRest(s.origin, s.userId), "while the editor holds typed work", *gone)
        d.app.close()
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted")
        assertMarkAtRest(d.atRest(s.origin, s.userId), "the app's own close keeps the key", *gone)
        val next = unlockedAfresh(d)
        assertLineSaid(next, "the next start's unlock")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "after the line was reported shown")
    }

    @Test
    fun aNewItemsEditorsTypedWork_theAppsOwnClose_theNextUnlockSaysTheSameLineOnce() = bounded {
        val d = Device()
        d.start()
        signUp(d, "alice@example.com")
        val s = assertNotNull(d.app.keeper.session)
        val c = assertNotNull(d.app.content)
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertMarkAtRest(d.atRest(s.origin, s.userId), "while a new item's editor holds typed work")
        d.app.close()
        val next = unlockedAfresh(d)
        assertLineSaid(next, "a new item's editor, the next start's unlock")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "after the line was reported shown")
    }

    @Test
    fun anEditorsTypedWork_theSystemEndsTheProcessWithNoClose_theNextUnlockSaysTheLineOnce() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertMarkAtRest(d.atRest(s.origin, s.userId), "while the editor holds typed work", "Bank", id, secret)
        // The system ends the process: no close, no lock.
        val next = unlockedAfresh(d)
        assertLineSaid(next, "the next start's unlock")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "after the line was reported shown")
    }

    @Test
    fun theRoadOfLinesOfLossRewritesTheRecordWhileAnEditorHoldsTypedWork_theKeyStays_andTheNextProcessSaysTheLineOnce() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val disk = Disk()
        r.server.journal = true
        val o = openLoss(LossProcess(r, disk), r.engine)
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, lossLogin(KEPT_NAME), null))
        showAll(o.c)
        val id = o.c.state.items.single { it.name == KEPT_NAME }.itemId
        o.c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, o.c.addAttachment("file0.pdf", "page 0".encodeToByteArray()))
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, o.c.saveLogin(id, lossLogin(KEPT_NAME), null))
        r.server.refuseWith = null
        showAll(o.c)
        r.server.rejectItems[id] = "item_too_large"
        assertEquals(ActionResult.Ok, o.c.saveLogin(null, lossLogin(OTHER_NAME), null))
        assertTrue(cache.pending().none { it.itemId == id }, "it could: the refused change left the queue")
        r.server.rejectItems.remove(id)
        showAll(o.c)
        assertEquals(ActionResult.Ok, o.c.syncQuietly())
        val why = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        assertEquals(ContentCopy.keptSaveGivenUp(KEPT_NAME, newItem = false, files = 1, why = why), o.c.state.notice, "it could: the kept save is let go and said")
        assertTrue(lossRecord(disk, r)?.contains("\"unshown\":") == true, "it could: the unshown line's count lies in the plain record: ${lossRecord(disk, r)}")

        // An editor of the other item holds typed work; then the line is reported shown, and its count is written away.
        val other = o.c.state.items.single { it.name == OTHER_NAME }.itemId
        o.c.openAttachmentDraft(other)
        o.c.editorUnsaved(true)
        assertMarkAtRest(lossRecord(disk, r), "an editor holds typed work beside the unshown line's count", KEPT_NAME, OTHER_NAME, other)
        o.c.noticeShown(assertNotNull(o.c.state.noticeToken))
        assertFalse(lossRecord(disk, r)?.contains("\"unshown\":") == true, "it could: the report rewrote the record: ${lossRecord(disk, r)}")
        assertMarkAtRest(lossRecord(disk, r), "after the unshown line was reported shown", KEPT_NAME, OTHER_NAME, other)

        // The system ends the process.
        val next = openLoss(LossProcess(r, disk))
        val text = assertNotNull(next.c.state.notice, "the next process says the line; it says nothing")
        assertTrue(lostLine in text, "the next process says the line: $text")
        assertEquals(text.indexOf(lostLine), text.lastIndexOf(lostLine), "once in its text: $text")
    }

    @Test
    fun theLocksLineReportedShownRewritesTheRecordWhileAnEditorHoldsTypedWork_theKeyStays_andAKillSaysTheLineOnce() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val c = lockAndUnlock(d)
        assertEquals(LockCutKind.EDIT, c.state.lockCut.single().kind, "it could: the lock's line stands, not yet reported shown")
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        assertMarkAtRest(d.atRest(s.origin, s.userId), "an editor holds typed work while the lock's line stands", "Bank", id, secret)
        c.noticeShown(assertNotNull(c.state.noticeToken))
        assertMarkAtRest(d.atRest(s.origin, s.userId), "after the lock's line was reported shown", "Bank", id, secret)
        // The system ends the process.
        val next = unlockedAfresh(d)
        assertLineSaid(next, "the next start's unlock")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "after the line was reported shown")
    }

    @Test
    fun everyWriterOfTheRecordKeepsTheKeyItFoundAtRest() {
        val plain = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],$mark}"
        val withCount = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"unshown\":2,$mark}"
        val withCut = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"ITEM_DELETE\",0,1]],$mark}"
        val lost = ArrayList<String>()
        fun rewrite(writer: String, record: String, write: (UnsavedAtLock, FillSnapshotStore) -> FillSnapshotStore) {
            val store = InMemoryFillSnapshots()
            store.write(record.encodeToByteArray())
            val after = write(UnsavedAtLock(store), store).read()?.decodeToString()
            if (after?.contains(mark) != true) lost += "$writer: $after"
        }
        rewrite("a save not kept", plain) { h, at -> h.save("Ledger", "item-1"); at }
        rewrite("an import's counts", plain) { h, at -> h.import(1, 1); at }
        rewrite("a lock's cut", plain) { h, at -> h.cut(LockCutKind.ITEM_DELETE, "Ledger"); at }
        rewrite("the unshown lines' count set", plain) { h, at -> h.markUnshown(3); at }
        rewrite("the unshown lines' count taken", withCount) { h, at -> h.takeUnshownMark(); at }
        rewrite("the unshown lines' count added", plain) { h, at -> h.addUnshown(1); at }
        rewrite("a line reported shown", withCut) { h, at -> h.shown(assertNotNull(h.taken(), "it could: the cut at rest is told")); at }
        rewrite("a line given back", withCut) { h, at -> h.giveBack(assertNotNull(h.taken(), "it could: the cut at rest is told")); at }
        rewrite("the record moved to another name", plain) { h, _ -> InMemoryFillSnapshots().also { h.refile(it) } }
        assertEquals(emptyList(), lost, "these writers wrote the record again without the key they found at rest")
    }

    @Test
    fun theLineFromRestReportedShownNeverClearsThisProcesssOwnKey() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertMarkAtRest(d.atRest(s.origin, s.userId), "the first process ends with the key at rest")
        // The system ends the first process.
        val second = unlockedAfresh(d)
        assertLineSaid(second, "the second process")
        val id = assertNotNull(second.state.items.firstOrNull { it.name == "Bank" }).itemId
        second.openAttachmentDraft(id)
        second.editorUnsaved(true)
        second.noticeShown(assertNotNull(second.state.noticeToken))
        assertMarkAtRest(d.atRest(s.origin, s.userId), "the line from rest reported shown while this process's editor holds typed work", "Bank", id, secret)
        // The system ends the second process.
        assertLineSaid(unlockedAfresh(d), "the third process")
    }

    @Test
    fun aKeyHeldAsAStringIsNotARecord() {
        val text = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"editorOpen\":\"1\"}"
        assertNull(UnsavedAtLock.decode(text.encodeToByteArray()), "a string, as with the unshown lines' count")
    }

    @Test
    fun aNegativeKeyIsNotARecord() {
        val text = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"editorOpen\":-1}"
        assertNull(UnsavedAtLock.decode(text.encodeToByteArray()), "below 0, as with the unshown lines' count")
    }

    // ---- Controls: each of these holds today and after. ----

    @Test
    fun control_editingTurnedBack_thenTheSystemEndsTheProcess_nothingIsSaid() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertNotNull(d.app.content).editorUnsaved(false)
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "turned back")
        assertNothingSaid(unlockedAfresh(d), "the next start's unlock")
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "after the next start")
    }

    /** A Discard as the apps make it: the editor reports its work gone, then lets its draft go. */
    @Test
    fun control_aDiscard_thenTheSystemEndsTheProcess_nothingIsSaid() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val c = assertNotNull(d.app.content)
        c.editorUnsaved(false)
        c.closeAttachmentDraft()
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "discarded")
        assertNothingSaid(unlockedAfresh(d), "the next start's unlock")
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "after the next start")
    }

    /**
     * The draft let go with no report that the work is gone, as a window's end or an app's last screen going lets it go on
     * the way out of the process: the typed work is still lost, so the key stays and the next start says the line once.
     */
    @Test
    fun aDraftLetGoOnTheWayOut_keepsTheKey_andTheNextUnlockSaysTheLineOnce() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertNotNull(d.app.content).closeAttachmentDraft()
        d.app.close()
        assertMarkAtRest(d.atRest(s.origin, s.userId), "the draft let go on the way out")
        val next = unlockedAfresh(d)
        assertEquals(lostLine, next.state.notice, "the next start's unlock says the line")
    }

    @Test
    fun control_aKeptSave_thenTheSystemEndsTheProcess_nothingIsSaid() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(id, bankLogin("pw-changed-and-kept"), null))
        c.closeAttachmentDraft()
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "a kept save")
        assertNothingSaid(unlockedAfresh(d), "the next start's unlock")
        assertNoMarkAtRest(d.atRest(s.origin, s.userId), "after the next start")
    }

    @Test
    fun control_aLockWhileEditing_thenTheSystemEndsTheProcess_onlyTheLocksNamelessLineIsSaidOnce() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        d.app.lock()
        val text = assertNotNull(d.atRest(s.origin, s.userId), "noted at rest by the lock")
        assertNoMarkAtRest(text, "the lock's note")
        for (gone in listOf("Bank", id, secret, "alice-at-bank", "safe box", "bank.example")) assertFalse(text.contains(gone), "\"$gone\" at rest: $text")
        // The system ends the process while it is locked.
        val next = unlockedAfresh(d)
        val cut = next.state.lockCut.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertEquals("", cut.name)
        assertEquals(CopyKey.LOCK_CUT_EDIT_AT_REST_ONE.english, next.state.notice)
        assertFalse(next.state.notice.orEmpty().contains(lostLine), "never the new line beside it")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "said once")
    }

    @Test
    fun control_aSignOutWhileEditing_leavesNothingAtRest_andTheNextStartNothingNoted() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertNull(d.atRest(s.origin, s.userId), "nothing at rest")
        // The system ends the process after the sign-out.
        val again = d.start()
        assertFalse(again.stores.holdsUnsaved(s.origin, s.userId), "nothing noted for the next sign-in")
        assertNull(d.atRest(s.origin, s.userId), "nothing at rest after the next start")
    }

    @Test
    fun control_aSwitchToAnotherAccountWhileEditing_leavesNothingAtRest_andTheNextStartSaysNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val alice = assertNotNull(d.app.keeper.session)
        // One account at a time on a device: the switch is a sign-out, then the other account.
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        signUp(d, "bob@example.com")
        assertNothingSaid(assertNotNull(d.app.content), "the other account")
        assertNull(d.atRest(alice.origin, alice.userId), "nothing at rest")
        // The system ends the process.
        assertNothingSaid(unlockedAfresh(d), "the other account's next start")
        assertNull(d.atRest(alice.origin, alice.userId), "nothing at rest after the next start")
    }

    @Test
    fun control_forgettingTheServerAfterASignOutWhileEditing_leavesNothingAtRest() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        d.app.dropHeldAt(s.origin)
        assertNull(d.atRest(s.origin, s.userId), "nothing at rest")
        // The system ends the process.
        val again = d.start()
        assertFalse(again.stores.holdsUnsaved(s.origin, s.userId), "nothing noted")
        assertNull(d.atRest(s.origin, s.userId), "nothing at rest after the next start")
    }

    @Test
    fun control_thePolicysRemovalOfTheCopyWhileEditing_saysNothingInThisProcess() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val kept = assertNotNull(d.app.content)
        val s = assertNotNull(d.app.keeper.session)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "it could: the copy is kept at rest")
        d.server.forbids = true
        d.app.policies.fetch(d.app.clientFor(d.instance.origin), d.instance.now)
        d.app.policyWipe.running?.join()
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "the account stays open")
        val now = assertNotNull(d.app.content)
        assertTrue(now !== kept, "it could: the removal composed a new content")
        assertNothingSaid(now, "after the removal")
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted")
        assertNothingSaid(lockAndUnlock(d), "the next unlock")
    }

    /**
     * A save of the editor that the server refuses leaves the editor open with its work: the key comes back, and the next
     * start after the system ends the process says the line once.
     */
    @Test
    fun aSaveThatDoesNotTake_leavesTheEditorOpen_theKeyComesBack_andTheNextUnlockSaysTheLineOnce() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val c = assertNotNull(d.app.content)
        d.server.refusePush = 400 to "item_too_large"
        val r = c.saveLogin(id, bankLogin("pw-refused"), null)
        assertTrue(r is ActionResult.Failed, "it could: the server refused the save: $r")
        assertMarkAtRest(d.atRest(s.origin, s.userId), "a save that did not take, its editor still open")
        d.server.refusePush = null
        // The system ends the process with the editor still open.
        val next = unlockedAfresh(d)
        assertEquals(lostLine, next.state.notice, "the next start's unlock says the line")
    }

    @Test
    fun control_theSystemEndsTheProcessWhileASaveIsInFlight_noLineOfAnEditorIsSaid() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        val c = assertNotNull(d.app.content)
        d.server.hold = CompletableDeferred()
        val side = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            side.launch { c.saveLogin(id, bankLogin("pw-sent-no-answer"), null) }
            assertTrue(d.server.sent, "it could: the save was sent and has no answer yet")
            assertNoMarkAtRest(d.atRest(s.origin, s.userId), "a save in flight")
            // The system ends the process before the answer.
            val next = unlockedAfresh(d)
            assertFalse(next.state.notice.orEmpty().contains(lostLine), "no line of an editor: ${next.state.notice}")
            assertNoMarkAtRest(d.atRest(s.origin, s.userId), "after the next start")
        } finally {
            side.cancel()
        }
    }

    @Test
    fun control_aRecordWithNoKeyIsWrittenByteForByteAsBefore() {
        assertEquals(
            "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[]}",
            UnsavedAtLock.encode(UnsavedAtLock.AtRest(0, 0, 0, emptyList())).decodeToString(),
        )
        assertEquals(
            "{\"saves\":1,\"importKept\":2,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4}",
            UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 2, 3, listOf(Triple(LockCutKind.EDIT, 0, 1)), 4)).decodeToString(),
        )
        val withKey = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],$mark}"
        assertNotNull(UnsavedAtLock.decode(withKey.encodeToByteArray()), "a record with the key is still read")
    }

    private companion object {
        const val LOSS_ORIGIN = "https://vault.example.com"
        const val KEPT_NAME = "Quillon Ledger"
        const val OTHER_NAME = "Fennwick Notes"
    }
}
