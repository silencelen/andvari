package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeAppApi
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
 * The account's deletion on the iPhone, and what the phone keeps after it: a confirmed deletion leaves the first screen
 * as on a fresh install; an answer nobody can tell is never said as deleted nor as not deleted, and the account can be
 * forgotten on this phone only after its own second step. Android's model cases, over the iPhone's fake.
 */
class IphoneDeletionTest {
    private fun at(scene: FakeScene): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(scene))
        return api to model(api)
    }

    private fun IphoneTrustModel.delete(api: FakeAppApi, email: String = FakeScenes.EMAIL) {
        deleteAccount(assertNotNull(assertNotNull(api.snapshot.account).deletion), email, FakeScenes.PASSWORD, null)
        onSnapshot(api.snapshot)
    }

    /** Attack: a confirmed deletion leaves the account's state behind, or the model says it in place of the engine's notice. */
    @Test
    fun aConfirmedDeletionLandsOnTheFirstScreenWithTheEnginesNotice() {
        val (api, m) = at(FakeScene.DELETION)
        m.delete(api.fake)
        assertEquals(1, api.count("delete"))
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertNotNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).accountDeleted, "the engine's notice says it")
        assertNull(m.saidOn(api.snapshot), "the model adds no line of its own")
        assertFalse(m.deletionCannotTell(api.snapshot))
    }

    /** Attack: an account whose deletion got no answer is forgotten without its second step, or not at all. */
    @Test
    fun forgettingAnAccountWhoseDeletionGotNoAnswerAsksFirstThenForgetsIt() {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        assertTrue(assertNotNull(assertNotNull(api.snapshot.account).deletion).outcomeUnknown)
        m.askToForgetUnknownDeletion()
        assertNotNull(m.forgetUnknownAsked.value, "the offer's second step")
        assertEquals(0, api.count("forgetUnknown"), "nothing is forgotten by the step")
        m.forgetUnknownDeletion(SaidSection.DELETION)
        m.onSnapshot(api.snapshot)
        assertEquals(1, api.count("forgetUnknown"))
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the account is forgotten on this phone")
        assertFalse(m.deletionCannotTell(api.snapshot), "the outcome is no longer this phone's to tell")
        assertNull(m.forgetUnknownAsked.value)
    }

    /** Attack: a deletion a lock overtook is said as deleted or as failed. Nothing was deleted, and the lock says so. */
    @Test
    fun aDeletionALockOvertookDeletesNothingAndSaysSo() {
        val (api, m) = at(FakeScene.DELETION)
        val screen = assertNotNull(assertNotNull(api.snapshot.account).deletion)
        api.fake.script.holdNext()
        m.deleteAccount(screen, screen.email, FakeScenes.PASSWORD, null)
        assertTrue(api.fake.script.holding)
        m.act { lock() }
        api.fake.script.releaseHold()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the account is still here, locked")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        assertNull((api.snapshot.entry as? EntryScreen.FirstRun)?.accountDeleted, "nothing was deleted")
        assertFalse(m.deletionCannotTell())
    }

    /**
     * Attack (P5): an answer of the engine is said on another screen, or in words of its own. Each refusal is said in the
     * deletion's section with the result itself, the account still there; DONE and an outcome nobody knows say nothing
     * there.
     */
    @Test
    fun eachDeletionAnswerIsAValueInTheDeletionSection() {
        val (api, m) = at(FakeScene.DELETION)
        m.delete(api.fake, email = "someone.else@example.com")
        val said = assertNotNull(m.saidIn(api.snapshot, SaidSection.DELETION))
        assertEquals(DeletionResult.EMAIL_MISMATCH, said.result)
        assertNull(said.words.own)
        assertNull(m.saidOn(api.snapshot)?.takeIf { it.section == null }, "not under the screen's top")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)

        m.deleteAccount(assertNotNull(api.snapshot.account?.deletion), FakeScenes.EMAIL, "not the password", null)
        assertEquals(DeletionResult.WRONG_PASSWORD, m.saidIn(api.snapshot, SaidSection.DELETION)?.result)
        assertNotNull(api.snapshot.account)
    }

    /**
     * Attack (P5): an outcome nobody knows is said as deleted, or as not deleted, or the phone forgets the account by
     * itself. Nothing is said in place; the open vault says nothing of it; once locked the lock screen cannot tell, and
     * the copy is kept, as on Android; the account is there until the person forgets it after the second step.
     */
    @Test
    fun anUnknownOutcomeIsNeverSaidAsDeletedOrAsNotDeleted() {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        assertNull(m.saidOn(api.snapshot), "neither deleted nor not deleted is said")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the phone keeps the account")
        assertFalse(m.deletionCannotTell(api.snapshot), "the open vault's deletion screen says it itself")
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertTrue(m.deletionCannotTell(api.snapshot), "the lock screen cannot tell")
        assertTrue(m.deletionCopyKept(api.snapshot), "the lock screen's session is stored: the copy is kept")
        assertNull((api.snapshot.entry as? EntryScreen.FirstRun)?.accountDeleted)
        assertNotNull(m.forgetUnknownCheck(), "the offer to forget it stands")
        assertEquals(0, api.count("forgetUnknown"), "nothing forgot it by itself")
    }

    /**
     * Attack: a deletion whose outcome nobody knows is answered after the session already ended, so the snapshot carries
     * no deletion that says so, and the first screen then says nothing of it: the person is never told andvari cannot
     * tell. The answer itself keeps the outcome for the account it was asked for. The bed: before that answer, nothing
     * says so.
     */
    @Test
    fun anUnknownOutcomeAnsweredAfterTheSessionEndedIsStillKept() {
        val (api, m) = at(FakeScene.VAULTS)
        m.run({ signOut() })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertNull(api.snapshot.account?.deletion, "the snapshot carries no deletion")
        assertFalse(m.deletionCannotTell(api.snapshot), "the bed: nothing says so before the answer")
        m.deletionAnswered(DeletionResult.OUTCOME_UNKNOWN)
        assertTrue(m.deletionCannotTell(api.snapshot), "the first screen cannot tell")
    }

    /** The line a screen shows for a deletion nobody can tell yet, from what the screen hands. */
    private fun deletionLine(api: Ends, m: IphoneTrustModel): IphoneText? =
        IphoneSentences.deletionCannotTell(api.snapshot, m.deletionCannotTell(api.snapshot), m.deletionCopyKept(api.snapshot))

    private fun placeholderOf(text: IphoneText?): IphonePlaceholder = assertIs<IphoneText.Ph>(assertNotNull(text)).placeholder

    /**
     * Attack: after the person's own lock, a deletion whose answer was lost is said as the server's sign-out of this
     * device, which sends the person to sign in again where unlocking is the step. The lock screen says what the engine's
     * own flag says: andvari asked and got no answer.
     */
    @Test
    fun afterThePersonsOwnLockTheLockScreenSaysTheDeletionGotNoAnswer() {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        val locked = assertNotNull(api.snapshot.locked)
        assertTrue(locked.deletionOutcomeUnknown, "the bed: the engine's own flag stands")
        assertFalse(locked.signedOutByServer, "the bed: the person locked")
        assertEquals(IphonePlaceholder.LOCK_DELETION_OUTCOME_UNKNOWN, placeholderOf(deletionLine(api, m)))
    }

    /** The open vault after a deletion whose answer was lost: its deletion screen says it, and no line of this kind stands. */
    @Test
    fun theOpenVaultShowsNoLineOfItsOwnForAnUnknownDeletion() {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNull(deletionLine(api, m))
    }

    /** A deletion whose answer was lost, then the server's end of the session: the lock screen it leaves. */
    private fun signedOutByTheServerAfterAnUnknownDeletion(): Pair<Ends, IphoneTrustModel> {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        api.fake.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        val locked = assertNotNull(api.snapshot.locked)
        assertTrue(locked.signedOutByServer, "the bed: the server ended the session")
        assertTrue(locked.deletionOutcomeUnknown, "the bed: the engine's own flag stands here too")
        return api to m
    }

    /**
     * Attack: the lock screen of a session the server ended after a deletion whose answer was lost loses the line that
     * the server signed this device out and that its copy is kept.
     */
    @Test
    fun signedOutByTheServerTheLockScreenSaysSoWithTheCopyKept() {
        val (api, m) = signedOutByTheServerAfterAnUnknownDeletion()
        assertTrue(m.deletionCopyKept(api.snapshot))
        assertEquals(IphonePlaceholder.DELETION_CANNOT_TELL, placeholderOf(deletionLine(api, m)))
    }

    /** Attack: signed in again from that lock screen, the first screen says the engine's notice and the phone's own line both. */
    @Test
    fun theFirstScreenSaysTheEnginesNoticeAlone() {
        val (api, m) = signedOutByTheServerAfterAnUnknownDeletion()
        api.fake.signInAgain(assertNotNull(api.snapshot.locked))
        m.onSnapshot(api.snapshot)
        val notice = assertNotNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).deletionOutcomeUnknown, "the bed: the engine's notice")
        assertTrue(m.deletionCannotTell(api.snapshot), "the bed: the phone's own flag stands as well")
        assertEquals(IphoneSentences.line(notice.line).shown(), assertNotNull(deletionLine(api, m)).shown(), "the engine's notice, and only it")
    }

    /** Where the first screen carries no notice of the engine's, the phone's own line says it, with the copy kept or not. */
    @Test
    fun withoutTheEnginesNoticeTheFirstScreenSaysThePhonesOwnLine() {
        val (api, m) = at(FakeScene.VAULTS)
        m.run({ signOut() })
        m.onSnapshot(api.snapshot)
        m.deletionAnswered(DeletionResult.OUTCOME_UNKNOWN)
        assertNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).deletionOutcomeUnknown, "the bed: no notice of the engine's")
        val own = if (m.deletionCopyKept(api.snapshot)) IphonePlaceholder.DELETION_CANNOT_TELL else IphonePlaceholder.DELETION_CANNOT_TELL_NO_COPY
        assertEquals(own, placeholderOf(deletionLine(api, m)))
    }

    /**
     * The device itself ended the session because it could not confirm it in time, after a deletion whose answer was
     * lost. The server did not sign the device out, so the lock screen must not say it did: it says the deletion got no
     * answer.
     */
    @Test
    fun notConfirmedEndAfterALostDeletionAnswerSaysTheDeletionGotNoAnswer() {
        val (api, m) = at(FakeScene.DELETION)
        api.fake.script.deletionAnswerLost = true
        m.delete(api.fake)
        api.fake.script.sessionNotConfirmed()
        m.onSnapshot(api.snapshot)
        val locked = assertNotNull(api.snapshot.locked)
        assertTrue(locked.sessionNotConfirmed, "the bed: the device could not confirm the session")
        assertTrue(locked.deletionOutcomeUnknown, "the bed: the engine's own flag stands")
        assertEquals(IphonePlaceholder.LOCK_DELETION_OUTCOME_UNKNOWN, placeholderOf(deletionLine(api, m)))
    }

    /** Every one of the sixteen inputs of the line reaches exactly its line. */
    @Test
    fun allSixteenInputsReachExactlyTheirLine() {
        val notice = DeletionOutcomeUnknownNotice("bo@example.org", InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false))
        val noticeShown = IphoneSentences.line(notice.line).shown()
        for (lockedUnknown in listOf(false, true)) for (n in listOf(null, notice)) for (cannotTell in listOf(false, true)) for (copyKept in listOf(false, true)) {
            val got = IphoneSentences.deletionLine(lockedUnknown, n, cannotTell, copyKept)
            val inputs = "locked=$lockedUnknown notice=${n != null} cannotTell=$cannotTell copyKept=$copyKept"
            when {
                lockedUnknown -> assertEquals(IphonePlaceholder.LOCK_DELETION_OUTCOME_UNKNOWN, placeholderOf(got), inputs)
                n != null -> assertEquals(noticeShown, assertNotNull(got, inputs).shown(), inputs)
                !cannotTell -> assertNull(got, inputs)
                copyKept -> assertEquals(IphonePlaceholder.DELETION_CANNOT_TELL, placeholderOf(got), inputs)
                else -> assertEquals(IphonePlaceholder.DELETION_CANNOT_TELL_NO_COPY, placeholderOf(got), inputs)
            }
        }
    }
}
