package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lines the account's prompts say on a copy stopped at a jump of the server's change counter (decided on 26 November
 * 2026): the alert over a request this device could not read says that it can't cancel it and offers no button; the
 * operator recovery's two questions say that they can be answered after a sign-out and a sign-in again. Read as the
 * screens read them: from the prompt the app interface hands, on the stand-in engine, and from the prompt's own model.
 */
class StoppedCopyPromptLinesTest {
    private val label = InstanceLabel("Home", "https://h.example", ServerKind.PRIVATE_SERVER, false)

    /** The model: a stopped copy's unreadable request has its own line and no way to Settings; the twin as before. */
    @Test fun anUnreadableRequestOnAStoppedCopySaysItCannotBeCancelledHereAndOffersNoButton() {
        val stopped = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, stopped.unreadableLine)
        assertFalse(stopped.offersRecoverySettings, "no button under it")
        val open = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, open.unreadableLine, "twin: a copy not stopped")
        assertTrue(open.offersRecoverySettings, "twin: the way to Settings")
        assertNull(AccountPrompt.RecoveryRequest(emptyList(), unreadable = false, stopped = true).unreadableLine, "nothing unread, no line")
    }

    private fun FakeAppApi.prompt(): AccountPrompt.RecoveryRequest? =
        assertNotNull(snapshot.account).prompts.filterIsInstance<AccountPrompt.RecoveryRequest>().firstOrNull()

    /** The stand-in hands the stopped form once the copy stops; before, the twin. */
    @Test fun theStandInHandsTheStoppedFormOfTheUnreadableAlert() {
        val f = FakeScenes.at(FakeScene.VAULTS)
        val s = assertNotNull(f.session)
        s.account.helpListUnread = true
        f.publish()
        val before = assertNotNull(f.prompt(), "the alert")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, before.unreadableLine, "twin: before the stop")
        assertTrue(before.offersRecoverySettings)
        f.script.jumpStopsTheCopy()
        val after = assertNotNull(f.prompt())
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, after.unreadableLine)
        assertFalse(after.offersRecoverySettings)
    }

    /**
     * The stand-in, a stopped copy and a request it could not read with no row: only the line that says it can't be
     * cancelled here stands, not "You can still cancel it here". With a row beside it, both lines stand.
     */
    @Test fun theStandInOffersNoCancelHereOverAStoppedCopysUnreadableRequestWithNoRow() {
        val f = FakeScenes.at(FakeScene.VAULTS)
        val s = assertNotNull(f.session)
        s.account.helpListUnread = true
        f.publish()
        f.script.jumpStopsTheCopy()
        val alone = assertNotNull(f.prompt())
        assertTrue(alone.requests.isEmpty(), "no row")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, alone.unreadableLine)
        assertNull(alone.stoppedLine, "nothing to cancel here")
        assertNotNull(f.script.someoneAsksOperator(AppPlatform.WINDOWS))
        val beside = assertNotNull(f.prompt())
        assertEquals(1, beside.requests.size, "a row")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, beside.unreadableLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, beside.stoppedLine)
    }

    /** The operator recovery's question on the stand-in: no line before the stop, the line after it. */
    @Test fun theKeepOperatorQuestionOnAStoppedCopySaysItCanBeAnsweredAfterASignInAgain() {
        val f = FakeScenes.at(FakeScene.VAULTS)
        val s = assertNotNull(f.session)
        s.server.recoveryKey = true
        s.server.kind = ServerKind.PRIVATE_SERVER
        s.account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
        f.ownMirrors -= s.account.userId
        f.publish()
        val before = assertNotNull(assertNotNull(f.snapshot.account).prompts.filterIsInstance<AccountPrompt.KeepOperatorRecovery>().firstOrNull(), "the question")
        assertNull(before.stoppedLine, "twin: before the stop")
        f.script.jumpStopsTheCopy()
        val after = assertNotNull(assertNotNull(f.snapshot.account).prompts.filterIsInstance<AccountPrompt.KeepOperatorRecovery>().firstOrNull())
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, after.stoppedLine)
    }

    /** The model of the other question: the same line, carried as the prompt was made. */
    @Test fun theRecoveryKeyChangedQuestionCarriesTheLineWhereTheCopyIsStopped() {
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, AccountPrompt.RecoveryKeyChanged(label, CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN).stoppedLine)
        assertNull(AccountPrompt.RecoveryKeyChanged(label).stoppedLine)
    }
}
