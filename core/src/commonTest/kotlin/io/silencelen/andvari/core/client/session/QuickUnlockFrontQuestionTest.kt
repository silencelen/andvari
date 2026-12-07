package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The quick unlock question asked in front of the vault, once, right after the vault's first opening on this device
 * for an account: when it is asked, what each answer leaves behind, and that an app which never asks it in front sees
 * the offer behave as before.
 */
class QuickUnlockFrontQuestionTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val other = "bea@example.com"

    private class Env(
        val server: FakeInstance, val keeper: SessionKeeper, val onboarding: WireOnboarding, val wrap: TestKeyWrap,
        val clocks: TestClocks, val policies: KeptPolicies, val quick: QuickUnlockKeeper,
    )

    private suspend fun registered(biometric: Boolean = true): Env {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val transport = BearerTransport(mapOf(server.origin to server))
        val trust = server.pinnedTrust(state)
        val keeper = SessionKeeper(transport, secure, state, trust, crypto)
        val wrap = TestKeyWrap().also { it.biometric = biometric }
        val clocks = TestClocks()
        val policies = KeptPolicies(state)
        val quick = QuickUnlockKeeper(keeper, wrap, secure, state, trust, policies, clocks, crypto)
        val o = WireOnboarding(server.origin, keeper.clientFor(server.origin), trust, KnownDevices(state, crypto), keeper, crypto, state, "android", "Pixel",
            { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined)
        o.signupStart(email, true)
        val t = assertIs<SignupVerify.Ticket>(o.signupVerify(email, "482915"))
        val form = RegistrationForm(email, "Alice", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
        assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(t), form))
        assertNotNull(policies.fetch(keeper.clientFor(server.origin), clocks.wall))
        return Env(server, keeper, o, wrap, clocks, policies, quick)
    }

    private suspend fun Env.passwordUnlock() {
        keeper.lock()
        assertEquals(KeptUnlock.Unlocked, keeper.unlock(strong.toCharArray()))
    }

    /** How many times the Settings offer comes back over [n] password unlocks, put off each time it shows. */
    private suspend fun Env.returnsOver(n: Int): Int {
        var back = 0
        repeat(n) {
            passwordUnlock()
            if (quick.status().offerNow) {
                back++
                quick.notNow()
            }
        }
        return back
    }

    @Test fun theFirstOpeningAsksInFrontWhenTheDeviceCanAndItIsOff() = runBlocking<Unit> {
        val e = registered()
        val s = e.quick.status()
        assertTrue(s.askInFront, "asked in front after the first opening")
        assertTrue(s.offerNow, "and Settings offers it as before")
    }

    @Test fun theQuestionIsShownAtMostOnceWhateverTheAnswer() = runBlocking<Unit> {
        val e = registered()
        e.quick.askedInFront()
        assertFalse(e.quick.status().askInFront, "shown once: never again")
        assertTrue(e.quick.status().offerNow, "Settings still offers it until an answer")
        e.passwordUnlock()
        assertFalse(e.quick.status().askInFront)
    }

    @Test fun neverAskedWhenTheDeviceCannotOrItIsOnOrNotAllowed() = runBlocking<Unit> {
        val unable = registered(biometric = false)
        assertFalse(unable.quick.status().askInFront, "no strong biometric")

        val on = registered()
        assertEquals(QuickEnrolOutcome.ENROLLED, on.quick.enrol())
        assertFalse(on.quick.status().askInFront, "already on")

        val notAllowed = registered()
        notAllowed.clocks.wall += 8L * 24 * 60 * 60 * 1000
        assertFalse(notAllowed.quick.status().askInFront, "the policy not seen within a week")
    }

    @Test fun onlyTheFirstOpeningAsksAndALaterOpeningDoesNot() = runBlocking<Unit> {
        val e = registered(biometric = false)
        assertFalse(e.quick.status().askInFront)
        e.passwordUnlock()
        e.wrap.biometric = true
        assertFalse(e.quick.status().askInFront, "the device became able after the first opening: no question in front")
        assertTrue(e.quick.status().offerNow, "Settings offers it")
    }

    @Test fun notNowInFrontEndsTheReturnsOfTheOffer() = runBlocking<Unit> {
        val e = registered()
        e.quick.askedInFront()
        e.quick.notNowInFront()
        assertFalse(e.quick.status().offerNow, "the offer is put off")
        assertFalse(e.quick.status().askInFront)
        assertEquals(0, e.returnsOver(12), "and never comes back after password unlocks")
        assertEquals(QuickEnrolOutcome.ENROLLED, e.quick.enrol(), "Settings' switch still turns it on")
    }

    @Test fun aPersonNeverAskedInFrontKeepsTheThreeUnlockReturn() = runBlocking<Unit> {
        val e = registered(biometric = false)
        e.passwordUnlock()
        e.wrap.biometric = true
        assertTrue(e.quick.status().offerNow)
        e.quick.notNow()
        assertEquals(2, e.returnsOver(12), "two returns after three unlocks each, as before")
    }

    @Test fun aCancelledOrFailedCheckLeavesItOffCountsAsShownAndKeepsTheOffer() = runBlocking<Unit> {
        val e = registered()
        e.quick.askedInFront()
        e.wrap.next = TestKeyWrap.Next.CANCEL
        assertEquals(QuickEnrolOutcome.CANCELLED, e.quick.enrol())
        var s = e.quick.status()
        assertFalse(s.enrolled, "off")
        assertFalse(s.askInFront, "counted as shown")
        assertTrue(s.offerNow, "the offer stands as it does today after a cancel")

        val f = registered()
        f.quick.askedInFront()
        f.wrap.next = TestKeyWrap.Next.FAIL
        assertEquals(QuickEnrolOutcome.FAILED, f.quick.enrol())
        s = f.quick.status()
        assertFalse(s.enrolled)
        assertFalse(s.askInFront)
        assertTrue(s.offerNow)
    }

    @Test fun aSignOutKeepsTheMarkAndTheAnswer() = runBlocking<Unit> {
        val e = registered()
        e.quick.askedInFront()
        e.quick.notNowInFront()
        e.keeper.signOut()
        assertIs<SignIn.SignedIn>(e.onboarding.signIn(email, strong.toCharArray()))
        assertFalse(e.quick.status().askInFront, "the mark outlives the sign-out")
        assertFalse(e.quick.status().offerNow, "and so does the answer")
        assertEquals(0, e.returnsOver(9))
    }

    @Test fun aSignOutBeforeTheQuestionDoesNotMakeTheNextSignInAFirstOpening() = runBlocking<Unit> {
        val e = registered()
        e.keeper.signOut()
        assertIs<SignIn.SignedIn>(e.onboarding.signIn(email, strong.toCharArray()))
        assertFalse(e.quick.status().askInFront, "the account was opened here before")
    }

    @Test fun withNoQuestionInFrontTheOfferBehavesAsBefore() = runBlocking<Unit> {
        val e = registered()
        assertTrue(e.quick.status().offerNow)
        e.quick.notNow()
        assertEquals(2, e.returnsOver(12), "the first offer's two returns, as before")
    }

    @Test fun turnedOnInSettingsDuringTheFirstOpeningThenOffIsNeverAskedInFront() = runBlocking<Unit> {
        val e = registered()
        // Something else was in front, so the question waited; the person turned quick unlock on in Settings meanwhile.
        assertTrue(e.quick.status().askInFront)
        assertEquals(QuickEnrolOutcome.ENROLLED, e.quick.enrol())
        e.quick.turnOff()
        assertFalse(e.quick.status().askInFront, "turned off by hand: never asked in front to turn it on again")
        assertTrue(e.quick.status().offerNow, "Settings offers it as before")
    }

    @Test fun turnedOnDuringTheFirstOpeningThenWipedByAPresenceCheckIsNeverAskedInFront() = runBlocking<Unit> {
        val e = registered()
        assertEquals(QuickEnrolOutcome.ENROLLED, e.quick.enrol())
        e.wrap.next = TestKeyWrap.Next.INVALIDATED
        assertEquals(PresenceOutcome.TURNED_OFF, e.quick.confirmPresence("check"))
        assertNotNull(e.keeper.established, "the vault stays open")
        assertFalse(e.quick.status().askInFront, "a wipe with the vault open does not bring the question back")
    }

    @Test fun notNowOnTheSettingsCardDuringTheFirstOpeningEndsTheQuestionInFront() = runBlocking<Unit> {
        val e = registered()
        assertTrue(e.quick.status().askInFront)
        e.quick.notNow()
        assertFalse(e.quick.status().askInFront, "an answer in Settings is an answer")
    }

    @Test fun anotherAccountOnTheSameDeviceIsStillAskedAtItsOwnFirstOpening() = runBlocking<Unit> {
        val e = registered()
        e.quick.askedInFront()
        e.quick.notNowInFront()
        e.keeper.signOut()
        e.onboarding.signupStart(other, true)
        val t = assertIs<SignupVerify.Ticket>(e.onboarding.signupVerify(other, "482915"))
        val form = RegistrationForm(other, "Bea", strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
        assertIs<Registration.Registered>(e.onboarding.register(RegistrationAuth.Ticket(t), form))
        assertTrue(e.quick.status().askInFront, "the other account's first opening on this device")
        e.keeper.signOut()
        assertIs<SignIn.SignedIn>(e.onboarding.signIn(email, strong.toCharArray()))
        assertFalse(e.quick.status().askInFront, "the first account keeps its own answer")
    }

    @Test fun theSharedRuleAsksOnlyAtTheFirstOpeningWhenAbleAndOff() {
        val yes = QuickUnlockRules.FrontInputs(firstOpening = true, shown = false, available = true, allowed = true, enrolled = false)
        assertTrue(QuickUnlockRules.askInFront(yes))
        assertFalse(QuickUnlockRules.askInFront(yes.copy(firstOpening = false)))
        assertFalse(QuickUnlockRules.askInFront(yes.copy(shown = true)))
        assertFalse(QuickUnlockRules.askInFront(yes.copy(available = false)))
        assertFalse(QuickUnlockRules.askInFront(yes.copy(allowed = false)))
        assertFalse(QuickUnlockRules.askInFront(yes.copy(enrolled = true)))
    }

    @Test fun theSharedRuleNeverReturnsAnOfferEndedInFront() {
        val ended = QuickUnlockRules.ReofferInputs(dismissed = true, unlocks = 2, reoffers = 0, endedInFront = true)
        val out = QuickUnlockRules.reofferDecision(ended)
        assertFalse(out.reoffer)
        assertEquals(2, out.unlocks)
        assertEquals(0, out.reoffers)
    }
}
