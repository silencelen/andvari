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
import io.silencelen.andvari.core.app.fromOffer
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
 * Locked after a restart, never unlocked, unsent work at rest: the check before "Keep me signed in" goes off reads the
 * work's records where they lie and takes none of them into the run. So when the question is answered yes, the
 * switch-off deletes them for good, as the locked line says: after it, no record of that work reads through this
 * computer's store in this run, and the store holds none of them. Over the real engine and this computer's real files,
 * with the rig of the locked cases of [KeepOffDeletesNoUnreadWorkTest]. The store's own holders are read by their field
 * names through reflection, since no API lists them.
 */
class KeepOffLockedCheckTakesNoWorkTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** Every one-record store of unsent work, and the offer's marks that go with its sends. */
        val WORK = listOf(
            ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.RESTORES, ContentStores.OFFER_SENDS,
            ContentStores.OFFER_MARKS, ContentStores.UNSHOWN_LINES,
        )
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server, with room for a save's file; an upload of one gets no answer (the bytes call's default). */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        /** Once set, a push gets no answer: the request went and nothing came back, and the server keeps none of it. */
        var answersLost = false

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
                WireRoute.PUSH -> if (answersLost) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else {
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

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer)

    private fun world(name: String): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-locked-check-$name").toFile(), instance, ItemServer(instance))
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
        return Run(w.dir, home, api, m, files, w.server)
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

    /** The names under the app's folder that start with [prefix]. */
    private fun named(dir: File, prefix: String): List<String> = dir.walkTopDown().filter { it.name.startsWith(prefix) }.map { it.name }.sorted().toList()

    /** A new login with a file whose upload gets no answer: the save is kept to finish, in the account's kept-saves record. */
    private suspend fun Run.keepASave() {
        val c = assertNotNull(api.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("doc.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login("Doc"), null))
        assertEquals(1, c.keptSavesWaiting(), "bed: the save is kept to finish")
    }

    /**
     * A first send of the weak-password offer's save that went and whose answer was lost, as its record holds it until the
     * settle sends it again: the offer's form of the login Bank is saved and this world's server gives no answer to a push
     * from then on. The bed's check reads the content's own record of the offer's sends, reached by its field name through
     * reflection, through its own call, picked by its name.
     */
    private suspend fun Run.keepAnOfferSend() {
        val c = assertNotNull(api.content)
        val bank = server.items.single().itemId
        server.answersLost = true
        assertIs<ActionResult.NotDone>(c.saveLogin(bank, login("Bank").fromOffer(), null), "bed: the put went and its answer was lost")
        val content = assertNotNull(api.content)
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val sends = assertNotNull(controller.javaClass.getDeclaredField("offerSends").apply { isAccessible = true }.get(controller), "bed: the content's offer sends")
        val held = sends.javaClass.methods.single { it.name == "held" }.invoke(sends) as Set<*>
        assertEquals(1, held.size, "bed: the send's record is written before it goes")
    }

    /**
     * The names of the records and file sets of [prefix] that this computer's store holds for the run, read from its two
     * holders by their field names through reflection.
     */
    private fun Run.heldWork(prefix: String): List<String> {
        val c = home.content
        fun names(field: String): List<String> =
            (c.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(c) as Map<*, *>).keys.map { it.toString() }
        val kinds = WORK + ContentStores.FILES
        return (names("records") + names("blobSets")).filter { n -> n.startsWith(prefix) && kinds.any { n.endsWith(it) } }.sorted()
    }

    /**
     * A first run keeps unsent work ([keep]) whose records [kept] lie at rest, locks and ends; a second run over the same
     * folder starts on the lock screen and is never unlocked; the switch is turned off, asked with the locked question,
     * and answered yes.
     */
    private fun lockedYesOverWork(name: String, kept: List<String>, keep: suspend Run.() -> Unit) = runBlocking<Unit> {
        val w = world(name)
        val first = start(w)
        first.copyAtRest()
        first.keep()
        val prefix = "kept-${first.key()}"
        first.lock()
        first.api.close()
        val atRest = named(w.dir, prefix)
        for (suffix in kept) assertTrue(prefix + suffix in atRest, "bed: the first run left its $suffix record at rest; at rest: $atRest")

        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "bed: the restart opens on the lock screen")
        assertTrue(s.m.keepSignIn.value, "bed: the switch reads on, the account's own")
        s.m.setKeepSignIn(false)?.join()
        s.m.onSnapshot(s.api.snapshot)
        val ask = assertNotNull(s.m.keepOffAsked.value, "bed: the locked switch-off asks first")
        assertTrue(ask.locked, "bed: the question is the locked one")
        s.m.keepOffConfirmed()?.join()
        s.m.onSnapshot(s.api.snapshot)
        assertNull(s.m.keepOffAsked.value, "yes puts the question away")
        assertFalse(s.m.keepSignIn.value, "yes turns the switch off")
        assertEquals(emptyList(), named(w.dir, prefix).filterNot { it.endsWith(ContentStores.UNSAVED) }, "yes deletes the work's records at rest")

        // The store's holders as the switch-off left them, before the reads below go through the store.
        val held = s.heldWork(prefix)
        val storage = s.home.content.storage
        val readable = WORK.filter { storage.record(prefix + it).read() != null } +
            listOfNotNull(ContentStores.FILES.takeIf { storage.blobs(prefix + ContentStores.FILES).ids().isNotEmpty() })
        assertEquals(emptyList(), readable, "after yes, no record of the work reads through this computer's store in this run; at rest before: $atRest")
        assertEquals(emptyList(), held, "after yes, this computer's store holds no record of the work")
    }

    @Test
    fun lockedAfterARestartYesOverAKeptSaveLeavesNoRecordOfItInTheRun() =
        lockedYesOverWork("saves", listOf(ContentStores.KEPT_SAVES, ContentStores.FILES)) { keepASave() }

    @Test
    fun lockedAfterARestartYesOverAnOfferSendLeavesNoRecordOfItInTheRun() =
        lockedYesOverWork("offer", listOf(ContentStores.OFFER_SENDS)) { keepAnOfferSend() }
}
