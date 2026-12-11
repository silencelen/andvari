package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.FrameParts
import io.silencelen.andvari.core.trust.G3
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.TrustPurpose
import io.silencelen.andvari.core.trust.VerifiedGenesis
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The client's registration signs a version-3 genesis and nothing else (spec 01 §5.4; spec 03 §14.3: "`genesis` is the
 * version-3 genesis"), seen from the server's side of the wire: the genesis in the register body that reached
 * [FakeInstance] is, byte for byte, the version-3 template with the new account's `userId`, its seed-derived X25519 key,
 * `kemKey` = `hexLower(SHA-256(ek))` of the ML-KEM key of the SAME seed, `pqSig` `"none"`, the instance, the personal
 * vault, and is signed by that seed's Ed25519 key. Both readers take it: the server's register check, and the unlock check
 * with the seed's ek hash.
 *
 * Test bed: [FakeInstance] and the sign-up steps of `OnboardingTest`, used as they are. Change an assertion only with a
 * written security review.
 */
class GenesisV3RegisterSignsTest {
    private val base = createCryptoProvider()

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    @Test fun theRegistrationSendsTheVersion3GenesisOfItsOwnSeed() = runBlocking<Unit> {
        val spy = G3OpenSpy(base)
        val server = FakeInstance(base)
        val state = MemoryDeviceState()
        val sink = Sink()
        val o = WireOnboarding(server.origin, server, server.pinnedTrust(state), KnownDevices(state, spy), sink, spy, state, "android", "Pixel",
            { server.now }, work = Dispatchers.Unconfined)
        o.signupStart(G3OpenRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(G3OpenRig.EMAIL, "482915"))
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(G3OpenRig.EMAIL, "Alice", G3OpenRig.PASSWORD.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")))
        val sent = assertNotNull(server.lastRegister, "the registration reached the server")
        sink.sessions.single().account.wipe()

        val identityPub = Bytes.fromB64(sent.identityPub)
        val seed = spy.seedOf(identityPub)
        val kem = AccountKem.fromIdentitySeed(base, seed.copyOf())
        kem.privateKey.fill(0)
        val ekSha256 = base.sha256(kem.publicKey)
        val signPub = base.signKeypairFromSeed(seed.copyOf()).publicKey

        val frame = Bytes.fromB64(sent.genesis)
        val parts = assertIs<Checked.Ok<FrameParts>>(SignedFrame.split(frame)).value
        assertEquals(TrustPurpose.ACCOUNT_GENESIS, parts.purpose)
        assertContentEquals(signPub, parts.signerPub, "signed by the new seed's Ed25519 key")
        val statement = parts.statement.decodeToString()
        val createdAt = assertNotNull(Regex("\"createdAt\":(\\d+)\\}$").find(statement), statement).groupValues[1].toLong()
        val expected = G3.v3(sent.userId, sent.identityPub, Bytes.toHexLower(ekSha256), "none", server.instanceId, sent.personalVault.vaultId, createdAt)
        assertEquals(expected.render(), statement, "the version-3 template, byte for byte, naming the new seed's ML-KEM key")

        // The server's register check and the unlock check, as the server and every device run them.
        assertIs<Checked.Ok<VerifiedGenesis>>(Seam.verifyAtRegistration(base, frame, identityPub, sent.userId, server.instanceId, null))
        val v = assertIs<Checked.Ok<VerifiedGenesis>>(
            Seam.verifyAtUnlock(base, frame, signPub, identityPub, ekSha256, sent.userId, server.instanceId, sent.personalWrap.vaultId),
        )
        assertEquals(Bytes.toHexLower(ekSha256), Seam.kemKeyOfFields(v.value.fields))
    }
}
