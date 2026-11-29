package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Forgetting a server over a copy stopped at a jump of the server's change counter, over the fake: the second step of the
 * forgetting after a deletion of unknown outcome, and the drawn question of "Forget this server" with its confirmation
 * button. "Keep me signed in" is on, and the stand-in switch records every time it is set.
 */
class ForgetOverStoppedCopyTest {
    private class Switch {
        var on = false
        var keptFor: String? = null
        val sets = ArrayList<Boolean>()
        var api: FakeDesktopAppApi? = null
        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@Switch.on
            override val unknown: Boolean get() = false
            override val keptFor: String? get() = this@Switch.keptFor
            override val stoppedCopyAtRest: Boolean get() = false
            override fun set(on: Boolean, account: String?) {
                sets += on
                this@Switch.on = on
                this@Switch.keptFor = account
                if (!on) api?.script?.keepSignedInTurnedOff()
            }
        }
    }

    private class At(val api: FakeDesktopAppApi, val m: TrustModel, val sw: Switch) {
        val instance: InstanceSnapshot get() = assertNotNull(api.snapshot.instance)
    }

    private fun unlocked(): At {
        val sw = Switch()
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.setKeepSignIn(true)
        assertTrue(sw.on)
        sw.sets.clear()
        return At(api, m, sw)
    }

    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty())
    }

    private fun At.lock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** A login saved while the server does not answer: it waits on this computer. */
    private fun At.savedOffline(name: String) {
        val c = assertNotNull(api.fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** Draws [content], presses [text] once, and says whether something took the press. */
    private fun pressed(text: String, content: @Composable () -> Unit): Boolean {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.pressLast(text)
        } finally {
            d.close()
        }
    }

    private fun shownAs(key: CopyKey): String = UiText.of(key).shown()

    private val backupLine = UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT).shown()
    private val backupButton = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val forgetButton = UiText.ph(Placeholder.FORGET_UNKNOWN_CONFIRM).shown()
    private val forgetServerButton = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
    private val unsentKeys = setOf(
        CopyKey.DELETION_UNKNOWN_FORGET_UNSENT_CANNOT_TELL, CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT,
        CopyKey.DELETION_UNKNOWN_FORGET_ONE_UNSENT, CopyKey.DELETION_UNKNOWN_FORGET_UNSENT,
    )

    /** Asserts [seq] appears in [lines] as consecutive lines, and returns its start. */
    private fun consecutive(lines: List<String>, seq: List<String>): Int {
        val at = lines.indexOf(seq.first())
        assertTrue(at >= 0, "missing ${seq.first()} in $lines")
        assertEquals(seq, lines.subList(at, minOf(lines.size, at + seq.size)), "in order and adjacent: $lines")
        return at
    }

    @Test
    fun theSecondStepOfAnOpenStoppedCopyDrawsItsLinesInOrderBetweenTheBackupAndTheTwoButtons() {
        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        val c = assertNotNull(a.m.forgetUnknownCheck())
        assertTrue(c.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, assertNotNull(c.restoredLine).key)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_CONFIRM, c.confirmLine.key)
        assertTrue(c.unsentLine.key in unsentKeys)
        val expected = listOf(backupLine, UiText.of(c.confirmLine).shown(), UiText.of(c.unsentLine).shown())
        assertEquals(expected, forgetUnknownConfirmLines(c).map { it.shown() })
        assertTrue(forgetUnknownBackupOffered(a.m, c))
        a.m.askToForgetAfterUnknownDeletion(c)
        assertSame(c, a.m.forgetUnknownAsked.value)
        val lines = drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        consecutive(lines, listOf(backupLine, backupButton, expected[1], expected[2], cancel, forgetButton))
        assertEquals(1, lines.count { it == backupButton }, "one backup button: $lines")
    }

    @Test
    fun theSecondStepOfACopyThatIsNotStoppedDrawsNoBackupLineOrButtonOpenOrLocked() {
        val t = unlocked()
        t.api.script.deletionOutcomeUnknown = true
        t.m.onSnapshot(t.api.snapshot)
        val c = assertNotNull(t.m.forgetUnknownCheck())
        assertFalse(c.restoredStop)
        assertNull(c.restoredLine)
        assertEquals(listOf(UiText.of(c.confirmLine).shown(), UiText.of(c.unsentLine).shown()), forgetUnknownConfirmLines(c).map { it.shown() })
        assertFalse(forgetUnknownBackupOffered(t.m, c))
        t.m.askToForgetAfterUnknownDeletion(c)
        val lines = drawn { ForgetUnknownDeletionOffer(t.m, t.api.snapshot) }
        consecutive(lines, listOf(UiText.of(c.confirmLine).shown(), UiText.of(c.unsentLine).shown(), cancel, forgetButton))
        assertFalse(backupLine in lines, "$lines")
        assertFalse(backupButton in lines, "$lines")
        t.lock()
        val l = assertNotNull(t.m.forgetUnknownCheck())
        assertFalse(forgetUnknownBackupOffered(t.m, l))
        t.m.askToForgetAfterUnknownDeletion(l)
        val ll = drawn { ForgetUnknownDeletionOffer(t.m, t.api.snapshot) }
        assertFalse(backupLine in ll || backupButton in ll, "$ll")
    }

    @Test
    fun theSecondStepOfALockedStoppedCopyDrawsItsLinesInOrderAndNoBackupButton() {
        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        a.lock()
        val c = assertNotNull(a.m.forgetUnknownCheck())
        assertTrue(c.restoredStop)
        assertFalse(forgetUnknownBackupOffered(a.m, c))
        a.m.askToForgetAfterUnknownDeletion(c)
        val lines = drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        consecutive(lines, listOf(backupLine, UiText.of(c.confirmLine).shown(), UiText.of(c.unsentLine).shown(), cancel, forgetButton))
        assertFalse(backupButton in lines, "$lines")
    }

    /** After the backup's button the person can still forget: the offer is still handed, a new tap shows the step again, and forgetting works. */
    @Test
    fun afterTheBackupButtonThePersonCanStillForgetAfterAnUnknownDeletion() {
        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        val c = assertNotNull(a.m.forgetUnknownCheck())
        a.m.askToForgetAfterUnknownDeletion(c)
        assertTrue(pressed(backupButton) { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) })
        a.m.onSnapshot(a.api.snapshot)
        assertNotNull(a.api.snapshot.account, "nothing forgotten")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertNotNull(a.m.content.value?.state?.exporting, "backup panel open")
        assertNull(a.m.forgetUnknownAsked.value, "step closed")
        val again = assertNotNull(a.m.forgetUnknownCheck(), "the offer is still handed")
        assertTrue(again.restoredStop)
        val offerLines = drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        assertTrue(UiText.of(again.offerLine).shown() in offerLines, "first step shown again: $offerLines")
        a.m.askToForgetAfterUnknownDeletion(again)
        assertSame(again, a.m.forgetUnknownAsked.value, "a new tap shows the second step again")
        val d2 = RestoreTestKit.Drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        try {
            val lines = d2.lines()
            consecutive(lines, listOf(backupLine, backupButton, UiText.of(again.confirmLine).shown()))
            assertTrue(d2.press(forgetButton), "the forget button is there: $lines")
        } finally {
            d2.close()
        }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "forgotten after all")
    }

    /** Another check object that says the same ends nothing, through the model and through the shared code. */
    @Test
    fun anotherCheckObjectThatSaysTheSameEndsNothingAfterAnUnknownDeletion() {
        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        val old = assertNotNull(a.m.forgetUnknownCheck())
        a.api.script.deletionOutcomeUnknown = false
        assertNull(a.m.forgetUnknownCheck())
        a.api.script.deletionOutcomeUnknown = true
        a.m.onSnapshot(a.api.snapshot)
        val now = assertNotNull(a.m.forgetUnknownCheck())
        assertNotSame(old, now)
        assertEquals(old.restoredStop, now.restoredStop)
        assertEquals(old.unsentChanges, now.unsentChanges)
        assertEquals(old.email, now.email)
        a.m.askToForgetAfterUnknownDeletion(old)
        assertNull(a.m.forgetUnknownAsked.value, "the old object raises no step")
        assertNull(a.m.forgetAfterUnknownDeletion(old), "the model ends nothing")
        a.m.askToForgetAfterUnknownDeletion(now)
        assertSame(now, a.m.forgetUnknownAsked.value)
        assertNull(a.m.forgetAfterUnknownDeletion(old), "the old object while the new one is on show ends nothing")
        assertEquals(PlainResult.STALE, runBlocking { a.api.forgetAfterUnknownDeletion(old) }, "the shared code ends nothing")
        a.m.onSnapshot(a.api.snapshot)
        assertNotNull(a.api.snapshot.account, "nothing forgotten")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
    }

    // ---- the drawn question of "Forget this server": its Cancel and its confirmation button ----

    /** The confirmation button of the question drawn over a stopped copy forgets it; the Cancel button closes the question and forgets nothing. */
    @Test
    fun theDrawnQuestionOverAStoppedCopyForgetsOnlyOnItsConfirmationButtonAndClosesOnCancel() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        var closed = 0
        val lines = drawn { ForgetServerQuestion(a.m, a.instance) { closed++ } }
        assertTrue(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET) in lines, "$lines")
        assertTrue(forgetServerButton in lines, "$lines")
        assertTrue(cancel in lines, "$lines")
        assertTrue(pressed(cancel) { ForgetServerQuestion(a.m, a.instance) { closed++ } }, "the Cancel button is there")
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(1, closed, "Cancel closes the question")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "Cancel forgets nothing")
        assertEquals(emptyList(), a.sw.sets)
        assertTrue(pressed(forgetServerButton) { ForgetServerQuestion(a.m, a.instance) { closed++ } }, "the confirmation button is there")
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(2, closed, "the answer that held closes the question")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "forgotten")
        assertEquals(listOf(false), a.sw.sets, "the person's own end switches it off once")
    }

    /** The question stays up when the answer says the check no longer held, and then draws the check read anew. */
    @Test
    fun theDrawnQuestionReadsItsCheckAnewAtALockAndItsConfirmationThenForgets() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        var closed = 0
        val d = RestoreTestKit.Drawn { ForgetServerQuestion(a.m, a.instance) { closed++ } }
        try {
            assertTrue(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET) in d.lines())
            assertFalse(shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN) in d.lines(), "open: the count is known")
            assertTrue(backupButton in d.lines(), "open: the backup is offered")
            a.lock()
            val locked = d.lines()
            assertTrue(shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN) in locked, "the check read anew is drawn: $locked")
            assertFalse(backupButton in locked, "locked: no backup: $locked")
            assertEquals(0, closed, "the question stays up")
            assertEquals(AppPhase.LOCKED, a.api.snapshot.phase, "nothing forgotten")
            assertTrue(d.pressLast(forgetServerButton), "the confirmation button is there")
        } finally {
            d.close()
        }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(1, closed, "the answer that held closes the question")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "forgotten")
        assertNull(a.m.said.value, "nothing said")
        assertEquals(listOf(false), a.sw.sets)
    }

    /** The plain form, drawn before the copy stopped, stays up on the not-confirmed answer and draws the check read anew. */
    @Test
    fun theDrawnPlainQuestionStaysUpWhenTheCopyStoppedAfterItWasDrawn() {
        val a = unlocked()
        a.savedOffline("Bank")
        var closed = 0
        val d = RestoreTestKit.Drawn { ForgetServerQuestion(a.m, a.instance) { closed++ } }
        try {
            assertTrue(UiText.ph(Placeholder.FORGET_DELETES_COPY).shown() in d.lines())
            a.stop()
            assertTrue(d.pressLast(forgetServerButton), "the confirmation button is there")
            val after = d.lines()
            assertEquals(0, closed, "the question stays up: $after")
            assertTrue(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET) in after, "the check read anew is drawn: $after")
        } finally {
            d.close()
        }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing forgotten")
        assertNull(a.m.said.value, "nothing said")
        assertEquals(emptyList(), a.sw.sets)
    }

    /** A copy that stopped with no change waiting: the check asks, draws no count line, and its confirmation forgets. */
    @Test
    fun aStopWithNoChangeWaitingAsksAndItsConfirmationForgets() {
        val a = unlocked()
        a.stop()
        val check = assertNotNull(a.m.forgetCheck(a.instance))
        assertTrue(check.needsConfirmation)
        assertNull(check.countLine, "nothing waits")
        val lines = drawn { ForgetServerQuestion(a.m, a.instance) {} }
        assertTrue(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET) in lines, "$lines")
        assertTrue(backupButton in lines, "$lines")
        var answered: PlainResult? = null
        a.m.forgetServerConfirmed(check) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.DONE, answered)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertNull(a.m.said.value, "nothing said")
        assertEquals(listOf(false), a.sw.sets)
        assertFalse(a.sw.on)
    }

    // ---- what the answers leave of the person's own end ----

    @Test
    fun afterAStaleAnswerALaterEndByTheServerIsNotThePersonsOwn() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val old = assertNotNull(a.m.forgetCheck(a.instance))
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        var answered: PlainResult? = null
        a.m.forgetServerConfirmed(old) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.STALE, answered)
        assertNull(a.m.said.value, "nothing said after STALE")
        assertEquals(emptyList(), a.sw.sets)
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        a.api.script.sessionEndedByServer()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(emptyList(), a.sw.sets, "the server's end after STALE is not the person's own")
        assertTrue(a.sw.on)
    }

    @Test
    fun afterTheNotConfirmedAnswerALaterEndByTheServerIsNotThePersonsOwn() {
        val a = unlocked()
        a.stop()
        a.m.forgetServer(a.instance)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        a.api.script.sessionEndedByServer()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(emptyList(), a.sw.sets, "the server's end after the not-confirmed answer is not the person's own")
        assertTrue(a.sw.on)
    }

    @Test
    fun theConfirmationItselfIsThePersonsOwnEnd() {
        val a = unlocked()
        a.stop()
        a.m.forgetServerConfirmed(assertNotNull(a.m.forgetCheck(a.instance)))
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertEquals(listOf(false), a.sw.sets)
        assertFalse(a.sw.on)
    }
}
