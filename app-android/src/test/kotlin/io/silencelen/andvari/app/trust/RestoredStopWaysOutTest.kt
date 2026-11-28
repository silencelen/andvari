package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ways out of a copy stopped at a jump of the server's change counter, with nothing queued: the copy is read, its
 * backup screen opens, and its person can sign out.
 */
class RestoredStopWaysOutTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /**
     * Unlocked and stopped, nothing queued. Settings' sign-out needs the person's confirmation only because of the stop
     * (the check's [io.silencelen.andvari.core.app.SignOutCheck.restoredLine], no count's line): its first confirmation
     * says that line and signs out, with no second confirmation (which is drawn only over a count's line). The lock
     * screen's check has a line ("cannot tell"), so its second confirmation is drawn and signs out. The switch to
     * another server's invitation switches at the first tap of its button.
     */
    @Test
    fun theWaysOutOfAStoppedCopyWithNothingQueued() {
        val (api, m) = at(FakeScene.LOCKED)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val fake = assertNotNull(api.fakeContent)
        val id = fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)

        // The copy reads, and its backup screen opens.
        val c = assertNotNull(m.content.value)
        assertTrue(c.state.serverStopped)
        assertEquals(listOf("Bank"), c.state.items.map { it.name })
        assertNotNull(c.itemDetail(id))
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        assertNotNull(c.state.exporting)
        c.closeExport()

        // Settings: the check asks for the stop alone, and its one confirmation signs out.
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertEquals(0, check.unsentChanges)
        assertTrue(check.needsConfirmation)
        assertNull(check.line, "no count's line")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        // The second confirmation would draw nothing over a check without a count's line; it is not reached.
        assertTrue("val line = ask.check?.line ?: return" in src("SignOutConfirm.kt").substringAfter("internal fun SecondSignOutConfirm("))
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "signed out from Settings")
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)

        // The lock screen: its check has the line "cannot tell", so the second confirmation is drawn and signs out.
        val (api2, m2) = at(FakeScene.LOCKED)
        m2.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        api2.script.jumpStopsTheCopy()
        m2.onSnapshot(api2.snapshot)
        lockScreenSignsOut(api2, m2)

        // The switch to another server's invitation: its button switches at the first tap.
        val (other, om) = at(FakeScene.OPENED_OTHER_INSTANCE)
        other.script.jumpStopsTheCopy()
        om.onSnapshot(other.snapshot)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(other.snapshot.account).opened)
        val switch = om.switchAsk(opened).also { it.open() }
        assertNull(switch.check?.line)
        assertTrue(assertNotNull(switch.check).needsConfirmation)
        assertFalse(switch.sending)
        switch.confirm()
        assertNull(other.snapshot.account, "the first tap switches")
    }

    private fun lockScreenSignsOut(api: FakeAppApi, m: TrustModel) {
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val locked = m.signOutAsk()
        locked.open()
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, locked.check?.line?.key)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, locked.check?.restoredLine?.key)
        locked.confirm()
        assertEquals(SignOutAsk.Step.SECOND, locked.step)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        locked.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "signed out from the lock screen")
    }
}
