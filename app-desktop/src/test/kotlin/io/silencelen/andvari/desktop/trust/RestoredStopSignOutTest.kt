package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sign-out of a copy stopped at a jump of the server's change counter (decided on 23 November 2026: it asks about
 * the backup file first), over the fake, by key: what each question says, in order, and where its buttons lead.
 */
class RestoredStopSignOutTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        var closed = 0
        fun ask(): SignOutAsk = SignOutAsk(m, SignOutAct.SignOut) { closed++ }
        fun switch(): SignOutAsk = SignOutAsk(m, SignOutAct.Switch(assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened))) { closed++ }
    }

    private fun model(api: FakeDesktopAppApi): At {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return At(api, m)
    }

    private fun unlocked(): At {
        val a = model(FakeScenes.desktopAt(FakeScene.LOCKED))
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        return a
    }

    /** The fake's stop of the open copy, as a jump of the server's counter makes it. */
    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
    }

    private fun At.lock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** A login saved while the server answers: it is sent, and nothing waits. */
    private fun At.savedBeforeTheStop(name: String) {
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
        assertEquals(0, c.state.queued)
    }

    /** A login saved while the server does not answer: it waits on this computer. */
    private fun At.savedOffline(name: String) {
        val c = assertNotNull(api.fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun ph(p: Placeholder): String = UiText.ph(p).shown()

    private fun shownAs(key: CopyKey): String = UiText.of(key).shown()

    private fun lines(ask: SignOutAsk): List<String> = firstQuestionLines(ask).map { it.shown() }

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** Presses the drawn control that shows [text]; false when none does. */
    private fun press(text: String, content: @Composable () -> Unit): Boolean {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.press(text)
        } finally {
            d.close()
        }
    }

    // ---- Settings, the vault open ----

    /**
     * A stopped copy with nothing queued, its sign-out asked from Settings, drawn: the question says the backup line
     * first, offers the backup under it, and its Sign out signs out at once. The copy reads and its backup opens.
     */
    @Test
    fun theSignOutFromSettingsOfAStoppedCopyWithNothingQueued() {
        val a = unlocked()
        a.savedBeforeTheStop("Bank")
        a.stop()
        val c = assertNotNull(a.m.content.value)
        assertTrue(c.state.serverStopped)
        assertFalse(forked(a.api.snapshot), "not a fork: Settings, its backup and its sign-out are offered")
        val bank = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "the copy's items are listed")
        assertNotNull(c.itemDetail(bank.itemId), "and read")
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) }, "the backup screen opens")
        c.closeExport()

        val ask = a.ask()
        val check = assertNotNull(ask.check)
        assertEquals(0, check.unsentChanges)
        assertTrue(check.needsConfirmation)
        assertNull(check.line)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        // The question's title, its one line, the way to the backup under it, then its two buttons (one row: their order
        // is the row's own, held by the sign-out's source case).
        val first = drawn { SignOutQuestion(a.m, null, a.api.snapshot) {} }
        assertEquals(listOf(ph(Placeholder.SIGN_OUT_CONFIRM), shownAs(CopyKey.RESTORED_KEEP_SAVES), ph(Placeholder.EXPORT_BACKUP)), first.take(3), first.toString())
        assertEquals(setOf(ph(Placeholder.STAY_SIGNED_IN), ph(Placeholder.SIGN_OUT)), first.drop(3).toSet(), first.toString())
        assertEquals(5, first.size, first.toString())
        ask.proceed()
        assertFalse(ask.second, "no second confirmation")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "the sign-out goes through")
        assertEquals(1, a.closed)
    }

    @Test
    fun aStoppedCopysSignOutAsksAboutTheBackupFileFirstAndSignsOutInOneStep() {
        val a = unlocked()
        a.stop()
        // Unconfirmed, the shared code refuses: the copy stays.
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, runBlocking { a.api.signOut() })
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        val ask = a.ask()
        assertEquals(0, assertNotNull(ask.check).unsentChanges)
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES)), lines(ask), "the backup line, and only it")
        assertNull(ask.sendFirstLabel)
        ask.proceed()
        assertFalse(ask.second)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertEquals(1, a.closed)
    }

    @Test
    fun oneChangeQueuedBeforeTheStopSaysTheStopThenTheCountAndAsksTwice() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val ask = a.ask()
        val check = assertNotNull(ask.check)
        assertEquals(1, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.line?.key)
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES), UiText.of(assertNotNull(check.line)).shown()), lines(ask))
        assertNull(ask.sendFirstLabel, "no \"Try sending them first\": a stopped copy sends nothing")
        assertFalse(shownAs(CopyKey.SIGN_OUT_SEND_FIRST) in drawn { SignOutQuestion(a.m, null, a.api.snapshot) {} })
        ask.proceed()
        assertTrue(ask.second, "the second confirmation, as today")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        ask.confirmLoss()
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    // ---- locked ----

    @Test
    fun lockedTheQuestionSaysTheStopThenCannotTellOffersNoBackupAndTheSecondConfirmationSignsOut() {
        val a = unlocked()
        a.stop()
        assertTrue(backupOffered(a.m, a.ask()), "offered while the vault is open")
        a.lock()
        val ask = a.ask()
        val check = assertNotNull(ask.check)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key)
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES), shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN)), lines(ask))
        assertFalse(backupOffered(a.m, ask), "no backup while locked")
        val first = drawn { SignOutQuestion(a.m, null, a.api.snapshot) {} }
        assertEquals(listOf(ph(Placeholder.SIGN_OUT_CONFIRM), shownAs(CopyKey.RESTORED_KEEP_SAVES), shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN)), first.take(3), first.toString())
        assertFalse(ph(Placeholder.EXPORT_BACKUP) in first)
        ask.proceed()
        assertTrue(ask.second)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        ask.confirmLoss()
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    /** Locked, the road to the backup: "Stay signed in" returns to the lock screen, whose unlock leads to Settings and its "Vault backup". */
    @Test
    fun lockedTheRoadToTheBackupIsStaySignedInThenTheUnlockThenSettings() {
        val a = unlocked()
        a.stop()
        a.lock()
        assertTrue(press(ph(Placeholder.STAY_SIGNED_IN)) { SignOutQuestion(a.m, null, a.api.snapshot) { a.closed++ } })
        assertEquals(1, a.closed, "the question closed")
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase, "nothing signed out")
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertFalse(forked(a.api.snapshot), "Settings is offered")
        assertTrue(ph(Placeholder.EXPORT_BACKUP) in drawn { BackupSection(a.m) }, "with its \"Vault backup\"")
        assertTrue(backupOffered(a.m, a.ask()), "and the question offers it again")
    }

    // ---- the way to the backup ----

    @Test
    fun theBackupButtonOpensThePanelOverTheVaultAndSignsNothingOut() {
        val a = unlocked()
        a.stop()
        assertTrue(backupOffered(a.m, a.ask()))
        assertTrue(press(ph(Placeholder.EXPORT_BACKUP)) { SignOutQuestion(a.m, null, a.api.snapshot) { a.closed++ } })
        assertEquals(1, a.closed, "the question closed")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing signed out")
        val c = assertNotNull(a.m.content.value, "the copy is there")
        assertEquals(ExportKind.BACKUP, assertNotNull(c.state.exporting).kind)
        // The shell shows the vault page while a panel is open, and the panel is drawn there.
        val window = drawn { TrustApp(a.m, null, "log") }
        assertTrue(ph(Placeholder.EXPORT_CHOOSE_PLACE) in window, window.toString())
    }

    // ---- the switch to another server's invitation ----

    @Test
    fun theSwitchsWindowOnAStoppedCopySaysTheLineBeforeTheUnsentLinesAndSwitchesInOneStep() {
        val a = model(FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE))
        a.stop()
        val opened = assertIs<OpenedInvite.OtherInstance>(a.api.snapshot.account?.opened)
        val ask = a.switch()
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES)), lines(ask))
        assertTrue(backupOffered(a.m, ask))
        val window = drawn { OtherInstanceWindow(a.m, a.api.snapshot, opened) }
        val said = UiText.of(opened.signOutLine).shown()
        assertTrue(window.indexOf(said) in 0 until window.indexOf(shownAs(CopyKey.RESTORED_KEEP_SAVES)), window.toString())
        assertEquals(window.indexOf(shownAs(CopyKey.RESTORED_KEEP_SAVES)) + 1, window.indexOf(ph(Placeholder.EXPORT_BACKUP)), window.toString())
        ask.proceed()
        assertFalse(ask.second)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertEquals(opened.inviteInstance.origin, a.api.snapshot.instance?.label?.origin, "switched")
    }

    @Test
    fun theSwitchsBackupButtonOpensThePanelAndLeavesTheInvitationOpen() {
        val a = model(FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE))
        a.stop()
        val opened = assertIs<OpenedInvite.OtherInstance>(a.api.snapshot.account?.opened)
        assertTrue(press(ph(Placeholder.EXPORT_BACKUP)) { OtherInstanceWindow(a.m, a.api.snapshot, opened) })
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(a.m.content.value).state.exporting).kind)
        assertIs<OpenedInvite.OtherInstance>(a.api.snapshot.account?.opened, "the invitation stays, for the Sharing page")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
    }

    // ---- a check that no longer holds ----

    @Test
    fun aCheckTakenBeforeTheStopAndConfirmedAfterItIsRefusedAndTheNewCheckHoldsTheLine() {
        val a = unlocked()
        val ask = a.ask()
        assertFalse(assertNotNull(ask.check).needsConfirmation, "before the stop nothing is asked")
        a.stop()
        ask.proceed()
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "refused: nothing is deleted")
        assertEquals(shownAs(CopyKey.UNSENT_NOT_CONFIRMED), assertNotNull(ask.said).shown())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, assertNotNull(ask.check).restoredLine?.key)
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES), shownAs(CopyKey.UNSENT_NOT_CONFIRMED)), lines(ask))
        assertEquals(0, a.closed)
        // Asked again, with the line: it signs out.
        ask.proceed()
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    @Test
    fun aCheckTakenBeforeALockAndConfirmedAfterItIsRefusedAndTheNewCheckHoldsTheLine() {
        val a = unlocked()
        a.stop()
        val ask = a.ask()
        a.lock()
        ask.proceed()
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase, "refused: nothing is deleted")
        assertEquals(shownAs(CopyKey.UNSENT_NOT_CONFIRMED), assertNotNull(ask.said).shown())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, assertNotNull(ask.check).restoredLine?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, assertNotNull(ask.check).line?.key)
        assertFalse(ask.second)
    }

    // ---- no stop ----

    @Test
    fun aCopyThatIsNotStoppedAsksAsToday() {
        val a = unlocked()
        val ask = a.ask()
        assertNull(ask.restoredLine)
        assertEquals(emptyList(), lines(ask))
        assertFalse(backupOffered(a.m, ask))
        assertFalse(ph(Placeholder.EXPORT_BACKUP) in drawn { SignOutQuestion(a.m, null, a.api.snapshot) {} })
        a.savedOffline("Bank")
        ask.reread()
        assertEquals(listOf(UiText.of(assertNotNull(ask.check?.line)).shown()), lines(ask))
        assertNotNull(ask.sendFirstLabel, "sending first is offered as today")
        ask.proceed()
        assertTrue(ask.second)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
    }

    // ---- a session the server ended, with the stop ----

    private fun At.window(): List<String> = drawn { TrustApp(m, null, "log") }

    /** The fake's stop, then a session the server ended over it. */
    private fun At.stopThenEnd() {
        stop()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
    }

    /**
     * Attack: a server that ends the session over a stopped copy. Unlocked again (read-only, a fork for the screens, so
     * Settings is not offered), the card's "Sign out" asks the backup line and offers the backup; its panel is drawn on
     * the vault page; the question asked again signs out in one step.
     */
    @Test
    fun anEndedSessionWithTheStopReachesTheBackupFromTheCardsSignOutThenSignsOutInOneStep() {
        val a = unlocked()
        a.stopThenEnd()
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertTrue(assertNotNull(a.api.snapshot.account).signedOutByServer)
        assertTrue(forked(a.api.snapshot), "Settings is not offered")
        assertNotNull(a.m.content.value, "the copy is open")
        assertTrue(ph(Placeholder.SIGN_OUT) in a.window(), "the card offers Sign out")

        val ask = a.ask()
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, ask.check?.restoredLine?.key)
        assertTrue(backupOffered(a.m, ask))
        val question = drawn { SignOutQuestion(a.m, null, a.api.snapshot) {} }
        assertTrue(shownAs(CopyKey.RESTORED_KEEP_SAVES) in question, question.toString())
        assertTrue(ph(Placeholder.EXPORT_BACKUP) in question, question.toString())
        var left = 0
        assertTrue(press(ph(Placeholder.EXPORT_BACKUP)) { SignOutQuestion(a.m, null, a.api.snapshot) { left++ } })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(1, left, "the question is put away")
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(a.m.content.value).state.exporting).kind)
        assertTrue(forked(a.api.snapshot))
        val panel = a.window()
        assertTrue(ph(Placeholder.EXPORT_CHOOSE_PLACE) in panel, panel.toString())
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing signed out")

        val again = a.ask()
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES)), lines(again))
        again.proceed()
        assertFalse(again.second, "one step")
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    /**
     * Attack: a server that ends the session over a stopped copy, locked: the lock screen's "Sign out" says the backup
     * line, then that the changes cannot be told, offers no backup, and signs out in two steps.
     */
    @Test
    fun anEndedSessionWithTheStopLockedSaysTheLineThenCannotTellAndSignsOutInTwoSteps() {
        val a = unlocked()
        a.stopThenEnd()
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        assertTrue(ph(Placeholder.SIGN_OUT) in a.window(), "the lock screen offers Sign out")
        val ask = a.ask()
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES), shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN)), lines(ask))
        assertFalse(backupOffered(a.m, ask), "no backup while locked")
        ask.proceed()
        assertTrue(ask.second, "two steps")
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        ask.confirmLoss()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }
}
