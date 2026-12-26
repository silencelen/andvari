package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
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
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A phone over the shared code's REAL engine ([EngineAppApi] over [AppEngine]) and its question before an export: a new
 * account, one login "Bank" in its open vault, nothing exported yet. The setting that asks is on, as it is by default,
 * and the phone has no fingerprint set up, so the question takes the master password.
 */
internal class ExportUnderItsYesBed {
    val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val instance = FakeInstance(crypto)
    private val plane = PlaneServer(instance)
    private val api = EngineAppApi(
        AppEngine(
            AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to plane)), MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = CacheFiles(), keepsAtRest = { true },
        ),
    )
    val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
    val c: VaultContent

    init {
        m.start()
        m.onSnapshot(api.snapshot)
        register()
        c = assertNotNull(m.content.value, "bed: the vault is open")
        val bank = LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, bank, null) }, "bed: the login is saved")
    }

    /** Opens the backup's export as its press does: the export is open and its own question is on show. */
    fun openBackupExport() {
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) }, "bed: the export opens")
        assertExportsQuestion()
        assertNotNull(c.state.exporting, "bed: the export is open")
    }

    /** An export that is still opening: its question is on show, and the server holds its sync. */
    class Opening(private val result: Deferred<ActionResult>, private val release: CompletableDeferred<Unit>) {
        /** Lets the sync go on, and the opening come to its end. */
        fun end() {
            release.complete(Unit)
            assertEquals(ActionResult.Ok, runBlocking { withTimeout(WAIT_MS) { result.await() } }, "bed: the opening names nothing that went wrong")
        }
    }

    /** Presses the backup's export over a slow connection: its own question is on show, and the export is not open yet. */
    fun startBackupExport(): Opening {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        plane.duringNextSync = {
            held.complete(Unit)
            release.await()
        }
        val result = CoroutineScope(Dispatchers.Unconfined).async { c.openExport(ExportKind.BACKUP) }
        runBlocking { withTimeout(WAIT_MS) { held.await() } }
        assertExportsQuestion()
        assertNull(c.state.exporting, "bed: the export is not open yet")
        return Opening(result, release)
    }

    private fun assertExportsQuestion() {
        val ask = assertIs<AskState.Asking>(api.snapshot.ask, "bed: a question is on show")
        assertTrue(ask.forExport, "bed: the question is the export's own")
    }

    /** Answers the question on show with the master password. */
    fun answerYes() {
        m.answerAsk(strong.toCharArray())
        assertNull(api.snapshot.ask, "bed: the question is answered")
    }

    /** Cancels the question on show. */
    fun answerNo() {
        m.cancelAsk()
        assertNull(api.snapshot.ask, "bed: the question is answered")
    }

    fun close() {
        runCatching { api.close() }
    }

    private inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "bed: on ${api.snapshot.entry}")

    private fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        runBlocking { m.run(intent) { result = it }.join() }
        m.onSnapshot(api.snapshot)
        return assertNotNull(result, "bed: the intent ended without a result: ${m.wentWrong.value?.text}")
    }

    private fun step(intent: AppApi.() -> Unit) {
        m.act(intent)
        m.onSnapshot(api.snapshot)
    }

    /** A new account through the first screens, its kit typed back, then locked and opened again. */
    private fun register() {
        step { entry.openOwnServer(at()) }
        assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") }, "bed: the server's address")
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }, "bed: trusted") }
        assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) }, "bed: an account here")
        assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), alice, true) }, "bed: sign-up started")
        val code = instance.codes.getValue(alice)
        assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), code) }, "bed: the code")
        assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "Alice", strong, true)) }, "bed: the account")
        val reveal = at<EntryScreen.Kit>().kit
        val doc = assertNotNull(api.kit.kitDocument(reveal), "bed: the kit")
        step { kit.proceedToConfirm(reveal) }
        val confirm = at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) }, "bed: the kit typed back")
        step { lock() }
        assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked, "bed: locked"), strong) }, "bed: unlocked")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the vault is open")
    }

    /** Cache files in memory that answer as durable (the copy is "at rest"), as the phone's database files are. */
    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()

        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    /** [instance] with an item plane that keeps what is pushed: the personal vault's row and its items. */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        private var rev = 1L
        private val items = ArrayList<SyncItem>()

        /** Runs once, before the next sync is answered; the answer waits for it. */
        var duringNextSync: (suspend () -> Unit)? = null

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    duringNextSync?.let { hold ->
                        duringNextSync = null
                        hold()
                    }
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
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
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
    }

    private companion object {
        /** How long a held opening may take to come to its hold or to its end. */
        const val WAIT_MS = 30_000L
    }
}
