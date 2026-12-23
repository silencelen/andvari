package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The person edits a login in the editor (or makes a new one there) and presses Save. While the save's change is on its
 * way to the server and its answer is not back yet, they sign out, delete the account, or press "Forget this server".
 * Each of those ends deletes what waits on this device, and goes without asking when its count of unsent changes is
 * none. As far as this device knows the change is not on the server yet: if its answer never comes, the change lives
 * only here. A count of none would let the end delete it without a word, a silent loss. So each end must count it (one
 * or more), or say it cannot tell (null); either way the end asks first.
 *
 * Each case runs on a phone, whose records lie at rest, and on a computer with "Keep me signed in" off, whose records
 * are held in memory.
 */
class EngineEndsCountDuringAnEditorSaveTest {
    private val crypto = createCryptoProvider()

    /** Where the records lie: at rest on a phone, in memory on a computer with the switch off. */
    private enum class Device { PHONE, COMPUTER_SWITCH_OFF }

    /** The rig's server, with a hook that can keep a request waiting before the server answers it. */
    private class HoldingServer(val inner: RestoredStopRig.Server) : WireClient by inner {
        /** Run before each request reaches the server; null: nothing waits. */
        var hold: (suspend (WireRoute) -> Unit)? = null

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> {
            hold?.invoke(route)
            return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
        }

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> {
            hold?.invoke(route)
            return inner.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    /** Signed up and opened again over a server that can hold a request: the vault is open. Built as the rig builds its own. */
    private suspend fun env(device: Device): Pair<Env, HoldingServer> {
        val desktop = device == Device.COMPUTER_SWITCH_OFF
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance).also { it.fileMaxBytes = 1_000_000 }
        val holding = HoldingServer(server)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(if (desktop) AppPlatform.LINUX else AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to holding)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = (if (desktop) EngineDesktopAppApi(engine) else EngineAppApi(engine)).also { it.start() }
        val e = Env(instance, server, files, state, secure, records, queue, consent, app, stop)
        if (desktop) e.consent.on = false
        e.signUp()
        e.app.lock()
        e.unlock()
        return e to holding
    }

    /** The three ends' counts: the sign-out's, the account deletion's and the forget's (the kept account at its server). */
    private fun Env.ends(): Triple<Int?, Int?, Int?> {
        val (o, _) = account()
        return Triple(app.signOutCheck()?.unsentChanges, app.endCounts().first, app.stopForForgetting(o).count)
    }

    private fun Triple<Int?, Int?, Int?>.say(): String = "sign-out=$first delete=$second forget=$third"

    /**
     * The editor opens on a login ([newItem]: on a new one), and its save goes with the push of its change held at the
     * server: the three counts are read while it is held, then the server answers and the save ends.
     */
    private fun heldCase(newItem: Boolean, device: Device) = runBlocking<Unit> {
        val what = (if (newItem) "a new login saved from the editor" else "an existing login edited and saved") + ", $device"
        val (e, server) = env(device)
        val c = assertNotNull(e.app.content, "bed: $what: the vault is open")
        val itemId: String? = if (newItem) null else {
            assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null), "bed: $what: the login is added")
            c.state.items.single { it.name == "Bank" }.itemId
        }
        // The editor opens, as the app opens it on the login (or on a new one).
        c.openAttachmentDraft(itemId)
        assertEquals("sign-out=0 delete=0 forget=0", e.ends().say(), "bed: $what: nothing waits before the save")
        val input = if (newItem) login("Doc") else login("Bank").let { LoginInput(it.name, "me.home", it.password, it.uris, it.notes, it.totp, it.favorite) }

        val (counts, answer) = withTimeout(60_000) {
            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                var pushHeld = false
                server.hold = { route ->
                    if (route == WireRoute.PUSH && !entered.isCompleted) {
                        pushHeld = true
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val save = async {
                    try {
                        runCatching { c.saveLogin(itemId, input, null) }
                    } finally {
                        entered.complete(Unit)
                    }
                }
                entered.await()
                val read = if (pushHeld) e.ends() else null
                release.complete(Unit)
                val ended = save.await()
                server.hold = null
                read to ended
            }
        }

        val held = assertNotNull(counts, "bed: $what: the save's push went and was held before its answer (the save answered $answer)")
        println("held counts: $what: ${held.say()}")
        val (s, d, f) = held
        assertTrue(s != 0 && d != 0 && f != 0, "$what: while the save's push awaits its answer, no end may count none: ${held.say()}")
        assertTrue(answer.isSuccess, "$what: the save does not throw: ${answer.exceptionOrNull()}")
        assertEquals(ActionResult.Ok, answer.getOrThrow(), "$what: the save finished once the server answered")
    }

    @Test fun anExistingLoginsSaveInFlightIsCountedByEveryEndOnAPhone() = heldCase(newItem = false, Device.PHONE)

    @Test fun anExistingLoginsSaveInFlightIsCountedByEveryEndOnAComputerWithTheSwitchOff() = heldCase(newItem = false, Device.COMPUTER_SWITCH_OFF)

    @Test fun aNewLoginsSaveInFlightIsCountedByEveryEndOnAPhone() = heldCase(newItem = true, Device.PHONE)

    @Test fun aNewLoginsSaveInFlightIsCountedByEveryEndOnAComputerWithTheSwitchOff() = heldCase(newItem = true, Device.COMPUTER_SWITCH_OFF)
}
