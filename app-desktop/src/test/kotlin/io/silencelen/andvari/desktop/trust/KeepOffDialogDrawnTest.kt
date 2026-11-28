package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The dialog that asks before "Keep me signed in" goes off over a stopped copy, drawn by the app's root: its lines in
 * order, and what each of its three buttons does.
 */
class KeepOffDialogDrawnTest {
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

    private class At(val api: FakeDesktopAppApi, val m: TrustModel, val sw: Switch)

    /** A stopped copy with the switch on and the question up. */
    private fun asked(): At {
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
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(false)
        assertNotNull(m.keepOffAsked.value, "the question is up")
        return At(api, m, sw)
    }

    private fun At.lines(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private fun At.press(text: String) {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            assertTrue(d.press(text), "$text is drawn and takes a press")
        } finally {
            d.close()
        }
        m.onSnapshot(api.snapshot)
    }

    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val turnOff = UiText.of(CopyKey.KEEP_OPERATOR_TURN_OFF).shown()
    private val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()

    @Test
    fun theDialogDrawsItsLineThenTheBackupAndHasTheCancelAndTheTurnItOffButtons() {
        val a = asked()
        val lines = a.lines()
        val first = lines.indexOf(UiText.of(assertNotNull(a.m.keepOffAsked.value).line).shown())
        assertTrue(first >= 0, "its line is drawn: $lines")
        assertEquals(backup, lines[first + 1], "the backup button under the line: $lines")
        assertTrue(cancel in lines, "$lines")
        assertTrue(turnOff in lines, "$lines")
        assertTrue(a.lines().indexOf(cancel) < a.lines().indexOf(turnOff), "the way out first, then the one that turns it off")
    }

    @Test
    fun theDialogsCancelButtonClosesItAndChangesNothing() {
        val a = asked()
        a.press(cancel)
        assertNull(a.m.keepOffAsked.value)
        assertTrue(a.sw.on)
        assertTrue(a.m.keepSignIn.value)
        assertEquals(emptyList(), a.sw.sets)
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isNotEmpty(), "the stop holds")
        assertFalse(UiText.of(CopyKey.RESTORED_KEEP_OFF_OPEN).shown() in a.lines(), "the dialog is gone")
    }

    @Test
    fun theDialogsBackupButtonClosesItOpensTheBackupPanelAndLeavesTheSwitchOn() {
        val a = asked()
        a.press(backup)
        assertNull(a.m.keepOffAsked.value)
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(a.m.content.value).state.exporting).kind)
        assertTrue(a.sw.on)
        assertTrue(a.m.keepSignIn.value)
        assertEquals(emptyList(), a.sw.sets)
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isNotEmpty(), "the stop holds")
    }

    @Test
    fun theDialogsTurnItOffButtonTurnsTheSwitchOffOnceAndEndsTheStop() {
        val a = asked()
        a.press(turnOff)
        assertNull(a.m.keepOffAsked.value)
        assertEquals(listOf(false), a.sw.sets, "set(false) once")
        assertFalse(a.sw.on)
        assertFalse(a.m.keepSignIn.value)
        assertEquals(emptyList(), assertNotNull(a.api.snapshot.account).restoredStop)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "the vault goes on from memory")
    }
}
