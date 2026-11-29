package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.KeptUnlock
import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.client.session.QuickEnrolOutcome
import io.silencelen.andvari.core.client.session.QuickUnlockKeeper
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.client.session.quickUnlockSlot
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [QuickUnlockKeeper] over [FaceIdKeyWrap] and the stand-in Secure Enclave, against the same keeper over [TestKeyWrap]. */
class FaceIdKeeperTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** What a scenario does to the platform under the keeper, whichever wrap it is. */
    private interface Platform {
        val wrap: PlatformKeyWrap
        fun cancelNextConsent()
        fun cancelNextPrompt()
        fun lockOutNextPrompt()
        fun changeFaces()
        fun keys(): Int
    }

    private class OverTestWrap(override val wrap: TestKeyWrap = TestKeyWrap()) : Platform {
        override fun cancelNextConsent() { wrap.next = TestKeyWrap.Next.CANCEL }
        override fun cancelNextPrompt() { wrap.next = TestKeyWrap.Next.CANCEL }
        override fun lockOutNextPrompt() { wrap.next = TestKeyWrap.Next.REFUSE }
        override fun changeFaces() { wrap.keys.clear() }
        override fun keys(): Int = wrap.keys.size
    }

    private class OverFaceId(val enclave: StandInEnclave, override val wrap: FaceIdKeyWrap) : Platform {
        override fun cancelNextConsent() { enclave.nextConsent = -2L }
        override fun cancelNextPrompt() { enclave.nextDecrypt = -2L }
        override fun lockOutNextPrompt() { enclave.nextDecrypt = -8L }
        override fun changeFaces() = enclave.faceChange()
        override fun keys(): Int = enclave.keyCount
    }

    private fun faceId(): OverFaceId {
        val enclave = StandInEnclave(crypto)
        return OverFaceId(enclave, FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords))
    }

    private class Env(val server: FakeInstance, val keeper: SessionKeeper, val quick: QuickUnlockKeeper, val secure: MemoryDeviceState, val platform: Platform)

    private suspend fun registered(platform: Platform): Env {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val transport = BearerTransport(mapOf(server.origin to server))
        val trust = server.pinnedTrust(state)
        val keeper = SessionKeeper(transport, secure, state, trust, crypto)
        val clocks = TestClocks()
        val policies = KeptPolicies(state)
        val quick = QuickUnlockKeeper(keeper, platform.wrap, secure, state, trust, policies, clocks, crypto)
        val o = WireOnboarding(server.origin, keeper.clientFor(server.origin), trust, KnownDevices(state, crypto), keeper, crypto, state, "ios", "iPhone",
            { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        o.signupStart("alice@example.com", true)
        val t = assertIs<SignupVerify.Ticket>(o.signupVerify("alice@example.com", "482915"))
        val form = RegistrationForm("alice@example.com", "Alice", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "iPhone", "ios")
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(t), form))
        assertNotNull(policies.fetch(keeper.clientFor(server.origin), clocks.wall))
        return Env(server, keeper, quick, secure, platform)
    }

    /** Every step of quick unlock's life, as QuickUnlockKeeperTest and QuickUnlockPresenceTest take them, with each outcome. */
    private suspend fun life(platform: Platform): List<String> {
        val e = registered(platform)
        val out = ArrayList<String>()
        fun note(what: String, outcome: Any) { out += "$what=$outcome" }
        e.platform.cancelNextConsent()
        note("enrol, cancelled", e.quick.enrol())
        note("keys", e.platform.keys())
        note("enrol", e.quick.enrol())
        note("keys", e.platform.keys())
        note("confirm", e.quick.confirmPresence("a new phone"))
        e.platform.cancelNextPrompt()
        note("confirm, cancelled", e.quick.confirmPresence(null))
        e.keeper.lock()
        note("unlock", e.quick.unlock())
        e.keeper.lock()
        e.platform.cancelNextPrompt()
        note("unlock, cancelled", e.quick.unlock())
        e.platform.lockOutNextPrompt()
        note("unlock, locked out", e.quick.unlock())
        note("enrolled", e.quick.status().enrolled)
        note("keys", e.platform.keys())
        note("unlock again", e.quick.unlock())
        e.quick.turnOff()
        note("turned off, enrolled", e.quick.status().enrolled)
        note("keys", e.platform.keys())
        // Turning it off forgets the stamp of the last full password too: a password unlock comes first.
        e.keeper.lock()
        note("password after turning off", e.keeper.unlock(strong.toCharArray()) == KeptUnlock.Unlocked)
        note("enrol again", e.quick.enrol())
        e.keeper.lock()
        e.platform.changeFaces()
        note("unlock, faces changed", e.quick.unlock())
        note("enrolled", e.quick.status().enrolled)
        note("unlock, not enrolled", e.quick.unlock())
        note("password", e.keeper.unlock(strong.toCharArray()) == KeptUnlock.Unlocked)
        note("enrol once more", e.quick.enrol())
        e.platform.changeFaces()
        note("confirm, faces changed", e.quick.confirmPresence("a new phone"))
        note("enrolled", e.quick.status().enrolled)
        return out
    }

    /**
     * (K12) The keeper over the Face ID wrap enrols, unlocks, confirms presence, cancels, is refused, is invalidated and
     * turns off with the very outcomes it has over the test wrap: the wrap keeps the contract the keeper was built on.
     */
    @Test fun theKeeperOverTheFaceIdWrapHasTheOutcomesItHasOverTheTestWrap() = runBlocking<Unit> {
        val expected = listOf(
            "enrol, cancelled=CANCELLED", "keys=0", "enrol=ENROLLED", "keys=1", "confirm=CONFIRMED", "confirm, cancelled=CANCELLED",
            "unlock=UNLOCKED", "unlock, cancelled=CANCELLED", "unlock, locked out=USE_PASSWORD", "enrolled=true", "keys=1",
            "unlock again=UNLOCKED", "turned off, enrolled=false", "keys=0", "password after turning off=true", "enrol again=ENROLLED", "unlock, faces changed=TURNED_OFF",
            "enrolled=false", "unlock, not enrolled=USE_PASSWORD", "password=true", "enrol once more=ENROLLED",
            "confirm, faces changed=TURNED_OFF", "enrolled=false",
        )
        assertEquals(expected, life(OverTestWrap()), "over the test wrap")
        val f = faceId()
        assertEquals(expected, life(f), "over the Face ID wrap")
        assertTrue(f.enclave.promptWords.any { it.reason == standInWords(FaceIdPrompt.Confirm("a new phone")).reason }, "the engine's reason reached its prompt")
    }

    /**
     * (K13) A record changed in the shared storage: the keeper's own slot and sealed bytes, opened with another origin's
     * or another account's associated data (what an extension would build for a record that names them), give
     * Invalidated, and the wrap destroys nothing for it. In the same bed, the keeper's own associated data opens it.
     */
    @Test fun theKeepersRecordOpenedWithAnotherOriginOrAccountIsInvalidatedAndNothingIsDestroyed() = runBlocking<Unit> {
        val f = faceId()
        val e = registered(f)
        assertEquals(io.silencelen.andvari.core.client.session.QuickEnrolOutcome.ENROLLED, e.quick.enrol())
        val userId = assertNotNull(e.keeper.established).userId
        val origin = e.server.origin
        val shared = assertNotNull(e.quick.sharedInputs(origin, userId))
        val sealed = Bytes.fromB64(shared.sealed)
        // The last two are outside the grammar, which quickUnlockAad refuses: their bytes are built here, as a forged record's would be.
        val forged = { o: String, u: String -> "andvari/ovh|quick-unlock|$o|$u".encodeToByteArray() }
        for (aad in listOf(quickUnlockAad("https://other.example", userId)!!, forged(origin, "$userId-2"), forged(origin + "/", userId))) {
            assertEquals(KeyWrapOpen.Invalidated, f.wrap.open(shared.slot, sealed, aad))
        }
        assertEquals(1, f.enclave.keyCount, "nothing destroyed")
        assertTrue(f.enclave.deleted.isEmpty(), "nothing asked to go")
        val opened = assertIs<KeyWrapOpen.Opened>(f.wrap.open(shared.slot, sealed, quickUnlockAad(origin, userId)!!))
        val same = assertNotNull(e.keeper.established).account.uvk.use { Bytes.ctEquals(it, opened.secret) }
        assertTrue(same, "its own associated data opens the account's key")
        opened.secret.fill(0)
    }

    /** The keeper over a wrap whose gate [gone] decides: closed until an earlier install's keys are known to be gone. */
    private fun gated(gone: () -> Boolean): Pair<ScriptedEnclave, OverFaceId> {
        val enclave = ScriptedEnclave(StandInEnclave(crypto))
        return enclave to OverFaceId(enclave.inner, FaceIdKeyWrap(enclave, crypto, gone, ::standInWords))
    }

    /**
     * Quick unlock is not offered while an earlier install's keys are not known to be gone: turning it on could only
     * fail, so an offer then would be untrue. The wrap says no strong biometric, and the keeper's status is neither
     * available nor offered. In the same bed, once the gate opens, both say yes, and the device can do it.
     */
    @Test fun theOfferFollowsTheMarkThatTheEarlierKeysAreGone() = runBlocking<Unit> {
        var gone = false
        val (enclave, platform) = gated { gone }
        val e = registered(platform)
        assertFalse(platform.wrap.strongBiometric(), "closed: the wrap says no strong biometric")
        val closed = e.quick.status()
        assertFalse(closed.available, "closed: not available")
        assertFalse(closed.offerNow, "closed: not offered")
        assertTrue(enclave.inner.biometricUsable(), "although the device's biometric is usable")
        gone = true
        assertTrue(platform.wrap.strongBiometric(), "open: the wrap says yes")
        val open = e.quick.status()
        assertTrue(open.available, "open: available")
        assertTrue(open.offerNow, "open: offered")
        enclave.inner.biometric = false
        assertFalse(platform.wrap.strongBiometric(), "open, and no usable biometric: no")
    }

    /**
     * The keeper over a closed gate: turning quick unlock on is not available, with no key made, no prompt shown and
     * nothing kept, and the wrap's own preparation over that gate fails the same way. In the same bed, once the gate
     * opens, it enrols.
     */
    @Test fun theKeeperOverAClosedGateMakesNoKeyShowsNoPromptAndKeepsNothing() = runBlocking<Unit> {
        var gone = false
        val (enclave, platform) = gated { gone }
        val e = registered(platform)
        val userId = assertNotNull(e.keeper.established).userId
        assertEquals(QuickEnrolOutcome.NOT_AVAILABLE, e.quick.enrol())
        val slot = assertNotNull(quickUnlockSlot(crypto, e.server.origin, userId))
        assertEquals(KeyWrapPrepare.Failed, platform.wrap.prepare(slot, assertNotNull(quickUnlockAad(e.server.origin, userId))), "the wrap's own gate")
        assertEquals(0, enclave.prompts, "no prompt")
        assertTrue(enclave.made.isEmpty(), "no key made")
        assertEquals(0, enclave.inner.keyCount, "no key there")
        assertNull(e.quick.sharedInputs(e.server.origin, userId), "nothing kept")
        assertFalse(e.quick.status().enrolled)
        gone = true
        assertEquals(QuickEnrolOutcome.ENROLLED, e.quick.enrol())
        assertEquals(1, enclave.prompts, "its consent was shown")
        assertNotNull(e.quick.sharedInputs(e.server.origin, userId), "its record is kept")
    }

    /**
     * Two enrolments on two threads, counted in opposite orders: the keeper counts its enrolments before it calls the
     * wrap, and the wrap counts its preparations a few calls later, so a second enrolment can begin between the first
     * one's two counts (run here inside the first one's call for its prompt's words). The keeper's newest (the second)
     * seals under the slot's present key, which the wrap's newest (the first) made, and keeps its record; the first is
     * then cancelled. Its clean-up must leave that key: the kept record opens. In the same bed, the second one's own key
     * was there to go, and a cancelled enrolment alone leaves no key.
     */
    @Test fun twoEnrolmentsCountedInOppositeOrdersKeepNoRecordWithoutItsKey() = runBlocking<Unit> {
        val enclave = ScriptedEnclave(StandInEnclave(crypto))
        var inside: (() -> Unit)? = null
        val wrap = FaceIdKeyWrap(enclave, crypto, { true }) { prompt ->
            val hook = inside
            inside = null
            hook?.invoke()
            standInWords(prompt)
        }
        val e = registered(OverFaceId(enclave.inner, wrap))
        enclave.holdConsents = 2
        var first: QuickEnrolOutcome? = null
        var second: QuickEnrolOutcome? = null
        var secondJob: Job? = null
        inside = { secondJob = launch(start = CoroutineStart.UNDISPATCHED) { second = e.quick.enrol() } }
        val firstJob = launch(start = CoroutineStart.UNDISPATCHED) { first = e.quick.enrol() }
        assertEquals(2, enclave.held.size, "both prompts are up")
        assertEquals(2, enclave.made.size, "each made the slot's key in turn")
        enclave.held[0].complete(Consent.Given)
        assertNotNull(secondJob).join()
        assertEquals(QuickEnrolOutcome.ENROLLED, second, "the keeper's newest enrolment kept its record")
        enclave.held[1].complete(Consent.Declined(-2L))
        firstJob.join()
        assertEquals(QuickEnrolOutcome.CANCELLED, first)
        val userId = assertNotNull(e.keeper.established).userId
        val shared = assertNotNull(e.quick.sharedInputs(e.server.origin, userId), "a record is kept")
        assertTrue(enclave.inner.hasKey(shared.slot), "the kept record's key is there")
        val opened = assertIs<KeyWrapOpen.Opened>(wrap.open(shared.slot, Bytes.fromB64(shared.sealed), assertNotNull(quickUnlockAad(e.server.origin, userId))), "the kept record opens")
        opened.secret.fill(0)

        e.quick.turnOff()
        assertEquals(0, enclave.inner.keyCount, "turning it off took the key")
        enclave.inner.nextConsent = -2L
        assertEquals(QuickEnrolOutcome.CANCELLED, e.quick.enrol())
        assertEquals(0, enclave.inner.keyCount, "a cancelled enrolment alone leaves no key")
    }
}
