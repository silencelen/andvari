package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A sign-out on a keeper that keeps no session has nothing to sign out: it sends nothing and answers `NO_SESSION`, never
 * `NOT_SENT`, which is a kept session's sign-out its server did not confirm (the first screen says so of that one). The
 * answer is read by its name, so this file also builds where that value is missing.
 */
class SignOutWithNoSessionKeptTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Env(val transport: BearerTransport, val keeper: SessionKeeper, val onboarding: WireOnboarding)

    /** A keeper over a pinned origin, built as [SignOutRenewsLapsedAccessTest] builds it, that keeps no session yet. */
    private suspend fun env(): Env {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val transport = BearerTransport(mapOf(server.origin to server))
        val trust = server.pinnedTrust(state)
        val keeper = SessionKeeper(transport, MemoryDeviceState(), state, trust, crypto)
        val o = WireOnboarding(server.origin, keeper.clientFor(server.origin), trust, KnownDevices(state, crypto), keeper, crypto, state, "android", "Pixel",
            { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        return Env(transport, keeper, o)
    }

    /** The sign-up, which keeps its session. */
    private suspend fun Env.signedUp() {
        onboarding.signupStart("alice@example.com", true)
        val t = assertIs<SignupVerify.Ticket>(onboarding.signupVerify("alice@example.com", "482915"))
        val form = RegistrationForm("alice@example.com", "Alice", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
        assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(t), form))
        assertNotNull(keeper.session, "the sign-up keeps its session")
    }

    private fun Env.routesSentSince(from: Int): List<WireRoute> = transport.sent.drop(from).map { it.route }

    /** Attack: NOT_SENT (which puts the "not confirmed" line on the first screen) from a keeper that never kept a session, or a request sent. */
    @Test fun aKeeperThatNeverKeptASessionAnswersNoSessionAndSendsNothing() = runBlocking<Unit> {
        val e = env()
        assertNull(e.keeper.session, "no session kept")
        val from = e.transport.sent.size
        val outcome = e.keeper.signOut()
        assertEquals("NO_SESSION", outcome.name, "the sign-out with no session kept")
        assertEquals(emptyList<WireRoute>(), e.routesSentSince(from), "nothing was sent")
    }

    /** Attack: NOT_SENT from a sign-out after the session already ended on this device, or a second logout sent. */
    @Test fun aSignOutAfterTheSessionEndedHereAnswersNoSessionAndSendsNothing() = runBlocking<Unit> {
        val e = env()
        e.signedUp()
        assertEquals("ENDED", e.keeper.signOut().name, "the first sign-out")
        assertNull(e.keeper.session, "the session is gone on this device")
        val from = e.transport.sent.size
        val outcome = e.keeper.signOut()
        assertEquals("NO_SESSION", outcome.name, "the sign-out with no session kept")
        assertEquals(emptyList<WireRoute>(), e.routesSentSince(from), "nothing was sent")
    }
}
