package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.originStopped
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.TrustCardChainVerifier
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Design §4.4: the device verifies the server's identity card against its pin before any credential goes there, at
 * every start of the engine. Another server put behind the pinned address (a card chain of its own) receives no
 * bearer and no refresh token; the pin forks, and the session's tokens stay on the device, since they belong to the
 * server that issued them.
 */
class CardBeforeFirstSendTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class World(
        val real: FakeInstance,
        val servers: MutableMap<String, WireClient>,
        val transport: BearerTransport,
        val state: MemoryDeviceState,
        val secure: MemoryDeviceState,
    ) {
        val origin get() = real.origin

        /** A new start of the engine over the same stores: its own trust and keeper, nothing checked yet in it. */
        fun restart(crypto: io.silencelen.andvari.core.crypto.CryptoProvider): SessionKeeper {
            val trust = CardTrust(PinStore(state), TrustCardChainVerifier(crypto), { servers.getValue(it) }, crypto, null, false)
            return SessionKeeper(transport, secure, state, trust, crypto)
        }
    }

    private suspend fun signedUp(): World {
        val real = FakeInstance(crypto)
        val servers = mutableMapOf<String, WireClient>(real.origin to real)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val transport = BearerTransport(servers)
        val trust = CardTrust(PinStore(state), TrustCardChainVerifier(crypto), { servers.getValue(it) }, crypto, null, false)
        val gate = assertIs<FirstPin.NeedsTrustGate>(trust.beginTrustGate(real.origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(trust.confirmTrustGate(gate.confirm))
        val keeper = SessionKeeper(transport, secure, state, trust, crypto)
        val o = WireOnboarding(real.origin, keeper.clientFor(real.origin), trust, KnownDevices(state, crypto), keeper, crypto, state, "android", "Pixel",
            { real.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        o.signupStart("alice@example.com", true)
        val t = assertIs<SignupVerify.Ticket>(o.signupVerify("alice@example.com", "482915"))
        val form = RegistrationForm("alice@example.com", "Alice", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(t), form))
        assertNotNull(keeper.session)
        return World(real, servers, transport, state, secure)
    }

    @Test fun aServerWithAnotherCardAtThePinnedAddressIsSentNoCredential() = runBlocking<Unit> {
        val w = signedUp()
        val keeper = w.restart(crypto)
        val kept = assertNotNull(keeper.session)
        // The access token is stale: a request that carried it would be followed by the refresh token.
        w.transport.expired += "at-${kept.deviceId}"
        w.servers[w.origin] = FakeInstance(crypto, instanceId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val mark = w.transport.sent.size

        val r = keeper.clientFor(w.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }

        val after = w.transport.sent.drop(mark)
        assertEquals(emptyList(), after.filter { it.bearer != null || !it.route.credentialFree }.map { "${it.route} ${it.bearer}" },
            "no credential reaches a server whose card does not verify against the pin")
        assertEquals(emptyList(), w.transport.refreshTokensReceived, "no refresh token reaches it")
        assertTrue(r.originStopped, "$r")
        assertIs<PinState.Forked>(PinStore(w.state).state(w.origin))
        // The tokens are kept: they belong to the real server.
        val still = assertNotNull(keeper.session)
        assertEquals(false, still.endedByServer, "the session is not ended by an impostor's refusal")
        // Nothing more goes there.
        keeper.clientFor(w.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }
        assertEquals(mark, w.transport.sent.size, "nothing is sent after the fork")
    }

    /** Signing in again at a new start: no prelogin (it carries the email) and no proof reach another server at the address. */
    @Test fun aSignInAgainSendsNothingToAServerWithAnotherCard() = runBlocking<Unit> {
        val w = signedUp()
        val keeper = w.restart(crypto)
        w.servers[w.origin] = FakeInstance(crypto, instanceId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val mark = w.transport.sent.size
        val trust = CardTrust(PinStore(w.state), TrustCardChainVerifier(crypto), { w.servers.getValue(it) }, crypto, null, false)
        val o = WireOnboarding(w.origin, keeper.clientFor(w.origin), trust, KnownDevices(w.state, crypto), keeper, crypto, w.state, "android", "Pixel",
            { w.real.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)

        o.signIn("alice@example.com", strong.toCharArray(), null)

        assertEquals(emptyList(), w.transport.sent.drop(mark).map { it.route }.filter { it != WireRoute.INSTANCE }, "nothing but the card's read leaves")
        assertIs<PinState.Forked>(PinStore(w.state).state(w.origin))
    }

    @Test fun theRealServerStillGetsTheSessionAtANewStart() = runBlocking<Unit> {
        val w = signedUp()
        val keeper = w.restart(crypto)
        val r = keeper.clientFor(w.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }
        assertIs<WireResult.Ok<String>>(r)
        assertIs<PinState.Pinned>(PinStore(w.state).state(w.origin))
    }
}
