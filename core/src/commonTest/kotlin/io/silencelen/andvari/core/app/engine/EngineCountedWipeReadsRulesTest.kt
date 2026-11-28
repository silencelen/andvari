package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy whose removal under a rule against copies was counted, and whose file was not removed yet when the process
 * ended, is removed at a later start only once the server has answered a read of its rules made in that start (or at a
 * later opening): the number of the server's last jump kept with the rules may come from before the server was put back
 * from a backup. Above the copy's place the copy stops and stays; with no answer nothing is removed and the mark stays.
 * The run's own read of the rules has one request's limit, so a sign-out that waits for the run waits no longer.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked.
 */
class EngineCountedWipeReadsRulesTest {
    private val crypto = createCryptoProvider()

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

    /** The run counted the copy under rules whose kept number is [kept]; the process ended before the copy was removed. */
    private fun Env.countedThenEnded(kept: Long?) {
        val (o, u) = account()
        KeptPolicies(state).record(o, forbidding(this, kept), instance.now)
        PolicyWipeMarks(state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
        app.close()
        server.down = false
        server.offlineCache = false
        server.seen.clear()
    }

    /** The server put back from a backup: its counter jumped above the copy's place and its number is served. */
    private fun Env.restored() {
        server.items.clear()
        server.rev += JUMP
        server.lastJumpRev = server.rev
    }

    /** A start over the same stores and server; the wipe's read is waited for. */
    private suspend fun Env.start(): Env {
        val e = RestoredStopRig.env(crypto, from = this)
        e.app.policyWipe.counting?.join()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertEquals(0, e.app.snapshot.containedFaults, "nothing failed at the start")
        return e
    }

    private fun Env.assertKeptAndUnsent(name: String, what: String) {
        val cache = assertNotNull(files.caches[name], "$what: the copy stays (deleted: ${files.deleted}, seen: ${server.seen})")
        assertFalse(name in files.deleted, "$what: nothing of it is deleted")
        assertEquals(1, cache.pending().size, "$what: Shop still waits in the copy")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing is sent: ${server.seen}")
        assertEquals(emptyList(), PolicyWipeMarks(state).notices().map { it.userId }, "$what: no notice of a removal")
    }

    private fun Env.assertStoppedAndKept(name: String, what: String) {
        assertKeptAndUnsent(name, what)
        assertNotNull(files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$what: the copy carries its stop")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: nothing is owed of it")
    }

    private fun Env.assertStillCounted(name: String, what: String) {
        assertKeptAndUnsent(name, what)
        assertNull(files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$what: not stopped")
        val (o, u) = account()
        assertNotNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "$what: the mark stays").count, "$what: still counted")
    }

    /** The wipe made as before, after the read: the copy is gone, its notice set, nothing sent at the start. */
    private fun Env.assertWipedAfterTheRead(name: String, what: String) {
        assertTrue(WireRoute.CLIENT_POLICY in server.seen, "$what: the rules were read: ${server.seen}")
        assertNull(files.caches[name], "$what: the copy is removed")
        assertTrue(name in files.deleted, what)
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: the mark ends")
        assertEquals(listOf(u), PolicyWipeMarks(state).notices().map { it.userId }, "$what: its notice is kept")
        assertNotNull(app.snapshot.policyWipe, "$what: and shown")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing is sent at a start: ${server.seen}")
    }

    /** The course of the fault: counted, ended before the wipe, the server put back, a start: the copy stops and stays. */
    @Test fun aCountedCopyWhoseServerWasPutBackStopsAtTheStartAndIsKept() = runBlocking<Unit> {
        for (atCursor in listOf(false, true)) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded(if (atCursor) first.cursor() else null)
            first.restored()
            val e = first.start()
            val what = "kept number ${if (atCursor) "at the cursor" else "none"}"
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$what: the start read the rules: ${e.server.seen}")
            e.assertStoppedAndKept(name, what)
        }
    }

    /** The twin: no restore; after the start's answer the wipe is made as before, with its notice. */
    @Test fun withNoRestoreTheCountedCopyIsWipedAtTheStartAsBefore() = runBlocking<Unit> {
        for (atCursor in listOf(false, true)) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded(if (atCursor) first.cursor() else null)
            first.start().assertWipedAfterTheRead(name, "kept number ${if (atCursor) "at the cursor" else "none"}")
        }
    }

    /**
     * No answer at the start: nothing is deleted and the mark stays. A later start, or a later opening, that gets an answer
     * wipes the copy, or stops it where the server was put back meanwhile.
     */
    @Test fun noAnswerAtTheStartDeletesNothingAndALaterAnswerDecides() = runBlocking<Unit> {
        for (restore in listOf(false, true)) for (later in listOf("start", "opening")) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded(first.cursor())
            first.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val e = first.start()
            val what = "restore $restore, then $later"
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$what: the read was made: ${e.server.seen}")
            e.assertStillCounted(name, "$what, no answer")

            if (restore) e.restored()
            e.server.override.remove(WireRoute.CLIENT_POLICY)
            e.server.seen.clear()
            val next = if (later == "start") {
                e.app.close()
                e.start()
            } else {
                e.unlock()
                e.app.policyWipe.running?.join()
                e.app.policyWipe.counting?.join()
                e
            }
            if (restore) {
                assertTrue(WireRoute.CLIENT_POLICY in next.server.seen, "$what: the rules were read: ${next.server.seen}")
                assertNotNull(next.files.caches[name], "$what: the copy stays (deleted: ${next.files.deleted})")
                assertFalse(name in next.files.deleted, "$what: nothing of it is deleted")
                assertNotNull(next.files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$what: it carries its stop")
                assertEquals(emptyList(), PolicyWipeMarks(next.state).marks().map { it.userId }, "$what: nothing is owed of it")
                assertEquals(emptyList(), PolicyWipeMarks(next.state).notices().map { it.userId }, "$what: no notice of a removal")
            } else {
                assertTrue(WireRoute.CLIENT_POLICY in next.server.seen, "$what: the rules were read: ${next.server.seen}")
                assertNull(next.files.caches[name], "$what: the copy is removed")
                assertTrue(name in next.files.deleted, what)
                assertEquals(1, PolicyWipeMarks(next.state).notices().size, "$what: its notice is kept")
            }
        }
    }

    /** A number the server's answer at the start lowers below the copy's place or leaves out: the wipe is made. */
    @Test fun aNumberLoweredOrLeftOutAtTheStartLetsTheWipeBeMade() = runBlocking<Unit> {
        for (served in listOf<(Long) -> Long?>({ null }, { 0L }, { it }, { it - 1 })) {
            val first = shopWaiting()
            val name = first.cacheName()
            val c = first.cursor()
            first.countedThenEnded(c)
            first.server.lastJumpRev = served(c)
            first.start().assertWipedAfterTheRead(name, "served ${served(c)}, cursor $c, kept at the cursor")
        }
    }

    /**
     * The run's read of the rules that is never answered: a sign-out that waits for the run ends within one request's
     * limit, and the run sent and removed nothing.
     */
    @Test fun aSignOutWaitingForTheRunsUnansweredReadEndsWithinTheRequestLimit() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.app.policyWipe.requestMs = 200
        KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.offlineCache = false
        e.server.seen.clear()
        e.server.during[WireRoute.CLIENT_POLICY] = { awaitCancellation() }
        e.app.policyWipe.startIfOwed()
        assertTrue(e.app.policyWipe.lock.held, "the run holds the lock while its read is out")
        val ended = withTimeout(10_000) { e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck())) }
        assertEquals(PlainResult.DONE, ended)
        e.app.policyWipe.running?.join()
        assertEquals(listOf(WireRoute.CLIENT_POLICY), e.server.seen.filter { it == WireRoute.CLIENT_POLICY || it == WireRoute.PUSH }, "the run read the rules once and sent nothing")
        assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "the run removed nothing: no notice of a removal")
        assertTrue(name in e.files.deleted, "the sign-out itself removed the copy")
    }
}
