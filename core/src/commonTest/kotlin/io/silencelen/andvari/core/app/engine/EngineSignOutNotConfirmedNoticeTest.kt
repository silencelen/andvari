package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.ORIGIN_STOPPED
import io.silencelen.andvari.core.client.net.TokenSource
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.WireTransport
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The person's own sign-out on device B, whose logout the server answers as each case says. One its server did not
 * confirm (no answer, a refusal, nothing sent) ends on this device, and the first screen says once that the sign-in may
 * still be live there; one the server ended, or found already ended, says nothing. The notice is read by its name.
 */
class EngineSignOutNotConfirmedNoticeTest {
    private val notConfirmed = "SIGN_OUT_NOT_CONFIRMED"

    /**
     * The test transport answers the logout and its renewal itself, so those two never reach [A359Rig.front]; this one asks
     * the front's [A359Front.answer] for them first, and hands every route on to the test transport.
     */
    private class FrontAnswersSignOut(private val front: A359Front, private val inner: WireTransport) : WireTransport by inner {
        val sent = ArrayList<WireRoute>()

        override fun open(origin: String, tokens: TokenSource?): WireClient = Asked(inner.open(origin, tokens))

        private inner class Asked(private val c: WireClient) : WireClient by c {
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                sent += route
                val mine = if (route == WireRoute.LOGOUT || route == WireRoute.REFRESH) front.answer(route) else null
                return mine ?: c.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /**
     * [server]: the test transport, which answers the logout and its renewal for the server. [ended]: the refresh token of
     * B's session that the server ended before the sign-out, where it did.
     */
    private class Out(val b: EngineAppApi, val sent: List<WireRoute>, val server: BearerTransport, val ended: String?)

    private inline fun <reified T : EntryScreen> at(b: EngineAppApi): T = assertIs<T>(b.snapshot.entry, "on ${b.snapshot.entry}")

    /** Device B: the rig's password sign-in through [A359Rig.front], over [t]. */
    private suspend fun signIn(r: A359Rig, t: FrontAnswersSignOut): EngineAppApi {
        val b = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", t, MemoryDeviceState(), MemoryDeviceState(), r.crypto,
                { r.s.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
        b.entry.openSignIn(at(b))
        b.entry.openPasswordSignIn(at(b))
        assertEquals(ServerResult.DONE, b.entry.chooseOwnServer(at(b), r.s.origin))
        (b.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, b.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.DONE, b.entry.submitSignIn(at(b), "alice@example.com", r.strong))
        assertEquals(AppPhase.UNLOCKED, b.snapshot.phase)
        return b
    }

    /**
     * Device B, signed in beside A's sign-up, signs out while the server in front answers as [answer] says. [endedFirst]:
     * the server ends B's session itself before the sign-out ([endAtTheServer]).
     */
    private suspend fun signedOut(endedFirst: Boolean = false, answer: (WireRoute) -> WireResult<Nothing>?): Out {
        val r = A359Rig()
        r.signUp()
        // From here on the server keeps each session it opens in its live list, so that B's can be ended there.
        if (endedFirst) r.s.countSessions = true
        val server = BearerTransport(mapOf(r.s.origin to r.front))
        val t = FrontAnswersSignOut(r.front, server)
        val b = signIn(r, t)
        val ended = if (endedFirst) endAtTheServer(r, server, b) else null
        val from = t.sent.size
        r.front.answer = answer
        assertEquals(PlainResult.DONE, b.signOut(), "the sign-out")
        r.front.answer = { null }
        val sent = t.sent.drop(from)
        assertTrue(WireRoute.LOGOUT in sent, "the logout was tried: $sent")
        assertEquals(AppPhase.ENTRY, b.snapshot.phase, "signed out on this device")
        assertNull(b.keeper.session, "no session kept on this device")
        return Out(b, sent, server, ended)
    }

    /**
     * The server ends B's one session itself, as removing the device on another device does: the session leaves the
     * server's live list, and from then on the server answers its access token `401` and refuses its refresh token. The
     * test transport answers the logout and the renewal for the server, so it is told the same; the logout's `401` then
     * meets the client that renews, as the server's own answer does. Answers the session's refresh token.
     */
    private fun endAtTheServer(r: A359Rig, server: BearerTransport, b: EngineAppApi): String {
        val device = assertNotNull(b.keeper.session, "B keeps its session").deviceId
        val (refresh, live) = r.s.live.entries.single { it.value.deviceId == device }.toPair()
        r.s.live.remove(refresh)
        assertTrue(r.s.live.values.none { it.deviceId == device }, "no session of B is live at the server")
        server.expired += live.accessToken
        // The server holds no live session for B's refresh token any more: a renewal is refused, as the server does.
        server.refreshAnswer = { WireResult.Refused(401, WireError(WireErrors.INVALID_REFRESH, "m")) }
        return refresh
    }

    private fun firstRun(b: EngineAppApi): EntryScreen.FirstRun = assertIs(b.snapshot.entry, "the first screen: ${b.snapshot.entry}")

    private fun saysNotConfirmed(b: EngineAppApi, what: String) =
        assertEquals(notConfirmed, firstRun(b).notice?.name, "$what: the first screen's notice")

    /** Attack: no notice after a logout that got no answer, or one the dismiss does not take away. */
    @Test fun noAnswerToTheLogoutSaysSoUntilDismissed() = runBlocking<Unit> {
        val out = signedOut { if (it == WireRoute.LOGOUT) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else null }
        saysNotConfirmed(out.b, "no answer")
        out.b.entry.dismissNotice(firstRun(out.b))
        assertNull(firstRun(out.b).notice, "the dismiss takes it away")
    }

    /** Attack: no notice after a logout the server refused. */
    @Test fun aRefusedLogoutSaysSo() = runBlocking<Unit> {
        val out = signedOut { if (it == WireRoute.LOGOUT) WireResult.Refused(503, WireError("unavailable", "m")) else null }
        saysNotConfirmed(out.b, "refused")
    }

    /** Attack: no notice after a logout the origin guard's answer stopped (nothing sent). */
    @Test fun aLogoutNotSentSaysSo() = runBlocking<Unit> {
        val out = signedOut { if (it == WireRoute.LOGOUT) WireResult.Refused(0, WireError(ORIGIN_STOPPED, "m")) else null }
        saysNotConfirmed(out.b, "not sent")
    }

    /** Attack: a notice after a logout the server took. */
    @Test fun aLogoutTheServerTookSaysNothing() = runBlocking<Unit> {
        val out = signedOut { null }
        assertNull(firstRun(out.b).notice, "ended: no notice")
    }

    /**
     * Attack: a notice after a logout whose renewal found the session already ended at the server. The server ended B's
     * session before the sign-out, so the logout meets the server's own `401`, the keeper renews once, and the server
     * refuses the renewal.
     */
    @Test fun aSessionAlreadyEndedAtTheServerSaysNothing() = runBlocking<Unit> {
        val out = signedOut(endedFirst = true) { null }
        assertTrue(WireRoute.REFRESH in out.sent, "the renewal was tried: ${out.sent}")
        assertEquals(listOfNotNull(out.ended), out.server.refreshTokensReceived, "renewed once, with the refresh token of B's ended session")
        assertNull(firstRun(out.b).notice, "already ended: no notice")
    }
}
