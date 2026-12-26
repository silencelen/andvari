package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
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
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EditorEnd
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.PendingEditor
import io.silencelen.andvari.core.app.content.UnsavedAtLock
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
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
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
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneEntryRows
import io.silencelen.andvari.core.iphone.IphoneForm
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneScreens
import io.silencelen.andvari.core.iphone.IphoneTone
import io.silencelen.andvari.core.iphone.IphoneTrustModel
import io.silencelen.andvari.core.iphone.model
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A copy of the bed of the kept editor (EditorKeptAcrossWipeAndMoveRedTest), with the platform's move of its data
 * ([mover]) that can leave a followed move unfinished. One device over the engine whose open editor outlives the
 * content that closes under it, as Android's and the
 * desktop's do: the server's policy removes the copy ([wipe]), or the session follows the server to its new address
 * ([move]); or it forbids the copy and lifts that again before anything is removed ([lift]). The server answers at both
 * addresses, takes files, and serves its own policy: the next of [answers], else as [forbids] says (null: allows a copy at
 * rest), with limits that take the bed's files.
 */
internal class EditorDropRig {
    val crypto = createCryptoProvider()
    val strong = "correct horse Battery 9 staple"
    val moved = "https://moved.example"
    val instance = FakeInstance(crypto)

    /** The platform's move of its data at a followed move: false leaves the move unfinished, as a held move. */
    class Mover : io.silencelen.andvari.core.client.pin.NamespaceMover {
        var works = true
        override fun onMoved(from: String, to: String): Boolean = works
    }

    val mover = Mover()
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
            cacheFiles = files, contentStores = ContentStores(crypto, disk), keepsAtRest = { true }, namespaceMover = mover),
    ).also {
        self = it
        it.linksFlow.answersPollMs = Long.MAX_VALUE
        it.start()
    }

    var app: EngineAppApi = started()
        private set

    /**
     * The app ends and starts again over the same device: its state, its copies and its records at rest. [between] runs
     * after the end and before the start, as a write at rest made while no process runs.
     */
    fun restart(between: () -> Unit = {}) {
        app.close()
        between()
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
        assertEquals(if (mover.works) MoveResult.DONE else MoveResult.NOT_FINISHED, app.instance.followMove(card), "the bed: the move is followed")
        assertEquals(moved, assertNotNull(app.keeper.session, "the bed: signed in").origin, "the bed: the session followed the move")
        assertEquals(if (mover.works) AppPhase.UNLOCKED else AppPhase.LOCKED, app.snapshot.phase, "the bed: the vault is open at the new address, or locked while the move is held")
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

    companion object {
        fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(180_000) { body() } }
    }
}

/** The vault opens again after a lock or a restart: an unlock with the account's password. */
internal suspend fun EditorDropRig.unlockAgain() {
    assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked, "the bed: locked"), strong), "the bed: unlocked")
    assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the vault is open")
}

/** A move followed with the platform's data not moved ([EditorDropRig.Mover]): the app locks with the move held. */
internal suspend fun EditorDropRig.moveHeld() {
    mover.works = false
    move()
    assertEquals(moved, assertNotNull(app.keeper.session, "the bed: signed in").origin, "the bed: the session is at the new address")
    mover.works = true
}

/** The held move is finished, and the vault opens at the new address. */
internal suspend fun EditorDropRig.finishHeldMove() {
    val unfinished = assertNotNull(app.snapshot.instance?.unfinishedMove, "the bed: the move stands unfinished")
    assertEquals(MoveResult.DONE, app.instance.finishMove(unfinished), "the bed: the move is finished")
    unlockAgain()
    assertEquals(moved, assertNotNull(app.vault, "the bed: the vault is open").origin, "the bed: the vault is open at the new address")
}

/** The person forgets the signed-in account's server (confirming it where the app asks first): the first screen follows. */
internal suspend fun EditorDropRig.forget() {
    val snap = assertNotNull(app.snapshot.instance, "the bed: the instance")
    val r = app.instance.forgetServer(snap)
    if (r != PlainResult.DONE) {
        val check = assertNotNull(app.instance.forgetServerCheck(snap), "the bed: the forget asks first ($r)")
        assertEquals(PlainResult.DONE, app.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
    }
    assertEquals(AppPhase.ENTRY, app.snapshot.phase, "the bed: at the first screen")
}

/**
 * Red first: roads on which an app drops an editor holding work not saved yet, staged with today's calls. A move left
 * unfinished closes the vault with no road and locks, so its editor went with nothing said at the new address. The
 * others pin what goes unsaid before the new calls: the notice of the forget's first screen (its line has a field of its
 * own), an item gone and a policy's removal whose editor the app let go say nothing of the editor.
 */
class EditorDropRoadsRedTest {
    private val movedBank = "andvari switched to your server's new address while you were editing “Bank”, so the changes you hadn't saved weren't kept."
    private val line3Bank = "A link from another app opened while you were editing “Bank”, so the changes you hadn't saved weren't kept."
    private val line3New = "A link from another app opened while you were adding an item, so it wasn't saved."
    private val line3RestOne = "Before andvari was last closed, a link from another app opened while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line3Rest = "Before andvari was last closed, links from other apps opened while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."
    private val line4 = "You chose Forget this server while you were editing an item, so the changes you hadn't saved weren't kept."
    private val line5 = "The item you were editing isn't available here anymore, so the changes you hadn't saved weren't kept."
    private val line5RestOne = "Before andvari was last closed, an item you were editing stopped being available here, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line5Rest = "Before andvari was last closed, {0} items you were editing stopped being available here, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."
    private val line6 = "You were editing an item, and the changes you hadn't saved weren't kept."
    private val line6RestOne = "Before andvari was last closed, you were editing an item, and the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line6Rest = "Before andvari was last closed, the changes you hadn't saved in {0} items you were editing weren't kept. This device no longer knows which items they were."
    private val line7Bank = "andvari switched to your server's new address while you were editing “Bank”, so the changes you hadn't saved weren't kept."
    private val line7New = "andvari switched to your server's new address while you were adding an item, so it wasn't saved."
    private val line7RestOne = "Before andvari was last closed, it switched to your server's new address while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line7Rest = "Before andvari was last closed, it switched to your server's new address while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."

    /** A key looked up by name, so this file reads on a tree without it and says why it fails there. */
    private fun key(name: String): CopyKey = assertNotNull(CopyKey.entries.firstOrNull { it.name == name }, "the key $name")

    /** A road looked up by name, as [key]. */
    private fun road(name: String): CloseRoad = assertNotNull(CloseRoad.entries.firstOrNull { it.name == name }, "the road $name")

    @Test
    fun aMoveLeftUnfinishedSaysTheDroppedEditorAtTheNewAddressOnceTheMoveIsFinished() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.moveHeld()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the bed: the held move locks")
        w.finishHeldMove()
        assertEquals(movedBank, w.content.state.notice, "the editor the held move dropped is said at the new address")
    }

    @Test
    fun unsaidToday_theForgetsFirstScreenHasNoEntryNotice() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.forget()
        val first = assertIs<EntryScreen.FirstRun>(w.app.snapshot.entry, "the bed: the first screen")
        assertNull(first.notice, "no entry notice: the editor's loss is a field of its own")
    }

    @Test
    fun unsaidToday_anItemGoneUnderTheEditorIsNotSaid() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        assertEquals(ActionResult.Ok, e.content.deleteItem(e.id), "the bed: Bank is deleted")
        // The iPhone's item turned null under the editor; with no call to say it, the app lets the draft go.
        e.content.closeAttachmentDraft()
        assertFalse(e.content.state.notice.orEmpty().contains("you were editing"), "nothing says the editor: ${e.content.state.notice}")
    }

    @Test
    fun unsaidToday_aRemovalWhoseEditorTheAppLetGoSaysNoMoreThanItsOpening() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        // The iPhone drops the editor: no draft is opened on the content that followed.
        val lines = assertNotNull(w.app.snapshot.policyWipe, "the bed: the notice").lines
        assertEquals(1, lines.size, "only the opening: ${lines.map { it.key }}")
        assertEquals(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED, lines.single().key)
    }

    // ---- The words

    @Test
    fun theWordsOfEveryEditorsLineAreByteForByte() {
        assertEquals(line3Bank.replace("Bank", "{0}"), key("LINK_OPENED_EDIT").english)
        assertEquals(line3New, key("LINK_OPENED_NEW_ITEM").english)
        assertEquals(line3RestOne, key("LINK_OPENED_EDIT_AT_REST_ONE").english)
        assertEquals(line3Rest, key("LINK_OPENED_EDIT_AT_REST").english)
        assertEquals(line4, key("FORGOT_SERVER_EDITOR_NOT_KEPT").english)
        assertEquals(line5, key("ITEM_GONE_EDITOR_NOT_KEPT").english)
        assertEquals(line5RestOne, key("ITEM_GONE_EDITOR_AT_REST_ONE").english)
        assertEquals(line5Rest, key("ITEM_GONE_EDITOR_AT_REST").english)
        assertEquals(line6, key("EDITOR_NOT_KEPT").english)
        assertEquals(line6RestOne, key("EDITOR_NOT_KEPT_AT_REST_ONE").english)
        assertEquals(line6Rest, key("EDITOR_NOT_KEPT_AT_REST").english)
        assertEquals(line7Bank.replace("Bank", "{0}"), key("SERVER_MOVED_EDIT").english)
        assertEquals(line7New, key("SERVER_MOVED_NEW_ITEM").english)
        assertEquals(line7RestOne, key("SERVER_MOVED_EDIT_AT_REST_ONE").english)
        assertEquals(line7Rest, key("SERVER_MOVED_EDIT_AT_REST").english)
    }

    /** Each end says its own line, a removal's and a move's as the other roads' do, by its count at rest. */
    @Test
    fun theEndsOfTheRemovalAndTheMoveSayTheirWords_asTheOtherRoadsDo() {
        assertEquals(line6, EditorEnd(CloseRoad.WIPE, null).line, "a removal's end, in the process that noted it")
        assertEquals(line6RestOne, EditorEnd(CloseRoad.WIPE, null, 1, atRest = true).line, "a removal's end at rest, one")
        assertEquals(line6Rest.replace("{0}", "2"), EditorEnd(CloseRoad.WIPE, null, 2, atRest = true).line, "a removal's ends at rest, two")
        assertEquals(line7Bank, EditorEnd(CloseRoad.MOVE, "Bank").line, "a move's end, named")
        assertEquals(line7New, EditorEnd(CloseRoad.MOVE, null).line, "a move's end of a new item")
        assertEquals(line7RestOne, EditorEnd(CloseRoad.MOVE, null, 1, atRest = true).line, "a move's end at rest, one")
        assertEquals(line7Rest.replace("{0}", "2"), EditorEnd(CloseRoad.MOVE, null, 2, atRest = true).line, "a move's ends at rest, two")
        val gone = road("ITEM_GONE")
        assertEquals(line5, EditorEnd(gone, null).line, "an item gone, nameless")
        assertEquals(line5RestOne, EditorEnd(gone, null, 1, atRest = true).line)
        assertEquals(line5Rest.replace("{0}", "2"), EditorEnd(gone, null, 2, atRest = true).line)
        val link = road("LINK")
        assertEquals(line3Bank, EditorEnd(link, "Bank").line, "a link, named")
        assertEquals(line3New, EditorEnd(link, null).line, "a link over a new item's editor")
        assertEquals(line3RestOne, EditorEnd(link, null, 1, atRest = true).line)
    }

    // ---- A policy's removal: the iPhone lets the editor go

    @Test
    fun anEditorTheIphoneLetGoAfterARemoval_addsTheEditorsLineRightAfterTheNoticesOpening() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val (m, _) = w.bankEditedOnIphone(w.app)
        w.wipe()
        m.onSnapshot(w.app.snapshot)
        assertNull(m.itemOnShow.value, "the bed: the page and its editor went with their content")
        assertEquals(listOf("POLICY_COPY_REMOVED_SAVED_SYNCED", "EDITOR_NOT_KEPT"), w.noticeKeys(), "the editor's line, right after the opening")
        assertFalse(w.content.state.notice.orEmpty().contains(line6), "said in the notice, so never again by the content: ${w.content.state.notice}")
    }

    @Test
    fun aRemovalsNoticeAtRestWithTheEditorsField_saysTheEditorsLineAfterARestart() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        assertEquals(listOf("POLICY_COPY_REMOVED_SAVED_SYNCED"), w.noticeKeys(), "the bed: the opening alone, no editor let go")
        val text = assertNotNull(w.deviceState.get(PolicyWipeMarks.NOTICES_KEY), "the bed: the notice at rest").trimEnd()
        assertTrue(text.endsWith("|1"), "the bed: the ninth field says the editor's work went: $text")
        // As the let-go writes it: the tenth field, set.
        w.restart { w.deviceState.set(PolicyWipeMarks.NOTICES_KEY, "$text|1") }
        assertEquals(listOf("POLICY_COPY_REMOVED_SAVED_SYNCED", "EDITOR_NOT_KEPT"), w.noticeKeys(), "the tenth field read after a restart: the editor's line")
    }

    @Test
    fun aRemovalsNoticeAtRestWithOnlyTheEditorsTenthField_neverSaysNothingWasLost() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = true, typed = false)
        w.wipe()
        assertEquals(listOf("POLICY_COPY_REMOVED_NOTHING_LOST"), w.noticeKeys(), "the bed: a file removed only, so nothing was lost")
        val text = assertNotNull(w.deviceState.get(PolicyWipeMarks.NOTICES_KEY), "the bed: the notice at rest").trimEnd()
        // The ninth field unset and the tenth set: read as an editor let go, never "nothing was lost" (the let-go itself sets both).
        w.restart { w.deviceState.set(PolicyWipeMarks.NOTICES_KEY, "$text|0|1") }
        assertEquals(listOf("POLICY_COPY_REMOVED_SAVED_SYNCED", "EDITOR_NOT_KEPT"), w.noticeKeys(), "an editor let go: never \"nothing was lost\" beside it")
    }

    @Test
    fun anEditorTheIphoneLetGoAfterALiftedRemoval_isSaidByTheContent_andKeptAtRestAsTheRemovalsRoad() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val (m, _) = w.bankEditedOnIphone(w.app)
        w.lift()
        m.onSnapshot(w.app.snapshot)
        assertNull(m.itemOnShow.value, "the bed: the page and its editor went with their content")
        assertEquals(line6, w.content.state.notice, "no removal notice stands: the content says the editor's line")
        val text = w.unsavedAtRest(w.home)
        assertTrue(text.endsWith(",\"ends\":[[\"WIPE\",1]]}"), "the removal's own road and its count, as the last key: $text")
        // Its positive control is the bed's check that the change was marked at rest ([bankEditedOnIphone]).
        assertFalse("editorOpen" in text, "the editor's mark went in the same write as the end: $text")
    }

    @Test
    fun filesAddedOnlyInAnEditorTheIphoneLetGoAfterALiftedRemoval_areSaidAndKeptAtRestToo() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val (m, _) = w.bankEditedOnIphone(w.app, change = false)
        // A file added to the draft the iPhone's editor opened, with no change told by the editor.
        assertEquals(ActionResult.Ok, w.content.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
        w.lift()
        m.onSnapshot(w.app.snapshot)
        assertNull(m.itemOnShow.value, "the bed: the page and its editor went with their content")
        assertEquals(line6, w.content.state.notice, "files added are work not kept")
        val text = w.unsavedAtRest(w.home)
        assertTrue(text.endsWith(",\"ends\":[[\"WIPE\",1]]}"), "files added are kept at rest as the removal's road: $text")
    }

    // ---- Ends kept at rest, said after a start

    @Test
    fun aRemovalsEndKeptAtRest_isSaidInItsAtRestFormAfterAStart() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.endAtRestThenStart("WIPE")
        w.unlockAgain()
        assertEquals(line6RestOne, w.content.state.notice, "the removal's end at rest, said at the first opening")
    }

    @Test
    fun aMovesEndKeptAtRest_isSaidInItsAtRestFormAfterAStart() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.endAtRestThenStart("MOVE")
        w.unlockAgain()
        assertEquals(line7RestOne, w.content.state.notice, "the move's end at rest, said at the first opening")
    }

    // ---- A followed move: the iPhone lets the editor go

    @Test
    fun anEditorTheIphoneLetGoAfterAFollowedMove_isSaidByItsNameAtTheNewAddress() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val (m, _) = w.bankEditedOnIphone(w.app)
        w.move()
        m.onSnapshot(w.app.snapshot)
        assertNull(m.itemOnShow.value, "the bed: the page and its editor went with their content")
        assertEquals(w.moved, assertNotNull(w.app.vault, "the bed: the vault is open").origin, "the bed: at the new address")
        assertEquals(line7Bank, w.content.state.notice, "named, in the process that noted it")
        val there = w.unsavedAtRest(w.moved)
        assertTrue("[\"MOVE\",1]" in there, "at rest in the new address's record: $there")
        assertFalse("MOVE" in w.unsavedAtRest(w.home), "nothing at the old address: ${w.unsavedAtRest(w.home)}")
    }

    @Test
    fun aNewItemsEditorTheIphoneLetGoAfterAFollowedMove_saysTheNewItemLine() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val m = model(w.app)
        m.onSnapshot(w.app.snapshot)
        m.openAddingItem("login")
        val n = assertNotNull(m.addingItem, "the bed: the new item's editor stands").number
        m.editorChanged(n)
        w.move()
        m.onSnapshot(w.app.snapshot)
        assertNull(m.addingItem, "the bed: the new item's editor went with its content")
        assertEquals(line7New, w.content.state.notice, "a new item's editor: the new item's line")
    }

    // ---- A move left unfinished

    @Test
    fun aMoveLeftUnfinished_saysLine7AtTheNewAddress_andTheAtRestFormAfterARestartThere() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.moveHeld()
        assertTrue("[\"MOVE\",1]" in w.unsavedAtRest(w.moved), "let go at once, at the new address: ${w.unsavedAtRest(w.moved)}")
        // The start tries each unfinished move once by itself: the platform's data still does not move then, so the
        // move stands unfinished after the restart and the person finishes it.
        w.mover.works = false
        w.restart()
        w.mover.works = true
        w.finishHeldMove()
        assertEquals(line7RestOne, w.content.state.notice)
    }

    @Test
    fun aMoveLeftUnfinished_thatTheStartFinishesByItself_stillSaysLine7sAtRestFormAtTheNextUnlock() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.moveHeld()
        assertTrue("[\"MOVE\",1]" in w.unsavedAtRest(w.moved), "let go at once, at the new address: ${w.unsavedAtRest(w.moved)}")
        // The platform's data moves now, so the start's own try finishes the move before anything opens there.
        w.restart()
        assertNull(w.app.snapshot.instance?.unfinishedMove, "the bed: the start finished the move by itself")
        w.unlockAgain()
        assertEquals(w.moved, assertNotNull(w.app.vault, "the bed: the vault is open").origin, "the bed: the vault is open at the new address")
        assertEquals(line7RestOne, w.content.state.notice, "the move finished with no one there still says the editor's work went")
    }

    // ---- An item gone under the iPhone's editor

    @Test
    fun anItemGoneUnderTheIphonesEditor_isSaidByItsContent_namingNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val api = ItemGoneApp(w.app)
        val (m, id) = w.bankEditedOnIphone(api)
        api.gone = id
        assertNull(m.itemOnShowDetail(), "the bed: Bank is no longer available here")
        assertNull(m.itemOnShow.value, "the bed: the page and its editor went")
        assertEquals(line5, w.content.state.notice, "the item gone under its editor is said, naming nothing")
    }

    // ---- Forget this server: the iPhone's first screen

    @Test
    fun theIphonesFirstScreenAfterAForgetOverAnEditor_drawsTheEditorsLineAsItsOwnPlainNotice() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.forget()
        val crashes = Crashes()
        val m = model(w.app, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val list = IphoneEntryRows.firstRun(IphoneForm(m, null, {}, {}), "case", { w.app.snapshot }, screens.actions)
        val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        assertTrue(rows.isNotEmpty(), "the bed: the first screen's rows")
        val n = assertNotNull(rows.filterIsInstance<IphoneRow.Notice>().singleOrNull { it.id == "firstRun.editorNotKept" }, "its own notice: ${rows.map { it.id }}")
        assertEquals(line4, n.text.shown(), "its words, naming nothing")
        assertEquals(IphoneTone.PLAIN, n.tone, "plain")
        crashes.none()
    }

    // ---- A note offered and not taken

    @Test
    fun aNoteOfferedOnceAndNotTaken_goesAtTheNextOffer_withItsRecordsWiped() {
        val digest = byteArrayOf(7, 7, 7)
        val keyBytes = byteArrayOf(9, 9, 9)
        val open = ContentController.KeptOpen("item", 3, mapOf(SecretField.PASSWORD to digest))
        val note = PendingEditor(CloseRoad.MOVE, "item", true, 0, emptyList(), ContentController.KeptOpensCarried(keyBytes, mapOf("open" to open)))
        fun wiped() = listOf(digest, keyBytes).all { b -> b.all { it == 0.toByte() } }
        val h = UnsavedAtLock()
        h.editorPending(note)
        assertSame(note, h.offerPending(), "the bed: offered to the content that opened")
        assertSame(note, h.pendingEditor(), "offered once and not taken: still held")
        assertFalse(wiped(), "offered once and not taken: its records still held")
        assertNull(h.offerPending(), "the bed: offered once, so never offered again")
        assertNull(h.pendingEditor(), "at the next offer the stale note went")
        assertTrue(wiped(), "and the records it still carried are wiped")
    }
}

/** The keys of the removal's notice on show, by name. */
private fun EditorDropRig.noticeKeys(): List<String> = assertNotNull(app.snapshot.policyWipe, "the bed: the notice stands").lines.map { it.key.name }

/**
 * Bank saved; the iPhone's model over [api] (the app, or the app as [ItemGoneApp] hands it), with Bank's page and its
 * editor open, and with [change] one change in it, marked at rest. The model and Bank's id.
 */
private suspend fun EditorDropRig.bankEditedOnIphone(api: AppApi, change: Boolean = true): Pair<IphoneTrustModel, String> {
    assertEquals(ActionResult.Ok, content.saveLogin(null, login("Bank"), null), "the bed: Bank is saved")
    val id = assertNotNull(content.state.items.firstOrNull { it.name == "Bank" }, "the bed: Bank is listed").itemId
    val m = model(api)
    m.onSnapshot(app.snapshot)
    m.openItem(id)
    assertEquals(id, m.itemOnShow.value?.itemId, "the bed: Bank's page")
    m.openItemEditor(id)
    val n = assertNotNull(m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number
    assertNotNull(content.state.attachmentDraft, "the bed: the editor's draft is open in the content")
    if (change) {
        m.editorChanged(n)
        assertTrue("editorOpen" in unsavedAtRest(home), "the bed: the change is marked at rest: ${unsavedAtRest(home)}")
    }
    return m to id
}

/** The app ends; while no process runs, the account's record at rest holds one end of [road] alone; then it starts again. */
private fun EditorDropRig.endAtRestThenStart(road: String) {
    val s = assertNotNull(app.keeper.session, "the bed: signed in")
    val name = ItemCacheNames.keptPrefix(crypto, home, s.userId) + ContentStores.UNSAVED
    val text = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"$road\",1]]}"
    restart { assertTrue(disk.record(name).write(text.encodeToByteArray()), "the bed: the record is written") }
}

/**
 * The app as the iPhone's model reads it, with the item [gone] no longer available in the content it hands, as where it
 * was deleted or moved elsewhere. One wrapper per content the app opens, so the model sees each content once.
 */
private class ItemGoneApp(private val app: EngineAppApi) : AppApi by app {
    var gone: String? = null
    private var from: VaultContent? = null
    private var made: VaultContent? = null

    override val content: VaultContent?
        get() = app.content?.let { now ->
            if (now !== from) {
                from = now
                made = Gone(now)
            }
            made
        }

    private inner class Gone(private val inner: VaultContent) : VaultContent by inner {
        override fun itemDetail(itemId: String) = if (itemId == gone) null else inner.itemDetail(itemId)
    }
}
