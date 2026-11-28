package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out's question about the backup file while no vault is open: after a lock (what the open copy said, kept when
 * its vault closed), after a restart into the lock screen (one read of the copy at rest), and on the way back from a
 * session the server ended. A read that cannot be made counts as a stop and is made again at the next asking.
 */
class EngineRestoredStopLockedTest {
    private val crypto = createCryptoProvider()

    private fun io.silencelen.andvari.core.app.SignOutCheck.asksAboutTheBackup(what: String) {
        assertTrue(restoredStop, "$what: the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, restoredLine?.key, "$what: the backup question")
    }

    /** An open stopped copy, then a lock: the check still asks about the backup file. */
    @Test fun afterALockTheCheckOfAStoppedCopyStillAsksAboutTheBackupFile() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val opened = e.files.opened.size
        val check = assertNotNull(e.app.signOutCheck())
        check.asksAboutTheBackup("locked")
        assertEquals(opened, e.files.opened.size, "said from what the open copy said at the lock: no read at rest")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key, "the stopped copy's line: it cannot count while locked")
        assertSame(check, e.app.signOutCheck(), "the same check while what it says holds")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark(), "nothing deleted")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    /** The same after the stop's own course and a lock. */
    @Test fun afterTheStopsOwnCourseAndALockTheSame() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedThroughCourse()
        e.app.lock()
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("locked after the course")
    }

    /** A restart into the lock screen: the copy at rest is read once, and the check asks; the same check twice. */
    @Test fun afterARestartTheCopyAtRestIsReadOnceAndTheCheckAsks() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        val name = first.cacheName()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val opened = e.files.opened.size
        val check = assertNotNull(e.app.signOutCheck())
        check.asksAboutTheBackup("after a restart")
        assertSame(check, e.app.signOutCheck())
        assertEquals(opened + 1, e.files.opened.size, "the copy at rest was read once")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark(), "nothing deleted")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name], "the copy went with the sign-out")
    }

    /**
     * The server ends the session of a stopped copy: on its lock screen, and on the way back after "Sign in again", the
     * check asks about the backup file; its confirmation signs out.
     */
    @Test fun onTheWayBackFromASessionTheServerEndedTheCheckAsks() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (origin, userId) = e.account()
        e.app.bellRevoked(origin, userId)
        val locked = assertNotNull(e.app.snapshot.locked)
        assertTrue(locked.signedOutByServer)
        val opened = e.files.opened.size
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("on the lock screen of the ended session")
        assertEquals(opened, e.files.opened.size, "said from what the open copy said when the session ended: no read at rest")
        e.app.signInAgain(locked)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        val check = assertNotNull(e.app.signOutCheck(), "a sign-out acts on the way back")
        check.asksAboutTheBackup("on the way back")
        assertSame(check, e.app.signOutCheck())
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark())
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.app.keeper.session)
    }

    /** A locked copy that is not stopped: no backup question, as before; after a restart too, its copy read and found unmarked. */
    @Test fun aLockedCopyThatIsNotStoppedHasNoBackupQuestion() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        val check = assertNotNull(first.app.signOutCheck())
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, check.line?.key)
        val e = RestoredStopRig.env(crypto, from = first)
        assertNotNull(e.files.caches[first.cacheName()], "the copy is at rest, readable")
        val again = assertNotNull(e.app.signOutCheck())
        assertFalse(again.restoredStop)
        assertNull(again.restoredLine)
    }

    /** A check handed out while unlocked and confirmed after a lock is refused, and the new check still asks. */
    @Test fun aCheckTakenUnlockedAndConfirmedAfterALockIsRefused() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val unlocked = assertNotNull(e.app.signOutCheck())
        e.app.lock()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(unlocked))
        assertNotNull(e.mark(), "the copy stays")
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("the new check")
    }

    /**
     * A held account whose policy as last read forbids a copy is not opened at rest for the check: its stop is read from
     * the copy's mark alone (an opening would open that stopped copy as it is, whatever the policy as last read says), so
     * the check says "cannot tell" with the stop.
     */
    @Test fun aHeldCopyWhosePolicyForbidsACopyIsNotReadAtRest() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        val origin = first.instance.origin
        // The policy as last read now forbids a copy; no wipe is owed in this store (written as a plain record).
        KeptPolicies(first.state).record(origin, ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, first.instance.now,
            SignupPolicy(SignupMode.OPEN, false, true, 0), false), first.instance.now)
        val e = RestoredStopRig.env(crypto, from = first)
        assertNotNull(e.mark(), "the copy at rest is marked")
        val opened = e.files.opened.size
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(opened, e.files.opened.size, "not opened")
        assertTrue(check.restoredStop, "the stop, read from the mark")
        assertNull(check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key)
        assertTrue(check.needsConfirmation)
    }

    /**
     * A read at rest that fails counts as a stop, and is not kept: the next asking, with the read working over a copy that
     * is not stopped, holds neither the stop nor its line.
     */
    @Test fun aReadAtRestThatFailsAsksAndTheNextAskingReadsAgain() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first)
        e.files.failOpen = true
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("the read failed")
        e.files.failOpen = false
        val again = assertNotNull(e.app.signOutCheck())
        assertFalse(again.restoredStop)
        assertNull(again.restoredLine)
    }

    /**
     * Locked on a computer, its consent to keep a copy switched off and the files deleted: what was kept of the stop goes,
     * and the check asks no backup question for a copy that is gone.
     */
    @Test fun theConsentSwitchedOffWhileLockedLetsGoOfTheStopKept() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        e.app.lock()
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("locked, before the switch")
        e.consent.on = false
        e.app.atRestConsentChanged()
        e.files.delete(e.cacheName())
        val after = assertNotNull(e.app.signOutCheck())
        assertFalse(after.restoredStop, "the copy is gone: no stop")
        assertNull(after.restoredLine)
    }
}
