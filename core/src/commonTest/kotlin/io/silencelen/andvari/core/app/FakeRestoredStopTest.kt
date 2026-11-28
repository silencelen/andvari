package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake app interface plays a copy stopped at a jump of the server's change counter, for the apps' tests, as the
 * engine answers: the content read-only, the snapshot's three lines, the sign-out's backup question (locked too), a
 * computer's question before "Keep me signed in" goes off, and the backup screen's line; a sign-out, "Forget this
 * server" or the switch-off ends it. Without it, every answer is as before.
 */
class FakeRestoredStopTest {
    private val lines = listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR)

    private fun FakeAppApi.account(): AccountSnapshot = assertNotNull(snapshot.account)

    @Test
    fun theFakePlaysTheStopAndTheSignOutEndsIt() {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        val signedIn = assertNotNull(app.storedSession).second
        val before = assertNotNull(app.signOutCheck())
        assertFalse(before.needsConfirmation)
        app.script.jumpStopsTheCopy()
        val c = assertNotNull(app.fakeContent)
        assertTrue(c.state.serverStopped, "read-only: nothing can be saved")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOutConfirmed(before) }, "a check taken before the stop is refused")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(lines, app.account().restoredStop.map { it.key })
        assertSame(app.account().restoredStop, app.account().restoredStop)
        assertFalse(app.account().serverStopped, "not a fork")

        val check = assertNotNull(app.signOutCheck())
        assertTrue(check.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertTrue(check.needsConfirmation)
        assertFalse(check.canSendFirst)
        assertSame(check, app.signOutCheck())
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOut() })
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)

        assertEquals(ActionResult.Ok, await { c.openExport(ExportKind.BACKUP) })
        assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, assertNotNull(c.state.exporting).offlineNote)
        c.closeExport()

        // Locked, and unlocked again: the stop holds.
        app.lock()
        val locked = assertNotNull(app.signOutCheck())
        assertTrue(locked.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, locked.restoredLine?.key)
        app.script.unlock()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(lines, app.account().restoredStop.map { it.key })
        assertTrue(assertNotNull(app.fakeContent).state.serverStopped)

        // The confirmed sign-out ends it: the next sign-in is not stopped.
        assertEquals(PlainResult.DONE, await { app.signOutConfirmed(assertNotNull(app.signOutCheck())) })
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
        app.script.signedInAs(signedIn)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(emptyList(), app.account().restoredStop)
        assertFalse(assertNotNull(app.fakeContent).state.serverStopped)
        assertFalse(assertNotNull(app.signOutCheck()).restoredStop)
    }

    @Test
    fun forgetThisServerEndsTheStop() {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        val signedIn = assertNotNull(app.storedSession).second
        app.script.jumpStopsTheCopy()
        assertEquals(lines, app.account().restoredStop.map { it.key })
        // Asked as the sign-out asks (decided on 26 November 2026): unconfirmed, nothing goes; confirmed, it ends the stop.
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.instance.forgetServer(assertNotNull(app.snapshot.instance)) })
        val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)))
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerConfirmed(check) })
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
        app.script.signedInAs(signedIn)
        assertEquals(emptyList(), app.account().restoredStop)
        assertFalse(assertNotNull(app.fakeContent).state.serverStopped)
    }

    @Test
    fun aComputerAsksBeforeKeepMeSignedInGoesOffAndTheSwitchOffEndsTheStop() {
        val app = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        assertNull(app.keepOffCheck(), "not stopped: nothing to ask")
        app.script.jumpStopsTheCopy()
        val ask = assertNotNull(app.keepOffCheck())
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, ask.line.key)
        assertSame(ask, app.keepOffCheck())
        app.script.keepSignedInTurnedOff()
        assertNull(app.keepOffCheck())
        assertEquals(emptyList(), assertNotNull(app.snapshot.account).restoredStop)
        assertNull(assertNotNull(app.signOutCheck()).restoredLine)
        assertFalse(assertNotNull(app.fakeContent).state.serverStopped)
    }

    @Test
    fun withoutTheStopEveryAnswerIsAsBefore() {
        val app = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        assertEquals(emptyList(), assertNotNull(app.snapshot.account).restoredStop)
        val check = assertNotNull(app.signOutCheck())
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
        assertFalse(check.needsConfirmation)
        assertNull(app.keepOffCheck())
        val c = assertNotNull(app.fakeContent)
        assertFalse(c.state.serverStopped)
        app.script.keepSignedInTurnedOff()
        assertFalse(assertNotNull(app.fakeContent).state.serverStopped)
        assertEquals(ActionResult.Ok, await { c.openExport(ExportKind.BACKUP) })
        assertNull(assertNotNull(c.state.exporting).offlineNote, "online: no note")
    }

    /**
     * The Cancel of a request for the operator's help still goes from a stopped copy, as on the engine (decided on 26
     * November 2026), and the alert says so under its line; before the stop the alert has no such line.
     */
    @Test
    fun theCancelStillGoesFromAStoppedCopyAndTheAlertSaysSo() {
        val app = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        assertNotNull(app.script.someoneAsksOperator(AppPlatform.IOS))
        fun alert() = app.account().prompts.filterIsInstance<AccountPrompt.RecoveryRequest>().singleOrNull()
        assertNull(assertNotNull(alert(), "the alert stands").stoppedLine, "not stopped: no line under the alert")
        app.script.jumpStopsTheCopy()
        val p = assertNotNull(alert(), "the alert stands over the stopped copy")
        assertEquals(CopyKey.RECOVERY_REQUEST_ALERT, p.line)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, p.stoppedLine)
        assertEquals(PlainResult.DONE, await { app.recovery.cancelRecoveryRequest(p.requests.single()) }, "the Cancel goes")
        assertNull(alert(), "the request is cancelled")
        assertTrue(assertNotNull(app.fakeContent).state.serverStopped, "the copy stays stopped")
    }
}
