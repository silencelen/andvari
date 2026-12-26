package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A server for these runs: its policy read gets no answer once [policyDown]; its syncs and pushes none once [pushDown]. */
internal class SparesServer(private val instance: FakeInstance) : WireClient {
    override val origin: String get() = instance.origin
    var policyDown = false
    var pushDown = false
    var rev = 1L
    val items = ArrayList<SyncItem>()

    private fun policy(): String = WireJson.json.encodeToString(
        ClientPolicy.serializer(),
        ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1_000_000, 1_000_000, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
    )

    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

    override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

    private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        if (policyDown && route == WireRoute.CLIENT_POLICY) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        if (pushDown && (route == WireRoute.PUSH || route == WireRoute.SYNC)) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        return when (route) {
            WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
            WireRoute.SYNC -> {
                val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = null)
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
}

internal class SparesRecording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
    var last: Pair<String, String>? = null
    override fun open(fileName: String, userId: String): VaultCache {
        last = fileName to userId
        return inner.open(fileName, userId)
    }
}

internal class SparesRun(
    val dir: File, val instance: FakeInstance, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel,
    val files: SparesRecording, val transport: BearerTransport, val server: SparesServer, val state: JsonDeviceState,
)

/** The rig of the switch-off runs: the real engine over this computer's real files, no key store. */
internal object SparesRig {
    const val EMAIL = "alice@example.com"
    const val POLICY_KEY = "ovh.policy|"
    const val RESTORED_STOP = "restore.stopped"
    const val STRONG = "correct horse Battery 9 staple"

    /** A line of loss the person has not seen yet. */
    const val LOSS_LINE = "A change to Doc wasn't saved."
    private val crypto = createCryptoProvider()

    fun start(dir: File, instance: FakeInstance = FakeInstance(crypto), server: SparesServer = SparesServer(instance)): SparesRun {
        val transport = BearerTransport(mapOf(instance.origin to server))
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = SparesRecording(home.cacheFiles)
        val state = JsonDeviceState(home.stateFile())
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = transport,
                state = state, secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return SparesRun(dir, instance, home, api, m, files, transport, server, state)
    }

    fun fresh(name: String): SparesRun = start(java.nio.file.Files.createTempDirectory("andvari-spares-$name").toFile())

    inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    suspend fun SparesRun.signUp() {
        val a = api
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        m.onSnapshot(a.snapshot)
    }

    fun SparesRun.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    suspend fun SparesRun.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), STRONG))
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    /** Signed up, the switch on (a file only this account can read), the copy at rest, its vault open. */
    suspend fun SparesRun.copyAtRest() {
        signUp()
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        assertTrue(home.vaultFileOnDisk(), "bed: the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
    }

    /** A new login with a file whose upload gets no answer: the save is kept to finish. */
    suspend fun SparesRun.keepASave() {
        val c = assertNotNull(api.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("doc.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login("Doc"), null))
        assertEquals(1, c.keptSavesWaiting(), "bed: the save is kept to finish")
    }

    /** A change the server does not take now: it waits in the copy's queue. Returns the server's item count before. */
    suspend fun SparesRun.queueAChange(): Int {
        server.pushDown = true
        val sent = server.items.size
        val c = assertNotNull(api.content)
        c.saveLogin(null, login("Queued"), null)
        c.syncQuietly()
        assertEquals(sent, server.items.size, "bed: nothing reached the server")
        // Read from the closed copy: the queue is in its file once the vault is locked.
        lock()
        assertEquals(true, home.cacheFiles.holdsUnsent(copyName(), ""), "bed: the copy holds the queued change")
        unlock()
        return sent
    }

    /**
     * A line of loss said by the content itself and not yet seen: the content's own saying of such a line, reached by its
     * name, as the lines tests of the switch-off reach it (no road of this rig gives a kept save up).
     */
    fun SparesRun.sayALossLine() {
        val content = assertNotNull(api.content, "bed: the vault is open")
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val say = controller.javaClass.declaredMethods.single { it.name == "say" }.apply { isAccessible = true }
        val kind = assertNotNull(say.parameterTypes[1].enumConstants, "bed: the lines' kinds").first { (it as Enum<*>).name == "RECORDS" }
        say.invoke(controller, LOSS_LINE, kind, emptyList<Any>(), true, emptyList<Any>())
        m.onSnapshot(api.snapshot)
    }

    /** The record of loss lines at rest, where there is one. */
    fun SparesRun.linesFile(): File? = dir.walkTopDown().firstOrNull { it.isFile && it.name.startsWith("kept-") && it.name.endsWith(ContentStores.UNSHOWN_LINES) }

    fun SparesRun.copyName(): String = assertNotNull(files.last, "bed: a copy was opened").first

    fun SparesRun.sessionFile(): File = File(File(dir, DesktopHome.NEW_DIR), "secure-state.json")

    fun SparesRun.keptSaves(): File? = dir.walkTopDown().firstOrNull { it.isFile && it.name.startsWith("kept-") && it.name.endsWith(ContentStores.KEPT_SAVES) }

    /** The server ends the session, met at an unlock, and the person presses "Sign in again": the signed-out journey. */
    suspend fun SparesRun.serverEndsThenSignInAgain() {
        transport.expired += transport.sent.mapNotNull { it.bearer }
        transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_revoked", "no")) }
        api.lock()
        m.onSnapshot(api.snapshot)
        api.unlock(assertNotNull(api.snapshot.locked, "bed: the lock screen is up"), STRONG)
        m.onSnapshot(api.snapshot)
        transport.refreshAnswer = null
        if (api.snapshot.phase == AppPhase.UNLOCKED) {
            api.lock()
            m.onSnapshot(api.snapshot)
        }
        val locked = assertNotNull(api.snapshot.locked, "bed: the server's end shows the lock screen; phase ${api.snapshot.phase}")
        assertTrue(locked.signedOutByServer, "bed: signed out by the server")
        api.signInAgain(locked)
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "bed: Sign in again opens the journey")
        assertTrue(m.keepSignIn.value, "bed: the switch reads on in the journey")
    }

    /** A sign-in with the password at the same server, over the copy at rest. */
    suspend fun SparesRun.signIn() {
        transport.expired.clear()
        api.entry.openSignIn(api.at())
        api.entry.openPasswordSignIn(api.at())
        assertEquals(ServerResult.DONE, api.entry.chooseOwnServer(api.at(), instance.origin))
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, api.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.DONE, api.entry.submitSignIn(api.at(), EMAIL, STRONG))
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    /** "Don't keep me signed in": the no-key-store question raised by the switch, then answered no. */
    suspend fun SparesRun.dontKeepMeSignedIn() {
        m.setKeepSignIn(true)
        assertTrue(m.noKeyStoreQuestion.value, "bed: the no-key-store question is up")
        m.answerNoKeyStore(false)?.join()
        m.onSnapshot(api.snapshot)
    }

    /** The stop mark written into the copy [name] while it is closed, as the item engine writes it. */
    fun SparesRun.markStopped(name: String, user: String) {
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(name, user)
        try {
            val cursor = cache.cursor()
            cache.setClientState(RESTORED_STOP, "$cursor ${cursor + 1_000_000_000L}")
        } finally {
            cache.close()
        }
    }

    /** Every file of the copies at rest and of the kept records, by path relative to [SparesRun.dir]. */
    fun SparesRun.work(): Set<String> =
        dir.walkTopDown().filter { it != dir && it.isFile }.map { it to it.relativeTo(dir).invariantSeparatorsPath }
            .filter { (f, path) -> path.startsWith("${DesktopHome.NEW_DIR}/vault-cache/") || f.name.startsWith("kept-") }
            .map { it.second }.toSortedSet()

    /** The settings damaged and the app started again over the same folder: "could not read its settings" stands. */
    fun SparesRun.restartWithDamagedSettings(): SparesRun {
        lock()
        api.close()
        File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")
        return start(dir, instance, server)
    }
}
