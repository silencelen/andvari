package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.FakeContentSource
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.KemPairWatch
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.G3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A throw while an account's keys are derived from its seed leaves no derived private key behind. Each place that
 * derives the identity pair, the joint signing pair and then the ML-KEM pair from one seed (a new account's
 * registration, the open at every unlock, the content fake's pretend account) is driven through a provider that
 * records the identity and signing pairs it hands out and throws a plain [IllegalStateException] (not a
 * crypto refusal) from the next HMAC once both exist: the first HMAC of the ML-KEM derivation. After the throw,
 * every private key it recorded is zeros.
 */
class DerivationThrowWipesKeysTest {
    private val base = createCryptoProvider()

    /**
     * Records the box pair and the signing pair derived from one seed, one after the other (the account's own keys,
     * not a device's or a recovery key's), and throws from the first HMAC after that pair of derivations.
     */
    private class DerivationFaultSpy(private val base: CryptoProvider, private val atKemKey: Boolean = false) : CryptoProvider by base {
        val accountPairs = ArrayList<Pair<String, KeyPairBytes>>()
        var thrown = 0
            private set
        private var lastBox: Pair<ByteArray, KeyPairBytes>? = null
        private var armed = false

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes =
            base.boxKeypairFromSeed(seed).also { lastBox = seed.copyOf() to it }

        override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            val made = base.signKeypairFromSeed(seed)
            val box = lastBox
            if (box != null && box.first.contentEquals(seed)) {
                accountPairs += "identity" to box.second
                accountPairs += "signing" to made
                armed = true
            }
            box?.first?.fill(0)
            lastBox = null
            return made
        }

        /** With [atKemKey]: the throw comes instead from the hash of the ML-KEM public key, which names it in the genesis. */
        override fun sha256(data: ByteArray): ByteArray {
            if (atKemKey && armed && data.size == MlKem768.EK_BYTES) {
                armed = false
                thrown++
                throw IllegalStateException("kemKey stopped by the test")
            }
            return base.sha256(data)
        }

        override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            if (armed && !atKemKey) {
                armed = false
                thrown++
                throw IllegalStateException("derivation stopped by the test")
            }
            return base.hmacSha256(key, data)
        }

        /** Over a [KemPairWatch]: the ML-KEM pair made after the account's two pairs is recorded too, as "kem". */
        init {
            (base as? KemPairWatch)?.onMade = { if (armed) accountPairs += "kem" to it }
        }

        fun notWiped(): List<String> = accountPairs.filter { (_, p) -> !G3.allZero(p.privateKey) }.map { it.first }
    }

    private fun assertWipedAfterOneThrow(spy: DerivationFaultSpy, what: String) {
        assertEquals(1, spy.thrown, "$what: the derivation was stopped once, after the identity and signing pairs")
        assertEquals(listOf("identity", "signing"), spy.accountPairs.map { it.first }, "$what: the account's two pairs were derived")
        assertEquals(emptyList(), spy.notWiped(), "$what: every derived private key is zeros")
    }

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    @Test fun aThrowAtTheRegistrationsDerivationWipesItsKeysAndSendsNothing() = runBlocking<Unit> {
        val spy = DerivationFaultSpy(base)
        val server = FakeInstance(base)
        val state = MemoryDeviceState()
        val sink = Sink()
        val o = WireOnboarding(server.origin, server, server.pinnedTrust(state), KnownDevices(state, spy), sink, spy, state, "android", "Pixel",
            { server.now }, work = Dispatchers.Unconfined)
        o.signupStart(G3OpenRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(G3OpenRig.EMAIL, "482915"))
        runCatching {
            o.register(RegistrationAuth.Ticket(ticket),
                RegistrationForm(G3OpenRig.EMAIL, "Alice", G3OpenRig.PASSWORD.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android"))
        }
        assertWipedAfterOneThrow(spy, "registration")
        assertNull(server.lastRegister, "registration: nothing reached the server")
        assertTrue(sink.sessions.isEmpty(), "registration: no session was established")
    }

    @Test fun aThrowAtTheOpensDerivationWipesItsKeysAndTheAccountKey() {
        val alice = G3.keys(base, G3.f3Rows()[0].identitySeed)
        val served = G3OpenRig.served(base, G3.f3Rows()[0].identitySeed, G3.frame(base, alice.signing, G3.v3(G3.USER, alice.identityB64, alice.kemKey).render()))
        val spy = DerivationFaultSpy(base)
        val uvk = served.uvk()
        assertFailsWith<IllegalStateException> { AccountOpen.open(spy, G3.USER, uvk, served.keys, G3.INSTANCE) }
        assertWipedAfterOneThrow(spy, "open")
        assertTrue(G3.allZero(uvk), "open: the UVK the open was handed is zeros")
    }

    @Test fun aThrowAtTheContentFakesDerivationWipesItsKeys() {
        val spy = DerivationFaultSpy(base)
        assertFailsWith<IllegalStateException> { FakeContentSource(spy).keeping(InMemorySaveQueue()) }
        assertWipedAfterOneThrow(spy, "content fake")
    }

    @Test fun aThrowAtTheContentFakesKemKeyWipesItsKeys() {
        val spy = DerivationFaultSpy(base, atKemKey = true)
        assertFailsWith<IllegalStateException> { FakeContentSource(spy).keeping(InMemorySaveQueue()) }
        assertWipedAfterOneThrow(spy, "content fake kemKey")
    }

    @Test fun aThrowAtTheContentFakesKemKeyWipesItsMlKemPrivateKey() {
        val spy = DerivationFaultSpy(KemPairWatch(base), atKemKey = true)
        assertFailsWith<IllegalStateException> { FakeContentSource(spy).keeping(InMemorySaveQueue()) }
        assertEquals(1, spy.thrown, "the kemKey step was stopped once")
        assertEquals(listOf("identity", "signing", "kem"), spy.accountPairs.map { it.first }, "the account's three pairs were derived")
        assertEquals(emptyList(), spy.notWiped(), "every derived private key, the ML-KEM one included, is zeros")
    }
}
