package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.TokenPair
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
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
 * A sign-out ends every sign-in of this device at its server whenever it reaches the server: a kept access token that has
 * lapsed (the server's `401`) is renewed once with the kept refresh token, and the logout goes again with the fresh one.
 * Whatever the server's side came to, the session ends on this device as the person's own act, and the sign-out answers
 * what came of the server's side.
 */
class SignOutRenewsLapsedAccessTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Env(val server: FakeInstance, val transport: BearerTransport, val keeper: SessionKeeper, val deviceId: String) {
        /** Every end the keeper told as not asked for (the server's end of the session). */
        val told = ArrayList<SessionEndReason>()
        val stale: String get() = "at-$deviceId"
        val refresh: String get() = "rt-$deviceId"
    }

    private suspend fun env(): Env {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val transport = BearerTransport(mapOf(server.origin to server))
        val trust = server.pinnedTrust(state)
        val keeper = SessionKeeper(transport, MemoryDeviceState(), state, trust, crypto)
        val o = WireOnboarding(server.origin, keeper.clientFor(server.origin), trust, KnownDevices(state, crypto), keeper, crypto, state, "android", "Pixel",
            { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        o.signupStart("alice@example.com", true)
        val t = assertIs<SignupVerify.Ticket>(o.signupVerify("alice@example.com", "482915"))
        val form = RegistrationForm("alice@example.com", "Alice", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(t), form))
        val kept = assertNotNull(keeper.session)
        // The server holds the session it issued as live (the fake keeps no list of its own unless it counts sessions).
        server.live["rt-${kept.deviceId}"] = FakeInstance.Live(kept.userId, kept.deviceId, "at-${kept.deviceId}")
        return Env(server, transport, keeper, kept.deviceId).also { e -> keeper.onEnded = { e.told += it } }
    }

    /** The server's renewal: the session of the refresh token is replaced by a new one of the same device, as a refresh does there. */
    private fun Env.renewing() {
        transport.refreshAnswer = { rt ->
            val old = server.live.remove(rt)
            if (old == null) {
                WireResult.Refused(401, WireError("invalid_refresh", "m"))
            } else {
                val pair = TokenPair("fresh-$rt", "next-$rt")
                server.live[pair.refreshToken] = FakeInstance.Live(old.userId, old.deviceId, pair.accessToken)
                WireResult.Ok(WireJson.json.encodeToString(TokenPair.serializer(), pair), 200)
            }
        }
    }

    /** The sign-out's answer, read by its name: this file also builds against a sign-out that answers nothing. */
    private fun named(outcome: Any?): String = outcome.toString()

    private fun Env.signedOutAtServer(): Boolean = server.live.values.none { it.deviceId == deviceId }

    /** The session is gone on this device as the person's own sign-out: the same end, the same own-end record, and nothing told as the server's end. */
    private fun Env.endedAsOwnAct() {
        assertNull(keeper.session, "the session is gone on this device")
        assertEquals(KeptPhase.NONE, keeper.phase.value)
        assertEquals(SessionEndReason.SIGNED_OUT, keeper.lastEnd)
        val own = keeper.ownEnds().single()
        assertEquals(server.origin, own.origin)
        assertEquals(SessionEndReason.SIGNED_OUT.name, own.why, "noted as the person's own sign-out")
        assertTrue(told.isEmpty(), "nothing was told as the server's end: $told")
    }

    @Test fun aLapsedAccessIsRenewedOnceAndTheLogoutGoesWithTheFreshToken() = runBlocking<Unit> {
        val e = env()
        e.renewing()
        e.transport.expired += e.stale
        val outcome = e.keeper.signOut()
        assertEquals(listOf<String?>(e.stale, "fresh-${e.refresh}"), e.transport.bearersFor(WireRoute.LOGOUT), "the logout went again with the fresh token")
        assertEquals(listOf(e.refresh), e.transport.refreshTokensReceived, "renewed once, with the kept refresh token")
        assertTrue(e.signedOutAtServer(), "every session of the device ended at the server")
        assertEquals("ENDED", named(outcome))
        e.endedAsOwnAct()
    }

    @Test fun aLapsedAccessWhoseRenewalIsRefusedIsAlreadyEndedAndStillTheOwnEnd() = runBlocking<Unit> {
        val e = env()
        e.transport.refreshAnswer = { WireResult.Refused(401, WireError("invalid_refresh", "m")) }
        e.transport.expired += e.stale
        val outcome = e.keeper.signOut()
        assertEquals(listOf(e.refresh), e.transport.refreshTokensReceived, "renewed once, with the kept refresh token")
        assertEquals(listOf<String?>(e.stale), e.transport.bearersFor(WireRoute.LOGOUT), "no second logout without a fresh token")
        assertEquals("ALREADY_ENDED", named(outcome))
        e.endedAsOwnAct()
    }

    @Test fun aRenewalWithNoAnswerIsNoAnswerAndTheLocalEndIsStillDone() = runBlocking<Unit> {
        val e = env()
        e.transport.loseAnswers = 1
        e.transport.expired += e.stale
        val outcome = e.keeper.signOut()
        assertEquals(listOf(e.refresh), e.transport.refreshTokensReceived, "renewed once, with the kept refresh token")
        assertEquals("NO_ANSWER", named(outcome))
        e.endedAsOwnAct()
    }

    @Test fun theDeferredLogoutOfEndNowRenewsALapsedAccessWithTheTokensItCaptured() = runBlocking<Unit> {
        val e = env()
        e.renewing()
        e.transport.expired += e.stale
        val logout = assertNotNull(e.keeper.endNow())
        assertNull(e.keeper.session, "the session is gone here before anything is sent")
        assertTrue(e.transport.bearersFor(WireRoute.LOGOUT).isEmpty())
        val outcome = logout()
        assertEquals(listOf<String?>(e.stale, "fresh-${e.refresh}"), e.transport.bearersFor(WireRoute.LOGOUT), "the logout went again with the fresh token")
        assertEquals(listOf(e.refresh), e.transport.refreshTokensReceived, "renewed once, with the captured refresh token")
        assertTrue(e.signedOutAtServer(), "every session of the device ended at the server")
        assertEquals("ENDED", named(outcome))
        e.endedAsOwnAct()
    }

    @Test fun aLiveAccessSendsOneLogoutAndNoRefresh() = runBlocking<Unit> {
        val e = env()
        val outcome = e.keeper.signOut()
        assertEquals(listOf<String?>(e.stale), e.transport.bearersFor(WireRoute.LOGOUT))
        assertTrue(e.transport.sent.none { it.route == WireRoute.REFRESH }, "no refresh")
        assertTrue(e.signedOutAtServer(), "every session of the device ended at the server")
        assertEquals("ENDED", named(outcome))
        e.endedAsOwnAct()
    }
}
