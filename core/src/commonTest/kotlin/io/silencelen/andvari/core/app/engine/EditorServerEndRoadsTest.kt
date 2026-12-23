package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.SignedOutWords
import io.silencelen.andvari.core.app.content.VaultContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server ends the sign-in while an editor holds work not saved yet: the close notes it before the content goes, the
 * lock screen that follows says it ([LockedScreen.editorNotKept]) for every cause, and a lock screen that reported it
 * shown ([io.silencelen.andvari.core.app.AppApi.editorNotKeptShown]) leaves nothing for the next content. Not reported,
 * the account's next content says it once ([io.silencelen.andvari.core.app.content.ContentState.editorEnds]), in this
 * process by the item's name and after a restart from the record at rest by a count. A "Sign out" on the lock screen
 * takes it away. No note without the editor's unsaved mark.
 */
class EditorServerEndRoadsTest {

    private fun ServerEndDevice.lockScreen(): LockedScreen = assertNotNull(app.snapshot.locked, "on ${app.snapshot.phase}")

    private fun ServerEndDevice.holdsEnd(): Boolean {
        val s = assertNotNull(app.keeper.session)
        return app.stores.holdsEditorEnd(s.origin, s.userId, CloseRoad.SERVER_END)
    }

    private fun assertNothingSaid(c: VaultContent, what: String) {
        assertNull(c.state.notice, "$what: ${c.state.notice}")
        assertTrue(c.state.editorEnds.isEmpty(), what)
        assertTrue(c.state.lockCut.isEmpty(), what)
    }

    @Test
    fun aRefusedRefreshSaysItOnTheLockScreen_andOnceShownTheNextContentSaysNothing() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        d.refreshRefused()
        val locked = d.lockScreen()
        assertTrue(locked.signedOutByServer)
        assertTrue(locked.editorNotKept, "the lock screen says the editor's work was not kept")
        assertTrue(d.holdsEnd(), "held until a screen says it")
        d.app.editorNotKeptShown()
        assertFalse(d.holdsEnd(), "told by the lock screen")
        assertTrue(d.lockScreen().editorNotKept, "it stays on show until the person leaves the lock screen")
        assertNull(d.atRest(), "nothing at rest: the mark of the open editor went with the note")
        assertNothingSaid(d.unlockHere(), "the next content")
        d.app.lock()
        assertFalse(d.lockScreen().editorNotKept, "left the lock screen: a later lock screen does not say it")
    }

    @Test
    fun aSessionNotConfirmedSaysItOnTheLockScreen() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        d.notConfirmed()
        val locked = d.lockScreen()
        assertTrue(locked.sessionNotConfirmed, "it could: the end this device made")
        assertEquals(CopyKey.SESSION_NOT_CONFIRMED, locked.endLine)
        assertTrue(locked.editorNotKept)
    }

    @Test
    fun withTheKeysKeptAtTheServerTheLockScreenSaysIt() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.signUp("alice@example.com")
        // The policy forbids the copy: it is removed and the account's keys are at the server; the account stays open.
        d.server.forbids = true
        d.app.policies.fetch(d.app.clientFor(d.instance.origin), d.instance.now)
        d.app.policyWipe.running?.join()
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "it could: the account stays open")
        val c = assertNotNull(d.app.content)
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        d.refreshRefused()
        val locked = d.lockScreen()
        assertNotNull(locked.keysAtServerLine, "it could: the keys are at the server")
        assertEquals(CopyKey.SIGNED_OUT_KEYS_AT_SERVER, locked.endLine)
        assertTrue(locked.editorNotKept)
    }

    @Test
    fun notShownTheNextContentSaysItOnceByTheItemsName() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        d.refreshRefused()
        assertTrue(d.lockScreen().editorNotKept)
        val next = d.unlockHere()
        assertEquals(ContentNoticeKind.LOCK, next.state.noticeKind)
        val end = next.state.editorEnds.single()
        assertEquals(CloseRoad.SERVER_END, end.road)
        assertEquals("Bank", end.name)
        assertEquals(1, end.count)
        assertFalse(end.atRest)
        assertTrue(next.state.lockCut.isEmpty(), "never as a lock's cut")
        assertFalse(next.state.notice!!.contains(d.typedSecret()))
        // The process that made the note: the named line, never the at-rest one.
        assertEquals(SignedOutWords.EDIT.replace("{0}", "Bank"), next.state.notice)
        assertEquals(next.state.notice, end.line)
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(d.lockAndUnlock(), "said once")
    }

    @Test
    fun aNewItemsEditorHasNoName() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.signUp("alice@example.com")
        val c = assertNotNull(d.app.content)
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        d.refreshRefused()
        assertTrue(d.lockScreen().editorNotKept)
        val next = d.unlockHere()
        val end = next.state.editorEnds.single()
        assertNull(end.name)
        assertFalse(end.atRest)
        assertEquals(SignedOutWords.NEW_ITEM, next.state.notice)
    }

    @Test
    fun reportedShownByTheLockScreen_itIsNeverSaidAgain_notEvenAfterAProcessStart() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        d.refreshRefused()
        assertTrue(d.lockScreen().editorNotKept)
        d.app.editorNotKeptShown()
        d.app.close()
        val again = d.start()
        assertFalse(assertNotNull(again.snapshot.locked).editorNotKept)
        assertNothingSaid(d.unlockHere(), "a new process after the lock screen said it")
    }

    @Test
    fun theAppEndedOnTheLockScreen_theNextProcessSaysItFromTheRecordAtRestOnce() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        d.refreshRefused()
        d.app.close()
        val again = d.start()
        assertFalse(assertNotNull(again.snapshot.locked).editorNotKept, "a new process says it in the content, never twice")
        assertEquals(VaultUnlockResult.DONE, again.unlock(assertNotNull(again.snapshot.locked), d.strong))
        val next = assertNotNull(again.content)
        assertNotEquals(CopyKey.EDITOR_LOST_AT_REST.english, next.state.notice, "the editor's mark went with the note: not told twice")
        // Exactly the at-rest line, by its count: no name, and no "editor lost" line beside it.
        assertEquals(SignedOutWords.AT_REST_ONE, next.state.notice)
        assertEquals(ContentNoticeKind.LOCK, next.state.noticeKind)
        val end = next.state.editorEnds.single()
        assertEquals(CloseRoad.SERVER_END, end.road)
        assertNull(end.name)
        assertEquals(1, end.count)
        assertTrue(end.atRest)
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(d.lockAndUnlock(), "said once")
    }

    @Test
    fun aSignOutOnTheLockScreenErasesIt() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        val s = assertNotNull(d.app.keeper.session)
        d.refreshRefused()
        assertTrue(d.lockScreen().editorNotKept)
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertEquals(AppPhase.ENTRY, d.app.snapshot.phase)
        assertFalse(d.app.stores.holdsEditorEnd(s.origin, s.userId, CloseRoad.SERVER_END), "erased")
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted for the next sign-in")
    }

    @Test
    fun noUnsavedMarkMeansNoNote() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        assertNotNull(d.app.content).editorUnsaved(false)
        d.refreshRefused()
        assertFalse(d.lockScreen().editorNotKept)
        assertFalse(d.holdsEnd())
        assertNothingSaid(d.unlockHere(), "the next content")
    }

    @Test
    fun theLockStillNotesItAsALocksCut() = serverEndBounded {
        val d = ServerEndDevice()
        d.start()
        d.editing()
        val next = d.lockAndUnlock()
        assertEquals(CopyKey.LOCK_CUT_EDIT.english.replace("{0}", "Bank"), next.state.notice)
        assertTrue(next.state.editorEnds.isEmpty(), "a lock is never an end of another road")
    }
}
