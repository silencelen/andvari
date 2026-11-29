package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget the earlier account on this device" (decided on 2026-11-17), as the engine hands it: the offer, the second
 * step, the call only from the person's own tap, a call that throws leaves the second step on show and is never tried
 * again by the model, each answer said as the engine's line, and the notice at the next sign-in under the address.
 * Android's model cases, over the iPhone's fake.
 */
class IphoneEarlierAccountTest {
    private val email = "ada@example.com"

    /** A sign-in refused because this phone remembers an earlier account under the address, which it keeps a copy of. */
    private fun refusedSignIn(): Pair<Ends, IphoneTrustModel> {
        val fake = fake(FakeScene.SIGN_IN)
        fake.script.publicInstance.addAccount(email, FakeScenes.PASSWORD)
        val api = Ends(fake)
        val m = model(api)
        fake.script.earlierAccountKnown = true
        fake.script.earlierCopyKept = true
        fake.script.identityFault = true
        m.run({ entry.submitSignIn(assertIs(snapshot.entry), email, FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(SignInAnswer.IDENTITY_FAULT, assertNotNull(m.saidOn(api.snapshot)).result, "the refused result, said on the screen")
        return api to m
    }

    /** Attack: the offer's first tap forgets, or Cancel forgets. Neither calls the forgetting. */
    @Test
    fun theOffersFirstStepAndCancelForgetNothing() {
        val (api, m) = refusedSignIn()
        val offer = assertNotNull(api.snapshot.earlierAccount, "offered on the refused screen")
        assertFalse(offer.confirming)
        assertEquals(CopyKey.REMADE_ACCOUNT_REFUSAL, offer.refusal.key)
        m.askToForgetEarlierAccount()
        val confirm = assertNotNull(api.snapshot.earlierAccount)
        assertTrue(confirm.confirming)
        assertEquals(0, api.count("forgetEarlier"), "the second step is shown; the forgetting is not called with it")
        assertTrue(api.fake.script.earlierAccountKnown, "nothing forgotten yet")
        assertEquals(
            listOf(CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS),
            confirm.confirmLines.map { it.key },
        )
        m.keepEarlierAccount()
        assertFalse(assertNotNull(api.snapshot.earlierAccount).confirming)
        m.keepEarlierAccount()
        assertNull(api.snapshot.earlierAccount)
        assertEquals(0, api.count("forgetEarlier"))
    }

    /** Attack: a confirmation kept from before a lock is answered after it, or a tap without the second step forgets. */
    @Test
    fun aConfirmationIsNeverCarriedAcrossALockAndATapWithoutTheSecondStepCallsNothing() {
        val (api, m) = refusedSignIn()
        m.forgetEarlierAccount()
        assertEquals(0, api.count("forgetEarlier"), "the second step is never offered by itself, nor skipped")
        m.askToForgetEarlierAccount()
        assertTrue(assertNotNull(api.snapshot.earlierAccount).confirming)
        m.act { lock() }
        assertFalse(assertNotNull(api.snapshot.earlierAccount).confirming, "the lock took the confirmation back")
        m.forgetEarlierAccount()
        assertEquals(0, api.count("forgetEarlier"), "the model holds no confirmation of its own to carry across the lock")
        assertTrue(api.fake.script.earlierAccountKnown)
    }

    /** Attack: a forgetting that throws crashes, closes the step, or is tried again by the model. */
    @Test
    fun aForgettingThatThrowsLeavesTheSecondStepForTheNextTapAndIsNeverTriedAgainByTheModel() {
        val (api, m) = refusedSignIn()
        api.fake.script.forgetFailsOnce = true
        m.askToForgetEarlierAccount()
        m.forgetEarlierAccount()
        assertEquals(1, api.count("forgetEarlier"))
        val said = assertNotNull(m.saidOn(api.snapshot), "the fault is said in place")
        assertNull(said.result)
        assertEquals(ModelLine.WENT_WRONG, said.words.own)
        assertTrue(assertNotNull(api.snapshot.earlierAccount, "the second step stays on show").confirming)
        m.tick()
        m.onSnapshot(api.snapshot)
        m.returnedToForeground()
        assertEquals(1, api.count("forgetEarlier"), "never retried by the model")

        m.forgetEarlierAccount()
        assertEquals(2, api.count("forgetEarlier"))
        assertNull(api.snapshot.earlierAccount)
        assertIs<EntryScreen.SignIn>(api.snapshot.entry, "the refused screen stays for the person to submit again")
        val forgotten = assertNotNull(m.saidOn(api.snapshot))
        assertEquals(ForgetEarlierResult.FORGOTTEN, forgotten.result)
        assertEquals(CopyKey.REMADE_ACCOUNT_FORGOTTEN, forgotten.words.line?.key)
        assertEquals(listOf(email), forgotten.words.line?.values)

        // The next sign-in under the address: the engine's notice, until the person dismisses it.
        m.run({ entry.submitSignIn(assertIs(snapshot.entry), email, FakeScenes.PASSWORD) })
        val notice = assertNotNull(api.snapshot.rememberedNewAccount)
        assertEquals(CopyKey.REMADE_ACCOUNT_REMEMBERED, notice.line.key)
        m.onSnapshot(api.snapshot)
        assertNotNull(api.snapshot.rememberedNewAccount, "the model never dismisses it by itself")
        m.dismissNewAccountRemembered(notice)
        assertNull(api.snapshot.rememberedNewAccount)
        assertEquals(1, api.count("dismissRemembered"), "the person's dismissal of the one on show is passed on")
        m.dismissNewAccountRemembered(notice)
        assertEquals(1, api.count("dismissRemembered"), "a notice no longer on show is not passed on")
    }

    /** Attack: an answer is said in words of the model's, or not at all. Each is the engine's line, naming the address. */
    @Test
    fun eachAnswerIsSaidInItsOwnLine() {
        for (answer in listOf(ForgetEarlierResult.UNDER_WAY, ForgetEarlierResult.REQUEST_KEPT, ForgetEarlierResult.ACCOUNT_OPEN, ForgetEarlierResult.NOTHING_TO_FORGET)) {
            val (api, m) = refusedSignIn()
            api.fake.script.forgetAnswer = answer
            m.askToForgetEarlierAccount()
            m.forgetEarlierAccount()
            val said = assertNotNull(m.saidOn(api.snapshot), "$answer")
            assertEquals(answer, said.result)
            assertEquals(answer.sentence, said.words.line?.key, "$answer")
            assertEquals(listOf(email), said.words.line?.values)
            assertEquals(1, api.count("forgetEarlier"))
        }
    }

    /** Attack: the forgetting is under way and a second tap of its second step sends it again. It is sent once. */
    @Test
    fun aForgettingUnderWayIsSentOnce() {
        val (api, m) = refusedSignIn()
        m.askToForgetEarlierAccount()
        assertTrue(assertNotNull(api.snapshot.earlierAccount).confirming)
        api.hold = kotlinx.coroutines.CompletableDeferred()
        m.forgetEarlierAccount()
        assertEquals(1, api.count("forgetEarlier"), "the bed: the forgetting is under way")
        m.forgetEarlierAccount()
        api.release()
        assertEquals(1, api.count("forgetEarlier"), "sent once")
    }
}
