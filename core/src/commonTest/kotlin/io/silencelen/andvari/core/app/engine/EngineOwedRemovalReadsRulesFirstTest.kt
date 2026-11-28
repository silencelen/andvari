package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A removal a rule against copies owed from before (its rules recorded while the device was locked, or a run cut short
 * when the process ended) sends and removes nothing until the server has answered a read of its rules made by that run:
 * the number of the server's last jump kept with the rules that owed it may come from before the server was put back
 * from a backup. With no answer nothing is sent or removed, and the removal stays owed for the next run that gets one.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked; the restore leaves the server without Bank,
 * its counter jumped above the copy's cursor and its number served.
 */
class EngineOwedRemovalReadsRulesFirstTest {
    private val crypto = createCryptoProvider()

    /** How the removal came to be owed before the opening. */
    private enum class Owed { RECORDED_WHILE_LOCKED, RUN_CUT_SHORT }

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    private fun forbidding(e: Env, lastJump: Long?) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )

    /**
     * The removal owed with rules whose number is [n]: read and recorded while locked, through the app's own road; or
     * recorded and owed by a run the process ended (its state as it was left), then a start over the same stores.
     */
    private suspend fun Env.owe(how: Owed, n: Long?): Env {
        val (o, u) = account()
        val e = when (how) {
            Owed.RECORDED_WHILE_LOCKED -> {
                server.offlineCache = false
                server.lastJumpRev = n
                assertNotNull(app.policies.fetch(app.clientFor(o), instance.now), "the rules were read while locked")
                app.policyWipe.running?.join()
                this
            }
            Owed.RUN_CUT_SHORT -> {
                KeptPolicies(state).record(o, forbidding(this, n), instance.now)
                PolicyWipeMarks(state).owe(o, u)
                app.close()
                RestoredStopRig.env(crypto, from = this)
            }
        }
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal is owed ($how)").count, "and not counted")
        assertNotNull(e.files.caches[e.cacheName()], "nothing removed yet ($how)")
        return e
    }

    private fun Env.restored() {
        server.items.clear()
        server.rev += JUMP
        server.lastJumpRev = server.rev
        server.down = false
        server.offlineCache = false
        server.seen.clear()
    }

    /** The copy is kept with what waits in it, and nothing of it was sent. */
    private fun Env.assertKeptAndUnsent(name: String, what: String) {
        val cache = assertNotNull(files.caches[name], "$what: the copy stays (deleted: ${files.deleted}, seen: ${server.seen})")
        assertFalse(name in files.deleted, "$what: nothing of it is deleted")
        assertEquals(1, cache.pending().size, "$what: Shop still waits in the copy")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing of the copy is sent: ${server.seen}")
    }

    /** Kept and stopped: the copy carries its stop, nothing is owed, no line or notice says it is being removed. */
    private fun Env.assertStoppedAndKept(name: String, what: String) {
        assertKeptAndUnsent(name, what)
        assertNotNull(files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$what: the copy carries its stop")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: nothing is owed")
        assertNull(app.content?.state?.removingLine, "$what: no line says that it is being removed")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
    }

    /** Kept, not stopped, the removal still owed. */
    private fun Env.assertStillOwed(name: String, what: String) {
        assertKeptAndUnsent(name, what)
        assertNull(files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$what: not stopped")
        val (o, u) = account()
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "$what: the removal stays owed").count, "$what: not counted")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
    }

    /** The rule acted as before: the rules were read first, then what waited was sent, the copy removed and its notice set. */
    private fun Env.assertRemovedAfterTheRead(name: String, what: String) {
        assertNull(files.caches[name], "$what: the copy is removed (seen: ${server.seen})")
        assertTrue(name in files.deleted, what)
        assertNotNull(app.snapshot.policyWipe, "$what: its notice is set")
        val rules = server.seen.indexOf(WireRoute.CLIENT_POLICY)
        val push = server.seen.indexOf(WireRoute.PUSH)
        assertTrue(rules >= 0 && push > rules, "$what: the rules are read before the push: ${server.seen}")
    }

    /**
     * The course of a removal owed before the restore, in both ways it comes to be owed, the kept number none or at the
     * cursor, the opening's pull answered or not: the run reads the restored server's rules before it sends anything, the
     * copy stops, and it stays with Shop waiting in it.
     */
    @Test fun aRemovalOwedBeforeARestoreStopsTheCopyAndSendsNothing() = runBlocking<Unit> {
        for (how in Owed.values()) for (atCursor in listOf(false, true)) for (pullAnswered in listOf(false, true)) {
            val first = shopWaiting()
            val name = first.cacheName()
            val e = first.owe(how, if (atCursor) first.cursor() else null)
            e.restored()
            if (!pullAnswered) e.server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            e.unlock()
            e.app.policyWipe.running?.join()
            val what = "$how, kept number ${if (atCursor) "at the cursor" else "none"}, pull answered $pullAnswered"
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$what: the rules were read: ${e.server.seen}")
            e.assertStoppedAndKept(name, what)
        }
    }

    /** The twin: the same course with no restore; the rules are read first, and the removal runs as before. */
    @Test fun withNoRestoreTheOwedRemovalRunsAsBefore() = runBlocking<Unit> {
        for (how in Owed.values()) for (atCursor in listOf(false, true)) {
            val first = shopWaiting()
            val name = first.cacheName()
            val e = first.owe(how, if (atCursor) first.cursor() else null)
            e.server.down = false
            e.server.offlineCache = false
            e.server.seen.clear()
            e.unlock()
            e.app.policyWipe.running?.join()
            val what = "$how, number ${if (atCursor) "at the cursor" else "none"}"
            e.assertRemovedAfterTheRead(name, what)
            assertEquals(2, e.server.items.size, "$what: Shop was sent before the removal")
        }
    }

    /** No answer to the rules at the opening: nothing is sent or removed, the removal stays owed; the next opening with an answer runs it. */
    @Test fun noAnswerToTheRulesSendsAndRemovesNothingAndTheNextOpeningRunsIt() = runBlocking<Unit> {
        for (how in Owed.values()) {
            val first = shopWaiting()
            val name = first.cacheName()
            val e = first.owe(how, first.cursor())
            e.server.down = false
            e.server.offlineCache = false
            e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            e.server.seen.clear()
            e.unlock()
            e.app.policyWipe.running?.join()
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$how: the read was made: ${e.server.seen}")
            e.assertStillOwed(name, "$how, no answer")

            e.app.lock()
            e.server.override.remove(WireRoute.CLIENT_POLICY)
            e.server.seen.clear()
            e.unlock()
            e.app.policyWipe.running?.join()
            e.assertRemovedAfterTheRead(name, "$how, the next opening")
        }
    }

    /**
     * The answer comes after a quick lock: the run that asked does nothing with it while locked. Then the restore; the
     * next opening reads the rules again first and stops the copy, and does not run on the number of the opening before.
     */
    @Test fun anAnswerAfterAQuickLockRunsNothingAndTheNextOpeningReadsAgain() = runBlocking<Unit> {
        for (how in Owed.values()) {
            val first = shopWaiting()
            val name = first.cacheName()
            val e = first.owe(how, first.cursor())
            e.server.down = false
            e.server.offlineCache = false
            e.server.lastJumpRev = e.cursor()
            e.server.seen.clear()
            val held = CompletableDeferred<Unit>()
            e.server.during[WireRoute.CLIENT_POLICY] = { held.await() }
            e.unlock()
            e.app.lock()
            held.complete(Unit)
            e.app.policyWipe.running?.join()
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$how: the read was made: ${e.server.seen}")
            e.assertStillOwed(name, "$how, answered after the lock")

            e.restored()
            e.unlock()
            e.app.policyWipe.running?.join()
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$how: the next opening reads again: ${e.server.seen}")
            e.assertStoppedAndKept(name, "$how, the next opening")
        }
    }

    /**
     * A session the server ended needs no opening and sends nothing of the copy: its run, too, reads the rules first (the
     * one request it makes, which needs no session), and removes nothing on a number from before. No answer: it stays owed.
     */
    @Test fun aSessionTheServerEndedReadsTheRulesFirstAndRemovesNothingOnANumberFromBefore() = runBlocking<Unit> {
        for (answered in listOf(true, false)) {
            val e = shopWaiting()
            val name = e.cacheName()
            val (o, u) = e.account()
            e.app.keeper.endedByServer(o)
            assertTrue(assertNotNull(e.app.keeper.session).endedByServer)
            KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.restored()
            if (!answered) e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            e.app.policyWipe.startIfOwed()
            e.app.policyWipe.running?.join()
            assertEquals(listOf(WireRoute.CLIENT_POLICY), e.server.seen, "answered $answered: the run asks the rules only")
            if (answered) e.assertStoppedAndKept(name, "ended, answered") else e.assertStillOwed(name, "ended, no answer")
        }
    }

    /**
     * A number the server lowers or leaves out in this opening's answer after a higher one was kept (none, zero, equal or
     * below the cursor): the rule acts as before.
     */
    @Test fun aNumberLoweredOrLeftOutInThisOpeningsAnswerLetsTheRuleAct() = runBlocking<Unit> {
        for (served in listOf<(Long) -> Long?>({ null }, { 0L }, { it }, { it - 1 })) {
            val e = shopWaiting()
            val name = e.cacheName()
            val (o, u) = e.account()
            val c = e.cursor()
            KeptPolicies(e.state).record(o, forbidding(e, c + JUMP), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.server.down = false
            e.server.offlineCache = false
            e.server.lastJumpRev = served(c)
            e.server.seen.clear()
            e.unlock()
            e.app.policyWipe.running?.join()
            e.assertRemovedAfterTheRead(name, "served ${served(c)}, cursor $c")
        }
    }

    /** A copy already stopped stays stopped when this opening's answer lowers the number or leaves it out. */
    @Test fun aCopyAlreadyStoppedStaysStoppedUnderALoweredNumber() = runBlocking<Unit> {
        for (lowered in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.stoppedThroughCourse()
            val name = e.cacheName()
            val (o, u) = e.account()
            val c = e.cursor()
            e.app.lock()
            KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.server.offlineCache = false
            e.server.lastJumpRev = if (lowered) c - 1 else null
            e.server.seen.clear()
            e.unlock()
            e.app.policyWipe.running?.join()
            assertNotNull(e.files.caches[name], "lowered $lowered: the copy stays (deleted: ${e.files.deleted})")
            assertNotNull(e.files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "lowered $lowered: and stays stopped")
            assertFalse(WireRoute.PUSH in e.server.seen, "lowered $lowered: nothing sent")
            assertNull(e.app.snapshot.policyWipe, "lowered $lowered: no notice of a removal")
        }
    }
}
