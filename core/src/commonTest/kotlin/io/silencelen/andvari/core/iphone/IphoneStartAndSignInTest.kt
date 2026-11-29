package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The saved sign-in that cannot be read, the policy's windows and the copy a server signed out, on the iPhone's model. */
class IphoneStartAndSignInTest {
    /**
     * Attack: the phone's saved sign-in could not be read (its key is gone), and the person lands on the first screen
     * with no word of why; or the notice lingers over a new session; or the kept copy is replaced more than once. The
     * first screen says it until it is dismissed or a new session opens; no other screen does; the replacement hook is
     * called once, when the new session opens.
     */
    @Test
    fun theUnreadableSignInIsSaidUntilANewSessionAndTheHookIsCalledOnce() {
        val api = fake(FakeScene.FIRST_RUN)
        api.script.publicInstance.addAccount(FakeScenes.EMAIL, FakeScenes.PASSWORD)
        var unreadable = true
        var replaced = 0
        val m = model(api, unreadable = { unreadable }, replaced = { replaced++; unreadable = false })
        assertTrue(m.savedSignInUnreadable.value, "the first screen says it")
        var steps = 0
        while (api.snapshot.phase != AppPhase.UNLOCKED && steps++ < 8) {
            when (val e = api.snapshot.entry) {
                is EntryScreen.FirstRun -> m.act { entry.openSignIn(e) }
                is EntryScreen.SignInChoice -> m.act { entry.openPasswordSignIn(e) }
                is EntryScreen.SignInServer -> m.run({ entry.choosePublicInstance(e) })
                is EntryScreen.SignIn -> m.run({ entry.submitSignIn(e, FakeScenes.EMAIL, FakeScenes.PASSWORD) })
                else -> error("the sign-in went to ${e?.let { it::class.simpleName }}: ${m.said.value?.result}")
            }
            m.onSnapshot(api.snapshot)
            if (api.snapshot.phase == AppPhase.ENTRY) {
                assertFalse(m.savedSignInUnreadable.value, "only the first screen says it")
                assertEquals(0, replaced, "nothing is replaced before a session opens")
            }
        }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "signed in")
        assertEquals(1, replaced, "the new session replaced the unreadable copy")
        m.onSnapshot(api.snapshot)
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(1, replaced, "once")
        assertFalse(m.savedSignInUnreadable.value)

        // Dismissed, it is not said again on the first screen.
        val other = fake(FakeScene.FIRST_RUN)
        val m2 = model(other, unreadable = { true })
        assertTrue(m2.savedSignInUnreadable.value)
        m2.dismissSavedSignInNotice()
        assertFalse(m2.savedSignInUnreadable.value)
        m2.onSnapshot(other.snapshot)
        assertFalse(m2.savedSignInUnreadable.value, "dismissed")
        // A readable sign-in is never said.
        assertFalse(model(fake(FakeScene.FIRST_RUN)).savedSignInUnreadable.value)
    }

    /**
     * The lock window and the clipboard's window are the account's policy as the engine clamped it, and the old app's
     * defaults while no account is open; the open vault of a session the server ended is the read-only copy.
     */
    @Test
    fun theLockWindowAndTheClipboardFollowThePolicy() {
        val first = model(fake(FakeScene.FIRST_RUN))
        assertEquals(IphoneTrustModel.DEFAULT_AUTO_LOCK_MS, first.autoLockMs())
        assertEquals(IphoneTrustModel.DEFAULT_CLIPBOARD_CLEAR_S * 1000L, first.clipboardClearMs())
        val api = fake(FakeScene.LOCKED)
        val server = assertNotNull(api.script.server(assertNotNull(api.snapshot.locked).prompt.instance.origin))
        server.autoLockSeconds = 120
        server.clipboardClearSeconds = 12
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(120_000L, m.autoLockMs())
        assertEquals(12_000L, m.clipboardClearMs())
        assertFalse(m.openedSignedOutByServer(), "a session this phone holds")
        api.script.sessionEndedByServer()
        val locked = assertNotNull(api.snapshot.locked)
        assertTrue(locked.signedOutByServer)
        m.run({ unlock(locked, FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the master password opens the copy: ${m.said.value?.result}")
        assertTrue(m.openedSignedOutByServer(), "the read-only copy")
        assertTrue(signedOutCopy(api.snapshot))
    }
}
