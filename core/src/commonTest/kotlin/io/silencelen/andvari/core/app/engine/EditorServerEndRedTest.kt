package io.silencelen.andvari.core.app.engine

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
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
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
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Copies kept at rest, one durable cache per file. */
internal class ServerEndKeptFiles : VaultCacheFiles {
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

/** The platform's files of the content's kept records. */
internal class ServerEndDisk : KeptStorage {
    val records = HashMap<String, FillSnapshotStore>()
    override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
    override fun blobs(name: String): BlobStore = InMemoryBlobs()
}

/** Items in each account's personal vault; the policy as [forbids] says (null: the instance's own). */
internal class ServerEndItemServer(val instance: FakeInstance) : WireClient {
    override val origin: String get() = instance.origin
    var account: String = "alice@example.com"
    var forbids: Boolean? = null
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

/**
 * One device for the roads on which the server ends the sign-in: its state, files, kept records and transport outlive
 * each process ([start]). The transport is the device's, so a test can make the server refuse its refresh.
 */
internal class ServerEndDevice {
    val crypto = createCryptoProvider()
    val strong = "correct horse Battery 9 staple"
    private val secret = "pw-bank-very-secret"

    /** The item's typed password, for the checks that no line says it. */
    fun typedSecret(): String = secret

    val instance = FakeInstance(crypto)
    val server = ServerEndItemServer(instance)
    val transport = BearerTransport(mapOf(instance.origin to server))
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val files = ServerEndKeptFiles()
    val disk = ServerEndDisk()
    lateinit var app: EngineAppApi

    /** A process of the app over this device. */
    fun start(): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", transport, state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, contentStores = ContentStores(crypto, disk), keepsAtRest = { true }),
    ).also {
        it.start()
        app = it
    }

    /** The account's record at rest of what a close cut short, as text; null: none. */
    fun atRest(): String? {
        val s = assertNotNull(app.keeper.session)
        return disk.records[ItemCacheNames.keptPrefix(crypto, s.origin, s.userId) + ContentStores.UNSAVED]?.read()?.decodeToString()
    }

    inline fun <reified T : EntryScreen> at(): T = assertIs<T>(app.snapshot.entry, "on ${app.snapshot.entry}")

    /** Sign-up of [email], kit, and opened again with the server's policy read: the vault takes saves. */
    suspend fun signUp(email: String) {
        val a = app
        server.account = email
        a.entry.openOwnServer(at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(), "h.example"))
        if (a.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(), NewAccountInput("", "Someone", strong, true)))
        val kit = at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        lockAndUnlock()
    }

    suspend fun lockAndUnlock(): VaultContent {
        app.lock()
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        return unlockHere()
    }

    /** The lock screen's password: the account's next content (read-only after the server's end). */
    suspend fun unlockHere(): VaultContent {
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), strong))
        return assertNotNull(app.content)
    }

    /** Alice's open vault with the login Bank, and Bank's editor open holding unsaved work: the item's id. */
    suspend fun editing(): String {
        signUp("alice@example.com")
        val c = assertNotNull(app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", secret, listOf("https://bank.example"), "safe box 12", "", false), null))
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }).itemId
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        return id
    }

    /** The server refuses the refresh (`refresh_reuse`): it ended the session. The device learns it at its next call. */
    suspend fun refreshRefused() {
        transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
        transport.expired += "at-${assertNotNull(app.keeper.session).deviceId}"
        app.keeper.clientFor(instance.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }
    }

    /** Two refresh answers lost: no try left, this device ends the session as one it could not confirm. */
    suspend fun notConfirmed() {
        transport.graceMs = 60_000
        transport.clock = { instance.now }
        transport.loseAnswers = 2
        transport.expired += "at-${assertNotNull(app.keeper.session).deviceId}"
        repeat(4) {
            if (app.keeper.session?.endedByServer != true) app.keeper.clientFor(instance.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }
        }
    }
}

internal fun serverEndBounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(120_000) { body() } }

/**
 * Red first: the server ends the sign-in (its refresh refused) while an item's editor holds work not saved yet. That end
 * closes the vault as a lock does, and the work goes with it; the account's next content must say so. Uses only what the
 * engine had before the note of that end, so it compiles there and fails on its own assertion.
 */
class EditorServerEndRedTest {
    @Test
    fun theServersEndOverAnEditorHoldingWorkIsSaidByTheAccountsNextContent() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        val s = assertNotNull(d.app.keeper.session)
        d.refreshRefused()
        val locked = assertNotNull(d.app.snapshot.locked, "it could: the lock screen of the server's end")
        assertTrue(locked.signedOutByServer, "it could: signed out by the server")
        assertNull(locked.endLine, "it could: the server's own end, keys on this device")
        val next = d.unlockHere()
        // The red line: before the note, the next content says nothing (null).
        assertEquals(ContentNoticeKind.LOCK, next.state.noticeKind, "the next content says the editor's work was not kept")
        assertNotNull(next.state.noticeToken, "under a token, told only when reported shown")
        assertTrue(next.state.lockCut.isEmpty(), "never as a lock's cut: ${next.state.lockCut.map { it.kind }}")
        assertTrue(d.app.stores.holdsUnsaved(s.origin, s.userId), "held until reported shown")
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"SERVER_END\",1]]}", d.atRest(), "at rest: the road and a count; the editor's mark gone in the same write")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNull(d.atRest(), "told: nothing at rest")
        assertNull(d.lockAndUnlock().state.notice, "said once")
    }
}
