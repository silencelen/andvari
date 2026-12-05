package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.EngineVault
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The ends of a copy stopped at a jump of the server's change counter, run against the engine and against the stand-in
 * engine the screens' tests run on, so that the two cannot drift apart: the forgetting after a deletion of unknown outcome
 * ends the stop; a damaged pin record stops the server, as a fork does; "Keep me signed in" switched off ends the stop
 * with a new content, never by unstopping the one on show; and a policy that forbids the copy, served while the copy is
 * stopped, is not read, so nothing becomes owed. The cases read only what the app interface hands a screen.
 */
abstract class RestoredStopEndsContract {
    /** An app at an unlocked copy stopped at a jump, with the hooks a case needs that no screen has. */
    protected abstract class Bed {
        abstract val app: AppApi
        abstract val origin: String
        abstract val userId: String

        /** This device's stored pin record for the session's server no longer decodes. */
        abstract fun damagePin()

        /** Signed in again to the same account at the same server: the vault is open. */
        abstract suspend fun signInAgain()

        /** After the answer to the question before it: the switch "Keep me signed in" itself goes off. */
        abstract suspend fun keepOffSwitched()

        /** Locked, the server's policy then forbids a copy on devices, and the vault is unlocked again (which reads it). */
        abstract suspend fun forbidCopyAndUnlockAgain()

        /** The server's card chain no longer holds the card this device pinned: a fork, stored with the pin. */
        abstract fun fork()

        /** A followed move to the session's server whose platform data has not moved yet. */
        abstract fun movingHere()

        /** Unlocked again with the master password. */
        abstract suspend fun unlockAgain()

        /** The next deletion of the copy at rest fails: its file stays. */
        abstract fun copyWillNotDelete()

        /** The server's change counter jumps again, and the open vault syncs. */
        abstract suspend fun jumpAgain()

        /** This device also holds another account's copy at the session's server, not stopped. */
        abstract fun anotherAccountsCopyHere()
    }

    /**
     * A phone's app (a computer's where [desktop]) at an unlocked copy stopped at a jump of the server's counter (kept at
     * rest and not stopped where not [jump]). Where [deletionUnknownFirst], the account's deletion was sent from this
     * device before the copy stopped and no answer came: its outcome is not known (a deletion is not sent over a stopped
     * copy). Where [waiting], one change made on this device before the stop waits in the copy, never sent.
     */
    protected abstract suspend fun stoppedOpen(desktop: Boolean = false, deletionUnknownFirst: Boolean = false, jump: Boolean = true, waiting: Boolean = false): Bed

    /**
     * "Forget this server" over a stopped copy asks as the sign-out does: unconfirmed it
     * deletes nothing; its check asks about the backup file, offers the way to it while the vault is open, and counts what
     * goes as the sign-out counts it; confirmed, the server is forgotten.
     */
    @Test fun forgetThisServerOverAStoppedCopyAsksAsTheSignOutDoes() = runBlocking<Unit> {
        val b = stoppedOpen(waiting = true)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)), "not deleted at once")
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "nothing ended")
        val signOut = assertNotNull(b.app.signOutCheck())
        assertTrue(signOut.restoredStop, "the copy stays, stopped")
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(check.restoredStop, "the check carries the stop")
        assertTrue(check.needsConfirmation)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key, "it asks about the backup file")
        assertTrue(check.backupOffered, "open: the way to the backup file")
        assertEquals(1, check.unsentChanges, "the change waiting is counted")
        assertEquals(signOut.unsentChanges, check.unsentChanges, "as the sign-out counts it")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
        assertSame(check, b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)), "the same check while it holds")
        assertEquals(PlainResult.DONE, b.app.instance.forgetServerConfirmed(check))
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase, "the server is forgotten")
    }

    /** The twin: over a copy that is not stopped, the check asks nothing and the forgetting is as before, at once. */
    @Test fun forgetThisServerOverACopyNotStoppedIsAsBefore() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false)
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertFalse(check.restoredStop)
        assertFalse(check.needsConfirmation)
        assertNull(check.restoredLine)
        assertNull(check.countLine)
        assertFalse(check.backupOffered)
        assertEquals(PlainResult.DONE, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)))
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase)
    }

    /**
     * A change saved while the server did not answer waits in a copy that is not stopped, the vault open: the forgetting
     * would delete it, so the check asks and counts it as the sign-out counts it, and the forgetting asked for at once
     * deletes nothing. The vault is open, so the backup file is offered first under its own line, not the stopped copy's.
     */
    @Test fun forgetThisServerOverACopyNotStoppedWithAChangeWaitingAsksAndCountsIt() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false, waiting = true)
        val ids = assertNotNull(b.app.content).state.items.map { it.itemId }
        assertTrue(ids.size >= 2, "the copy holds its item and the one saved: $ids")
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertFalse(check.restoredStop, "the copy is not stopped")
        assertTrue(check.needsConfirmation, "the change waiting is asked about")
        assertEquals(1, check.unsentChanges, "and counted")
        assertEquals(assertNotNull(b.app.signOutCheck()).unsentChanges, check.unsentChanges, "as the sign-out counts it")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check.restoredLine?.key?.name, "the line over the way to the backup file")
        assertTrue(check.backupOffered, "open: the way to the backup file")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)), "not forgotten at once")
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "nothing ended")
        assertEquals(ids, assertNotNull(b.app.content).state.items.map { it.itemId }, "the item saved is still there")
        assertEquals(1, assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance))).unsentChanges, "it still waits")
    }

    /**
     * The same change across a lock: the forgetting still asks, and its count is the true number or "cannot tell", never
     * none; the forgetting asked for at once deletes nothing.
     */
    @Test fun acrossALockAChangeWaitingInACopyNotStoppedIsStillAskedAbout() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false, waiting = true)
        b.app.lock()
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase)
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertFalse(check.restoredStop)
        assertTrue(check.needsConfirmation, "asked")
        assertTrue(check.unsentChanges == null || check.unsentChanges == 1, "the true number or unknown, never none: ${check.unsentChanges}")
        assertNotNull(check.countLine, "a line says what goes")
        assertNull(check.restoredLine)
        assertFalse(check.backupOffered)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)), "not forgotten at once")
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase, "nothing ended")
    }

    /**
     * Nothing waits and the copy is not stopped: open, nothing is asked and the forgetting goes at once; locked, the check
     * asks exactly where it cannot tell (never says none for what it cannot count), and goes at once where it counts none.
     */
    @Test fun withNothingWaitingTheForgettingAsksOnlyWhereItCannotTell() = runBlocking<Unit> {
        val open = stoppedOpen(jump = false)
        val o = assertNotNull(open.app.instance.forgetServerCheck(assertNotNull(open.app.snapshot.instance)))
        assertEquals(0, o.unsentChanges, "open: counted, none")
        assertFalse(o.needsConfirmation, "open: nothing is asked")
        assertNull(o.countLine)
        assertEquals(PlainResult.DONE, open.app.instance.forgetServer(assertNotNull(open.app.snapshot.instance)), "open: at once")
        val locked = stoppedOpen(jump = false)
        locked.app.lock()
        val l = assertNotNull(locked.app.instance.forgetServerCheck(assertNotNull(locked.app.snapshot.instance)))
        assertFalse(l.restoredStop)
        assertEquals(l.unsentChanges != 0, l.needsConfirmation, "locked: asked exactly where it cannot tell (${l.unsentChanges})")
        assertEquals(l.unsentChanges != 0, l.countLine != null, "locked: a line exactly where it asks")
        assertFalse(l.backupOffered)
        val answer = locked.app.instance.forgetServer(assertNotNull(locked.app.snapshot.instance))
        assertEquals(if (l.needsConfirmation) PlainResult.UNSENT_NOT_CONFIRMED else PlainResult.DONE, answer, "locked")
    }

    /**
     * After the yes over a copy not stopped with a change waiting, the forgetting goes as before: the server is forgotten,
     * the yes holds once, and no check is left there.
     */
    @Test fun theYesOverACopyNotStoppedWithAChangeWaitingForgetsAsBefore() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false, waiting = true)
        val instance = assertNotNull(b.app.snapshot.instance)
        val check = assertNotNull(b.app.instance.forgetServerCheck(instance))
        assertTrue(check.needsConfirmation)
        assertSame(check, b.app.instance.forgetServerCheck(instance), "the same check while it holds")
        assertEquals(PlainResult.DONE, b.app.instance.forgetServerConfirmed(check))
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase, "the server is forgotten")
        assertEquals(PlainResult.STALE, b.app.instance.forgetServerConfirmed(check), "the yes holds once")
        assertNull(b.app.instance.forgetServerCheck(instance), "nothing is left there to ask about")
    }

    /** A stopped copy with nothing waiting: the check asks about the backup file, offers it, and counts none, as before. */
    @Test fun forgetThisServerOverAStoppedCopyWithNothingWaitingIsAsBefore() = runBlocking<Unit> {
        val b = stoppedOpen()
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key)
        assertTrue(check.backupOffered)
        assertEquals(0, check.unsentChanges)
        assertNull(check.countLine, "nothing goes")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)))
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
    }

    /**
     * A lock between the forgetting's check and its confirmation: the confirmation of the check shown while open is STALE
     * and nothing is deleted; the check while locked cannot count, says so, and offers no backup file; confirmed, it forgets.
     */
    @Test fun aLockBetweenTheForgetCheckAndItsConfirmationRefusesIt() = runBlocking<Unit> {
        val b = stoppedOpen(waiting = true)
        val open = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        b.app.lock()
        assertEquals(PlainResult.STALE, b.app.instance.forgetServerConfirmed(open), "the check shown before the lock")
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase, "nothing ended")
        val locked = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertNotSame(open, locked)
        assertTrue(locked.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, locked.restoredLine?.key)
        assertNull(locked.unsentChanges, "locked: it cannot count")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, locked.countLine?.key)
        assertFalse(locked.backupOffered, "locked: no backup file")
        assertEquals(PlainResult.DONE, b.app.instance.forgetServerConfirmed(locked))
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase)
    }

    /**
     * A stopped copy, its vault open, beside another account's copy held at that server: the count cannot be told, and
     * unlocking would not tell it, so the line is the one for a count that cannot be told while open, never the one that
     * asks to unlock first; the backup file is still offered.
     */
    @Test fun aStoppedOpenCopyBesideAnotherAccountsCopySaysTheCountCannotBeToldWithoutTheLock() = runBlocking<Unit> {
        val b = stoppedOpen()
        b.anotherAccountsCopyHere()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation, "asked")
        assertNull(check.unsentChanges, "cannot be told")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key, "not the line of a locked vault")
        assertTrue(check.backupOffered, "open: the way to the backup file")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.instance.forgetServer(assertNotNull(b.app.snapshot.instance)), "not forgotten at once")
    }

    /**
     * The twin: the same copy locked. Unlocking would not tell the count either (the other account's copy stays), so the
     * line is the one for a count that cannot be told, never the one that asks to unlock first; no backup file while locked.
     */
    @Test fun aStoppedLockedCopyBesideAnotherAccountsCopyDoesNotAskToUnlockFirst() = runBlocking<Unit> {
        val b = stoppedOpen()
        b.anotherAccountsCopyHere()
        b.app.lock()
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase)
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertNull(check.unsentChanges)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key, "not the line that asks to unlock first")
        assertFalse(check.backupOffered, "locked: no backup file")
        b.unlockAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        val open = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertNull(open.unsentChanges, "unlocked: still cannot be told")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, open.countLine?.key)
    }

    /**
     * A stopped copy, locked, alone at that server: only the lock hides the count, so the line asks to unlock first, as
     * before; unlocked, the number and its line, and the backup file.
     */
    @Test fun aStoppedLockedCopyAloneAsksToUnlockFirstAndUnlockedGivesTheNumber() = runBlocking<Unit> {
        val b = stoppedOpen(waiting = true)
        b.app.lock()
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase)
        val locked = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(locked.restoredStop)
        assertNull(locked.unsentChanges, "locked: it cannot count")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, locked.countLine?.key)
        assertFalse(locked.backupOffered)
        b.unlockAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        val open = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertTrue(open.restoredStop)
        assertEquals(1, open.unsentChanges, "unlocked: counted")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, open.countLine?.key)
        assertTrue(open.backupOffered)
    }

    /** A check read while locked is not accepted after the unlock: the yes with it is STALE and nothing is forgotten. */
    @Test fun aForgetCheckReadWhileLockedIsStaleAfterTheUnlock() = runBlocking<Unit> {
        val b = stoppedOpen(waiting = true)
        b.app.lock()
        val locked = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        b.unlockAgain()
        assertEquals(PlainResult.STALE, b.app.instance.forgetServerConfirmed(locked), "the check read while locked")
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "nothing is forgotten")
        assertNotSame(locked, b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
    }

    /**
     * Locked over a stopped copy alone, then another account's copy comes to be held at that server: the stop, the count
     * that cannot be told and the absent backup file stay as they were, and only the reason differs, so the check is a new
     * one with the other line, and the yes with the earlier one is STALE.
     */
    @Test fun anotherAccountsCopyArrivingWhileLockedMakesTheEarlierCheckStale() = runBlocking<Unit> {
        val b = stoppedOpen(waiting = true)
        b.app.lock()
        val first = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, first.countLine?.key)
        b.anotherAccountsCopyHere()
        val second = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertEquals(first.restoredStop, second.restoredStop)
        assertEquals(first.unsentChanges, second.unsentChanges)
        assertEquals(first.backupOffered, second.backupOffered)
        assertNotSame(first, second, "a new check")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, second.countLine?.key)
        assertEquals(PlainResult.STALE, b.app.instance.forgetServerConfirmed(first), "the earlier check")
        assertEquals(AppPhase.LOCKED, b.app.snapshot.phase, "nothing is forgotten")
    }

    /**
     * A copy not stopped, open, beside another account's copy: asked, the count cannot be told, and since the forgetting
     * may delete changes not sent, the backup file of the open vault is offered first under its own line.
     */
    @Test fun anOpenCopyNotStoppedBesideAnotherAccountsCopySaysTheCountCannotBeTold() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false)
        b.anotherAccountsCopyHere()
        val check = assertNotNull(b.app.instance.forgetServerCheck(assertNotNull(b.app.snapshot.instance)))
        assertFalse(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertNull(check.unsentChanges)
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check.restoredLine?.key?.name)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key)
        assertTrue(check.backupOffered)
    }

    /**
     * On a computer, the question before "Keep me signed in" goes off over a stopped copy, open then locked:
     * open, its line, the way to the backup file and the count as the sign-out counts it; locked, its
     * own line and the line that it cannot count, with no backup file. The question shown while open is STALE after a lock.
     */
    @Test fun theKeepOffQuestionCountsWhatGoesOpenAndSaysWhileLockedThatItCannot() = runBlocking<Unit> {
        val b = stoppedOpen(desktop = true, waiting = true)
        val d = assertIs<DesktopAppApi>(b.app)
        val open = assertNotNull(d.keepOffCheck())
        assertFalse(open.locked)
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, open.line.key)
        assertTrue(open.backupOffered)
        assertEquals(1, open.unsentChanges, "the change waiting is counted")
        assertEquals(assertNotNull(b.app.signOutCheck()).unsentChanges, open.unsentChanges, "as the sign-out counts it")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, open.countLine?.key)
        b.app.lock()
        val locked = assertNotNull(d.keepOffCheck())
        assertNotSame(open, locked)
        assertTrue(locked.locked)
        assertEquals(CopyKey.RESTORED_KEEP_OFF_LOCKED, locked.line.key)
        assertFalse(locked.backupOffered)
        assertNull(locked.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, locked.countLine?.key)
        assertEquals(PlainResult.STALE, d.keepOffConfirmed(open), "the question shown before the lock")
        assertEquals(PlainResult.DONE, d.keepOffConfirmed(locked))
    }

    /**
     * On a computer, after the answer to the question before "Keep me signed in" goes off and the switch: the change that
     * waited in the stopped copy went with it, as at a sign-out. Nothing of it waits in the
     * vault in memory, and the sign-out counts none. The twin, in the same bed first: one waits before.
     */
    @Test fun afterKeepOffTheChangesWaitingGoWithTheCopy() = runBlocking<Unit> {
        val b = stoppedOpen(desktop = true, waiting = true)
        val d = assertIs<DesktopAppApi>(b.app)
        assertEquals(1, assertNotNull(b.app.signOutCheck()).unsentChanges, "twin: one change waits in the stopped copy")
        assertEquals(PlainResult.DONE, d.keepOffConfirmed(assertNotNull(d.keepOffCheck())))
        b.keepOffSwitched()
        assertEquals(0, assertNotNull(b.app.content).state.queued, "nothing of it waits in memory")
        assertEquals(0, assertNotNull(b.app.signOutCheck()).unsentChanges, "and the sign-out counts none")
    }

    /**
     * On a computer, the question before "Keep me signed in" goes off is asked only where a copy is kept at rest: after the
     * switch-off the vault goes on in memory, and a jump of the server's counter met there asks nothing (there is no copy
     * at rest to delete). The twin is the question asked over the copy at rest, in the same bed first.
     */
    @Test fun aComputerWithNoCopyAtRestIsNotAskedBeforeKeepMeSignedInGoesOff() = runBlocking<Unit> {
        val b = stoppedOpen(desktop = true)
        val d = assertIs<DesktopAppApi>(b.app)
        assertEquals(PlainResult.DONE, d.keepOffConfirmed(assertNotNull(d.keepOffCheck(), "twin: asked over the copy at rest")))
        b.keepOffSwitched()
        b.jumpAgain()
        assertNull(d.keepOffCheck(), "no copy at rest: nothing to ask")
    }

    /**
     * The forgetting after a deletion of unknown outcome, offered on the lock screen of a copy that stopped after it: its
     * check carries the stop and asks about the backup file; confirmed, it ends the stop, and a sign-in again opens a copy
     * that is not stopped. The twin, in the same bed first: another check that says the same is not the one on show, and
     * the stop holds.
     */
    @Test fun aForgettingEndsTheStop() = runBlocking<Unit> {
        val b = stoppedOpen(deletionUnknownFirst = true)
        b.app.lock()
        val check = assertNotNull(b.app.forgetAfterUnknownDeletionCheck())
        assertTrue(check.restoredStop, "the check carries the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key, "and asks about the backup file")

        val other = ForgetUnknownDeletion(check.email, check.instance, check.origin, check.userId, check.unsentChanges, check.restoredStop)
        assertEquals(PlainResult.STALE, b.app.forgetAfterUnknownDeletion(other), "twin: a check not on show")
        assertTrue(assertNotNull(b.app.signOutCheck()).restoredStop, "twin: the stop holds")

        assertEquals(PlainResult.DONE, b.app.forgetAfterUnknownDeletion(assertNotNull(b.app.forgetAfterUnknownDeletionCheck())))
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase)
        b.signInAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        assertEquals(emptyList(), assertNotNull(b.app.snapshot.account).restoredStop, "the copy opened again is not stopped")
    }

    /**
     * A damaged pin record of the session's server, over an open stopped copy: the server is stopped, as under a fork
     * (nothing can be sent through it). The twin, in the same bed first: a stop at a jump alone is not a stopped server.
     */
    @Test fun aDamagedPinStopsTheServer() = runBlocking<Unit> {
        val b = stoppedOpen()
        assertFalse(assertNotNull(b.app.snapshot.account).serverStopped, "twin: the stop at a jump alone")
        b.damagePin()
        assertTrue(assertNotNull(b.app.snapshot.account).serverStopped, "the damaged pin stops the server")
    }

    /**
     * On a computer, the answer to the question before "Keep me signed in" goes off, then the switch: the stop ends with a
     * new content, which is not stopped; the stopped content is never made writable. The twin, in the same bed first: a
     * question not on show ends nothing, and the stopped content stays on show.
     */
    @Test fun keepOffEndsTheStopWithANewContent() = runBlocking<Unit> {
        val b = stoppedOpen(desktop = true)
        val d = assertIs<DesktopAppApi>(b.app)
        val before = assertNotNull(b.app.content)
        assertTrue(before.state.serverStopped, "the stopped content is read-only")
        val ask = assertNotNull(d.keepOffCheck())
        assertEquals(PlainResult.STALE, d.keepOffConfirmed(KeepOffCheck(ask.origin, ask.userId)), "twin: a question not on show")
        assertSame(before, b.app.content, "twin: the stopped content stays on show")
        assertTrue(before.state.serverStopped, "twin: and stopped")
        assertTrue(before.state.vaults.isNotEmpty(), "twin: with its vaults on show")

        assertEquals(PlainResult.DONE, d.keepOffConfirmed(assertNotNull(d.keepOffCheck())))
        b.keepOffSwitched()
        val after = assertNotNull(b.app.content)
        assertNotSame(before, after, "a new content")
        assertFalse(after.state.serverStopped, "which is not stopped")
        // A closed content hands out nothing of its opening (no item, no vault, sync not yet) and is not a stopped server
        // then: the stopped content, closed, reads stopped or empty, never its vaults on show without the stop.
        val shut = before.state
        assertTrue(
            shut.serverStopped || (shut.items.isEmpty() && shut.vaults.isEmpty() && shut.sync == VaultSyncState.NOT_YET),
            "the stopped content was not made writable",
        )
        assertEquals(emptyList(), assertNotNull(b.app.snapshot.account).restoredStop)
        assertNull(d.keepOffCheck(), "nothing to ask")
    }

    /**
     * A policy that forbids the copy, served while the copy is stopped, at its next unlock: a stopped copy does not read
     * its server's rules, so the copy stays stopped (it goes only by its person's answer) and nothing becomes owed, in
     * the snapshot or for that account; the rule waits for the sign-out by itself. The twin, in the same bed first: before
     * the policy nothing is owed either.
     */
    @Test fun aForbiddingPolicyServedOverAStoppedCopyIsNotReadAndOwesNothing() = runBlocking<Unit> {
        val b = stoppedOpen()
        assertFalse(b.app.snapshot.policyWipeOwed, "twin: nothing owed before the policy")
        assertFalse(b.app.policyWipeOwed(b.origin, b.userId), "twin: for that account neither")
        b.forbidCopyAndUnlockAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        assertTrue(assertNotNull(b.app.signOutCheck()).restoredStop, "the copy stays stopped")
        assertFalse(b.app.snapshot.policyWipeOwed, "nothing becomes owed: the rules are not read over a stopped copy")
        assertFalse(b.app.policyWipeOwed(b.origin, b.userId), "for that account neither")
    }

    /**
     * Under a rule that forbids copies, the stopped copy stays within its person's reach until the sign-out, because the
     * operator's rule waits for it: the unlock opens it stopped and read-only, a save
     * made there is answered as before the rule, and the sign-out asks about the backup file first, then ends. The twin,
     * in the same bed first: the same save before the rule.
     */
    @Test fun underAForbiddingRuleTheStoppedCopyOpensAndItsSignOutAsksAboutTheBackupFile() = runBlocking<Unit> {
        val b = stoppedOpen()
        val save = LoginInput("Shop", "me", "pw-Shop", listOf("https://shop.test"), "", "", false)
        val twin = assertNotNull(b.app.content).saveLogin(null, save, null)
        b.forbidCopyAndUnlockAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase, "the unlock opens the copy")
        assertTrue(assertNotNull(b.app.snapshot.account).restoredStop.isNotEmpty(), "stopped: its lines are said")
        val c = assertNotNull(b.app.content)
        assertTrue(c.state.serverStopped, "read-only")
        assertEquals(twin, c.saveLogin(null, save, null), "a save there is answered as before the rule")
        val check = assertNotNull(b.app.signOutCheck())
        assertTrue(check.restoredStop, "the sign-out's check carries the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "and asks about the backup file first")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.app.signOut(), "a sign-out not answered ends nothing")
        assertEquals(PlainResult.DONE, b.app.signOutConfirmed(assertNotNull(b.app.signOutCheck())), "the answered sign-out ends it")
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase)
    }

    /**
     * Under a fork, a lock and an unlock: the copy opens again with its items, read-only (design §4.4, "a fork stops
     * traffic, not reading"); it is not an empty new copy. The twin, in the same bed first: before the fork the copy is
     * writable.
     */
    @Test fun underAForkALockAndAnUnlockKeepTheCopysItems() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false)
        val before = assertNotNull(b.app.content).state
        assertFalse(before.serverStopped, "twin: writable before the fork")
        val ids = before.items.map { it.itemId }
        assertTrue(ids.isNotEmpty(), "the copy holds items")
        b.fork()
        b.app.lock()
        b.unlockAgain()
        assertEquals(AppPhase.UNLOCKED, b.app.snapshot.phase)
        val after = assertNotNull(b.app.content).state
        assertEquals(ids, after.items.map { it.itemId }, "the copy's items, not an empty copy")
        assertTrue(after.serverStopped, "read-only")
    }

    /**
     * A followed move to the session's server whose platform data has not moved: nothing is sent there, so the server is
     * stopped, as under a fork. The twin, in the same bed first: before it the server is not stopped.
     */
    @Test fun aMoveWhosePlatformDataHasNotMovedStopsTheServer() = runBlocking<Unit> {
        val b = stoppedOpen(jump = false)
        assertFalse(assertNotNull(b.app.snapshot.account).serverStopped, "twin: before the move")
        b.movingHere()
        assertTrue(assertNotNull(b.app.snapshot.account).serverStopped, "the move stops the server")
    }

    /**
     * On a computer, the answer to the question before "Keep me signed in" goes off, where the copy at rest cannot be
     * deleted: FAILED, not DONE. The twin is [keepOffEndsTheStopWithANewContent].
     */
    @Test fun aKeepOffWhoseCopyCannotBeDeletedFails() = runBlocking<Unit> {
        val b = stoppedOpen(desktop = true)
        val d = assertIs<DesktopAppApi>(b.app)
        b.copyWillNotDelete()
        assertEquals(PlainResult.FAILED, d.keepOffConfirmed(assertNotNull(d.keepOffCheck())))
    }
}

/** [RestoredStopEndsContract] on the engine, over [RestoredStopRig]. */
class RestoredStopEndsOnEngineTest : RestoredStopEndsContract() {
    private val crypto = createCryptoProvider()

    override suspend fun stoppedOpen(desktop: Boolean, deletionUnknownFirst: Boolean, jump: Boolean, waiting: Boolean): Bed {
        val e = RestoredStopRig.env(crypto, desktop = desktop)
        if (!jump) {
            e.copyAtRest()
            if (waiting) {
                // A save made while the server does not answer waits in the copy, which is not stopped.
                e.server.down = true
                assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, RestoredStopRig.login("Shop"), null))
                e.server.down = false
            }
        } else if (waiting) {
            // A save made while the server does not answer waits; then the stop's mark, written while locked.
            e.copyAtRest()
            e.server.down = true
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, RestoredStopRig.login("Shop"), null))
            e.app.lock()
            e.writeMark()
            e.server.down = false
            e.unlock()
        } else if (deletionUnknownFirst) {
            e.copyAtRest()
            val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
            e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
                """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
            e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
            assertEquals(DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
            e.jumpNow()
        } else {
            e.stoppedByMark()
        }
        val (o, u) = e.account()
        return object : Bed() {
            override val app: AppApi get() = e.app
            override val origin: String = o
            override val userId: String = u

            override fun damagePin() {
                e.state.set(PinStore.KEY_PREFIX + o, "{not a pin")
                e.app.publish()
            }

            override suspend fun signInAgain() {
                assertEquals(SignInAnswer.DONE, e.signInAgain())
            }

            override suspend fun keepOffSwitched() {
                e.consent.on = false
                assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
            }

            override suspend fun forbidCopyAndUnlockAgain() {
                e.app.lock()
                e.server.offlineCache = false
                e.unlock()
                e.app.policyWipe.running?.join()
            }

            override fun fork() {
                val key = PinStore.KEY_PREFIX + o
                val pin = assertNotNull(e.state.get(key), "the server is pinned")
                val forked = if ("\"forked\":false" in pin) pin.replace("\"forked\":false", "\"forked\":true") else pin.trimEnd().removeSuffix("}") + ",\"forked\":true}"
                e.state.set(key, forked)
                e.app.publish()
            }

            override fun movingHere() {
                e.state.set(PinStore.MOVE_PREFIX + o, "https://old.example")
                e.app.publish()
            }

            override suspend fun unlockAgain() = e.unlock()

            override fun copyWillNotDelete() {
                e.files.failDelete = true
            }

            override suspend fun jumpAgain() {
                e.server.rev += RestoredStopRig.JUMP
                e.server.lastJumpRev = e.server.rev
                assertNotNull(e.app.content).syncQuietly()
            }

            override fun anotherAccountsCopyHere() {
                val other = "11111111-2222-4333-8444-555555555555"
                e.app.noteHeld(o, other)
                e.files.open(EngineVault.cacheName(e.app, o, other), other)
            }
        }
    }
}

/** [RestoredStopEndsContract] on the stand-in engine ([FakeAppApi]), as the screens' tests drive it. */
class RestoredStopEndsOnFakeTest : RestoredStopEndsContract() {
    override suspend fun stoppedOpen(desktop: Boolean, deletionUnknownFirst: Boolean, jump: Boolean, waiting: Boolean): Bed {
        val f: FakeAppApi = if (desktop) FakeScenes.desktopAt(FakeScene.VAULTS) else FakeScenes.at(FakeScene.VAULTS)
        if (deletionUnknownFirst) {
            f.script.deletionOutcomeUnknown = true
            f.script.changed()
        }
        // The copy holds an item, as the engine's rig saves "Bank" in its copy at rest.
        assertNotNull(f.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-Bank", "https://Bank.test")
        if (waiting) {
            // A save made while the server does not answer waits, as on the engine's rig.
            val c = assertNotNull(f.fakeContent)
            c.setOffline(true)
            assertEquals(ActionResult.Ok, c.saveLogin(null, RestoredStopRig.login("Shop"), null))
            c.setOffline(false)
        }
        if (jump) f.script.jumpStopsTheCopy()
        val s = assertNotNull(f.session)
        val account: FakeAccount = s.account
        return object : Bed() {
            override val app: AppApi get() = f
            override val origin: String = s.server.origin
            override val userId: String = account.userId

            override fun damagePin() = f.script.pinRecordDamaged(null)

            override suspend fun signInAgain() = f.script.signedInAs(account)

            override suspend fun keepOffSwitched() = f.script.keepSignedInTurnedOff()

            override suspend fun forbidCopyAndUnlockAgain() {
                f.lock()
                s.server.offlineCacheAllowed = false
                f.script.unlock()
            }

            override fun fork() = f.script.cardForked()

            override fun movingHere() {
                f.moving[s.server.origin] = "https://old.example"
                f.publish()
            }

            override suspend fun unlockAgain() = f.script.unlock()

            override fun copyWillNotDelete() {
                f.script.undeletableCopyAtRest = true
            }

            override suspend fun jumpAgain() = f.script.jumpStopsTheCopy()

            override fun anotherAccountsCopyHere() {
                f.script.anotherAccountKnownAtServer = true
            }
        }
    }
}
