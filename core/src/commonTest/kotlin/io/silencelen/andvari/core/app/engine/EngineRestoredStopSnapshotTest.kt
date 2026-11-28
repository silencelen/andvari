package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The account's snapshot hands the apps the stop of its copy at a jump of the server's change counter, with its three lines
 * in order, while the copy open now carries the stop's mark; it is a fact of the copy, beside a fork and a session the
 * server ended, and it never sets [io.silencelen.andvari.core.app.AccountSnapshot.serverStopped].
 */
class EngineRestoredStopSnapshotTest {
    private val crypto = createCryptoProvider()
    private val lines = listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR)

    /** A copy at rest marked while locked, then unlocked with the master password: the three lines, in order. */
    @Test fun aCopyMarkedWhileLockedHandsTheThreeLinesInOrderAtItsUnlock() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val account = assertNotNull(e.app.snapshot.account)
        assertEquals(lines, account.restoredStop.map { it.key })
        assertTrue(account.restoredStop.all { it.values.isEmpty() })
        assertFalse(account.serverStopped, "the stop is not a fork, nor a session the server ended")
        assertFalse(account.signedOutByServer)
        // Another snapshot while the stop holds: the same list.
        assertFalse(assertNotNull(e.app.content).syncQuietly() == ActionResult.Ok, "a stopped copy does not sync")
        assertSame(account.restoredStop, assertNotNull(e.app.snapshot.account).restoredStop)
    }

    /** The stop's own course, while the vault is open: the next snapshot holds the lines. */
    @Test fun theStopsOwnCourseHandsTheLinesInTheNextSnapshot() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop, "before the jump: none")
        e.jumpNow()
        val account = assertNotNull(e.app.snapshot.account)
        assertEquals(lines, account.restoredStop.map { it.key })
        assertFalse(account.serverStopped)
    }

    /** A copy that is not stopped, and a sync answered honestly: no line. */
    @Test fun aCopyThatIsNotStoppedHandsNoLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.rev += 5
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(null, e.mark())
        assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop)
    }

    /**
     * A stopped copy whose session the server then ends, opened again with the password: the session's end, the stopped
     * standing it brings, and the stop's lines all hold.
     */
    @Test fun aStoppedCopyWhoseSessionTheServerEndedHoldsTheLinesBesideTheEnd() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (origin, userId) = assertNotNull(e.app.keeper.session).let { it.origin to it.userId }
        e.app.bellRevoked(origin, userId)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertTrue(assertNotNull(e.app.snapshot.locked).signedOutByServer)
        e.unlock()
        val account = assertNotNull(e.app.snapshot.account)
        assertTrue(account.signedOutByServer)
        assertTrue(account.serverStopped)
        assertEquals(lines, account.restoredStop.map { it.key })
    }
}
