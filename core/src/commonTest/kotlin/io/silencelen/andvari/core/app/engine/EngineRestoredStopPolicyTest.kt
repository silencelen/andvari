package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A server's policy that forbids a copy on devices waits for the sign-out of a stopped copy (decided on 24 November
 * 2026: "the stop comes first: no copy goes without its person ... the operator's rule waits for the sign-out"): at an
 * unlock nothing of a stopped copy is sent or deleted, and no line says that a copy was removed or is being removed.
 */
class EngineRestoredStopPolicyTest {
    private val crypto = createCryptoProvider()

    /**
     * A copy at rest with one change waiting ("Shop", saved while the server answered nothing), locked, [stopped] by its
     * mark or not; the server's policy then forbids a copy, and the vault is unlocked: the unlock reads the policy.
     */
    private suspend fun forbiddenAtTheUnlock(stopped: Boolean): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        if (stopped) e.writeMark()
        e.server.down = false
        e.server.offlineCache = false
        e.server.seen.clear()
        e.unlock()
        e.app.policyWipe.running?.join()
        return e
    }

    /** At the unlock: nothing is sent of the stopped copy, nothing of it deleted, and no notice set. */
    @Test fun aForbiddingPolicyAtTheUnlockOfAStoppedCopySendsNothingAndRemovesNothing() = runBlocking<Unit> {
        val twin = forbiddenAtTheUnlock(stopped = false)
        assertTrue(WireRoute.PUSH in twin.server.seen, "a copy that is not stopped: what waits is sent")
        assertNull(twin.cache(), "and the copy is removed")
        assertNotNull(twin.app.snapshot.policyWipe, "and its notice is set")

        val e = forbiddenAtTheUnlock(stopped = true)
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing of the stopped copy is sent")
        assertEquals(1, e.server.items.size, "only Bank is on the server")
        assertNotNull(e.mark(), "the stopped copy stays with its mark")
        assertNull(e.app.snapshot.policyWipe, "no notice says that a copy was removed")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the stopped copy is open as it is")
        assertEquals(3, assertNotNull(e.app.snapshot.account).restoredStop.size, "its lines are said")
        assertNull(assertNotNull(e.app.content).state.removingLine, "no line says that it is being removed")
    }

    /** The next unlock opens the owed stopped copy as it is: still nothing sent, no removal line. */
    @Test fun theNextUnlockOpensTheOwedStoppedCopyAsItIs() = runBlocking<Unit> {
        val e = forbiddenAtTheUnlock(stopped = true)
        e.app.lock()
        e.server.seen.clear()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing sent")
        assertNotNull(e.mark())
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "opened as it is")
        assertFalse(v.wipeOwed, "not opened for the policy's removal")
        assertNull(assertNotNull(e.app.content).state.removingLine, "no removal line")
        assertNull(e.app.snapshot.policyWipe)
    }

    /**
     * Over a stopped copy the server's rules are not read, so a rule that forbids a copy, served meanwhile, makes nothing
     * owed: the operator's rule waits for the sign-out by itself. The answered sign-out deletes the copy, and the sign-in
     * after it reads the rules anew.
     */
    @Test fun nothingIsOwedOverAStoppedCopyAndTheSignInAfterItsSignOutReadsTheRules() = runBlocking<Unit> {
        val e = forbiddenAtTheUnlock(stopped = true)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertFalse(WireRoute.CLIENT_POLICY in e.server.seen, "the server's rules are not read over a stopped copy: ${e.server.seen}")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "nothing becomes owed")
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name], "the copy goes")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "and nothing of the policy is left")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the policy removed it")

        e.server.seen.clear()
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the sign-in after it reads the rules anew")
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "and keeps no copy at rest where they forbid one")
    }

    private fun RestoredStopRig.Env.cache() = files.caches[cacheName()]
}
