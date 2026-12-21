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
import kotlin.test.assertTrue

/**
 * The lock's record of what it cut short (kinds and numbers, no copy of anything in the vault) lies on disk whatever
 * "Keep me signed in" says, as core documents it ([ContentStores]: "under every policy"). Over the real engine and this
 * computer's real files: an item with a distinctive name and typed markers is in the vault, an editor of a new item
 * holds work not saved when the vault locks, and the app then ends without quitting (no close: a second start over the
 * same folder, as a crash or a kill leaves it). The record is a file after the lock, only its owner may read or write
 * it, its bytes hold none of the item's name, the typed markers or the account's address (read as plain text and as
 * UTF-8), and the opening after the restart tells the cut.
 * - The switch off from the start (the default): the restart opens on the sign-in, and the sign-in tells the cut.
 * - The control, the switch on: the restart opens on the lock screen, and the unlock tells the cut.
 */
class KeepOffUnsavedOnDiskTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** The item's distinctive name, and what was typed into its other fields. */
        const val ITEM_NAME = "Quillmarsh"
        const val USER_MARK = "zorvexmark"
        const val NOTE_MARK = "ploverline typed here"
        const val URL_MARK = "https://quillmarsh.test"

        /** A record of what a lock cut short, by its name: `kept-<the copy's key>-unsaved`. */
        val UNSAVED_NAME = Regex("^kept-[0-9A-Fa-f]{32}" + Regex.escape(ContentStores.UNSAVED) + "$")
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server (as the switch-off tests have it). */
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

    private fun world(name: String): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-unsaved-$name").toFile(), instance, ItemServer(instance))
    }

    /** One start of the app over the world's folder, as the switch-off tests build it. */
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

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** A sign-in with the password at the world's own server, as after a start with no kept sign-in. */
    private suspend fun Run.signIn(w: World) {
        api.entry.openSignIn(api.at())
        api.entry.openPasswordSignIn(api.at())
        assertEquals(ServerResult.DONE, api.entry.chooseOwnServer(api.at(), w.instance.origin))
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, api.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.DONE, api.entry.submitSignIn(api.at(), EMAIL, strong))
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    private fun Run.lockCut(): List<String> = api.content?.state?.lockCut.orEmpty().map { it.kind.name }

    /** Every file and folder under the app's folder, by path (a folder ends in a slash). */
    private fun paths(dir: File): Set<String> =
        dir.walkTopDown().filter { it != dir }.map { it.relativeTo(dir).invariantSeparatorsPath + if (it.isDirectory) "/" else "" }.toSortedSet()

    /**
     * Signed up, the switch on where [keep] and off (the default) otherwise; locked and unlocked; an item with a
     * distinctive name saved; an editor of a new item with work not saved; the lock; then the app ends without quitting
     * and starts again over the same folder.
     */
    private suspend fun cutThenEnd(name: String, keep: Boolean) {
        val what = if (keep) "the switch on" else "the switch off"
        val w = world(name)
        val first = start(w)
        signUp(first.api)
        first.m.onSnapshot(first.api.snapshot)
        if (keep) {
            first.m.setKeepSignIn(true)
            first.m.answerNoKeyStore(true)
        }
        assertEquals(keep, first.m.keepSignIn.value, "$what: the switch as set")
        first.lock()
        first.unlock()
        val c = assertNotNull(first.api.content, "$what: the vault is open")
        // An item with a distinctive name and typed markers, in the vault when the lock cuts the editor.
        val login = LoginInput(ITEM_NAME, USER_MARK, "pw-$ITEM_NAME", listOf(URL_MARK), NOTE_MARK, "", false)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login, null), "$what: the item is saved")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "$what: the item is sent")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        first.lock()
        // The app ends here without quitting: nothing is closed, as a crash or a kill leaves it.
        val records = w.dir.walkTopDown().filter { it.isFile && UNSAVED_NAME.matches(it.name) }.toList()
        assertEquals(1, records.size, "$what: the lock's record of what it cut short lies on disk; remaining: ${paths(w.dir)}")
        val record = records.single()
        first.files.last?.let { (fileName, _) ->
            val key = fileName.removePrefix("vault-").removeSuffix(".db")
            assertEquals("kept-$key${ContentStores.UNSAVED}", record.name, "$what: the record is the copy's own")
        }
        val perms = runCatching { java.nio.file.Files.getPosixFilePermissions(record.toPath()) }.getOrNull()
        if (perms != null) {
            assertTrue(perms.none { it.name.startsWith("GROUP_") || it.name.startsWith("OTHERS_") }, "$what: only its owner may read or write the record; it has $perms")
        }
        // Kinds and numbers only: nothing of the item or of what was typed, read as plain text and as UTF-8.
        val bytes = record.readBytes()
        val plain = String(bytes, Charsets.ISO_8859_1)
        val utf8 = String(bytes, Charsets.UTF_8)
        for (mark in listOf(ITEM_NAME, USER_MARK, NOTE_MARK, URL_MARK, EMAIL)) {
            assertFalse(plain.contains(mark, ignoreCase = true), "$what: the record's bytes as plain text hold '$mark'")
            assertFalse(utf8.contains(mark, ignoreCase = true), "$what: the record's bytes as UTF-8 hold '$mark'")
        }

        val s = start(w)
        if (keep) {
            assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "$what: the restart opens on the lock screen")
            s.unlock()
        } else {
            assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "$what: the restart opens on the sign-in")
            s.signIn(w)
        }
        assertTrue("ADDING" in s.lockCut(), "$what: the opening after the restart tells what the lock cut short; told: ${s.lockCut()}")
    }

    @Test
    fun theSwitchOffAnEndWithoutQuittingStillLetsTheNextOpeningTellWhatTheLockCutShort() = runBlocking<Unit> {
        cutThenEnd("off", keep = false)
    }

    @Test
    fun controlTheSwitchOnTheSameEndLetsTheNextUnlockTellWhatTheLockCutShort() = runBlocking<Unit> {
        cutThenEnd("on", keep = true)
    }
}
