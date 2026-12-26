package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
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
 * "Keep me signed in" off, the app holding only a line of loss not yet seen (nothing else unsent), and the person quits
 * by the app's own road ([TrustModel.askBeforeQuit], then the question's "Quit anyway" if one is asked; the window's
 * end closes nothing of the engine). Over the real engine and this computer's real files, the next start over the same
 * folder opens on the sign-in, and the opening after it must tell that line, at least as the count the lock's note
 * carries on disk (the mark of unshown lines): the plain line that earlier messages could not be shown.
 */
class KeepOffUnshownLinesAfterQuitTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** A line of loss the person has not seen yet. */
        const val LOSS_LINE = "A change to Doc wasn't saved."

        /** The approved plain line for earlier lines of loss that could not be shown, copied in as a literal. */
        const val PLAIN_LINE = "Some earlier messages about changes that weren't fully saved couldn't be shown."

        /** The lock's note, by its name: `kept-<the copy's key>-unsaved`. */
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

    /** One computer: the app's folder and the server it talks to, kept across a restart. */
    private class World(val dir: File, val instance: FakeInstance, val server: ItemServer)

    private class Run(val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel)

    private fun world(name: String): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-quit-$name").toFile(), instance, ItemServer(instance))
    }

    /** One start of the app over the world's folder, as the switch-off tests build it. */
    private fun start(w: World): Run {
        val home = DesktopHome(w.dir, NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(w.instance.origin to w.server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { w.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(home, api, m)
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

    /**
     * A line of loss said and not yet seen. The bed only: the content's own saying of such a line is reached by its name
     * through reflection and says it, carried until shown, since no road in this world gives a kept save up.
     */
    private fun Run.sayALossLine() {
        val content = assertNotNull(api.content, "bed: the vault is open")
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val say = controller.javaClass.declaredMethods.single { it.name == "say" }.apply { isAccessible = true }
        val kind = assertNotNull(say.parameterTypes[1].enumConstants, "bed: the lines' kinds").first { (it as Enum<*>).name == "RECORDS" }
        say.invoke(controller, LOSS_LINE, kind, emptyList<Any>(), true, emptyList<Any>())
        m.onSnapshot(api.snapshot)
    }

    @Test
    fun theSwitchOffAQuitHoldingOnlyAnUnshownLineLetsTheNextOpeningTellIt() = runBlocking<Unit> {
        val w = world("off")
        val first = start(w)
        signUp(first.api)
        first.m.onSnapshot(first.api.snapshot)
        assertFalse(first.m.keepSignIn.value, "bed: the switch is off, the default")
        first.lock()
        first.unlock()
        first.sayALossLine()
        assertEquals(0, first.api.waitingInMemory(), "bed: nothing else waits unsent")

        // The person's own quit, by the app's road: asked first only where something waits in memory.
        var ended = false
        first.m.quit = { ended = true }
        first.m.askBeforeQuit()
        val asked = first.m.quitAsked.value
        if (asked != null) first.m.quitAfterQuestion()
        assertTrue(ended, "the quit road ends the app; asked first: $asked")
        val notes = w.dir.walkTopDown().filter { it.isFile && UNSAVED_NAME.matches(it.name) }.count()

        val s = start(w)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "the restart opens on the sign-in")
        s.signIn(w)
        val told = s.api.content?.state?.notice
        assertTrue(
            told != null && (LOSS_LINE in told || PLAIN_LINE in told),
            "the opening after the quit tells the unshown line, at least as the note's count; told: $told; the lock's notes on disk after the quit: $notes; asked before quitting: $asked",
        )
        assertEquals(PLAIN_LINE, told, "the opening tells the note's count as the plain line; the lock's notes on disk after the quit: $notes; asked before quitting: $asked")
    }
}
