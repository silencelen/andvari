package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.FakeContentSource
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.devicelink.ExistingStep
import io.silencelen.andvari.core.client.devicelink.NewStep
import io.silencelen.andvari.core.client.devicelink.WireDeviceLinks
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptUnlock
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The account's ML-KEM-768 key pair is derived from the identity seed at every open and held by the opened account
 * (spec 01 §5.6: "`dk` is derived at unlock in the same step as the signing key, before the identity seed is wiped, held
 * for the session like `identityPriv`"; "the account's own `ek` comes only from its seed, never from anything the server
 * serves").
 *
 * 1. For each seed row of f3.json, the one open every unlock funnels into (`AccountOpen.open`) and the command line's
 *    `AccountOpen.openWithPassword` hold exactly the pair `AccountKem.fromIdentitySeed` makes: the row's `ek`, its hash,
 *    its F3, and the dk of the row's `kemSeed`.
 * 2. Each unlock funnel of a registered account holds the pair of the seed the registration made: the registration's own
 *    session (the server's echo, opened by `SessionOpener`), a password sign-in (`SessionOpener`), the command line's
 *    reopen (`openWithPassword` over the served keys), the kept session's unlock after a restart (`SessionKeeper`) and a
 *    device link's pickup (`WireDeviceLinks`). The seed is the one the product derived the identity key from, seen by
 *    the spy provider; the expected pair is made from it by `AccountKem`, outside the product.
 * 3. The content fake's pretend account holds its seed's pair too.
 *
 * Test beds, used as they are: [FakeInstance] (the server), the sign-up steps of `OnboardingTest`, the keeper set-up of
 * `SessionKeeperTest`, [DeviceLinkServer] with the two-device steps of `DeviceLinkFlowsTest`, and `FakeContentSource`.
 * Change an assertion only with a written security review.
 */
class AccountKemDerivationTest {
    private val base = createCryptoProvider()

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    /** [account] holds exactly the ML-KEM pair of [seed]: its ek, and a dk equal byte for byte to the seed's. */
    private fun assertHoldsThePairOf(seed: ByteArray, account: OpenedAccount, what: String) {
        val expected = KeysRig.kemOf(base, seed)
        try {
            val ek = Seam.kemPublicKey(account)
            assertContentEquals(expected.publicKey, ek, "$what: the ek is the seed's (spec 01 §5.6)")
            assertTrue(MlKem768.ekPasses(ek), "$what: the ek passes FIPS 203 §7.2")
            assertContentEquals(expected.privateKey, Seam.liveKemPrivateKey(account), "$what: the dk is the seed's")
        } finally {
            expected.privateKey.fill(0)
        }
    }

    // ------------------------------------------------------------------ 1. the f3.json rows

    @Test fun theOpenHoldsThePairOfEachVectorSeed() {
        for (row in F3Vectors.rows()) {
            val keys = KeysRig.keysFor(base, row.identitySeed)
            val spy = KemSpy(base)
            val account = KeysRig.open(spy, keys)
            try {
                assertContentEquals(row.identityPub, account.identityPub(), row.name)
                val ek = Seam.kemPublicKey(account)
                assertContentEquals(row.ek, ek, "${row.name}: f3.json's ek")
                assertContentEquals(row.ekSha256, base.sha256(ek), "${row.name}: f3.json's SHA-256(ek)")
                assertContentEquals(row.f3, KeysRig.f3Of(base, account.identityPub(), ek), "${row.name}: f3.json's F3")
                val fromKemSeed = MlKem768.keypairFromSeed(base, row.kemSeed)
                assertContentEquals(fromKemSeed.privateKey, Seam.liveKemPrivateKey(account), "${row.name}: the dk of f3.json's kemSeed")
                fromKemSeed.privateKey.fill(0)
                assertHoldsThePairOf(row.identitySeed, account, row.name)
                // Made once, by the engine, from the seed's own 64-byte kemSeed (nothing served is read for it).
                assertTrue(spy.keygens.any { it.ek.contentEquals(row.ek) }, "${row.name}: the engine made the pair in the open")
            } finally {
                account.wipe()
            }
        }
    }

    @Test fun theCommandLinesPasswordOpenHoldsThePairOfEachVectorSeed() {
        for (row in F3Vectors.rows()) {
            val keys = KeysRig.keysFor(base, row.identitySeed, KeysRig.STRONG)
            val opened = AccountOpen.openWithPassword(KemSpy(base), KeysRig.USER, KeysRig.STRONG.toCharArray(), keys.keys, KeysRig.INSTANCE)
            val account = assertIs<PasswordOpen.Opened>(opened, row.name).account
            try {
                assertContentEquals(row.ek, Seam.kemPublicKey(account), "${row.name}: openWithPassword holds f3.json's ek")
                assertHoldsThePairOf(row.identitySeed, account, "${row.name}, openWithPassword")
            } finally {
                account.wipe()
            }
        }
    }

    @Test fun theSameSeedOpenedTwiceHoldsTheSamePairAndTwoSeedsHoldTwo() {
        val rows = F3Vectors.rows()
        val a1 = KeysRig.open(base, KeysRig.keysFor(base, rows[0].identitySeed))
        val a2 = KeysRig.open(base, KeysRig.keysFor(base, rows[0].identitySeed))
        val b = KeysRig.open(base, KeysRig.keysFor(base, rows[1].identitySeed))
        try {
            assertContentEquals(Seam.kemPublicKey(a1), Seam.kemPublicKey(a2), "one seed, one ek, whatever the UVK")
            assertTrue(!Seam.kemPublicKey(a1).contentEquals(Seam.kemPublicKey(b)), "another seed, another ek")
            assertTrue(Seam.liveKemPrivateKey(a1) !== Seam.liveKemPrivateKey(a2), "each opened account holds a dk of its own")
        } finally {
            a1.wipe(); a2.wipe(); b.wipe()
        }
    }

    // ------------------------------------------------------------------ 2. every unlock funnel of a registered account

    @Test fun theRegistrationsSessionASignInAndTheCommandLinesReopenHoldTheSeedsPair() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val server = FakeInstance(spy)
        val state = MemoryDeviceState()
        val sink = Sink()
        val o = WireOnboarding(server.origin, server, server.pinnedTrust(state), KnownDevices(state, spy), sink, spy, state, "android", "Pixel",
            { server.now }, work = Dispatchers.Unconfined)
        assertEquals(SignupStart.Sent, o.signupStart(KeysRig.EMAIL, true))
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(KeysRig.EMAIL, "482915"))
        val reg = assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(KeysRig.EMAIL, "Alice", KeysRig.STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")))
        val registered = sink.sessions.single()
        val seed = spy.seedOf(registered.account.identityPub())
        assertHoldsThePairOf(seed, registered.account, "the registration's session (SessionOpener)")

        assertIs<SignIn.SignedIn>(o.signIn(KeysRig.EMAIL, KeysRig.STRONG.toCharArray()))
        val signedIn = sink.sessions.last()
        assertEquals(SessionHow.PASSWORD, signedIn.how)
        assertHoldsThePairOf(seed, signedIn.account, "a password sign-in (SessionOpener)")

        val served = server.keys(server.account(KeysRig.EMAIL))
        val cli = assertIs<PasswordOpen.Opened>(AccountOpen.openWithPassword(spy, reg.userId, KeysRig.STRONG.toCharArray(), served, server.instanceId)).account
        assertHoldsThePairOf(seed, cli, "the command line's reopen (openWithPassword)")
        assertContentEquals(Seam.kemPublicKey(registered.account), Seam.kemPublicKey(cli))
        cli.wipe()
    }

    @Test fun theKeptSessionsUnlockAfterARestartHoldsTheSeedsPair() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val server = FakeInstance(spy)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val transport = BearerTransport(mapOf(server.origin to server))
        val trust = server.pinnedTrust(state)
        val keeper = SessionKeeper(transport, secure, state, trust, spy)
        val o = WireOnboarding(server.origin, keeper.clientFor(server.origin), trust, KnownDevices(state, spy), keeper, spy, state, "android", "Pixel",
            { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        o.signupStart(KeysRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(KeysRig.EMAIL, "482915"))
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(KeysRig.EMAIL, "Alice", KeysRig.STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")))
        val first = assertNotNull(keeper.established).account
        val seed = spy.seedOf(first.identityPub())

        // A restart: a new keeper over the same stores finds the session locked; the password opens the kept copy.
        val again = SessionKeeper(transport, secure, state, trust, spy)
        assertEquals(KeptUnlock.Unlocked, again.unlock(KeysRig.STRONG.toCharArray()))
        val reopened = assertNotNull(again.established).account
        assertHoldsThePairOf(seed, reopened, "the kept session's unlock (SessionKeeper)")
        assertContentEquals(Seam.kemPublicKey(first), Seam.kemPublicKey(reopened))
        again.lock()
        keeper.lock()
    }

    @Test fun aDeviceLinksPickupHoldsTheSeedsPair() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val instance = FakeInstance(spy)
        val server = DeviceLinkServer(instance)
        val eState = MemoryDeviceState()
        val eTrust = instance.pinnedTrust(eState)
        val eSink = Sink()
        val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, spy), eSink, spy, eState, "desktop", "Laptop",
            { instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(KeysRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(KeysRig.EMAIL, "482915"))
        val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(KeysRig.EMAIL, "Alice", KeysRig.STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        val session = eSink.sessions.single()
        val store = StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), spy, eState)
        val acct = LinkAccount.of(session, "Alice", store)
        val e = WireDeviceLinks({ server.client(reg.userId, it) }, eTrust, eState, spy, { instance.now }, { acct }, KnownDevices(eState, spy), eSink,
            { _, _ -> }, "Laptop", "desktop")
        val nState = MemoryDeviceState()
        instance.pinnedTrust(nState)
        val nSink = Sink()
        val n = WireDeviceLinks({ server.client(null, it) }, instance.trust(nState), nState, spy, { instance.now }, { null }, KnownDevices(nState, spy), nSink,
            { _, _ -> }, "Pixel 9", "android")

        val shown = assertIs<ExistingStep.Shown>(e.create())
        val claimed = assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
        val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
        val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
        val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
        val ok = assertIs<ExistingStep.Approvable>(e.typeDigits(type, code.code))
        assertIs<ExistingStep.Approved>(e.approve(ok))
        val need = assertIs<NewStep.PasswordNeeded>(n.advance(code))
        assertIs<NewStep.Linked>(n.pickup(need, KeysRig.STRONG.toCharArray()))

        val linked = nSink.sessions.single().account
        val seed = spy.seedOf(session.account.identityPub())
        assertHoldsThePairOf(seed, session.account, "the linking device's own session")
        assertHoldsThePairOf(seed, linked, "the new device's pickup (WireDeviceLinks)")
        linked.wipe()
        session.account.wipe()
    }

    // ------------------------------------------------------------------ 3. the content fake's pretend account

    @Test fun theContentFakesAccountHoldsItsSeedsPair() {
        val spy = KemSpy(base)
        val account = FakeContentSource(spy).keeping(InMemorySaveQueue()).account
        try {
            assertHoldsThePairOf(spy.seedOf(account.identityPub()), account, "the content fake's account")
        } finally {
            account.wipe()
        }
    }
}
