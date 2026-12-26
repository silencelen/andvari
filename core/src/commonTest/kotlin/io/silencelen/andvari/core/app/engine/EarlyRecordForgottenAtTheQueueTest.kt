package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A plain save's early record goes right after its row under the same change id X is durably in the queue, before
 * anything is sent, in one step with that write against the keys' wipe: a lock or the server's end comes before both or
 * after both. At every moment one durable copy holds the save: the record until the row is queued, the row after it. A
 * save cut after it was queued lands at the next opening as any queued change does, with no done line; the done line
 * stays for a save its record rescued.
 */
class EarlyRecordForgottenAtTheQueueTest {
    private val crypto = createCryptoProvider()

    /** Bank as [copyAtRest] saved it, with its password changed. */
    private val changed = LoginInput("Bank", "me", "pw-new", listOf("https://Bank.test"), "", "", false)

    /** The device's kept records and files, with a call before each read of the kept saves while [onRead] is set. */
    private class HookedKept(val inner: RestoredStopRig.Records) : KeptStorage by inner {
        /** Answers true once it has done its part: it is then let go. */
        var onRead: (() -> Boolean)? = null

        /** The kept saves' record name, once the content asked for it. */
        var name: String? = null

        private fun reached() {
            val h = onRead ?: return
            onRead = null
            if (!h()) onRead = h
        }

        override fun record(name: String): FillSnapshotStore {
            val base = inner.record(name)
            if (!name.endsWith(ContentStores.KEPT_SAVES)) return base
            this.name = name
            return object : FillSnapshotStore by base {
                override fun read(): ByteArray? {
                    reached()
                    return base.read()
                }
            }
        }

        /** The kept saves' record as it lies at rest now (null: none). */
        fun atRest(): ByteArray? = name?.let { inner.record(it).read() }
    }

    /** A first process as [RestoredStopRig.env] makes one, its kept records and files through [kept]. */
    private fun hookedEnv(kept: HookedKept): RestoredStopRig.Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, kept, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, kept.inner, queue, consent, app, stop)
    }

    /** A push the server holds and never answers: [fired] once it reached the server. */
    private class PushHold {
        val fired = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
    }

    /** [e]'s next push, held by the server: once, never answered. */
    private fun holdPush(e: RestoredStopRig.Env): PushHold {
        val p = PushHold()
        e.server.during[WireRoute.PUSH] = {
            p.fired.complete(Unit)
            p.never.await()
        }
        return p
    }

    /** A sync whose pull the server holds: [fired] once the pull reached it. */
    private class Hold {
        val fired = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
    }

    /** A sync of [e]'s open content started on [side], held by the server at its pull and never answered. */
    private fun hold(e: RestoredStopRig.Env, side: CoroutineScope): Hold {
        val h = Hold()
        e.server.during[WireRoute.SYNC] = {
            h.fired.complete(Unit)
            h.never.await()
        }
        side.launch { runCatching { assertNotNull(e.app.content).syncQuietly() } }
        return h
    }

    /** A first process with Bank at rest: its env, Bank's id, and its queue. */
    private suspend fun bed(kept: HookedKept): Triple<RestoredStopRig.Env, String, List<String>> {
        val e = hookedEnv(kept)
        e.copyAtRest()
        val c = assertNotNull(e.app.content)
        val id = c.state.items.single { it.name == "Bank" }.itemId
        return Triple(e, id, queued(e))
    }

    /** The change ids waiting in [e]'s queue (its cache), in order. */
    private fun queued(e: RestoredStopRig.Env): List<String> =
        assertNotNull(e.cache(), "bed: the cache").queueInOrder().map { it.first.mutationId }

    private fun doneSaid(notice: String?): Boolean = notice?.contains(ContentCopy.KEPT_SAVE_DONE) == true

    /**
     * Signed in again after the server's end, the way the app offers it then: "Sign in again" on the lock screen of the
     * account its server signed out, then the sign-in form at the same server, answered as the engine answers.
     */
    private suspend fun signInAfterTheEnd(e: RestoredStopRig.Env): SignInAnswer {
        val a = e.app
        a.signInAgain(assertNotNull(a.snapshot.locked, "bed: the lock screen after the server's end"))
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), e.server.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.entry.submitSignIn(a.at(), EMAIL, STRONG)
    }

    @Test fun theServersEndBetweenTheQueueAndTheForgetLeavesNoRecordCountsTheChangeAndSendsXOnceAfterTheSignIn() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val kept = HookedKept(RestoredStopRig.Records())
                val (e, id, before) = bed(kept)
                assertEquals(emptyList(), before, "bed: nothing waits before the press")
                val c = assertNotNull(e.app.content)
                val push = holdPush(e)
                var seam: Job? = null
                var recordAtTheEnd = false
                kept.onRead = {
                    if (queued(e).isEmpty()) false else {
                        recordAtTheEnd = kept.atRest() != null
                        // The server's end, on another thread, right here: the save's row is queued, its record not yet gone.
                        val end = CoroutineScope(Dispatchers.Default).launch { e.app.keeper.endedByServer(e.instance.origin) }
                        seam = end
                        runBlocking { withTimeoutOrNull(1_000) { end.join() } }
                        true
                    }
                }
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                val q = queued(e)
                assertEquals(1, q.size, "presence: one change of the save waits in the queue: $q")
                val x = q.single()
                if (seam == null) {
                    // No read of the kept saves came between the queued row and the push the server holds: the end comes
                    // now, still before the save's answer.
                    assertTrue(push.fired.isCompleted, "presence: the save reached its push, which the server holds")
                    assertNull(answer, "presence: the save has no answer yet")
                    recordAtTheEnd = kept.atRest() != null
                    e.app.keeper.endedByServer(e.instance.origin)
                }
                seam?.join()
                assertTrue(recordAtTheEnd, "presence: the save's record was at rest when the end came")
                assertTrue(e.app.keeper.session?.endedByServer == true, "presence: the server ended the session")
                assertNull(kept.atRest(), "no record of the save at rest after the end: its row under X holds it")
                // This copy is kept at rest: after the end the change waits once, as its row under X, in the copy's queue at rest,
                // and it is sent from there after the sign-in.
                assertEquals(listOf(x), queued(e), "the change waits once after the end: its row under X in the queue at rest")
                // The push the server held is cut with the end of the session: it fails, and the server never takes X from it.
                push.never.completeExceptionally(IllegalStateException("the session ended"))
                assertEquals("DONE", signInAfterTheEnd(e).toString(), "bed: signed in again")
                runCatching { e.app.content?.syncQuietly() }
                assertEquals(1, e.server.takenIds.count { it == x }, "X is taken once after the sign-in")
            }
        } finally {
            side.cancel()
        }
    }

    /** What the next process showed: offline at its opening, then after a sync that got through. */
    private class Next(
        val x: String,
        val recordThere: Boolean,
        val queuedAtOpening: List<String>,
        val countedWhileWaiting: Int?,
        val taken: List<String>,
        val keptLeft: Int?,
        val recordLeft: ByteArray?,
        val notice: String?,
    )

    /** The next process over [e]'s stores as they lie at rest now, offline at first (the server is down), then online. */
    private suspend fun nextProcess(e: RestoredStopRig.Env, kept: HookedKept, x: String, recordThere: Boolean): Next {
        val r = RestoredStopRig.env(crypto, from = e)
        r.unlock()
        val rc = assertNotNull(r.app.content, "bed: the next opening is unlocked")
        val queuedAtOpening = queued(r)
        val counted = r.app.signOutCheck()?.unsentChanges
        r.server.down = false
        assertEquals(ActionResult.Ok, rc.syncQuietly(), "bed: the next opening syncs")
        return Next(x, recordThere, queuedAtOpening, counted, r.server.takenIds.toList(), rc.keptSavesWaiting(), kept.atRest(), rc.state.notice)
    }

    @Test fun aProcessEndBetweenTheQueueAndTheForgetIsTakenOnceCountedOnceWhileItWaitsAndSaysNoDoneLine() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val kept = HookedKept(RestoredStopRig.Records())
                val (e, id, before) = bed(kept)
                assertEquals(emptyList(), before, "bed: nothing waits before the press")
                val c = assertNotNull(e.app.content)
                val takenAtPress = e.server.takenIds.size
                // The push gets no answer: a record that goes only at the save's answer meets it with the row still queued.
                e.server.down = true
                var next: Result<Next>? = null
                kept.onRead = {
                    val q = queued(e)
                    if (q.isEmpty()) false else {
                        // The process ends here, between the queued row and the forget of the record. The next process
                        // runs over the stores as they lie at rest now and is read in full before this one goes on; this
                        // one is never read again, and waits at its push for good.
                        val there = kept.atRest() != null
                        next = runCatching { runBlocking { withTimeout(60_000) { nextProcess(e, kept, q.single(), there) } } }
                        e.server.during[WireRoute.PUSH] = { CompletableDeferred<Unit>().await() }
                        true
                    }
                }
                side.launch { runCatching { c.saveLogin(id, changed, null) } }
                val n = assertNotNull(next, "presence: the save's row was queued and the kept saves were read after it").getOrThrow()
                assertTrue(n.recordThere, "presence: the record was at rest beside its row when the process ended")
                assertEquals(listOf(n.x), n.queuedAtOpening, "presence: the next opening finds the row under X in the queue")
                assertEquals(1, n.countedWhileWaiting, "counted once while it waits: the record and its row under X as one")
                assertEquals(listOf(n.x), n.taken.drop(takenAtPress), "X is taken once at the next opening")
                assertEquals(0, n.keptLeft, "no kept save is left waiting")
                assertNull(n.recordLeft, "no record is left at rest")
                assertTrue(!doneSaid(n.notice), "no done line for a save that was already queued (said: ${n.notice})")
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun aLockAfterTheQueueLeavesNoRecordAndDropsNothingAndALockBeforeTheQueueKeepsTheRecord() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                // After the queue: the server holds the save's push, its row under X queued, when the lock comes.
                val kept = HookedKept(RestoredStopRig.Records())
                val (e, id, before) = bed(kept)
                assertEquals(emptyList(), before, "bed: nothing waits before the press")
                val c = assertNotNull(e.app.content)
                val takenAtPress = e.server.takenIds.size
                val push = holdPush(e)
                var recordAfterTheQueue: Boolean? = null
                kept.onRead = {
                    if (queued(e).isEmpty()) false else {
                        recordAfterTheQueue = kept.atRest() != null
                        true
                    }
                }
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertTrue(push.fired.isCompleted, "presence: the save reached its push, which the server holds")
                assertNull(answer, "presence: the save has no answer yet")
                val rows = assertNotNull(e.cache()).queueInOrder()
                assertEquals(1, rows.size, "presence: one change of the save waits in the queue")
                val x = rows.single().first.mutationId
                val sealed = rows.single().first.item?.blob
                assertTrue(recordAfterTheQueue ?: (kept.atRest() != null), "presence: the record was at rest once its row was queued")
                e.app.lock()
                assertNull(kept.atRest(), "a lock after the queue leaves no record: the row under X holds the save")
                e.unlock()
                val c2 = assertNotNull(e.app.content, "bed: unlocked")
                assertEquals(ActionResult.Ok, c2.syncQuietly(), "bed: the opening syncs")
                assertEquals(listOf(x), e.server.takenIds.drop(takenAtPress), "drops nothing: X is taken once")
                assertEquals(sealed, e.server.items.first { it.itemId == id }.blob, "the server holds the put the save sealed under X")
                assertEquals(0, c2.keptSavesWaiting(), "no kept save waits")
                assertTrue(!doneSaid(c2.state.notice), "no done line for a save that was queued (said: ${c2.state.notice})")

                // Before the queue: the save waits behind a sync the server holds when the lock comes.
                val kept2 = HookedKept(RestoredStopRig.Records())
                val (f, id2, before2) = bed(kept2)
                assertEquals(emptyList(), before2, "bed: nothing waits before the press")
                val d = assertNotNull(f.app.content)
                val taken2 = f.server.takenIds.size
                val h = hold(f, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer2: Result<ActionResult>? = null
                side.launch { answer2 = runCatching { d.saveLogin(id2, changed, null) } }
                assertNull(answer2, "presence: the save waits behind the running sync")
                assertEquals(emptyList(), queued(f), "presence: nothing of the save is queued")
                assertTrue(kept2.atRest() != null, "presence: the save's record is at rest")
                f.app.lock()
                assertTrue(kept2.atRest() != null, "a lock before the queue keeps the record")
                f.unlock()
                val d2 = assertNotNull(f.app.content, "bed: unlocked")
                assertEquals(ActionResult.Ok, d2.syncQuietly(), "bed: the opening syncs")
                assertEquals(1, f.server.takenIds.size - taken2, "the kept save lands once")
                assertTrue(doneSaid(d2.state.notice), "said done for the save its record rescued (said: ${d2.state.notice})")
                assertNull(kept2.atRest(), "and its record goes")
            }
        } finally {
            side.cancel()
        }
    }

    /** Rules that forbid a copy at rest. */
    private fun forbidding(e: RestoredStopRig.Env) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = null,
    )

    private suspend fun RestoredStopRig.Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    /** A hold on the next sync pull [e]'s server gets: the server holds that one pull and never answers it. */
    private class PullHold(e: RestoredStopRig.Env) {
        private val spent = CompletableDeferred<Unit>()
        private val never = CompletableDeferred<Unit>()

        /** Whether a pull reached the hold and is held there. */
        var held = false
            private set

        init {
            e.server.during[WireRoute.SYNC] = {
                if (spent.complete(Unit)) {
                    held = true
                    never.await()
                } else {
                    Unit
                }
            }
        }

        /** Lets every pull from now on through; a pull already held stays held. */
        fun spend() {
            spent.complete(Unit)
        }
    }

    /** The personal vault's key [e] holds while open. */
    private fun vaultKey(e: RestoredStopRig.Env): ByteArray =
        assertNotNull(e.app.keeper.established?.account?.personalVk, "bed: the vault's key is held").copyOut()

    /** The server's item [id] of [e], opened from its blob with [vk]; null for none, a delete or one that does not open. */
    private fun itemOnServer(e: RestoredStopRig.Env, vk: ByteArray, id: String) =
        e.server.items.firstOrNull { it.itemId == id && !it.deleted && it.blob != null }
            ?.let { runCatching { ItemCodec(crypto).open(vk, it) }.getOrNull() }

    @Test fun thePolicyWipesOneAttemptSendsAQueuedPlainSaveFromItsRowAloneOnceWithItsOwnEdit() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val kept = HookedKept(RestoredStopRig.Records())
                val (e, id, before) = bed(kept)
                assertEquals(emptyList(), before, "bed: nothing waits before the press")
                val c = assertNotNull(e.app.content)
                val takenAtPress = e.server.takenIds.size
                // The server holds the save's push for good: the first process ends there, the save's row under X queued
                // and its record already forgotten.
                val push = holdPush(e)
                var recordAfterTheQueue: Boolean? = null
                kept.onRead = {
                    if (queued(e).isEmpty()) false else {
                        recordAfterTheQueue = kept.atRest() != null
                        true
                    }
                }
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertTrue(push.fired.isCompleted, "presence: the save reached its push, which the server holds")
                assertNull(answer, "presence: the save has no answer yet")
                val q = queued(e)
                assertEquals(1, q.size, "presence: one change of the save waits in the queue: $q")
                val x = q.single()
                assertEquals(true, recordAfterTheQueue, "presence: the save's record was at rest once its row was queued")
                val vk = vaultKey(e)

                // The next process over the stores at rest, with the policy's wipe owed. It opens with the server down, so
                // its first sync (which sends the queue before it pulls) sends nothing; a pull of it is held, never answered.
                val r = RestoredStopRig.env(crypto, from = e)
                val pull = PullHold(r)
                r.server.down = true
                r.unlock()
                val (o, u) = r.account()
                val name = r.cacheName()
                KeptPolicies(r.state).record(o, forbidding(r), r.instance.now)
                PolicyWipeMarks(r.state).owe(o, u)
                r.server.offlineCache = false
                // Right before the attempt: what waits in the queue, the record at rest, and what the server took.
                val queuedAtTheAttempt = queued(r)
                val recordAtTheAttempt = kept.atRest()
                val takenBeforeTheAttempt = r.server.takenIds.drop(takenAtPress)
                pull.spend()
                r.server.down = false
                r.app.policyWipe.startIfOwed()
                r.settled()
                assertTrue(name in r.files.deleted, "bed: the wipe removed the copy")
                assertEquals(listOf(x), queuedAtTheAttempt, "presence: the save's row under X waits in the queue when the attempt runs")
                assertNull(recordAtTheAttempt, "presence: no record of the save is at rest when the attempt runs")
                assertEquals(emptyList(), takenBeforeTheAttempt, "presence: nothing of the save reached the server before the attempt")
                assertEquals(listOf(x), r.server.takenIds.drop(takenAtPress), "the attempt sends the save from its row alone: X is taken exactly once")
                assertEquals("pw-new", itemOnServer(r, vk, id)?.login?.password,
                    "the put under X, opened from its blob, holds the save's own edit")
            }
        } finally {
            side.cancel()
        }
    }

    /**
     * The policy's wipe of the copy, run with the keys live on another thread from inside a keep's read of the kept
     * saves: the keep read the list before the delete, and nothing it writes may be left at rest after the delete.
     */
    @Test fun aWipeOfTheCopyInsideAKeepsReadLeavesNoKeptSavesRecordAndNoSetAsideFileAtRest() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        val other = CoroutineScope(Dispatchers.Default)
        try {
            withTimeout(120_000) {
                val kept = HookedKept(RestoredStopRig.Records())
                val (e, id, before) = bed(kept)
                assertEquals(emptyList(), before, "bed: nothing waits before the press")
                assertNull(kept.atRest(), "bed: no kept save is at rest before the press")
                val c = assertNotNull(e.app.content)
                val (o, u) = e.account()
                val name = e.cacheName()
                // The save waits behind a sync the server holds: its keep at the press is the only write of the kept
                // saves, and nothing of it is queued or forgotten after it.
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                // Each read of the kept saves while none is at rest starts the wipe's drop of the copy on another thread
                // and waits for it inside the read, a bounded time.
                val drops = ArrayList<CompletableDeferred<Result<Boolean>>>()
                var doneInsideARead = 0
                kept.onRead = {
                    if (kept.atRest() == null) {
                        val done = CompletableDeferred<Result<Boolean>>()
                        drops += done
                        other.launch { done.complete(runCatching { e.app.dropCopyLocked(o, u) }) }
                        if (runBlocking { withTimeoutOrNull(2_000) { done.await() } } != null) doneInsideARead++
                    }
                    false
                }
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                kept.onRead = null
                val outcomes = withTimeout(10_000) { drops.map { it.await() } }
                assertNull(answer, "presence: the save waits behind the running sync")
                assertTrue(outcomes.isNotEmpty(), "presence: a read of the kept saves at the press started the wipe's drop")
                assertTrue(outcomes.all { it.isSuccess } && outcomes.any { it.getOrNull() == true },
                    "presence: the wipe's drop ran and took the copy: $outcomes")
                assertTrue(name in e.files.deleted, "presence: the copy's file is gone")
                assertNull(kept.atRest(),
                    "no kept-saves record is at rest after the wipe's drop: the keep read the list before it and wrote after it " +
                        "(drops done inside a read: $doneInsideARead of ${outcomes.size})")
                assertTrue(kept.inner.blobs.values.all { it.ids().isEmpty() }, "no set-aside file is at rest after the wipe's drop")
            }
        } finally {
            side.cancel()
            other.cancel()
        }
    }
}
