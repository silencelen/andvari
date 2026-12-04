package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * No copy on this phone is deleted over changes that were not sent without the person being told how many (rule of
 * 2026-11-17), at every place the iPhone signs out: Settings, the lock screen, the account its server signed out and the
 * phone kept, and the switch to another server's invitation. The Android app's cases, over the iPhone's fake.
 */
class IphoneSignOutAskTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, IphoneTrustModel> {
        val api = fake(scene)
        return api to model(api)
    }

    /** Attack: one confirmation is skipped where nothing waits, or adds a step: it signs out at once, as before. */
    @Test
    fun settingsWithNothingWaitingSignsOutAsToday() {
        val (api, m) = at(FakeScene.VAULTS)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(SignOutStep.FIRST, ask.step)
        val check = assertNotNull(ask.check)
        assertEquals(0, check.unsentChanges)
        assertNull(check.line, "no line about changes")
        assertNull(check.sendFirstLabel, "nothing to send first")
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "one confirmation signs out")
        assertEquals(SignOutStep.CLOSED, ask.step)
    }

    /** Attack: changes waiting are deleted by the first confirmation, or by backing out. Only the second signs out. */
    @Test
    fun settingsWithChangesWaitingSaysHowManyAndOnlyTheSecondConfirmationSignsOut() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        api.offlineSave("Shop")
        val ask = m.signOutAsk()
        ask.open()
        val line = assertNotNull(ask.check?.line, "the line says how many are lost")
        assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST, line.key)
        assertEquals(listOf("2"), line.values)
        assertEquals(CopyKey.SIGN_OUT_SEND_FIRST, ask.check?.sendFirstLabel?.key, "it offers to send them first")
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the first confirmation deletes nothing")
        ask.close()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "backing out deletes nothing")

        ask.open()
        ask.confirm()
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the second confirmation signs out")
    }

    /** Attack: a send that fails is taken as done and the next tap signs out over the changes. */
    @Test
    fun sendingFirstThatFailsKeepsEverythingAndStillAsks() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        val ask = m.signOutAsk()
        ask.open()
        ask.sendFirst()
        assertEquals(SendFirstResult.NOT_ALL_SENT, ask.state.value.sendAnswer)
        assertEquals(CopyKey.SIGN_OUT_SEND_FIRST_FAILED, SendFirstResult.NOT_ALL_SENT.sentence, "said in the confirmation by its sentence")
        assertEquals(1, ask.check?.unsentChanges, "the check is read again")
        assertEquals(SignOutStep.FIRST, ask.step)
        assertFalse(ask.state.value.sending)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step, "still asked twice")
    }

    /** Attack: after everything was sent, the stale count still asks twice (or the send's answer is said as a failure). */
    @Test
    fun sendingFirstThatSucceedsLetsTheOneConfirmationSignOut() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        val ask = m.signOutAsk()
        ask.open()
        assertTrue(ask.asksTwice)
        assertNotNull(api.fakeContent).setOffline(false)
        ask.sendFirst()
        assertNull(ask.state.value.sendAnswer, "nothing to say: everything was sent")
        assertEquals(0, ask.check?.unsentChanges)
        assertNull(ask.check?.line)
        assertFalse(ask.asksTwice)
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    /** Attack: the second confirmation signs out on a count that no longer holds. */
    @Test
    fun aCheckThatNoLongerHoldsDeletesNothingAndOpensTheConfirmationAgainWithTheNewCount() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        val ask = m.signOutAsk()
        ask.open()
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        api.offlineSave("Mail")
        ask.confirm()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "a check that no longer holds deletes nothing")
        assertEquals(SignOutStep.FIRST, ask.step, "the first confirmation again")
        assertEquals(listOf("2"), ask.check?.line?.values)
        assertNull(m.said.value, "the confirmation itself says it; nothing else under the screen")
    }

    /** Attack: a change made after a one-step confirmation opened is deleted by its one tap. */
    @Test
    fun aChangeMadeBeforeAOneStepConfirmationIsCaughtTheSameWay() {
        val (api, m) = at(FakeScene.VAULTS)
        val ask = m.signOutAsk()
        ask.open()
        assertFalse(ask.asksTwice)
        api.offlineSave("Bank")
        ask.confirm()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing signed out: a change waits now")
        assertEquals(SignOutStep.FIRST, ask.step)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST_ONE, ask.check?.line?.key, "one change: the line's one-form")
    }

    /** Attack: locked, the phone cannot count, and the sign-out goes on one tap. It says so and asks twice. */
    @Test
    fun theLockScreenSaysThisPhoneCannotTellAndStillAsksTwice() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertNull(check.unsentChanges)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, check.line?.key)
        assertNull(check.sendFirstLabel, "nothing can be sent while locked")
        ask.sendFirst()
        assertNull(ask.state.value.sendAnswer, "send first is not offered, so it does nothing")
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    /** Attack: the copy kept after the server's end is deleted without the person being told it cannot be counted. */
    @Test
    fun theKeptAccountCannotBeCountedSoItsSignOutSaysSoAndAsksTwice() {
        val (api, m) = at(FakeScene.VAULTS)
        api.offlineSave("Bank")
        api.script.sessionEndedByServer()
        api.signInAgain(assertNotNull(api.snapshot.locked))
        m.onSnapshot(api.snapshot)
        assertNotNull(api.snapshot.keptSignedOut)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, ask.check?.line?.key)
        assertNull(ask.check?.sendFirstLabel)
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        ask.close()
        assertNotNull(api.snapshot.keptSignedOut, "backing out keeps the copy")
        ask.open()
        ask.confirm()
        ask.confirm()
        assertNull(api.snapshot.keptSignedOut)
        assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
    }

    /** Attack: the switch adds a confirmation where nothing waits. It goes at once. */
    @Test
    fun theSwitchWithNothingWaitingGoesAtOnce() {
        val (api, m) = at(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(api.snapshot.account).opened)
        val ask = m.switchAsk(opened).also { it.open() }
        assertTrue(ask.state.value.switching)
        assertNull(ask.check?.line)
        ask.confirm()
        assertNull(api.snapshot.account, "switched: signed out here")
        assertNotNull(api.snapshot.entry)
    }

    /** Attack: the switch signs out over changes waiting without saying how many or asking twice. */
    @Test
    fun theSwitchOverChangesWaitingSaysHowManySendsFirstAndAsksASecondTime() {
        val (api, m) = at(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(api.snapshot.account).opened)
        assertEquals(CopyKey.OTHER_INSTANCE_SIGNS_OUT_LINK_UNKNOWN, opened.signOutLine.key, "the fake's account: whether linking is required is not known")
        api.offlineSave("Bank")
        val ask = m.switchAsk(opened).also { it.open() }
        assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST_ONE, ask.check?.line?.key, "one change: the line's one-form")
        assertEquals(listOf("1"), ask.check?.line?.values)

        ask.sendFirst()
        assertEquals(SendFirstResult.NOT_ALL_SENT, ask.state.value.sendAnswer, "still offline")
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        assertNotNull(api.snapshot.account, "the switch's screen is the first confirmation; nothing is signed out yet")
        ask.back()
        assertEquals(SignOutStep.FIRST, ask.step, "back to the switch's screen")
        assertNotNull(api.snapshot.account)

        ask.confirm()
        ask.confirm()
        assertNull(api.snapshot.account, "the second confirmation switches")
        assertNotNull(api.snapshot.entry)
    }

    /** Attack: after everything was sent, the switch still asks twice on the old count. */
    @Test
    fun theSwitchAfterSendingFirstNeedsNoSecondConfirmation() {
        val (api, m) = at(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(api.snapshot.account).opened)
        api.offlineSave("Bank")
        val ask = m.switchAsk(opened).also { it.open() }
        assertNotNull(api.fakeContent).setOffline(false)
        ask.sendFirst()
        assertFalse(ask.asksTwice)
        ask.confirm()
        assertNull(api.snapshot.account)
    }
}
