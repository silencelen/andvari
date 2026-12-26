package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A pressed save lands exactly once, under the one change id X its early record holds, wherever the process ends between
 * the press and the save's answer. The first process is left as it is at that point (never resumed, locked or closed),
 * and the next process starts over the same server and the stores as they lie at rest then. After that restart the
 * server holds one new version of the item, taken once under X; the done line is said once; no kept save waits; and a
 * second opening takes nothing more and says nothing more.
 */
class ExactlyOnceAfterTheEarlyRecordTest {
    private val crypto = createCryptoProvider()

    /** Bank as [copyAtRest] saved it, with its password changed. */
    private val changed = LoginInput("Bank", "me", "pw-new", listOf("https://Bank.test"), "", "", false)

    /** The lines a finished kept save is said with: done, or waiting in the queue. */
    private val finishLines: List<String> = Written.entries.mapNotNull { ContentCopy.kept(it) } + ContentCopy.KEPT_SAVE_DONE

    /** A sync whose pull the server holds: [fired] once the pull reached it, answered only after [release]. */
    private class Hold {
        val fired = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    /** A sync of [e]'s open content started on [side], held by the server at its pull. */
    private fun hold(e: RestoredStopRig.Env, side: CoroutineScope): Hold {
        val h = Hold()
        e.server.during[WireRoute.SYNC] = {
            h.fired.complete(Unit)
            h.release.await()
        }
        side.launch { runCatching { assertNotNull(e.app.content).syncQuietly() } }
        return h
    }

    /** A push the server holds and never answers: [fired] once it reached the server, with the [body] it carried. */
    private class PushHold {
        val fired = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var body: String? = null

        /** The change ids the held push carries. */
        fun ids(): List<String> =
            body?.let { b -> WireJson.json.decodeFromString(PushRequest.serializer(), b).mutations.map { it.mutationId } }.orEmpty()
    }

    /** [e]'s next push, held by the server: once, never answered. */
    private fun holdPush(e: RestoredStopRig.Env): PushHold {
        val p = PushHold()
        e.server.during[WireRoute.PUSH] = {
            p.body = e.server.sent.lastOrNull { it.route == WireRoute.PUSH }?.body
            p.fired.complete(Unit)
            p.never.await()
        }
        return p
    }

    /** The changes waiting in [e]'s queue at rest (its cache file), by change id. */
    private fun queued(e: RestoredStopRig.Env): List<String> =
        assertNotNull(e.cache(), "bed: the cache file").queueInOrder().map { it.first.mutationId }

    /** At the push the server holds: no answer, one change of the save waits in the queue, the held push carries it. Answers it (X). */
    private fun pushHeld(e: RestoredStopRig.Env, p: PushHold, answered: Boolean, takenAtPress: Int): String {
        assertTrue(p.fired.isCompleted, "presence: the save reached its push, which the server holds")
        assertTrue(!answered, "presence: the save has no answer yet")
        val q = queued(e)
        assertEquals(1, q.size, "presence: exactly one change of the save waits in the queue: $q")
        assertEquals(q, p.ids(), "presence: the held push carries that change")
        assertEquals(takenAtPress, e.server.takenIds.size, "presence: nothing of the save was taken")
        return q.single()
    }

    /** The puts the server met over a newer version than the one they were edited from: each is a conflict, kept as a conflict copy. */
    private class Conflicts {
        var met = 0
    }

    /**
     * From now on [server] meets every put of [itemId] whose base is not the version it holds as a conflict, counted into
     * [into]; a change id it already took is answered from its journal first, as the server does.
     */
    private fun meetConflicts(server: RestoredStopRig.Server, itemId: String, into: Conflicts) {
        server.during[WireRoute.PUSH] = {
            meetConflicts(server, itemId, into)
            val body = server.sent.lastOrNull { it.route == WireRoute.PUSH }?.body
            val held = server.items.firstOrNull { it.itemId == itemId }?.rev
            if (body != null && held != null) {
                into.met += WireJson.json.decodeFromString(PushRequest.serializer(), body).mutations.count {
                    it.itemId == itemId && it.op == MutationOp.PUT && it.mutationId !in server.journal && it.baseItemRev != held
                }
            }
        }
    }

    /** What one opening shows: its sync's answer, the item's earlier passwords, the kept saves waiting, the line said. */
    private class Look(val env: RestoredStopRig.Env, val synced: ActionResult, val earlier: Int?, val waiting: Int?, val notice: String?)

    /** The next process over [e]'s server and stores as they lie at rest now, unlocked and synced ([online]: the server answers), read for [id]. */
    private suspend fun opening(e: RestoredStopRig.Env, id: String, conflicts: Conflicts, online: Boolean = true): Look {
        e.server.down = !online
        val r = RestoredStopRig.env(crypto, from = e)
        meetConflicts(r.server, id, conflicts)
        r.unlock()
        val c = assertNotNull(r.app.content, "bed: the opening is unlocked")
        val synced = c.syncQuietly()
        if (online) assertEquals(ActionResult.Ok, synced, "bed: the opening syncs")
        return Look(r, synced, c.itemDetail(id)?.previousPasswords, c.keptSavesWaiting(), c.state.notice)
    }

    /** The opening after [look]'s: that process locked and closed, the next one over the same stores. What it took, and its line. */
    private suspend fun secondOpening(look: Look, id: String, conflicts: Conflicts): Pair<Int, String?> {
        val r = look.env
        r.app.lock()
        r.app.close()
        val before = r.server.takenIds.size
        val again = opening(r, id, conflicts)
        return (r.server.takenIds.size - before) to again.notice
    }

    /**
     * A restart: the next opening, the changes the server took since the press, the item's version on the server then, and
     * what a second opening took and said.
     */
    private class After(val look: Look, val gained: List<String>, val itemRev: Long?, val more: Int, val saidAgain: String?)

    private suspend fun afterRestart(e: RestoredStopRig.Env, id: String, takenAtPress: Int, conflicts: Conflicts): After {
        val look = opening(e, id, conflicts)
        val gained = look.env.server.takenIds.drop(takenAtPress)
        val itemRev = look.env.server.items.firstOrNull { it.itemId == id }?.rev
        val (more, said) = secondOpening(look, id, conflicts)
        return After(look, gained, itemRev, more, said)
    }

    private fun filesOnlySaid(notice: String?): Boolean =
        notice != null && listOf(false, true).any { notice.contains(ContentCopy.filesOnly("Bank", it)) }

    /**
     * After the restart [a]: the save is one new version of the item, taken once under X ([x], else the one change taken
     * since the press), and said done where [done] (a save its record rescued) or with no line (a save already queued);
     * then nothing else ([conflictsMet] conflicts, no kept save waiting, no files-only line); and a second opening takes
     * nothing more and says nothing more.
     */
    private fun assertOnce(a: After, x: String?, conflicts: Conflicts, conflictsMet: Int = 0, done: Boolean = true) {
        val change = x ?: a.gained.singleOrNull()
        assertEquals(
            "taken since the press 1, X among them 1, the item at X's version: true, said: ${if (done) ContentCopy.KEPT_SAVE_DONE else null}",
            "taken since the press ${a.gained.size}, X among them ${a.gained.count { it == change }}, the item at X's version: ${change != null && a.itemRev == a.look.env.server.journal[change]?.newItemRev}, said: ${a.look.notice}",
            "landed once: the save pressed before the process ended is one new version of the item, taken once under X, said done if its record rescued it, with no line if it was already queued (earlier passwords here: ${a.look.earlier})",
        )
        assertEquals(
            "conflicts $conflictsMet, kept saves waiting 0, files only said: false",
            "conflicts ${conflicts.met}, kept saves waiting ${a.look.waiting}, files only said: ${filesOnlySaid(a.look.notice)}",
            "and nothing else: no other conflict, no kept save left waiting, no files-only line",
        )
        assertEquals(
            "taken 0, a finish line said: false",
            "taken ${a.more}, a finish line said: ${a.saidAgain in finishLines}",
            "a second opening takes nothing more and says nothing more (said: ${a.saidAgain})",
        )
    }

    /** The device's kept records and files, with a call before each write or removal of the kept saves while [onKeptSaves] is set. */
    private class HookedKept(val inner: RestoredStopRig.Records) : KeptStorage by inner {
        /** Answers true once it has done its part: it is then let go. */
        var onKeptSaves: (() -> Boolean)? = null

        private fun reached() {
            val h = onKeptSaves ?: return
            onKeptSaves = null
            if (!h()) onKeptSaves = h
        }

        override fun record(name: String): FillSnapshotStore {
            val base = inner.record(name)
            if (!name.endsWith(ContentStores.KEPT_SAVES)) return base
            return object : FillSnapshotStore by base {
                override fun write(bytes: ByteArray): Boolean {
                    reached()
                    return base.write(bytes)
                }

                override fun delete() {
                    reached()
                    base.delete()
                }
            }
        }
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

    @Test fun aSaveWaitingBehindASyncWhenTheProcessEndsLandsOnceUnderXAtTheNextOpeningAndIsSaidOnce() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenAtPress = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(emptyList(), queued(e), "presence: nothing of the save is queued yet")
                assertEquals(takenAtPress, e.server.takenIds.size, "presence: nothing of the save reached the server")
                // The process ends here, in the wait: after the early record, before anything of the save is queued.
                val conflicts = Conflicts()
                assertOnce(afterRestart(e, id, takenAtPress, conflicts), null, conflicts)
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun aSaveWhosePushTheServerHoldsWhenTheProcessEndsLandsOnceUnderXAndIsSaidOnce() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenAtPress = e.server.takenIds.size
                val p = holdPush(e)
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                val x = pushHeld(e, p, answer != null, takenAtPress)
                // The process ends here: its change under X is queued and sent, and the server holds the push.
                val conflicts = Conflicts()
                assertOnce(afterRestart(e, id, takenAtPress, conflicts), x, conflicts, done = false)
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun aSaveTheServerAppliedBeforeItsEarlyRecordWasForgottenIsNotTakenAgainAndIsSaidOnce() = runBlocking<Unit> {
        withTimeout(120_000) {
            val kept = HookedKept(RestoredStopRig.Records())
            val e = hookedEnv(kept)
            e.copyAtRest()
            val c = assertNotNull(e.app.content)
            val id = c.state.items.single { it.name == "Bank" }.itemId
            assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
            val takenAtPress = e.server.takenIds.size
            val conflicts = Conflicts()
            var writtenBeforeTaken = 0
            var tookBeforeRestart: List<String>? = null
            var after: After? = null
            var fault: Throwable? = null
            kept.onKeptSaves = {
                val took = e.server.takenIds.drop(takenAtPress)
                if (took.isEmpty()) {
                    writtenBeforeTaken++
                    false
                } else {
                    tookBeforeRestart = took
                    // The process ends here: the server applied X, and the save's record is about to be forgotten.
                    try {
                        after = runBlocking { withTimeout(60_000) { afterRestart(e, id, takenAtPress, conflicts) } }
                    } catch (t: Throwable) {
                        fault = t
                    }
                    true
                }
            }
            val answer = runCatching { c.saveLogin(id, changed, null) }
            kept.onKeptSaves = null
            assertEquals(ActionResult.Ok, answer.getOrNull(), "presence: the save was answered: $answer")
            val took = tookBeforeRestart ?: e.server.takenIds.drop(takenAtPress)
            assertEquals(1, took.size, "presence: the server took the save's change once before the restart: $took")
            assertEquals(
                "written and forgotten before the server took it: true, written after: false",
                "written and forgotten before the server took it: ${writtenBeforeTaken >= 2}, written after: ${tookBeforeRestart != null}",
                "the early record: written at the press and forgotten once its row under X is queued, both before the save is sent, so the server never applies X while the record is at rest",
            )
            fault?.let { throw it }
            assertOnce(after ?: afterRestart(e, id, takenAtPress, conflicts), took.single(), conflicts, done = false)
        }
    }

    @Test fun anOfflineRestartWithThePushHeldWaitsAsOneQueuedChangeUnderXThenLandsOnceAndIsSaidOnceOnline() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenAtPress = e.server.takenIds.size
                val p = holdPush(e)
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                val x = pushHeld(e, p, answer != null, takenAtPress)
                // The process ends here, with the push held; the next process cannot reach the server.
                val conflicts = Conflicts()
                val look = opening(e, id, conflicts, online = false)
                val q = queued(look.env)
                assertEquals(
                    "queued 1, under X 1, kept saves waiting 0, the finish said: false",
                    "queued ${q.size}, under X ${q.count { it == x }}, kept saves waiting ${look.waiting}, the finish said: ${look.notice in finishLines}",
                    "offline, no finish runs: the save waits as one queued change under X, counted once, its record already gone (said: ${look.notice})",
                )
                val r = look.env
                r.server.down = false
                val c2 = assertNotNull(r.app.content)
                assertEquals(ActionResult.Ok, c2.syncQuietly(), "bed: the server answers again")
                assertEquals(null, c2.state.notice,
                    "online, the first sync that gets through sends the save's queued row under X once, with no line: no record held it")
                val gained = r.server.takenIds.drop(takenAtPress)
                assertEquals(
                    "taken since the press 1, X among them 1, the item at X's version: true",
                    "taken since the press ${gained.size}, X among them ${gained.count { it == x }}, the item at X's version: ${r.server.items.firstOrNull { it.itemId == id }?.rev == r.server.journal[x]?.newItemRev}",
                    "online again, the save lands once under X (earlier passwords here: ${c2.itemDetail(id)?.previousPasswords})",
                )
                assertEquals(
                    "conflicts 0, queued 0, kept saves waiting 0",
                    "conflicts ${conflicts.met}, queued ${queued(r).size}, kept saves waiting ${c2.keptSavesWaiting()}",
                    "and nothing else is left",
                )
                val (more, said) = secondOpening(look, id, conflicts)
                assertEquals(
                    "taken 0, a finish line said: false",
                    "taken $more, a finish line said: ${said in finishLines}",
                    "a second opening takes nothing more and says nothing more (said: $said)",
                )
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun anOlderPlainSaveMeetsTheNewerVersionAsOneConflictUnderXWithNoFilesOnlyLine() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenAtPress = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(emptyList(), queued(e), "presence: nothing of the save is queued yet")
                assertEquals(takenAtPress, e.server.takenIds.size, "presence: nothing of the save reached the server")
                // The process ends here, in the wait. While it is down, another device puts a newer version of the item.
                val i = e.server.items.indexOfFirst { it.itemId == id }
                e.server.rev++
                e.server.items[i] = e.server.items[i].copy(rev = e.server.rev, updatedAt = e.instance.now)
                val conflicts = Conflicts()
                assertOnce(afterRestart(e, id, takenAtPress, conflicts), null, conflicts, conflictsMet = 1)
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun theSignOutCountHoldsAPressedSaveOnceFromItsEarlyRecordAloneAndWithItsQueuedChange() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, e.app.signOutCheck()?.unsentChanges, "bed: nothing unsent before the press")
                val takenAtPress = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(emptyList(), queued(e), "presence: nothing of the save is queued yet")
                assertEquals(1, e.app.signOutCheck()?.unsentChanges,
                    "counted once: a sign-out now warns of the pressed save, which only its early record keeps")
                val p = holdPush(e)
                h.release.complete(Unit)
                pushHeld(e, p, answer != null, takenAtPress)
                assertEquals(1, e.app.signOutCheck()?.unsentChanges,
                    "counted once, never twice: the early record and its queued change under X are one save")
            }
        } finally {
            side.cancel()
        }
    }
}
