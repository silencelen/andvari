package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * GitHub Issue #235: Desktop - a stopped copy that turn-off cannot delete leaves no diagnostic line.
 * 
 * When keepOffConfirmed() is called and the copy deletion fails, the system should:
 * 1. Log a diagnostic fault line to the fault log
 * 2. Show a user error notice
 * 3. Keep the switch state on (allow retry)
 */
class KeepOffConfirmedDiagnosticTest {
    
    /**
     * The switch as a test sees it. Its switch-off plays what the computer's own does through the shared code
     * (`atRestConsentChanged` before any file goes): the fake's [io.silencelen.andvari.core.app.fake.FakeScript.keepSignedInTurnedOff].
     */
    private class Switch(var on: Boolean = false) {
        var keptFor: String? = null
        var api: FakeDesktopAppApi? = null

        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@Switch.on
            override val keptFor: String? get() = this@Switch.keptFor

            override fun set(on: Boolean, account: String?) {
                this@Switch.on = on
                this@Switch.keptFor = account
                if (!on) api?.script?.keepSignedInTurnedOff()
            }
        }
    }
    
    private class At(val api: FakeDesktopAppApi, val m: TrustModel, val sw: Switch)
    
    private fun unlocked(sw: Switch = Switch()): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m, sw)
    }
    
    /** "Keep me signed in" turned on, from Settings' tick. */
    private fun At.keepOn() {
        m.setKeepSignIn(true)
        sw.on = true
        assertTrue(m.keepSignIn.value)
    }
    
    /** The fake's stop of the open copy, as a jump of the server's counter makes it. */
    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
    }
    
    /** At a stopped question: up, with the switch on. */
    private fun At.asked(): io.silencelen.andvari.core.app.KeepOffCheck {
        keepOn()
        stop()
        m.setKeepSignIn(false)
        return assertNotNull(m.keepOffAsked.value)
    }
    
    @Test
    fun failedDeletionLogsDiagnosticFault() = runBlocking<Unit> {
        val faultLog = mutableListOf<String>()
        val sw = Switch()
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping, faultLog = { faultLog += it })
        
        val a = At(api, m, sw)
        
        // Set up: unlock the vault
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        
        // Turn on "Keep me signed in" and create a stopped copy
        a.keepOn()
        a.stop()
        
        // Simulate a stopped copy that cannot be deleted
        api.script.undeletableCopyAtRest = true
        
        // Turn off the switch to trigger the question
        m.setKeepSignIn(false)
        
        // Verify the question is asked
        val check = assertNotNull(m.keepOffAsked.value, "the question should be asked")
        
        // Clear fault log before confirming
        faultLog.clear()
        
        // Confirm the question (this should fail to delete and log a diagnostic fault)
        m.keepOffConfirmed()?.join()
        m.onSnapshot(api.snapshot)
        
        // Verify: 1. Diagnostic fault line is logged
        assertTrue(faultLog.isNotEmpty(), "fault log should have entries")
        val faultLine = faultLog.joinToString("\n")
        assertTrue(faultLine.contains("IllegalStateException") || faultLine.contains("keepOffConfirmed"), 
            "fault line should contain the exception type or diagnostic message: $faultLine")
        
        // Verify: 2. User sees error notice
        val said = m.said.value
        assertNotNull(said, "user should see an error notice")
        
        // Verify: 3. Switch stays on (allowing retry)
        assertTrue(m.keepSignIn.value, "switch should stay on after failed deletion")
        assertTrue(sw.on, "the switch object should still be on")
    }
    
    @Test
    fun successfulDeletionDoesNotLogFault() = runBlocking<Unit> {
        val faultLog = mutableListOf<String>()
        val sw = Switch()
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping, faultLog = { faultLog += it })
        
        val a = At(api, m, sw)
        
        // Set up: unlock the vault
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        
        // Turn on "Keep me signed in" and create a stopped copy
        a.keepOn()
        a.stop()
        
        // Deletion will succeed (default behavior)
        api.script.undeletableCopyAtRest = false
        
        // Turn off the switch
        m.setKeepSignIn(false)
        
        // Verify the question is asked
        val check = m.keepOffAsked.value
        assertNotNull(check, "the question should be asked for a stopped copy")
        
        // Clear fault log before confirming
        faultLog.clear()
        
        // Confirm the question (deletion should succeed)
        m.keepOffConfirmed()?.join()
        m.onSnapshot(api.snapshot)
        
        // Verify: No diagnostic fault is logged on success
        assertTrue(faultLog.isEmpty() || !faultLog.any { it.contains("keepOffConfirmed") }, 
            "fault log should not contain keepOffConfirmed errors on success: $faultLog")
    }
}
