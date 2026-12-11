package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.AccountWipedException
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptUnlock
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The account's ML-KEM key lives exactly as long as the session, like `identityPriv` (spec 01 §5.6, and "Keys in memory
 * and the lock"), and the identity seed is still wiped right after the open (§5):
 *
 * 1. After an open, every array that held the identity seed on its way through the product is zero: the opened envelope,
 *    the seeds handed to the X25519 and Ed25519 derivations, and the input key of the ML-KEM derivation's HKDF. The
 *    ML-KEM key is derived from the seed IN the open (an HKDF over the seed is seen there), so it keeps no copy of the
 *    seed. The engine's 64-byte `kemSeed` is zero too.
 * 2. An open that ends in the identity fault wipes the dk it derived, with the seed.
 * 3. `OpenedAccount.wipe()` zeroes the dk the account holds, under the account's ONE guard: every use refuses after it.
 *    The ek is public and stays readable, and so does the account ID, unchanged by the wipe (the registration shows the
 *    kit of a session the keeper refused and wiped). Which form the account ID has is not this test's: the version-3
 *    genesis tests pin it.
 * 4. The registration derives the new seed's ML-KEM key before it sends the registration (for the genesis that names
 *    it), wipes the seed after, and keeps no dk but the session's own.
 * 5. The keeper's lock and its sign-out leave no dk anywhere, and nothing it keeps on the device holds the dk.
 *
 * Test beds, used as they are: [FakeInstance], the sign-up steps of `OnboardingTest` and the keeper set-up of
 * `SessionKeeperTest`. Change an assertion only with a written security review.
 */
class AccountKemWipeTest {
    private val base = createCryptoProvider()

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    private fun assertNoneLeft(held: List<KemSpy.Held>, what: String) {
        assertEquals(emptyList(), held.filterNot { KeysRig.allZero(it.array) }.map { it.what }, what)
    }

    // ------------------------------------------------------------------ 1. the seed after an open

    @Test fun afterAnOpenEveryArrayThatHeldTheSeedIsZeroAndTheKemWasDerivedFromItThere() {
        for (row in F3Vectors.rows()) {
            val keys = KeysRig.keysFor(base, row.identitySeed)
            val spy = KemSpy(base)
            val account = KeysRig.open(spy, keys)
            try {
                val held = spy.arraysThatHeld(row.identitySeed)
                assertTrue(held.any { it.what == "boxKeypairFromSeed seed" }, "${row.name}: the open derived the identity key from the seed")
                assertTrue(held.any { it.what == "HKDF input key" }, "${row.name}: the open derived the ML-KEM key from the seed, in the open (spec 01 §5.6)")
                assertNoneLeft(held, "${row.name}: an array that held the identity seed is not zero after the open")
                assertTrue(spy.keygens.isNotEmpty(), "${row.name}: the engine made the pair")
                assertTrue(spy.keygens.all { KeysRig.allZero(it.seed) }, "${row.name}: kemSeed is wiped as soon as the pair is made")
                // The one dk alive is the account's own.
                assertEquals(emptyList(), spy.liveDks(Seam.liveKemPrivateKey(account)).map { it.ek.size }, "${row.name}: a dk outside the account")
            } finally {
                account.wipe()
            }
        }
    }

    @Test fun anOpenThatEndsInTheIdentityFaultWipesTheDkItDerived() {
        val row = F3Vectors.rows().first()
        val keys = KeysRig.keysFor(base, row.identitySeed)
        val other = KeysRig.keysFor(base, F3Vectors.rows()[1].identitySeed)
        val faults = listOf(
            "served identity key of another account" to keys.keys.copy(identityPub = other.keys.identityPub),
            "no genesis" to keys.keys.copy(genesis = null),
            "another account's genesis" to keys.keys.copy(genesis = other.keys.genesis),
        )
        for ((what, served) in faults) {
            val spy = KemSpy(base)
            val result = AccountOpen.open(spy, KeysRig.USER, keys.uvk(), served, KeysRig.INSTANCE)
            assertIs<AccountOpenResult.IdentityFault>(result, what)
            assertNoneLeft(spy.arraysThatHeld(row.identitySeed), "$what: the identity seed")
            assertEquals(emptyList(), spy.liveDks().map { it.ek.size }, "$what: a dk the refused open derived is still there")
            assertTrue(spy.keygens.all { KeysRig.allZero(it.seed) }, "$what: kemSeed")
        }
        // Another pinned instance: the genesis names this one. Same rule.
        val spy = KemSpy(base)
        assertIs<AccountOpenResult.IdentityFault>(AccountOpen.open(spy, KeysRig.USER, keys.uvk(), keys.keys, KeysRig.OTHER_INSTANCE))
        assertEquals(emptyList(), spy.liveDks().map { it.ek.size }, "instance mismatch: a dk is still there")
    }

    // ------------------------------------------------------------------ 3. the account's wipe

    @Test fun theWipeZeroesTheDkUnderTheAccountsOneGuardAndKeepsThePublicParts() {
        for (row in F3Vectors.rows()) {
            val spy = KemSpy(base)
            val account = KeysRig.open(spy, KeysRig.keysFor(base, row.identitySeed))
            assertSame(account.guard, Seam.kemGuard(account), "${row.name}: the ML-KEM pair is under the account's one guard")
            val dk = Seam.liveKemPrivateKey(account)
            assertEquals(2400, dk.size, row.name)
            assertTrue(!KeysRig.allZero(dk), row.name)
            val idBefore = account.accountId(spy)

            account.wipe()
            assertTrue(account.isWiped, row.name)
            assertTrue(KeysRig.allZero(dk), "${row.name}: the dk the account held reads back as zeros")
            assertEquals(emptyList(), spy.liveDks().map { it.ek.size }, "${row.name}: no dk the engine made is left")
            assertFailsWith<AccountWipedException>("${row.name}: no use of the dk after the wipe") { Seam.liveKemPrivateKey(account) }
            // Public material stays: the ek, and the account ID, the same as before the wipe.
            assertContentEquals(row.ek, Seam.kemPublicKey(account), "${row.name}: the ek is public and readable after the wipe")
            assertEquals(idBefore, account.accountId(spy), "${row.name}: the account ID is readable after the wipe, and unchanged")
            account.wipe() // idempotent
        }
    }

    // ------------------------------------------------------------------ 4. the registration

    @Test fun theRegistrationDerivesTheNewSeedsKemBeforeItSendsAndWipesTheSeedAfter() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val server = FakeInstance(spy)
        spy.mark = { server.calls.count { it == WireRoute.REGISTER } }
        val state = MemoryDeviceState()
        val sink = Sink()
        val o = WireOnboarding(server.origin, server, server.pinnedTrust(state), KnownDevices(state, spy), sink, spy, state, "android", "Pixel",
            { server.now }, work = Dispatchers.Unconfined)
        o.signupStart(KeysRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(KeysRig.EMAIL, "482915"))
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(KeysRig.EMAIL, "Alice", KeysRig.STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")))
        val account = sink.sessions.single().account
        val seedUse = assertNotNull(spy.seedUses.firstOrNull { it.identityPub.contentEquals(account.identityPub()) })
        assertEquals(0, seedUse.mark, "the registration made its identity key before it sent anything")
        val expected = KeysRig.kemOf(base, seedUse.seed)
        try {
            assertTrue(spy.keygens.any { it.mark == 0 && it.ek.contentEquals(expected.publicKey) },
                "the registration derived the new seed's ML-KEM key before the registration was sent (spec 01 §5.4, §5.6)")
        } finally {
            expected.privateKey.fill(0)
        }
        assertNoneLeft(spy.arraysThatHeld(seedUse.seed), "an array that held the new identity seed is not zero after the registration")
        assertTrue(spy.keygens.all { KeysRig.allZero(it.seed) }, "kemSeed")
        assertEquals(emptyList(), spy.liveDks(Seam.liveKemPrivateKey(account)).map { it.mark },
            "the registration keeps no dk: the only one alive is the session's own")
        account.wipe()
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "after the session's wipe, no dk is left")
    }

    // ------------------------------------------------------------------ 5. the keeper's lock and sign-out

    @Test fun theKeepersLockAndSignOutLeaveNoDkAndNoneIsKeptOnTheDevice() = runBlocking<Unit> {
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
        val firstDk = Seam.liveKemPrivateKey(first)
        assertNotKept(firstDk, state, secure)

        keeper.lock()
        assertNull(keeper.established)
        assertTrue(KeysRig.allZero(firstDk), "the lock zeroes the session's dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is left after the lock")

        assertEquals(KeptUnlock.Unlocked, keeper.unlock(KeysRig.STRONG.toCharArray()))
        val second = assertNotNull(keeper.established).account
        val secondDk = Seam.liveKemPrivateKey(second)
        assertContentEquals(Seam.kemPublicKey(first), Seam.kemPublicKey(second), "the unlock holds the same pair again")
        assertNotKept(secondDk, state, secure)

        keeper.signOut()
        assertNull(keeper.established)
        assertTrue(KeysRig.allZero(secondDk), "the sign-out zeroes the session's dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is left after the sign-out")
    }

    /**
     * Nothing either store of the device holds names [dk] in a text form (base64url or hex, of all of it or of its first
     * 48 bytes): the dk is never persisted (spec 01 §5.6). A net for a plain write; a sealed copy is not visible here.
     */
    private fun assertNotKept(dk: ByteArray, vararg stores: MemoryDeviceState) {
        val forms = listOf(Bytes.toB64(dk), Bytes.toHexLower(dk), Bytes.toB64(dk.copyOfRange(0, 48)), Bytes.toHexLower(dk.copyOfRange(0, 48)))
        for (s in stores) for (k in s.keys()) {
            val v = s.get(k).orEmpty()
            assertTrue(forms.none { it in v }, "the device keeps the dk under $k")
        }
    }
}
