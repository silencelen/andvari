package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One device over the engine whose open editor outlives the content that closes under it, as Android's and the
 * desktop's do: the server's policy removes the copy ([wipe]), or the session follows the server to its new address
 * ([move]); or it forbids the copy and lifts that again before anything is removed ([lift]). The server answers at both
 * addresses, takes files, and serves its own policy: the next of [answers], else as [forbids] says (null: allows a copy at
 * rest), with limits that take the bed's files.
 */
internal class EditorKeptRig {
    val crypto = createCryptoProvider()
    val strong = "correct horse Battery 9 staple"
    val moved = "https://moved.example"
    val instance = FakeInstance(crypto)
    val home: String = instance.origin
    var forbids: Boolean? = null

    /** Answers of the server's policy queued ahead of [forbids], one per read: true forbids the copy. */
    val answers = ArrayDeque<Boolean>()
    private val items = LinkedHashMap<String, SyncItem>()
    private val states = HashMap<String, Pair<String?, Long>>()
    private var rev = 1L

    /** Copies kept at rest, one durable cache per file, renamed as a platform renames them. */
    class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
        override fun rename(from: String, to: String): Boolean {
            val cache = caches[from] ?: return true
            if (to in caches) return false
            caches[to] = cache
            caches.remove(from)
            return true
        }
    }

    /** The platform's files of the content's kept records. */
    class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        private val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    val files = Files()
    val disk = Disk()
    private var self: EngineAppApi? = null

    private fun policy(forbid: Boolean): String = WireJson.json.encodeToString(
        ClientPolicy.serializer(),
        ClientPolicy(emptyMap(), instance.policyKdf, 300, 30, !forbid, 3600, 30, 1024L * 1024, 10L * 1024 * 1024, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
    )

    private fun client(at: String): WireClient = object : WireClient {
        override val origin: String = at

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.ATTACHMENT_UPLOAD) return instance.callBytes(route, pathParams, query, body, authenticated, decode)
            val q = query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val meta = "{\"attachmentId\":\"${pathParams.getValue("attachmentId")}\",\"itemId\":\"${q["itemId"]}\",\"vaultId\":\"${q["vaultId"]}\"," +
                "\"size\":${body.size},\"sha256\":\"${Bytes.toHexLower(crypto.sha256(body))}\",\"createdAt\":${instance.now}}"
            return WireResult.Ok(decode(meta), 200)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            instance.fetchBytes(route, pathParams, query, authenticated)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = self?.keeper?.session?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                // The instance's own policy allows 1 byte a file; this one allows the files the bed adds.
                WireRoute.CLIENT_POLICY -> ok(policy(answers.removeFirstOrNull() ?: (forbids == true)))
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.LOG_FETCH -> WireResult.Refused(403, WireError("no_grant", "m"))
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }

    /** The device's state, kept across a [restart]. */
    val deviceState = MemoryDeviceState()
    private val secondState = MemoryDeviceState()

    private fun started(): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(home to client(home), moved to client(moved))), deviceState, secondState, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, contentStores = ContentStores(crypto, disk), keepsAtRest = { true }),
    ).also {
        self = it
        it.linksFlow.answersPollMs = Long.MAX_VALUE
        it.start()
    }

    var app: EngineAppApi = started()
        private set

    /** The app ends and starts again over the same device: its state, its copies and its records at rest. */
    fun restart() {
        app.close()
        app = started()
    }

    val content: VaultContent get() = assertNotNull(app.content, "the bed: the vault is open")

    /** The record at rest of the signed-in account's notes of work not kept, as text ("" where there is none). */
    fun unsavedAtRest(origin: String): String {
        val s = assertNotNull(app.keeper.session, "the bed: signed in")
        return disk.records[ItemCacheNames.keptPrefix(crypto, origin, s.userId) + ContentStores.UNSAVED]?.read()?.decodeToString().orEmpty()
    }

    private inline fun <reified T : EntryScreen> at(): T = assertIs<T>(app.snapshot.entry, "the bed: on ${app.snapshot.entry}")

    /** Sign-up, kit, then a lock and an unlock: the vault is open over a copy kept at rest. */
    suspend fun open() {
        val a = app
        a.entry.openOwnServer(at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(), "h.example"), "the bed: the server's address")
        if (a.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(at()), "the bed: the server trusted")
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(at()), "the bed: an account here")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(), "alice@example.com", true), "the bed: sign-up starts")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(), NewAccountInput("", "Alice", strong, true)), "the bed: the account")
        val kit = at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit confirmed")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked, "the bed: locked"), strong), "the bed: unlocked")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the vault is open")
    }

    fun login(name: String, user: String = "alice-at-bank") = LoginInput(name, user, "pw-bank-very-secret", listOf("https://bank.example"), "", "", false)

    /** An editor of Bank kept on screen: its item, the stored file removed in it (a.txt), and the content it opened on. */
    class Editing(val id: String, val removed: String, val content: VaultContent)

    /**
     * Bank saved with two stored files, a.txt and b.txt; then its editor open, with a.txt removed in it ([removeFile]),
     * one file added ([addFile]) and typing not saved ([typed]).
     */
    suspend fun editingBank(addFile: Boolean, removeFile: Boolean = true, typed: Boolean = true): Editing {
        val c = content
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "first".encodeToByteArray()), "the bed: a.txt is added")
        assertEquals(ActionResult.Ok, c.addAttachment("b.txt", "second".encodeToByteArray()), "the bed: b.txt is added")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null), "the bed: Bank is saved with two files")
        c.closeAttachmentDraft()
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "the bed: Bank is listed").itemId
        c.openAttachmentDraft(id)
        val stored = assertNotNull(c.state.attachmentDraft, "the bed: the editor's files")
        assertEquals(listOf("a.txt", "b.txt"), stored.kept.map { it.name }.sorted(), "the bed: Bank holds both files")
        val a = stored.kept.first { it.name == "a.txt" }.id
        if (removeFile) c.removeAttachment(a)
        if (addFile) assertEquals(ActionResult.Ok, c.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
        if (typed) c.editorUnsaved(true)
        return Editing(id, a, c)
    }

    /** The server's policy forbids the copy: the one try runs, the copy goes, and the account stays open. */
    suspend fun wipe() {
        assertTrue(assertNotNull(app.vault, "the bed: the vault is open").keptAtRest, "the bed: the copy is kept at rest")
        forbids = true
        app.policies.fetch(app.clientFor(home), instance.now)
        app.policyWipe.running?.join()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
        assertNotNull(app.snapshot.policyWipe, "the bed: the copy was removed")
    }

    /**
     * The server's policy forbids the copy, and the run's own first read finds it allowed again: nothing is removed, and
     * the vault closed for the removal is composed again over the same copy at rest.
     */
    suspend fun lift() {
        assertTrue(assertNotNull(app.vault, "the bed: the vault is open").keptAtRest, "the bed: the copy is kept at rest")
        forbids = false
        answers += true
        app.policies.fetch(app.clientFor(home), instance.now)
        app.policyWipe.running?.join()
        assertTrue(answers.isEmpty(), "the bed: the forbidding answer was read")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
        assertTrue(assertNotNull(app.vault, "the bed: the vault is open again").keptAtRest, "the bed: the copy is still kept at rest")
        assertNull(app.snapshot.policyWipe, "the bed: nothing was removed")
    }

    /** The operator signs the next card naming [moved], and the person follows the move: the vault opens there. */
    suspend fun move() {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), moved, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        assertIs<CardStatus.Moved>((app.instance as EngineInstance).refresh(), "the bed: the card names the move")
        val card = assertIs<InstanceCardState.Moved>(assertNotNull(app.snapshot.instance, "the bed: the instance").card, "the bed: the move is shown")
        assertEquals(MoveResult.DONE, app.instance.followMove(card), "the bed: the move is followed")
        assertEquals(moved, assertNotNull(app.keeper.session, "the bed: signed in").origin, "the bed: the session followed the move")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the vault is open at the new address")
    }

    /** The content that follows the close, synced, with the editor's draft opened again as the app that kept it does. */
    suspend fun reopened(e: Editing): VaultContent {
        val now = content
        assertTrue(now !== e.content, "the bed: a new content opened")
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        assertNotNull(now.state.items.firstOrNull { it.itemId == e.id }, "the bed: Bank is there after the close")
        now.openAttachmentDraft(e.id)
        return now
    }

    /**
     * Bank's editor as the desktop's and Android's edit opens it, through the kept form on the content [e] opened on: the
     * password left kept (never loaded), the username typed. The form that editor holds across the close.
     */
    fun keptTyped(e: Editing, user: String = "typed-here"): LoginInput {
        val form = assertNotNull(e.content.keptLoginForm(e.id), "the bed: Bank's kept form")
        assertEquals(setOf(SecretField.PASSWORD), form.keptFields, "the bed: the password is kept")
        return form.edited(username = user)
    }

    /** The server's record of [itemId] as it holds it now. */
    fun servedItem(itemId: String): SyncItem = assertNotNull(items[itemId], "the bed: the server holds the item")

    /** Another device of the account writes [item] (sealed by it) to the server, at a new revision. */
    fun writtenElsewhere(item: SyncItem) {
        items[item.itemId] = item.copy(rev = rev++, updatedAt = instance.now)
    }

    companion object {
        fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(180_000) { body() } }
    }
}

/**
 * Red first: an editor that Android and the desktop keep on screen across the policy's removal of the copy, across a removal
 * the policy lifted again before anything was removed ([EditorKeptRig.lift]), and across a
 * followed move. Before the change, the file removed in it came back, a Save landed without the added file and without
 * a word, and the removal's notice said that nothing was lost beside the editor's typing. An editor opened through the
 * kept form, as the desktop's and Android's edit opens it, had every Save refused as changed somewhere else, since the
 * record of that open went with the closed content. Uses no new call.
 */
class EditorKeptAcrossWipeAndMoveRedTest {
    private val line9 = "Not saved yet: the files you added here weren't kept. Add them again, or choose Save again to save the item without them."

    @Test
    fun aFileRemovedInTheEditorStaysRemovedAcrossThePolicysWipe() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        w.wipe()
        val now = w.reopened(e)
        assertEquals(listOf("b.txt"), assertNotNull(now.state.attachmentDraft).kept.map { it.name }, "the file removed in the editor stays removed")
    }

    @Test
    fun aSaveAfterTheWipeOfAnEditorWithAnAddedFileDoesNotLandSilently() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        val now = w.reopened(e)
        val r = now.saveLogin(e.id, w.login("Bank"), null)
        assertEquals(ActionResult.NotDone(line9), r, "the first Save does not land without the added file and without a word: it is held once, with line 9")
    }

    /** The held Save's answer says "Add them again": a file added again after it is saved on the item. */
    private suspend fun addedAgainIsSaved(w: EditorKeptRig, e: EditorKeptRig.Editing, now: VaultContent) {
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, w.login("Bank"), null), "the first Save is held once, with line 9")
        assertEquals(ActionResult.Ok, now.addAttachment("new.txt", "third".encodeToByteArray()), "the file is added again after the hold")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank"), null), "the Save after the file is added again saves")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        val saved = assertNotNull(now.state.attachmentDraft, "Bank's files after the Save")
        assertEquals(listOf("b.txt", "new.txt"), saved.kept.map { it.name }.sorted(), "the file added again is on the item, with the removal kept")
    }

    @Test
    fun aFileAddedAgainAfterTheHeldSave_acrossThePolicysWipe_isSavedOnTheItem() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        addedAgainIsSaved(w, e, w.reopened(e))
    }

    @Test
    fun aFileAddedAgainAfterTheHeldSave_acrossAFollowedMove_isSavedOnTheItem() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.move()
        addedAgainIsSaved(w, e, w.reopened(e))
    }

    @Test
    fun theWipesNoticeNeverSaysNothingWasLostBesideAnEditorsUnsavedTyping() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        val drawn = ArrayList<List<CopyKey>>()
        w.app.observe { s -> s.policyWipe?.let { n -> drawn += n.lines.map { it.key } } }
        w.wipe()
        drawn += assertNotNull(w.app.snapshot.policyWipe, "the notice stands").lines.map { it.key }
        assertTrue(drawn.none { CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in it }, "never 'Nothing was lost' beside the editor's typing, not for one draw: $drawn")
    }

    @Test
    fun aFileRemovedInTheEditorStaysRemovedAcrossAFollowedMove() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        w.move()
        val now = w.reopened(e)
        assertEquals(listOf("b.txt"), assertNotNull(now.state.attachmentDraft).kept.map { it.name }, "the file removed in the editor stays removed")
    }

    @Test
    fun aSaveAfterAFollowedMoveOfAnEditorWithAnAddedFileDoesNotLandSilently() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.move()
        val now = w.reopened(e)
        val r = now.saveLogin(e.id, w.login("Bank"), null)
        assertEquals(ActionResult.NotDone(line9), r, "the first Save does not land without the added file and without a word: it is held once, with line 9")
    }

    @Test
    fun aFileRemovedInTheEditorStaysRemovedAcrossALiftedRemoval() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        w.lift()
        val now = w.reopened(e)
        assertEquals(listOf("b.txt"), assertNotNull(now.state.attachmentDraft, "the editor's files").kept.map { it.name }, "the file removed in the editor stays removed")
    }

    @Test
    fun aSaveAfterALiftedRemovalOfAnEditorWithAnAddedFileDoesNotLandSilently() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.lift()
        val now = w.reopened(e)
        val r = now.saveLogin(e.id, w.login("Bank"), null)
        assertEquals(ActionResult.NotDone(line9), r, "the first Save does not land without the added file and without a word: it is held once, with line 9")
    }

    @Test
    fun theKeptFormOfAnEditorKeptAcrossThePolicysWipe_isHeldOnce_thenSavesTheTypedUsername() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        val typed = w.keptTyped(e)
        w.wipe()
        val now = w.reopened(e)
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, typed, null), "the first Save of the kept form is held once, with line 9")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, typed, null), "the second Save of the kept form saves")
        val saved = assertNotNull(now.keptLoginForm(e.id), "Bank opens after the Save")
        assertEquals("typed-here", saved.username, "the typed username is saved")
        assertEquals(setOf(SecretField.PASSWORD), saved.keptFields, "the kept password stays as stored")
    }

    @Test
    fun theKeptFormOfAnEditorKeptAcrossThePolicysWipe_withNoFileAdded_savesAtTheFirstSave() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        val typed = w.keptTyped(e)
        w.wipe()
        val now = w.reopened(e)
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, typed, null), "with no file added there is no hold: the Save of the kept form saves")
        assertEquals("typed-here", assertNotNull(now.keptLoginForm(e.id), "Bank opens after the Save").username, "the typed username is saved")
    }

    @Test
    fun theKeptFormOfAnEditorKeptAcrossAFollowedMove_isHeldOnce_thenSavesTheTypedUsername() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        val typed = w.keptTyped(e)
        w.move()
        val now = w.reopened(e)
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, typed, null), "the first Save of the kept form is held once, with line 9")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, typed, null), "the second Save of the kept form saves")
        assertEquals("typed-here", assertNotNull(now.keptLoginForm(e.id), "Bank opens after the Save").username, "the typed username is saved")
    }
}
