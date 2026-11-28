package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out's question about the backup file while the lock of the policy's run is held (the copy is not read then,
 * and counts as stopped), and a save the server took in the same cycle whose pull then stopped the copy.
 */
class EngineRestoredStopHeldLockTest {
    private val crypto = createCryptoProvider()

    /**
     * A restart into the lock screen over a stopped copy, the run's lock held: the stop counts, the check is the same
     * object and nothing is read; once the lock goes the copy is read once, the check stays the same, and it is confirmed.
     */
    @Test fun theWipeLockHeldCountsTheStopAndTheCheckStaysTheSame() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first)
        val gate = CompletableDeferred<Unit>()
        val holder = launch { e.app.policyWipe.lock.hold { gate.await() } }
        yield()
        assertTrue(e.app.policyWipe.lock.held, "the run's lock is held")
        val opened = e.files.opened.size
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "held: counted as a stop")
        assertSame(check, e.app.signOutCheck(), "the same check while held")
        assertEquals(opened, e.files.opened.size, "no read while held")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        gate.complete(Unit)
        holder.join()
        assertSame(check, e.app.signOutCheck(), "the read after the lock goes says the same: the same check")
        assertEquals(opened + 1, e.files.opened.size, "read once now")
        val name = e.cacheName()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name])
    }

    /**
     * The same over a copy that is not stopped: asked as a stop while held (the safer reading); once the lock goes the
     * check changes, the one taken while held is refused, and nothing is deleted for it.
     */
    @Test fun theWipeLockHeldOverACopyNotStoppedAsksAndThenTheCheckChanges() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first)
        val gate = CompletableDeferred<Unit>()
        val holder = launch { e.app.policyWipe.lock.hold { gate.await() } }
        yield()
        val held = assertNotNull(e.app.signOutCheck())
        assertTrue(held.restoredStop, "held: counted as a stop though the copy is not stopped")
        gate.complete(Unit)
        holder.join()
        val after = assertNotNull(e.app.signOutCheck())
        assertFalse(after.restoredStop)
        assertNotSame(held, after)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(held), "the check from while it was held is refused")
        assertNotNull(e.cache(), "nothing deleted")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(after))
    }

    /**
     * A save the server takes in the same cycle whose pull then stops the copy is in the stopped copy, and after a
     * restart too; it is not counted as unsent, and the backup question is asked.
     */
    @Test fun aSaveTakenInTheCycleThatStopsIsInTheStoppedCopy() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.server.rev += JUMP
        first.server.lastJumpRev = first.server.rev
        assertEquals(ActionResult.Ok, assertNotNull(first.app.content).saveLogin(null, login("Late"), null))
        assertNotNull(first.app.content).syncQuietly()
        assertTrue(assertNotNull(first.app.vault).items.stoppedAtJump, "stopped in that cycle")
        assertTrue(first.server.items.any { it.rev > JUMP }, "the server took the save")
        assertTrue(assertNotNull(first.app.content).state.items.any { it.name == "Late" }, "the stopped copy holds the save the server took")
        val check = assertNotNull(first.app.signOutCheck())
        assertEquals(0, check.unsentChanges, "a taken save is not counted as unsent")
        assertTrue(check.restoredStop, "and the backup question is asked")
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first)
        e.unlock()
        assertTrue(assertNotNull(e.app.content).state.items.any { it.name == "Late" }, "after a restart the save is still there")
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump)
    }
}
