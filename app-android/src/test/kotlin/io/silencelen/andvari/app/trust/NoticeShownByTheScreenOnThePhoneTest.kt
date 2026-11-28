package io.silencelen.andvari.app.trust

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The phone's part that reports the vault list's notice as shown: the real [NoticeOnShow] in a real composition (the
 * runtime only, no layout), told by a list state that is at its top or scrolled away, over the app's own model and the
 * shared code's real engine. Every case is bounded in time.
 */
class NoticeShownByTheScreenOnThePhoneTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var onPush: (() -> WireResult<Nothing>?)? = null
        var forbid = false

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.CLIENT_POLICY -> if (forbid) ok(policy()) else instance.call(route, pathParams, query, bodyJson, authenticated, decode)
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
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    onPush?.let { hook -> onPush = null; hook()?.let { return it } }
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
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private val opened = ArrayList<EngineAppApi>()
    private val clock = LongArray(1)
    private val reports = ArrayList<Long>()

    private fun recording(api: AppApi): AppApi = object : AppApi by api {
        private var last: Pair<VaultContent, VaultContent>? = null
        override val content: VaultContent?
            get() {
                val raw = api.content ?: return null
                last?.let { if (it.first === raw) return it.second }
                val wrapped = object : VaultContent by raw {
                    override fun noticeShown(token: Long) {
                        reports += token
                        raw.noticeShown(token)
                    }
                }
                last = raw to wrapped
                return wrapped
            }
    }

    private fun model(api: AppApi): TrustModel =
        TrustModel(recording(api), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { clock[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    private fun TrustModel.seconds(n: Int) {
        for (i in 1..n) {
            clock[0] += 1000
            tick()
        }
    }

    private fun app(server: Server, transport: BearerTransport, platform: AppPlatform): EngineAppApi = EngineAppApi(
        AppEngine(
            platform, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = Files(), keepsAtRest = { true },
        ),
    ).also { opened += it }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: AppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), alice, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private suspend fun signIn(a: AppApi, server: Server, transport: BearerTransport): SignInAnswer {
        transport.expired.clear()
        transport.refreshAnswer = null
        val form = when (val now = a.snapshot.entry) {
            is EntryScreen.SignIn -> now
            else -> {
                if (a.snapshot.phase == AppPhase.LOCKED) a.signInAgain(assertNotNull(a.snapshot.locked))
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), server.instance.origin))
                val gate = a.snapshot.entry
                if (gate is EntryScreen.TrustGate) {
                    assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(gate))
                    a.at<EntryScreen.SignIn>()
                } else assertIs<EntryScreen.SignIn>(gate)
            }
        }
        return a.entry.submitSignIn(form, alice, strong)
    }

    private fun csv(n: Int, prefix: String) = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..n) append("$prefix$i,https://$prefix$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    /** A composition of the runtime alone: it holds no node, and it recomposes when a state it read changes. */
    private class Screen(val composition: Composition, val frames: BroadcastFrameClock) {
        suspend fun settle() {
            repeat(6) { n ->
                Snapshot.sendApplyNotifications()
                repeat(5) { yield() }
                frames.sendFrame(n.toLong())
                repeat(5) { yield() }
            }
        }
    }

    private object NoNodes : Applier<Unit> {
        override val current: Unit = Unit
        override fun down(node: Unit) {}
        override fun up() {}
        override fun insertTopDown(index: Int, instance: Unit) {}
        override fun insertBottomUp(index: Int, instance: Unit) {}
        override fun remove(index: Int, count: Int) {}
        override fun move(from: Int, to: Int, count: Int) {}
        override fun clear() {}
        override fun onBeginChanges() {}
        override fun onEndChanges() {}
    }

    private class Phone(val server: Server, val api: EngineAppApi, val model: TrustModel, val token: Long, val scope: CoroutineScope, val recomposer: Recomposer, val frames: BroadcastFrameClock) {
        /** One window of the app, with its own lifecycle, drawing [content]. */
        suspend fun screen(content: @Composable () -> Unit): Screen =
            Screen(Composition(NoNodes, recomposer).also { it.setContent(content) }, frames).also { it.settle() }
    }

    private fun owner(state: Lifecycle.State): Pair<LifecycleOwner, LifecycleRegistry> {
        lateinit var registry: LifecycleRegistry
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = registry
        }
        registry = LifecycleRegistry.createUnsafe(owner)
        registry.currentState = state
        return owner to registry
    }

    /**
     * The phone's notice bed: an import cut by a lock, the app opened again with the notice on show, the model holding
     * the opening. Bounded: a case that does not end in two minutes is red.
     */
    private fun case(course: suspend Phone.() -> Unit) = try {
        runBlocking<Unit> {
            withTimeout(120_000) {
                val server = Server(FakeInstance(crypto))
                val computer = app(server, BearerTransport(mapOf(server.instance.origin to server)), AppPlatform.WINDOWS)
                computer.start()
                register(computer)
                server.forbid = true
                val transport = BearerTransport(mapOf(server.instance.origin to server))
                val api = app(server, transport, AppPlatform.ANDROID)
                val m = model(api)
                assertEquals(SignInAnswer.DONE, signIn(api, server, transport))
                api.lock()
                assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
                m.onSnapshot(api.snapshot)
                val c0 = assertNotNull(m.content.value, "bed: the model holds the opening")
                assertEquals(ActionResult.Ok, c0.refresh())
                assertEquals(ActionResult.Ok, c0.importCsv(csv(201, "I")))
                server.onPush = { api.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
                runCatching { c0.confirmImport() }
                assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the lock cut the import")
                m.onSnapshot(api.snapshot)
                assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
                m.onSnapshot(api.snapshot)
                val token = assertNotNull(m.content.value?.state?.noticeToken, "bed: the opening tells the notice")
                assertEquals(emptyList(), reports, "bed: nothing reported yet")
                val frames = BroadcastFrameClock()
                withContext(frames) {
                    val recomposer = Recomposer(coroutineContext)
                    val loop = launch { recomposer.runRecomposeAndApplyChanges() }
                    repeat(5) { yield() }
                    try {
                        Phone(server, api, m, token, CoroutineScope(coroutineContext), recomposer, frames).course()
                    } finally {
                        recomposer.cancel()
                        loop.cancel()
                    }
                }
            }
        }
    } finally {
        opened.forEach { runCatching { it.close() } }
        opened.clear()
    }

    /** What the list's header does: tells only while the list cannot scroll backward ([NoticeOnShow] under that gate). */
    @Composable
    private fun Place(model: TrustModel, token: Long, scrolledAway: () -> Boolean) {
        if (!scrolledAway()) NoticeOnShow(model, token)
    }

    @Test
    fun scrolledAwayTheLineStopsCountingAndBackAtTheTopTheTenSecondsStartOverAndItIsReportedOnce() = case {
        val (lifecycleOwner, _) = owner(Lifecycle.State.RESUMED)
        val list = mutableStateOf(false)
        val s = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { list.value } } }
        model.seconds(9)
        assertEquals(emptyList(), reports, "nine seconds at the top: not yet")
        list.value = true
        s.settle()
        model.seconds(30)
        assertEquals(emptyList(), reports, "scrolled away: nothing counts, however long")
        list.value = false
        s.settle()
        model.seconds(9)
        assertEquals(emptyList(), reports, "back at the top the ten seconds start over: the nine before do not count")
        model.seconds(1)
        assertEquals(listOf(token), reports, "reported at its own ten seconds")
        model.seconds(30)
        assertEquals(listOf(token), reports, "once")
        s.composition.dispose()
    }

    @Test
    fun aScrollAwayAfterTheTenSecondsAndBackReportsNothingMore() = case {
        val (lifecycleOwner, _) = owner(Lifecycle.State.RESUMED)
        val list = mutableStateOf(false)
        val s = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { list.value } } }
        model.seconds(10)
        assertEquals(listOf(token), reports)
        list.value = true
        s.settle()
        model.seconds(5)
        list.value = false
        s.settle()
        model.seconds(30)
        assertEquals(listOf(token), reports, "once per token")
        s.composition.dispose()
    }

    @Test
    fun aSecondPlaceDrawingTheLineKeepsTheCountWhileEitherShowsItAndItIsReportedOnce() = case {
        val (lifecycleOwner, _) = owner(Lifecycle.State.RESUMED)
        val first = mutableStateOf(false)
        val second = mutableStateOf(false)
        val a = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { first.value } } }
        val b = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { second.value } } }
        model.seconds(4)
        first.value = true
        a.settle()
        model.seconds(5)
        assertEquals(emptyList(), reports, "nine seconds in all: the second place keeps it going")
        model.seconds(1)
        assertEquals(listOf(token), reports, "the count went on across the first place leaving: reported at ten")
        second.value = true
        b.settle()
        first.value = false
        a.settle()
        model.seconds(30)
        assertEquals(listOf(token), reports, "reported once, whichever place shows it")
        a.composition.dispose()
        b.composition.dispose()
    }

    @Test
    fun withBothPlacesScrolledAwayTheCountEndsAndStartsOverWhenOneComesBack() = case {
        val (lifecycleOwner, _) = owner(Lifecycle.State.RESUMED)
        val first = mutableStateOf(false)
        val second = mutableStateOf(false)
        val a = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { first.value } } }
        val b = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { Place(model, token) { second.value } } }
        model.seconds(6)
        first.value = true
        second.value = true
        a.settle()
        b.settle()
        model.seconds(20)
        assertEquals(emptyList(), reports, "neither place shows it: nothing counts")
        second.value = false
        b.settle()
        model.seconds(9)
        assertEquals(emptyList(), reports, "from zero")
        model.seconds(1)
        assertEquals(listOf(token), reports)
        a.composition.dispose()
        b.composition.dispose()
    }

    @Test
    fun theScreenStartedStoppedAndStartedAgainCountsOnlyWhileItIsInFront() = case {
        val (lifecycleOwner, registry) = owner(Lifecycle.State.CREATED)
        val s = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { NoticeOnShow(model, token) } }
        model.seconds(30)
        assertEquals(emptyList(), reports, "created, not in front: nothing counts")
        registry.currentState = Lifecycle.State.RESUMED
        model.seconds(5)
        registry.currentState = Lifecycle.State.STARTED
        model.seconds(30)
        assertEquals(emptyList(), reports, "stopped in front of the person: the count stopped with it")
        registry.currentState = Lifecycle.State.CREATED
        model.seconds(30)
        assertEquals(emptyList(), reports, "stopped")
        registry.currentState = Lifecycle.State.RESUMED
        model.seconds(9)
        assertEquals(emptyList(), reports, "started again: from zero, the five before do not count")
        model.seconds(1)
        assertEquals(listOf(token), reports)
        s.composition.dispose()
    }

    @Test
    fun nothingIsReportedFromAScreenThatIsGoneAndItsObserverIsGone() = case {
        val (lifecycleOwner, registry) = owner(Lifecycle.State.RESUMED)
        val s = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { NoticeOnShow(model, token) } }
        assertEquals(1, registry.observerCount, "bed: the screen watches its window")
        model.seconds(9)
        s.composition.dispose()
        assertEquals(0, registry.observerCount, "the gone screen watches nothing")
        model.seconds(30)
        assertEquals(emptyList(), reports, "gone: its nine seconds do not carry on")
        registry.currentState = Lifecycle.State.STARTED
        registry.currentState = Lifecycle.State.RESUMED
        model.seconds(30)
        assertEquals(emptyList(), reports, "the window's events tell the model nothing once the screen is gone")
    }

    @Test
    fun aScreenThatIsStoppedAndThenGoneTellsTheModelNotDrawnOnceAndNeverDrawnAgain() = case {
        val (lifecycleOwner, registry) = owner(Lifecycle.State.RESUMED)
        val s = screen { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) { NoticeOnShow(model, token) } }
        model.seconds(3)
        registry.currentState = Lifecycle.State.STARTED
        s.composition.dispose()
        registry.currentState = Lifecycle.State.RESUMED
        model.seconds(30)
        assertEquals(emptyList(), reports, "a screen gone while stopped never counts when the window returns")
    }
}
