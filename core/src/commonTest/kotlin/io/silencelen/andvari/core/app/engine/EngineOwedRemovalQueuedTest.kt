package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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

/**
 * A removal that a server's rule owes, on an engine whose scope queues what it launches (as the apps' main threads do)
 * rather than running it inside its caller. A run that ends with the removal still owed has recorded the rules by its own
 * read; that record starts no run, so the device does not read the rules again and again for as long as the state lasts.
 * The removal is tried again at the next start, the next opening, or the next record of the rules from elsewhere; a lifted
 * rule ends it as before.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked, its removal owed and not counted; then a start
 * over the same stores whose engine scope runs on [Queue].
 */
class EngineOwedRemovalQueuedTest {
    private val crypto = createCryptoProvider()

    /** One thread's queue of tasks: a launch waits its turn, after the code that launched it. */
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        private val guard = kotlinx.atomicfu.locks.SynchronizedObject()
        var ran = 0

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

    /** [body] as a task of a new [Queue], the queue run until nothing is left; a case that waits outside it fails. */
    private fun queued(body: suspend Queue.() -> Unit) {
        val q = Queue()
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
            task.run()
        }
        failure?.let { throw it }
        assertTrue(done, "the case ended (it waited on nothing outside the queue)")
    }

    /** The server's reads of the rules so far. */
    private fun Env.reads(): Int = server.seen.count { it == WireRoute.CLIENT_POLICY }

    /**
     * From now on the server answers the rules [SPIN] times at most, then no more, so that a case that reads them without
     * an end stops and fails on its count; [atRun] runs at the first read made while the run holds its lock (its own).
     */
    private fun Env.boundReads(atRun: suspend () -> Unit = {}) {
        var first = true
        fun arm() {
            server.during[WireRoute.CLIENT_POLICY] = {
                if (first && app.policyWipe.lock.held) {
                    first = false
                    atRun()
                }
                if (reads() >= SPIN) server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else arm()
            }
        }
        arm()
    }

    /** The bed, made unconfined, then started again over the same stores with its engine scope on [q]. */
    private suspend fun owedAtRest(q: Queue): Env {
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
        val e = RestoredStopRig.env(crypto, from = first, main = q)
        q.settle()
        e.server.seen.clear()
        e.files.deleted.clear()
        return e
    }

    private suspend fun Env.open() = assertEquals(io.silencelen.andvari.core.app.VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), STRONG))

    private fun Env.noRun(what: String) = assertFalse(app.policyWipe.running?.isActive == true, "$what: no run is active")

    /** Left as it is: at rest with Shop waiting, nothing sent or deleted, the removal still owed and not counted. */
    private fun Env.assertLeftAndOwed(name: String, what: String) {
        assertFalse(name in files.deleted, "$what: nothing of the copy is deleted (deleted: ${files.deleted})")
        assertEquals(1, assertNotNull(files.caches[name], "$what: the copy stays at rest").pending().size, "$what: Shop still waits")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing is sent: ${server.seen}")
        val (o, u) = account()
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "$what: the removal stays owed").count, "$what: not counted")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
    }

    /** A jump that cannot be told: the copy's place cannot be read, the server serves a number; the pull is not answered. */
    private fun Env.jumpCannotBeTold() {
        server.lastJumpRev = cursor()
        files.cursorUnreadable = true
        server.down = true
    }

    /** The queue run again: the server sees no more reads of the rules, and no run starts. */
    private suspend fun Queue.stillAt(e: Env, reads: Int, what: String) {
        settle()
        settle()
        assertEquals(reads, e.reads(), "$what: the count does not grow when the queue runs again: ${e.server.seen}")
        e.noRun(what)
    }

    // ---- 1. the course of the fault ----

    @Test fun aJumpThatCannotBeToldReadsTheRulesABoundedNumberOfTimes() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.jumpCannotBeTold()
        e.boundReads()
        e.open()
        settle()
        // The opening's own reads of the rules and the run's: none of them starts another run once the run has ended.
        assertEquals(4, e.reads(), "the opening's reads and the run's: ${e.server.seen}")
        stillAt(e, 4, "cannot tell")
        e.assertLeftAndOwed(name, "cannot tell")
    }

    // ---- 2. the other two ends ----

    @Test fun anotherOpeningHoldingTheAccountReadsTheRulesABoundedNumberOfTimes() = queued {
        val e = owedAtRest(this)
        e.server.down = true
        val held = CompletableDeferred<Unit>()
        e.boundReads { held.await() }
        e.open()
        settle()
        assertTrue(e.app.policyWipe.lock.held, "the run's read is out: ${e.server.seen}")
        e.app.lock()
        val second = CoroutineScope(this).launch { e.open() }
        settle()
        val opened = e.reads()
        held.complete(Unit)
        settle()
        assertTrue(second.isCompleted, "the other opening went through")
        // The two openings' own reads and the run's; after its answer the opening that took the account gets one run
        // of its own, which reads the rules once more, and nothing follows that.
        assertEquals(5, opened, "the reads before the answer: ${e.server.seen}")
        assertEquals(opened + 1, e.reads(), "one read by the run that took the removal up: ${e.server.seen}")
        stillAt(e, 6, "another opening")
    }

    @Test fun aStopThatCannotBeReadOnceTheRulesAnswerReadsTheRulesOnce() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.files.unreadable += name
        runCatching { e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG) }
        settle()
        e.files.unreadable -= name
        val before = e.reads()
        e.boundReads { e.files.unreadable += name }
        e.app.policyWipe.startIfOwed()
        settle()
        assertEquals(before + 1, e.reads(), "the run's own read only: ${e.server.seen}")
        stillAt(e, before + 1, "stop unreadable")
        e.files.unreadable -= name
        e.assertLeftAndOwed(name, "stop unreadable")
    }

    // ---- 3. a record from elsewhere still starts the run; 4. a lifted rule ends it ----

    @Test fun aReadOfTheRulesByTheAppStartsOneRunThatRemovesTheCopy() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.jumpCannotBeTold()
        e.boundReads()
        e.open()
        settle()
        val before = e.reads()
        e.files.cursorUnreadable = false
        e.server.down = false
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        assertEquals(before + 2, e.reads(), "the app's read, then the one run's: ${e.server.seen}")
        stillAt(e, before + 2, "a record from elsewhere")
        assertTrue(WireRoute.PUSH in e.server.seen, "the one try to send was made: ${e.server.seen}")
        assertEquals(2, e.server.items.size, "Shop reached the server")
        assertTrue(name in e.files.deleted, "the copy is removed")
        assertNull(e.files.caches[name], "nothing of it is at rest")
        val (o, u) = e.account()
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed any more")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the notice is shown")
        assertEquals(0, notice.notSent)
        assertEquals(0, notice.unsure)
        assertFalse(notice.cannotTell)
    }

    @Test fun aLiftedRuleEndsTheOwedRemoval() = queued {
        val e = owedAtRest(this)
        val name = e.cacheName()
        e.jumpCannotBeTold()
        e.boundReads()
        e.open()
        settle()
        val before = e.reads()
        e.server.offlineCache = true
        e.app.policies.fetch(e.app.clientFor(e.account().first), e.instance.now)
        settle()
        stillAt(e, before + 1, "lifted")
        val (o, u) = e.account()
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertNotNull(e.files.caches[name], "the copy stays at rest")
        assertFalse(WireRoute.PUSH in e.server.seen, "nothing is sent: ${e.server.seen}")
        assertNull(e.app.snapshot.policyWipe, "no notice of a removal")
        // The served jump cannot be held against a cursor that cannot be read: the vault is not composed again.
        assertTrue(assertNotNull(e.app.vault).wipeOwed, "the vault stays as it was, closed")
    }

    private companion object {
        /** The reads of the rules after which the server stops answering them. */
        const val SPIN = 20

        /** The tasks after which a case fails: the queue never ran empty. */
        const val TASKS = 50_000
    }
}
