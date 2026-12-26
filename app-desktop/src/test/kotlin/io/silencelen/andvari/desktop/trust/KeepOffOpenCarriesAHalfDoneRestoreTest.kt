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
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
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
 * The vault open after a restart over a restore stopped half way: its record lies at rest for the account, readable,
 * and no restore is chosen in this run before the switch-off. The check before "Keep me signed in" goes off takes
 * nothing into the run and changes no file. Turning the switch off with the vault open carries every readable record
 * into memory with no question, so this one too: after the switch-off the record still reads in this run and holds
 * what it held, so choosing the same backup again goes on where the restore stopped instead of storing again what it
 * already stored. Over the real engine and this computer's real files, with the rig of
 * [KeepOffLockedCheckTakesNoWorkTest]. The store's two holders are read by their field names through reflection, since
 * no API lists them.
 */
class KeepOffOpenCarriesAHalfDoneRestoreTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** One restore record, as the restore writes it: a vault was started and none of its batches came back done. */
        const val RECORD = """{"restore-1":"{\"fileId\":\"file-1\",\"started\":[\"vault-1\"],\"restored\":{},\"refused\":{}}"}"""
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server: it answers every push and keeps what was sent. */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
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

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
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

    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    /** One computer: the app's folder and the server it talks to, kept across a restart. */
    private class World(val dir: File, val instance: FakeInstance, val server: ItemServer)

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording)

    private fun world(): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-open-restore").toFile(), instance, ItemServer(instance))
    }

    /** One start of the app over the world's folder, as the model and the real-stores restart tests build it. */
    private fun start(w: World): Run {
        val home = DesktopHome(w.dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(w.instance.origin to w.server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { w.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(w.dir, home, api, m, files)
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

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** Signed up, the switch on for this account (a file only it can read: no key store here), a copy at rest. */
    private suspend fun Run.copyAtRest() {
        signUp(api)
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        assertTrue(home.vaultFileOnDisk(), "the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        lock()
        unlock()
    }

    /** The copy's key in its records' names (`kept-<key>-...` beside `vault-<key>.db`). */
    private fun Run.key(): String = assertNotNull(files.last).first.removePrefix("vault-").removeSuffix(".db")

    /**
     * What this computer's store holds for the run: each of its two holders (records and file sets), copied as it is now,
     * name to the store it holds, read by their field names through reflection.
     */
    private fun Run.held(): Map<String, Map<Any?, Any?>> {
        val c = home.content
        return listOf("records", "blobSets").associateWith { field ->
            LinkedHashMap(c.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(c) as Map<*, *>)
        }
    }

    private fun sha256(b: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Every file and folder under the app's folder, by path (a folder ends in a slash), each file with its bytes' sha256. */
    private fun files(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it != dir }.associate { f ->
            (f.relativeTo(dir).invariantSeparatorsPath + if (f.isDirectory) "/" else "") to (if (f.isFile) sha256(f.readBytes()) else "")
        }.toSortedMap()

    @Test
    fun openAfterARestartTheSwitchOffCarriesAHalfDoneRestoreRecordIntoMemoryAsItWas() = runBlocking<Unit> {
        val w = world()
        val first = start(w)
        first.copyAtRest()
        val name = "kept-${first.key()}${ContentStores.RESTORES}"
        assertTrue(first.home.content.storage.record(name).write(RECORD.encodeToByteArray()), "bed: the restore's record is written")
        first.lock()
        first.api.close()
        assertNotNull(w.dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the first run left the restore's record at rest")

        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "bed: the restart opens on the lock screen")
        assertTrue(s.m.keepSignIn.value, "bed: the switch reads on, the account's own")
        s.unlock()
        assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase, "bed: the vault is open over the copy")

        // The check alone takes nothing into the run and changes no file.
        val heldBefore = s.held()
        val filesBefore = files(w.dir)
        s.api.keepOffCheck()
        assertEquals(heldBefore, s.held(), "the check before the switch-off takes nothing into the run and drops nothing")
        assertEquals(filesBefore, files(w.dir), "the check before the switch-off changes no file, by path and sha256")

        s.m.setKeepSignIn(false)?.join()
        s.m.onSnapshot(s.api.snapshot)
        assertNull(s.m.keepOffAsked.value, "a readable restore record is carried: nothing is asked")
        assertFalse(s.m.keepSignIn.value, "the switch goes off")
        assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase, "the vault goes on in memory")
        assertEquals(RECORD, s.home.content.storage.record(name).read()?.decodeToString(), "the half-done restore's record still reads in this run after the switch-off, as it was")
    }
}
