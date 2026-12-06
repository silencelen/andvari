package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicy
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
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

/**
 * A removal that a server's rule owes, whose run reads the rules anew and finds the rule lifted: nothing is owed any more,
 * and the vault that was closed for the removal takes changes again in the same opening, with no lock and no line of a
 * removal; the copy at rest stays the copy in use. A run that ends still owing leaves the vault closed, as before.
 *
 * The bed, as in [EngineOwedRemovalQueuedTest]: a copy at rest with "Bank" synced and "Shop" waiting, locked, its removal
 * owed and not counted; then a start over the same stores whose engine scope runs on [Queue] (or unconfined).
 */
class EngineLiftedRuleOpensVaultTest {
    private val crypto = createCryptoProvider()

    /** One thread's queue of tasks: a launch waits its turn, after the code that launched it. */
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        private val guard = kotlinx.atomicfu.locks.SynchronizedObject()
        var ran = 0

        /** What was thrown into the engine's scope. */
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

    /**
     * The first read of the rules made while the run holds its lock (its own) waits for [held], then [atAnswer] runs
     * before it is answered; the server answers the rules [SPIN] times at most, then no more.
     */
    private fun Env.holdRunsRead(held: CompletableDeferred<Unit>, atAnswer: () -> Unit) {
        var first = true
        fun arm() {
            server.during[WireRoute.CLIENT_POLICY] = {
                if (first && app.policyWipe.lock.held) {
                    first = false
                    held.await()
                    atAnswer()
                }
                if (reads() >= SPIN) server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else arm()
            }
        }
        arm()
    }

    /** The bed, made unconfined, then started again over the same stores with its engine scope on [main]. */
    private suspend fun owedAtRest(q: Queue, main: CoroutineContext = q + q.handler): Env {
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

    private fun Env.owedNow(): Boolean = account().let { (o, u) -> PolicyWipeMarks(state).mark(o, u)?.let { it.count == null } == true }

    private fun Env.names(): List<String> = assertNotNull(app.content).state.items.map { it.name }.sorted()

    private fun Env.pendingAtRest(): Int = assertNotNull(files.caches[cacheName()], "the copy is at rest").pending().size

    private fun Env.marks(): String = app.vault.let { v ->
        "phase=${app.phase} wipeOwed=${v?.wipeOwed} halted=${v?.items?.halted} keptAtRest=${v?.keptAtRest} owed=${owedNow()} " +
            "line=${app.content?.state?.removingLine != null}"
    }

    /**
     * An opening over the owed removal; while the run's own read of the rules is out, the vault is closed for the removal
     * and a save ("Card") is refused under its line; then [atAnswer] sets the rules the read answers, and the queue runs.
     */
    private suspend fun Queue.openOverTheRun(e: Env, what: String, atAnswer: () -> Unit) {
        val held = CompletableDeferred<Unit>()
        e.holdRunsRead(held, atAnswer)
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "$what: the run's read is out: ${e.server.seen}")
        val v = assertNotNull(e.app.vault)
        println("LIFTED $what before: ${e.marks()}")
        assertTrue(v.wipeOwed && v.items.halted, "$what: the vault is closed for the removal")
        assertEquals(
            ActionResult.Failed(ContentCopy.COPY_BEING_REMOVED), assertNotNull(e.app.content).saveLogin(null, login("Card"), null),
            "$what: a change is refused under the removal's line",
        )
        held.complete(Unit)
        settle()
        settle()
        println("LIFTED $what after: ${e.marks()}")
        assertFalse(e.app.policyWipe.running?.isActive == true, "$what: no run is active")
    }

    /** The vault takes changes again: unlocked, nothing owed, no line of a removal, the copy at rest is the copy in use. */
    private fun Env.assertOpenAgain(name: String, what: String) {
        assertEquals(AppPhase.UNLOCKED, app.phase, "$what: the person is unlocked")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: nothing is owed")
        val v = assertNotNull(app.vault, "$what: a vault is open")
        assertFalse(v.closed, "$what: open")
        assertFalse(v.wipeOwed, "$what: not closed for a removal")
        assertFalse(v.items.halted, "$what: the item engine runs")
        assertTrue(v.keptAtRest, "$what: the copy at rest is the copy in use")
        assertNull(assertNotNull(app.content).state.removingLine, "$what: no line of a removal")
        assertFalse(name in files.deleted, "$what: nothing of the copy is deleted (deleted: ${files.deleted})")
        assertNotNull(files.caches[name], "$what: the copy stays at rest")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
    }

    /** A save in this opening is taken, kept at rest while the server does not answer, and reaches it at the next sync. */
    private suspend fun Queue.assertSaveTaken(e: Env, item: String, what: String) {
        settle()
        val atServer = e.server.items.size
        val waiting = e.pendingAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login(item), null), "$what: $item is taken")
        settle()
        assertEquals(waiting + 1, e.pendingAtRest(), "$what: $item waits in the copy at rest")
        assertTrue(item in e.names(), "$what: $item is listed: ${e.names()}")
        e.server.down = false
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly(), "$what: the sync")
        settle()
        assertEquals(atServer + waiting + 1, e.server.items.size, "$what: $item reached the server")
        assertEquals(0, e.pendingAtRest(), "$what: nothing waits")
    }

    // ---- 1. the course of the fault ----

    @Test fun aRuleLiftedAtTheRunsReadOpensTheVaultAgain() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        openOverTheRun(e, "queued") { e.server.offlineCache = true }
        e.assertOpenAgain(name, "queued")
        assertSaveTaken(e, "Mail", "queued")
    }

    @Test fun onTheUnconfinedDispatcherARuleLiftedAtTheRunsReadOpensTheVaultAgain() = queued {
        val e = owedAtRest(this, Dispatchers.Unconfined + handler)
        val name = e.cacheName()
        openOverTheRun(e, "unconfined") { e.server.offlineCache = true }
        e.assertOpenAgain(name, "unconfined")
        assertSaveTaken(e, "Mail", "unconfined")
    }

    // ---- 3. nothing lost or doubled ----

    @Test fun theOpeningAgainLosesAndDoublesNothing() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        assertEquals(1, e.pendingAtRest(), "Shop waits at rest before the opening")
        val rev = e.server.rev
        openOverTheRun(e, "kept") { e.server.offlineCache = true }
        e.assertOpenAgain(name, "kept")
        assertEquals(listOf("Bank", "Shop"), e.names(), "the list as it was; the refused Card is not in it")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        settle()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        settle()
        assertEquals(2, e.server.items.size, "Bank and Shop at the server, nothing else: Card is nowhere")
        assertEquals(1L, e.server.rev - rev, "Shop's change was taken once")
        assertEquals(0, e.pendingAtRest(), "nothing waits: Shop finished, Card never queued")
        assertEquals(listOf("Bank", "Shop"), e.names(), "the list after the syncs")
    }

    // ---- 4. lifted, then forbidden again ----

    @Test fun aRuleForbiddenAgainOwesTheRemovalAgainAndTheNextOpeningMakesIt() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        openOverTheRun(e, "again") { e.server.offlineCache = true }
        e.assertOpenAgain(name, "again")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        settle()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Mail"), null))
        settle()
        assertEquals(1, e.pendingAtRest(), "Mail waits at rest")
        e.app.lock()
        settle()
        e.server.down = false
        e.server.offlineCache = false
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        assertTrue(e.owedNow(), "forbidden again: the removal is owed and not counted")
        assertFalse(name in e.files.deleted, "locked: nothing is removed yet")
        val rev = e.server.rev
        e.server.seen.clear()
        e.open()
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "the run ended")
        assertEquals(1, e.server.seen.count { it == WireRoute.PUSH }, "the one try to send: ${e.server.seen}")
        assertEquals(1L, e.server.rev - rev, "Mail was taken once")
        assertEquals(3, e.server.items.size, "Mail reached the server")
        assertTrue(name in e.files.deleted, "the copy is removed")
        assertNull(e.files.caches[name], "nothing of it is at rest")
        val (o, u) = e.account()
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed any more")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the notice is shown")
        assertEquals(0, notice.notSent)
        assertEquals(0, notice.unsure)
        assertFalse(notice.cannotTell)
    }

    // ---- 5. a run that ends still owing ----

    @Test fun aRunThatEndsStillOwingLeavesTheVaultClosedForTheRemoval() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        // A jump that cannot be told: the copy's place cannot be read, the server serves a number; the pull is not answered.
        e.server.lastJumpRev = e.cursor()
        e.files.cursorUnreadable = true
        e.server.down = true
        e.open()
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "the run ended")
        println("LIFTED owing after: ${e.marks()}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase)
        assertTrue(e.owedNow(), "the removal stays owed")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.wipeOwed && v.items.halted, "the vault stays closed for the removal")
        assertEquals(
            ActionResult.Failed(ContentCopy.COPY_REMOVAL_UNCHECKED), assertNotNull(e.app.content).saveLogin(null, login("Card"), null),
            "a change is refused under the line of a removal not yet checked with the server",
        )
        e.files.cursorUnreadable = false
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
    }

    // ---- 6. where the vault is left as it is ----

    /** What the person and the server see of the vault closed for the removal, for a case to hold against. */
    private fun Env.seenNow(closed: EngineVault?): String = app.vault.let { v ->
        "same=${v === closed} closed=${v?.closed} stopped=${v?.items?.stoppedAtJump} markAtRest=${mark() != null} " +
            "deleted=${files.deleted} pending=${files.caches[cacheName()]?.pending()?.size} notice=${app.snapshot.policyWipe != null} " +
            "${marks()}"
    }

    @Test fun stillOwedACopyThatStopsAtTheRunsReadIsNotComposedAgain() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        var closed: EngineVault? = null
        openOverTheRun(e, "stops") {
            closed = e.app.vault
            e.server.lastJumpRev = e.cursor() + JUMP
        }
        println("LIFTED stops seen: ${e.seenNow(closed)} server=${e.server.seen}")
        // As with no call of the opening again at the run's end: the stop ends the owed removal and halts the same vault.
        assertEquals("phase=UNLOCKED wipeOwed=false halted=true keptAtRest=true owed=false line=false", e.marks())
        assertSame(closed, e.app.vault, "no composition: the vault is the one closed for the removal")
        assertFalse(WireRoute.SYNC in e.server.seen, "nothing was pulled: ${e.server.seen}")
        assertNotNull(e.mark(), "the copy stopped at rest")
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "the vault says the stop")
        assertFalse(e.owedNow(), "the stop ends what was owed")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing was sent: ${e.server.seen}")
    }

    @Test fun aStopThatCannotBeReadAfterTheRunsReadUnderTheRuleThrowsNothing() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        var closed: EngineVault? = null
        openOverTheRun(e, "unreadable in force") {
            closed = e.app.vault
            e.files.markUnreadable += name
        }
        println("LIFTED unreadable in force seen: ${e.seenNow(closed)} server=${e.server.seen}")
        // The removal goes on as before: Shop is sent, the copy's deletion is refused, the vault is held in memory beside it.
        assertEquals("phase=UNLOCKED wipeOwed=false halted=false keptAtRest=false owed=false line=false", e.marks())
        assertEquals(1, e.server.seen.count { it == WireRoute.PUSH }, "Shop was sent once: ${e.server.seen}")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the person is unlocked")
        assertNotNull(e.app.vault, "the person holds a vault")
        assertNotNull(e.app.content, "and its content")
        assertNotNull(e.files.caches[name], "the copy stays at rest")
        e.files.markUnreadable -= name
    }

    @Test fun aStopThatCannotBeReadAfterALiftAtTheRunsReadComposesNothing() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        var closed: EngineVault? = null
        openOverTheRun(e, "unreadable lifted") {
            closed = e.app.vault
            e.server.offlineCache = true
            e.files.markUnreadable += name
        }
        println("LIFTED unreadable lifted seen: ${e.seenNow(closed)} server=${e.server.seen}")
        assertEquals("phase=UNLOCKED wipeOwed=true halted=true keptAtRest=true owed=false line=true", e.marks())
        assertFalse(WireRoute.PUSH in e.server.seen || WireRoute.SYNC in e.server.seen, "nothing was sent or pulled: ${e.server.seen}")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the person is unlocked")
        assertSame(closed, e.app.vault, "no composition: the vault is the one closed for the removal")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.wipeOwed && v.items.halted && !v.closed, "the vault stays closed for the removal, and held")
        assertFalse(e.owedNow(), "the lift ends what was owed")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
        // The mark reads again: the app's next read of the rules opens the vault.
        e.files.markUnreadable -= name
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        e.assertOpenAgain(name, "read again")
        assertSaveTaken(e, "Mail", "read again")
    }

    @Test fun liftedAndStoppedAtTheRunsReadAtOnce() = queued {
        val e = owedAtRest(this)
        var closed: EngineVault? = null
        openOverTheRun(e, "lifted and stopped") {
            closed = e.app.vault
            e.server.offlineCache = true
            e.server.lastJumpRev = e.cursor() + JUMP
        }
        settle()
        println("LIFTED lifted and stopped seen: ${e.seenNow(closed)} server=${e.server.seen}")
        // The jump comes first: the copy stops in the same vault, nothing of it is sent or pulled, and a change is refused
        // under the stop's line.
        assertEquals("phase=UNLOCKED wipeOwed=false halted=true keptAtRest=true owed=false line=false", e.marks())
        assertSame(closed, e.app.vault, "no composition: the vault is the one closed for the removal")
        assertNotNull(e.mark(), "the copy stopped at rest")
        assertFalse(WireRoute.PUSH in e.server.seen || WireRoute.SYNC in e.server.seen, "nothing was sent or pulled: ${e.server.seen}")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
        assertEquals(ActionResult.Failed(ContentCopy.SERVER_STOPPED), assertNotNull(e.app.content).saveLogin(null, login("Card"), null))
    }

    // ---- 7. the other roads to a lift ----

    @Test fun aLiftReadByTheAppWithNoRunActiveOpensTheVaultAgain() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.server.lastJumpRev = e.cursor()
        e.files.cursorUnreadable = true
        e.server.down = true
        e.open()
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "the run ended")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.wipeOwed && v.items.halted, "the vault is closed for the removal")
        e.files.cursorUnreadable = false
        e.server.down = false
        e.server.offlineCache = true
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        println("LIFTED app's read after: ${e.marks()}")
        e.assertOpenAgain(name, "app's read")
        assertSaveTaken(e, "Mail", "app's read")
    }

    @Test fun aRunThatFindsNothingOwedAtItsStartOpensTheVaultAgain() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.open()
        var turns = 0
        while (e.app.policyWipe.running?.isActive != true && !e.app.policyWipe.lock.held) {
            if (++turns > SPIN) fail("no run was started: ${e.marks()}")
            yield()
        }
        println("LIFTED start: running=${e.app.policyWipe.running?.isActive} held=${e.app.policyWipe.lock.held} reads=${e.reads()} ${e.marks()}")
        assertFalse(e.app.policyWipe.lock.held, "the run has not begun")
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "the vault is closed for the removal")
        e.server.offlineCache = true
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        assertFalse(e.owedNow(), "the lift ends what was owed before the run begins")
        settle()
        settle()
        println("LIFTED start after: ${e.marks()}")
        assertFalse(e.app.policyWipe.running?.isActive == true, "no run is active")
        e.assertOpenAgain(name, "run's start")
        assertSaveTaken(e, "Mail", "run's start")
    }

    @Test fun oneLiftComposesTheVaultOnce() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        var first: Any? = null
        openOverTheRun(e, "once") {
            e.server.offlineCache = true
            e.server.during[WireRoute.SYNC] = { if (first == null) first = e.app.content }
        }
        settle()
        // A later read of the same lift by the app composes nothing either.
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        println("LIFTED once opened=${e.files.opened.count { it == name }} first=${first != null} same=${first === e.app.content}")
        assertNotNull(first, "the vault was composed again and synced")
        assertSame(first, e.app.content, "the content of the first composition is the one in use")
        e.assertOpenAgain(name, "once")
        assertSaveTaken(e, "Mail", "once")
    }

    @Test fun aLiftReadByTheAppWhileTheRunSendsComposesOnce() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val rev = e.server.rev
        val held = CompletableDeferred<Unit>()
        var out = false
        e.server.during[WireRoute.PUSH] = {
            out = true
            held.await()
        }
        e.open()
        settle()
        assertTrue(out && e.app.policyWipe.lock.held, "the run's send is out: ${e.server.seen}")
        e.server.offlineCache = true
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        val during = e.app.content
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "while the run sends, a lift read by the app composes nothing")
        held.complete(Unit)
        settle()
        settle()
        println("LIFTED sends opened=${e.files.opened.count { it == name }} rev=${e.server.rev - rev} same=${during === e.app.content} ${e.marks()}")
        assertFalse(e.app.policyWipe.running?.isActive == true, "no run is active")
        e.assertOpenAgain(name, "sends")
        assertSaveTaken(e, "Mail", "sends")
    }

    // ---- 8. a jump that cannot be told, on both roads ----

    private suspend fun Env.fetch() {
        app.policies.fetch(app.clientFor(account().first), instance.now)
    }

    /** A run that ended with the removal still owed (no answer to its read): the vault is closed for it, as before. */
    private suspend fun Queue.closedAfterTheRun(e: Env, what: String): EngineVault {
        // As in the case above that ends owing: the copy's place cannot be read, the pull is not answered.
        e.server.lastJumpRev = e.cursor()
        e.files.cursorUnreadable = true
        e.server.down = true
        e.open()
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "$what: the run ended")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.wipeOwed && v.items.halted, "$what: closed for the removal: ${e.marks()}")
        assertTrue(e.owedNow(), "$what: the removal stays owed")
        return v
    }

    @Test fun aLiftAtTheRunsReadWithAJumpThatCannotBeToldLeavesTheVaultAndSendsNothing() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val held = CompletableDeferred<Unit>()
        var closed: EngineVault? = null
        e.holdRunsRead(held) {
            closed = e.app.vault
            e.server.offlineCache = true
            e.server.lastJumpRev = e.cursor() + JUMP
            e.files.cursorUnreadable = true
        }
        e.open()
        settle()
        held.complete(Unit)
        settle()
        settle()
        assertSame(closed, e.app.vault, "no composition: the vault is the one closed for the removal")
        assertEquals(AppPhase.UNLOCKED, e.app.phase)
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "left as it is: ${e.marks()}")
        assertFalse(WireRoute.PUSH in e.server.seen || WireRoute.SYNC in e.server.seen, "nothing sent or pulled: ${e.server.seen}")
        assertNull(e.mark(), "no stop marked")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
        // Told later, the jump stops the copy and nothing of it is sent.
        e.files.cursorUnreadable = false
        e.fetch()
        settle()
        assertNotNull(e.mark(), "told later: the copy stopped")
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing sent: ${e.server.seen}")
    }

    @Test fun aRecordedLiftWithAJumpThatCannotBeToldLeavesTheVaultAndSendsNothing() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.server.lastJumpRev = e.cursor()
        e.files.cursorUnreadable = true
        val closed = closedAfterTheRun(e, "recorded")
        e.server.down = false
        e.server.offlineCache = true
        e.server.lastJumpRev = e.cursor() + JUMP
        e.server.seen.clear()
        e.fetch()
        settle()
        assertSame(closed, e.app.vault, "no composition: the vault is the one closed for the removal")
        assertTrue(closed.wipeOwed, "left as it is: ${e.marks()}")
        assertFalse(e.owedNow(), "the lift ends what was owed")
        assertFalse(WireRoute.PUSH in e.server.seen || WireRoute.SYNC in e.server.seen, "nothing sent or pulled: ${e.server.seen}")
        assertNull(e.mark(), "no stop marked")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        e.files.cursorUnreadable = false
        e.fetch()
        settle()
        assertNotNull(e.mark(), "told later: the copy stopped")
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing sent: ${e.server.seen}")
    }

    // ---- 9. what the opening again asks of the vault ----

    @Test fun aLiftRecordedForAnotherServerLeavesTheVaultClosed() = queued {
        val e = owedAtRest(this)
        val closed = closedAfterTheRun(e, "another server")
        val opened = e.files.opened.size
        e.app.policyWipe.recorded("https://other.example", KeptPolicy(300, 30, true, 0L, 0L, 0L), true)
        settle()
        assertSame(closed, e.app.vault, "no composition")
        assertTrue(closed.wipeOwed && closed.items.halted, "still closed for the removal: ${e.marks()}")
        assertTrue(e.owedNow(), "this server's removal stays owed")
        assertEquals(opened, e.files.opened.size, "the copy was not opened again")
    }

    @Test fun aVaultOverACopyThatCouldNotBeOpenedIsNotComposedAgainAtALift() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.files.openFails = true
        val closed = closedAfterTheRun(e, "not at rest")
        assertFalse(closed.keptAtRest, "the vault is in memory: its copy could not be opened")
        e.files.openFails = false
        e.files.cursorUnreadable = false
        e.server.down = false
        e.server.offlineCache = true
        e.fetch()
        settle()
        assertSame(closed, e.app.vault, "no composition")
        assertTrue(closed.wipeOwed && closed.items.halted, "left as it is: ${e.marks()}")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(1, e.pendingAtRest(), "Shop still waits")
    }

    @Test fun aLiftRecordedWhereNothingIsOwedComposesNothing() = queued {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first, main = this + handler)
        settle()
        e.open()
        settle()
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && !v.wipeOwed && !v.items.halted, "an ordinary open vault over its copy at rest: ${e.marks()}")
        val opened = e.files.opened.size
        e.app.policyWipe.recorded(e.account().first, KeptPolicy(300, 30, true, 0L, 0L, 0L), true)
        settle()
        assertSame(v, e.app.vault, "no composition")
        assertEquals(opened, e.files.opened.size, "the copy was not opened again")
        assertFalse(v.closed, "the vault is open")
    }

    // ---- 10. a sign-out during the run's read ----

    @Test fun aConfirmedSignOutDuringTheRunsReadThenALiftEndsAsASignOut() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val origin = e.account().first
        val held = CompletableDeferred<Unit>()
        e.holdRunsRead(held) {}
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out")
        var out: Any? = null
        val check = assertNotNull(e.app.signOutCheck())
        CoroutineScope(this).launch { out = e.app.signOutConfirmed(check) }
        settle()
        e.server.offlineCache = true
        held.complete(Unit)
        settle()
        settle()
        settle()
        println("LIFTED signOut after: result=$out phase=${e.app.phase}")
        assertNotNull(out, "the sign-out ended")
        assertNull(e.app.vault, "no vault")
        assertTrue(e.app.phase != AppPhase.UNLOCKED, "not unlocked: ${e.app.phase}")
        assertNull(e.app.keeper.session, "the session is gone")
        assertTrue(name in e.files.deleted, "the copy is removed with the sign-out")
        e.app.policyWipe.recorded(origin, KeptPolicy(300, 30, true, 0L, 0L, 0L), true)
        settle()
        assertNull(e.app.vault, "not opened again afterwards")
        assertTrue(e.app.phase != AppPhase.UNLOCKED, "still not unlocked")
    }

    // ---- 11. the lift that only the run's own check meets ----

    @Test fun aRunThatBeginsAfterTheLiftWasRecordedOpensTheVault() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val release = CompletableDeferred<Unit>()
        var holding = false
        CoroutineScope(this).launch { e.app.policyWipe.lock.hold { holding = true; release.await() } }
        settle()
        assertTrue(holding && e.app.policyWipe.lock.held, "another wipe holds the lock")
        e.open()
        settle()
        assertTrue(e.app.policyWipe.running?.isActive == true, "the run waits for the lock")
        e.server.offlineCache = true
        e.fetch()
        settle()
        assertTrue(e.app.policyWipe.running?.isActive == true, "the run still waits")
        assertFalse(e.owedNow(), "the lift ends what was owed")
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "no run active: the recorded lift left the vault to the run")
        release.complete(Unit)
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "the run ended")
        e.assertOpenAgain(name, "run begins late")
        assertSaveTaken(e, "Mail", "run begins late")
    }

    @Test fun aRunWhoseReadGetsNoAnswerAfterTheAppLiftedTheRuleOpensTheVault() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        val held = CompletableDeferred<Unit>()
        e.holdRunsRead(held) { e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out")
        e.server.offlineCache = true
        e.fetch()
        settle()
        assertFalse(e.owedNow(), "the lift ends what was owed")
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "a run is active: the recorded lift left the vault to it")
        held.complete(Unit)
        settle()
        settle()
        assertFalse(e.app.policyWipe.running?.isActive == true, "the run ended")
        e.assertOpenAgain(name, "no answer")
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
