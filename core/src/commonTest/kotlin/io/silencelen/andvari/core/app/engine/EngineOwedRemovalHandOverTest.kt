package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

/**
 * A removal that a server's rule owes, whose run is out reading the rules while the person locks and opens again. The
 * run that returns because another opening holds the account hands the removal on: once it has ended, one run starts for
 * the opening that holds the account now, and what that run finds decides. A run that ends still owing for any other
 * reason hands nothing on, so the rules are never read without an end.
 *
 * The bed, as in [EngineOwedRemovalQueuedTest]: a copy at rest with "Bank" synced and "Shop" waiting, locked, its removal
 * owed and not counted; then a start over the same stores whose engine scope runs on [Queue] (or unconfined).
 */
class EngineOwedRemovalHandOverTest {
    private val crypto = createCryptoProvider()

    /** One thread's queue of tasks: a launch waits its turn, after the code that launched it. */
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        private val guard = kotlinx.atomicfu.locks.SynchronizedObject()
        var ran = 0

        /** What was thrown into the engine's scope, when the case gives the scope [handler]. */
        val faults = ArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, t -> faults += t }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            kotlinx.atomicfu.locks.synchronized(guard) { tasks.addLast(block) }
        }

        fun next(): Runnable? = kotlinx.atomicfu.locks.synchronized(guard) { tasks.removeFirstOrNull() }

        val size: Int get() = kotlinx.atomicfu.locks.synchronized(guard) { tasks.size }

        /** The case's own coroutine lets every task queued before it run, until nothing else is left. */
        suspend fun settle() {
            var turns = 0
            while (size > 0) {
                if (++turns > TASKS) fail("the queue never ran empty")
                yield()
            }
        }
    }

    /**
     * [body] as a task of a new [Queue], the queue run until nothing is left; a case that waits outside it fails, and so
     * does one that runs past [LIMIT_S] seconds or throws into the engine's scope.
     */
    private fun queued(body: suspend Queue.() -> Unit) {
        val q = Queue()
        val started = TimeSource.Monotonic.markNow()
        var failure: Throwable? = null
        var done = false
        CoroutineScope(q).launch {
            try {
                q.body()
                done = true
            } catch (t: Throwable) {
                failure = t
            }
        }
        while (true) {
            val task = q.next() ?: break
            if (++q.ran > TASKS) fail("more than $TASKS tasks: the queue does not run empty")
            if (started.elapsedNow().inWholeSeconds > LIMIT_S) fail("the case ran past $LIMIT_S s")
            task.run()
        }
        failure?.let { throw it }
        assertTrue(done, "the case ended (it waited on nothing outside the queue)")
        assertTrue(q.faults.isEmpty(), "nothing was thrown into the engine's scope: ${q.faults}")
    }

    /** The server's reads of the rules so far. */
    private fun Env.reads(): Int = server.seen.count { it == WireRoute.CLIENT_POLICY }

    /** The runs that read the rules so far: a run reads them once, holding its lock, so each such read is one run. */
    private class Runs {
        var count = 0
    }

    /**
     * From now on the server answers the rules [SPIN] times at most, then no more, so that a case that reads them without
     * an end stops and fails on its count. [atRun] runs at each read made while a run holds its lock, with that read's
     * number among such reads (0 for the first); [runs] counts those reads.
     */
    private fun Env.boundReads(runs: Runs? = null, atRun: suspend (Int) -> Unit = {}) {
        var n = 0
        fun arm() {
            server.during[WireRoute.CLIENT_POLICY] = {
                if (app.policyWipe.lock.held) {
                    runs?.let { it.count++ }
                    atRun(n++)
                }
                if (reads() >= SPIN) server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else arm()
            }
        }
        arm()
    }

    /** The bed, made unconfined, then started again over the same stores with its engine scope on [main]. */
    private suspend fun owedAtRest(q: Queue, main: CoroutineContext = q): Env {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(first.app.content).saveLogin(null, login("Shop"), null))
        first.app.lock()
        first.server.down = false
        val (o, u) = first.account()
        first.server.offlineCache = false
        first.app.policies.fetch(first.app.clientFor(o), first.instance.now)
        assertNull(assertNotNull(PolicyWipeMarks(first.state).mark(o, u), "the rule owes the removal").count, "not counted yet")
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first, main = main)
        q.settle()
        e.server.seen.clear()
        e.files.deleted.clear()
        return e
    }

    private suspend fun Env.open() = assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), STRONG))

    private fun Env.noRun(what: String) = assertFalse(app.policyWipe.running?.isActive == true, "$what: no run is active")

    private fun Env.owedNow(): Boolean = account().let { (o, u) -> PolicyWipeMarks(state).mark(o, u)?.let { it.count == null } == true }

    /**
     * The course of the fault: the run of the first opening reads the rules, the read held; the person locks and opens
     * again; then the read is answered. [beforeAnswer] runs after the second opening, before the answer.
     */
    private suspend fun Queue.secondOpeningOverTheRun(e: Env, runs: Runs, atRun: suspend (Int) -> Unit = {}, beforeAnswer: () -> Unit = {}) {
        val held = CompletableDeferred<Unit>()
        e.boundReads(runs) { n ->
            if (n == 0) held.await()
            atRun(n)
        }
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out: ${e.server.seen}")
        e.app.lock()
        val second = CoroutineScope(this).launch { e.open() }
        settle()
        beforeAnswer()
        held.complete(Unit)
        settle()
        assertTrue(second.isCompleted, "the other opening went through")
    }

    /** The queue run again: the server sees no more reads of the rules, and no run is active; the count is returned. */
    private suspend fun Queue.stillAt(e: Env, what: String): Int {
        settle()
        val r = e.reads()
        settle()
        settle()
        assertEquals(r, e.reads(), "$what: the count does not grow when the queue runs again: ${e.server.seen}")
        assertTrue(r < SPIN, "$what: bounded below $SPIN ($r)")
        e.noRun(what)
        return r
    }

    /** Removed in the opening that holds the account: Shop sent, the copy gone, nothing owed, the notice shown. */
    private fun Env.assertRemovedInThisOpening(name: String, what: String) {
        assertTrue(WireRoute.PUSH in server.seen, "$what: the one try to send was made: ${server.seen}")
        assertEquals(2, server.items.size, "$what: Shop reached the server")
        assertTrue(name in files.deleted, "$what: the copy is removed")
        assertNull(files.caches[name], "$what: nothing of it is at rest")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: nothing is owed any more")
        val notice = assertNotNull(app.snapshot.policyWipe, "$what: the notice is shown")
        assertEquals(0, notice.notSent, "$what: notSent")
        assertEquals(0, notice.unsure, "$what: unsure")
        assertFalse(notice.cannotTell, "$what: cannotTell")
        assertFalse(app.phase == AppPhase.UNLOCKED && app.vault?.wipeOwed == true, "$what: the person is not left over a vault halted for a removal")
    }

    /** Left at rest: Shop still waits, nothing sent or deleted. */
    private fun Env.assertCopyStays(name: String, what: String) {
        assertFalse(name in files.deleted, "$what: nothing of the copy is deleted (deleted: ${files.deleted})")
        assertEquals(1, assertNotNull(files.caches[name], "$what: the copy stays at rest").pending().size, "$what: Shop still waits")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing is sent: ${server.seen}")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
    }

    // ---- 1. the course of the fault ----

    @Test fun aSecondOpeningOverTheRunTakesUpTheRemoval() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        secondOpeningOverTheRun(e, runs)
        val r = stillAt(e, "the second opening")
        println("HANDOVER course runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the person is in the second opening")
        e.assertRemovedInThisOpening(name, "the second opening")
        assertEquals(2, runs.count, "the first opening's run, then the one handed on")
    }

    // ---- 2. no circle ----

    @Test fun threeOpeningsInARowEachOverARunReadABoundedNumberOfTimes() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        val gates = List(3) { CompletableDeferred<Unit>() }
        e.boundReads(runs) { n -> if (n < gates.size) gates[n].await() }
        e.open()
        settle()
        val openings = ArrayList<kotlinx.coroutines.Job>()
        for (i in 0 until 3) {
            assertTrue(e.app.policyWipe.lock.held, "opening $i: a run's read is out: ${e.server.seen}")
            e.app.lock()
            openings += CoroutineScope(this).launch { e.open() }
            settle()
            gates[i].complete(Unit)
            settle()
            assertTrue(openings[i].isCompleted, "opening ${i + 1} went through")
        }
        val r = stillAt(e, "three openings")
        println("HANDOVER circle runs=${runs.count} reads=$r")
        assertEquals(4, runs.count, "one run per opening, no more: the first, then one handed on per new opening")
        stillAt(e, "three openings, the queue run again")
        assertEquals(4, runs.count, "no run starts when the queue runs again")
        e.assertRemovedInThisOpening(name, "the last opening")
    }

    @Test fun aLockWithNoNewOpeningHandsNothingOn() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        val held = CompletableDeferred<Unit>()
        e.boundReads(runs) { n -> if (n == 0) held.await() }
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out")
        e.app.lock()
        settle()
        held.complete(Unit)
        val r = stillAt(e, "locked")
        println("HANDOVER locked runs=${runs.count} reads=$r")
        assertEquals(1, runs.count, "no run while locked")
        assertEquals(AppPhase.LOCKED, e.app.phase, "still locked")
        e.assertCopyStays(name, "locked")
        assertTrue(e.owedNow(), "locked: the removal stays owed for the next opening")
    }

    // ---- 4. what the handed-over run finds decides ----

    @Test fun aCopyStoppedAfterARestoreFoundByTheHandedOverRunStaysAndStops() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        // The handed-over run's read answers a jump far above the copy's place: the server was put back from a backup.
        secondOpeningOverTheRun(e, runs, atRun = { n ->
            if (n == 1) {
                e.server.rev += JUMP
                e.server.lastJumpRev = e.server.rev
            }
        })
        val r = stillAt(e, "stopped")
        println("HANDOVER stopped runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(2, runs.count, "the first run, then the one handed on")
        assertFalse(e.owedNow(), "stopped: nothing is owed")
        e.assertCopyStays(name, "stopped")
        val v = e.app.vault
        assertTrue(e.mark() != null || v?.items?.stoppedAtJump == true, "the copy is stopped")
    }

    @Test fun aLiftedRuleFoundByTheHandedOverRunEndsTheRemoval() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        secondOpeningOverTheRun(e, runs, atRun = { n -> if (n == 1) e.server.offlineCache = true })
        val r = stillAt(e, "lifted")
        println("HANDOVER lifted runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(2, runs.count, "the first run, then the one handed on")
        val (o, u) = e.account()
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "lifted: nothing is owed")
        // The person is unlocked over the copy at rest, which takes a change again in this opening.
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "lifted: the person is unlocked")
        val v = assertNotNull(e.app.vault, "lifted: a vault is open")
        assertFalse(v.wipeOwed || v.items.halted, "lifted: the vault is not closed for a removal")
        assertTrue(v.keptAtRest, "lifted: the copy at rest is the copy in use")
        assertFalse(name in e.files.deleted, "lifted: nothing of the copy is deleted (deleted: ${e.files.deleted})")
        assertNotNull(e.files.caches[name], "lifted: the copy stays at rest")
        assertNull(e.app.snapshot.policyWipe, "lifted: no notice of a removal")
        val c = assertNotNull(e.app.content)
        assertNull(c.state.removingLine, "lifted: no line of a removal")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null), "lifted: the vault takes a change")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "lifted: the sync")
        settle()
        assertEquals(3, e.server.items.size, "lifted: Bank, Shop and Mail at the server")
    }

    @Test fun aStopThatCannotBeReadAtTheSecondOpeningLeavesAnOrdinaryOpening() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val runs = Runs()
        val held = CompletableDeferred<Unit>()
        e.boundReads(runs) { n -> if (n == 0) held.await() }
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out")
        e.app.lock()
        settle()
        e.files.unreadable += name
        val second = CoroutineScope(this).launch { e.open() }
        settle()
        held.complete(Unit)
        val r = stillAt(e, "stop unreadable")
        assertTrue(second.isCompleted, "the other opening went through")
        val v = assertNotNull(e.app.vault, "a vault is open")
        println("HANDOVER unreadable runs=${runs.count} reads=$r keptAtRest=${v.keptAtRest} wipeOwed=${v.wipeOwed} halted=${v.items.halted}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "unlocked")
        assertFalse(v.keptAtRest, "the opening is in memory, beside the copy")
        assertFalse(v.wipeOwed, "the opening waits for no removal")
        assertFalse(v.items.halted, "changes are taken")
        e.files.unreadable -= name
        e.assertCopyStays(name, "stop unreadable")
        assertTrue(e.owedNow(), "stop unreadable: the removal stays owed")
    }

    // ---- 5. the unconfined dispatcher ----

    @Test fun onTheUnconfinedDispatcherASecondOpeningOverTheRunTakesUpTheRemoval() = queued {
        val e = owedAtRest(this, Dispatchers.Unconfined)
        val name = e.cacheName()
        val runs = Runs()
        secondOpeningOverTheRun(e, runs)
        val r = stillAt(e, "unconfined")
        println("HANDOVER unconfined runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the person is in the second opening")
        e.assertRemovedInThisOpening(name, "unconfined")
        assertEquals(2, runs.count, "the first opening's run, then the one handed on")
    }

    // ---- 6. a run that starts with no opening ----

    /**
     * The first opening's run is launched, and the person locks before it has started: it starts with no opening, and its
     * read of the rules goes out, held. The person opens again; [beforeAnswer] runs; then the read is answered.
     */
    private suspend fun Queue.lockedStartThenSecondOpening(
        e: Env,
        runs: Runs,
        atRun: suspend (Int) -> Unit = {},
        beforeAnswer: suspend () -> Unit = {},
    ) {
        val held = CompletableDeferred<Unit>()
        e.boundReads(runs) { n ->
            if (n == 0) held.await()
            atRun(n)
        }
        e.open()
        // No settle: the run is launched and has not started when the person locks.
        e.app.lock()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run started while locked, its read is out: ${e.server.seen}")
        assertEquals(AppPhase.LOCKED, e.app.phase, "locked when the run started")
        val second = CoroutineScope(this).launch { e.open() }
        settle()
        beforeAnswer()
        held.complete(Unit)
        settle()
        assertTrue(second.isCompleted, "the other opening went through")
    }

    @Test fun aRunThatStartsWhileLockedAndIsOvertakenByAnOpeningHandsTheRemovalToIt() = queued {
        val e = owedAtRest(this, this + handler)
        val name = e.cacheName()
        val runs = Runs()
        lockedStartThenSecondOpening(e, runs)
        val r = stillAt(e, "locked start")
        println("HANDOVER locked-start runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the person is in the second opening")
        e.assertRemovedInThisOpening(name, "locked start")
        assertEquals(2, runs.count, "the run that started locked, then the one handed on")
    }

    @Test fun aRunThatStartsWhileLockedThenAThirdOpeningOverTheHandedOverRun() = queued {
        val e = owedAtRest(this, this + handler)
        val name = e.cacheName()
        val runs = Runs()
        val gate = CompletableDeferred<Unit>()
        lockedStartThenSecondOpening(e, runs, atRun = { n -> if (n == 1) gate.await() })
        assertTrue(e.app.policyWipe.lock.held, "the handed-over run's read is out: ${e.server.seen}")
        e.app.lock()
        val third = CoroutineScope(this).launch { e.open() }
        settle()
        gate.complete(Unit)
        val r = stillAt(e, "third opening")
        assertTrue(third.isCompleted, "the third opening went through")
        println("HANDOVER locked-start third runs=${runs.count} reads=$r phase=${e.app.phase} wipeOwed=${e.app.vault?.wipeOwed}")
        assertEquals(3, runs.count, "one run per opening: the one that started locked, then one handed on per new opening")
        stillAt(e, "third opening, the queue run again")
        assertEquals(3, runs.count, "no run starts when the queue runs again")
        e.assertRemovedInThisOpening(name, "third opening")
    }

    @Test fun aRunThatStartsWhileLockedThenALockAgainBeforeTheAnswerHandsNothingOn() = queued {
        val e = owedAtRest(this, this + handler)
        val name = e.cacheName()
        val runs = Runs()
        lockedStartThenSecondOpening(e, runs, beforeAnswer = { e.app.lock(); settle() })
        val r = stillAt(e, "locked again")
        println("HANDOVER locked-start locked-again runs=${runs.count} reads=$r phase=${e.app.phase}")
        assertEquals(AppPhase.LOCKED, e.app.phase, "still locked")
        assertEquals(1, runs.count, "nothing handed on while locked")
        e.assertCopyStays(name, "locked again")
        assertTrue(e.owedNow(), "locked again: the removal stays owed")
        e.open()
        stillAt(e, "opened after")
        assertEquals(2, runs.count, "one run for the next opening")
        e.assertRemovedInThisOpening(name, "opened after")
    }

    @Test fun aRunThatStartsWhileLockedAndStaysLockedRemovesNothingUntilTheNextOpening() = queued {
        val e = owedAtRest(this, this + handler)
        val name = e.cacheName()
        val runs = Runs()
        val held = CompletableDeferred<Unit>()
        e.boundReads(runs) { n -> if (n == 0) held.await() }
        e.open()
        // No settle: the run is launched and has not started when the person locks.
        e.app.lock()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run started while locked, its read is out: ${e.server.seen}")
        assertFalse(assertNotNull(e.app.keeper.session).endedByServer, "a session its server did not end")
        held.complete(Unit)
        val r = stillAt(e, "stays locked")
        println("HANDOVER locked-start stays-locked runs=${runs.count} reads=$r phase=${e.app.phase} deleted=${e.files.deleted}")
        assertEquals(AppPhase.LOCKED, e.app.phase, "still locked")
        assertEquals(1, runs.count, "no other run while locked")
        e.assertCopyStays(name, "stays locked")
        assertTrue(e.owedNow(), "stays locked: the removal stays owed")
        e.open()
        stillAt(e, "opened after")
        assertEquals(2, runs.count, "one run for the next opening")
        e.assertRemovedInThisOpening(name, "opened after")
    }

    @Test fun aRunHandedOnFromALockedStartThatCannotTellItsPlaceHandsNothingMore() = queued {
        val e = owedAtRest(this, this + handler)
        val name = e.cacheName()
        val runs = Runs()
        // The handed-over run's read answers a jump of the server, and the copy's place cannot be read to hold it against:
        // the run cannot tell whether the copy stops, and returns still owing.
        lockedStartThenSecondOpening(e, runs, atRun = { n ->
            if (n == 1) {
                e.server.lastJumpRev = 1
                e.files.cursorUnreadable = true
            }
        })
        val r = stillAt(e, "place unreadable")
        println("HANDOVER locked-start place-unreadable runs=${runs.count} reads=$r phase=${e.app.phase} seen=${e.server.seen}")
        e.files.cursorUnreadable = false
        assertEquals(2, runs.count, "the run that started locked, then the one handed on, and no other")
        assertFalse(name in e.files.deleted, "place unreadable: the copy is not removed")
        assertFalse(WireRoute.PUSH in e.server.seen, "place unreadable: nothing is sent: ${e.server.seen}")
        assertTrue(e.owedNow(), "place unreadable: the removal stays owed")
    }

    @Test fun aRunThatStartsWhileLockedThenASignOutBeforeTheAnswerStartsNoRunForTheGoneAccount() = queued {
        val e = owedAtRest(this, this + handler)
        val runs = Runs()
        var signOut: kotlinx.coroutines.Job? = null
        lockedStartThenSecondOpening(e, runs, beforeAnswer = {
            val check = assertNotNull(e.app.signOutCheck(), "a sign-out can be checked")
            signOut = CoroutineScope(this).launch { e.app.signOutConfirmed(check) }
            settle()
            assertFalse(assertNotNull(signOut).isCompleted, "the sign-out waits for the run")
        })
        settle()
        assertTrue(assertNotNull(signOut).isCompleted, "the sign-out ended")
        val seenAtEnd = e.server.seen.size
        val r = stillAt(e, "signed out")
        println("HANDOVER locked-start sign-out runs=${runs.count} reads=$r phase=${e.app.phase} seen=${e.server.seen}")
        assertEquals(AppPhase.ENTRY, e.app.phase, "signed out")
        assertNull(e.app.keeper.session, "no session")
        assertNull(e.app.vault, "no vault")
        assertEquals(1, runs.count, "the run that started locked only; nothing after the sign-out")
        assertEquals(seenAtEnd, e.server.seen.size, "nothing was sent after the sign-out")
        assertNull(e.app.snapshot.policyWipe, "no notice of a removal for an account that is gone")
    }

    private companion object {
        /** The reads of the rules after which the server stops answering them. */
        const val SPIN = 20

        /** The tasks after which a case fails: the queue never ran empty. */
        const val TASKS = 50_000

        /** The seconds after which a case fails. */
        const val LIMIT_S = 120L
    }
}
