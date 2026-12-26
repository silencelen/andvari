package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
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
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Locked, the account's own copy at rest holding a change the server never took, and no other record of unsent work:
 * "Don't keep me signed in", answered to the no-key-store question, asks first with the locked line and deletes
 * nothing. Over the real engine and this computer's real files, no key store. Control: locked with nothing queued and
 * no records, the switch goes off at once, as before.
 */
class KeepOffLockedCopyQueueTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** The approved line while the vault is locked and a record of unfinished work lies on this computer. */
        const val LOCKED_LINE = "While the vault is locked, andvari can't tell what saves, changes or messages this computer kept for later. Turning this off now deletes them for good. To keep them, cancel and unlock first."
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server; once [offline], a sync or a send gets no answer, so a change stays queued in the copy. */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var offline = false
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
            if (offline && (route == WireRoute.SYNC || route == WireRoute.PUSH)) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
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

    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    private class Run(val dir: File, val instance: FakeInstance, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer)

    private fun start(name: String): Run {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-keepoff-copyqueue-$name").toFile()
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(dir, instance, home, api, m, files, server)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** Signed up, the switch on (a file only this account can read: no key store here), the copy at rest, its vault open. */
    private suspend fun Run.copyAtRest() {
        signUp(api)
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
        assertTrue(home.vaultFileOnDisk(), "the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
    }

    /** Whether the account's copy at rest holds a change never sent, read as core reads it with no key. */
    private fun Run.copyHoldsUnsent(): Boolean? {
        val (name, user) = assertNotNull(files.last)
        return home.cacheFiles.holdsUnsent(name, user)
    }

    private fun Run.workRecordAtRest(): Boolean {
        val (_, user) = assertNotNull(files.last)
        return home.content.stores.workAtRest(instance.origin, user)
    }

    private fun sha256(b: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Every file and folder under the app's folder, by path, each file with its bytes' sha256. */
    private fun files(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it != dir }.associate { f ->
            (f.relativeTo(dir).invariantSeparatorsPath + if (f.isDirectory) "/" else "") to (if (f.isFile) sha256(f.readBytes()) else "")
        }.toSortedMap()

    /** The lines the question draws, in order, as their English text. */
    private fun said(ask: KeepOffCheck): List<String> =
        keepOffParts(ask, contentOpen = true).filterIsInstance<KeepOffPart.Said>().map { it.line.english }

    /** The no-key-store question raised (its "Keep me signed in" asked for again, no key store here). */
    private fun Run.questionUp() {
        m.setKeepSignIn(true)
        assertTrue(m.noKeyStoreQuestion.value, "bed: the no-key-store question is up")
    }

    @Test
    fun lockedWithAChangeQueuedInTheCopyDontKeepMeSignedInAsksWithTheLockedLineAndDeletesNothing() = runBlocking<Unit> {
        val r = start("queued")
        r.copyAtRest()
        r.server.offline = true
        assertNotNull(r.api.content).saveLogin(null, login("Offline"), null)
        r.lock()
        assertEquals(true, r.copyHoldsUnsent(), "bed: the copy at rest holds a change the server never took")
        assertFalse(r.workRecordAtRest(), "bed: no record of unsent work beside the copy")
        r.questionUp()
        val before = files(r.dir)
        r.m.answerNoKeyStore(false)?.join()
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(before, files(r.dir), "locked, a change queued in the copy: nothing is deleted, every file as it was by path and sha256")
        assertTrue(r.m.keepSignIn.value, "the switch stays on while it asks")
        val ask = assertNotNull(r.m.keepOffAsked.value, "the switch-off asks first")
        assertEquals(listOf(LOCKED_LINE), said(ask), "the locked line")
        r.m.keepOffStay()
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepSignIn.value, "Cancel leaves the switch on")
        assertEquals(before, files(r.dir), "Cancel deletes nothing")
        assertEquals(true, r.copyHoldsUnsent(), "the change still waits in the copy")
    }

    @Test
    fun lockedWithNothingQueuedAndNoRecordsDontKeepMeSignedInSwitchesOffAtOnce() = runBlocking<Unit> {
        val r = start("control")
        r.copyAtRest()
        r.lock()
        assertEquals(false, r.copyHoldsUnsent(), "bed: nothing queued in the copy")
        assertFalse(r.workRecordAtRest(), "bed: no record of unsent work")
        r.questionUp()
        r.m.answerNoKeyStore(false)?.join()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value, "nothing is asked")
        assertFalse(r.m.keepSignIn.value, "the switch goes off at once")
    }
}
