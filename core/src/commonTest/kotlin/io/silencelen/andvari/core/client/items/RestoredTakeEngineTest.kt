package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item engine built to take what the server holds after a restore ([AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS]): where
 * a device that stops would stop, it fetches the full list and takes it as a resync, writes no mark and goes on. A
 * counter that went back is still a rollback, and a copy that already carries the stop's mark stays stopped.
 */
class RestoredTakeEngineTest {
    private val take = AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS

    /** [server], whose answer to a pull is made by [answer] from the pull's cursor when set and nothing else is queued. */
    private class Answering(private val server: FakeItemServer) : ItemTransport by server {
        var answer: ((since: Long) -> SyncResponse)? = null
        override suspend fun pull(since: Long): WireResult<SyncResponse> {
            answer?.let { a -> if (server.queue.isEmpty() && !server.goneOnce && !server.offline) server.queue.add(a(since)) }
            return server.pull(since)
        }
    }

    private val answering = HashMap<ItemRig, Answering>()

    private fun ItemRig.answering(): Answering = answering.getOrPut(this) { Answering(server) }

    /** An engine over [this] rig's server, keys, gate and cache that takes what the server holds after a restore. */
    private fun ItemRig.taking(): ItemEngine = ItemEngine(answering(), keys, gate, cache, userId, crypto, { now }, afterRestore = take)

    private fun ItemRig.mark(): String? = cache.clientState(ItemStore.RESTORED_STOP)

    private fun ItemEngine.names(): Set<String> = items().mapTo(HashSet()) { it.doc.name }

    private fun ItemRig.row(name: String, rev: Long) = itemRow(id(), personal, personalKey, doc.copy(name = name), rev = rev)

    private fun ItemRig.fullList(rows: List<SyncItem>, rev: Long = server.rev): SyncResponse =
        response(rev, full = true, vaults = listOf(vaultRow(personal, personalKey, "personal", "Personal")), grants = listOf(personalGrant), items = rows)

    /** [this] engine holding [names], each served and taken, with the server keeping them; answers their rows. */
    private suspend fun ItemRig.holding(engine: ItemEngine, vararg names: String): List<SyncItem> = names.map { n ->
        val row = row(n, server.rev + 1)
        serve(row)
        engine.sync().ok()
        row
    }

    /**
     * The server put back from a backup: it holds [rows] and its counter is at [big], and every `/sync` answer serves
     * [big] as the number of its last jump. The answer to a pull from a cursor is a delta of what is newer than the cursor
     * (a full list where [firstFull]); the answer to a pull from 0 is the full list. Each answer is made when it is asked,
     * so a push taken first is in it.
     */
    private fun ItemRig.restoredTo(rows: List<SyncItem>, big: Long, firstFull: Boolean = false) {
        server.itemRows.clear()
        for (w in rows) server.itemRows[w.itemId] = w
        server.rev = big
        answering().answer = { since ->
            val held = server.itemRows.values.sortedBy { it.rev }
            val answer = if (since == 0L || firstFull) fullList(held) else response(server.rev, items = held.filter { it.rev > since })
            answer.copy(lastJumpRev = big)
        }
    }

    /** (a) A copy with items meets a restore: no mark, not halted, exactly the server's list, the cursor at its number. */
    @Test fun aCopyThatMeetsARestoreTakesExactlyTheServersListAndGoesOn() = runBlocking<Unit> {
        val r = ItemRig()
        val iphone = r.taking()
        val (both, _) = r.holding(iphone, "on both", "lost by the server")
        assertEquals(setOf("on both", "lost by the server"), iphone.names())
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        r.restoredTo(listOf(both, r.row("only on the server", big)), big)

        iphone.sync().ok()
        assertNull(r.mark(), "no mark")
        assertFalse(iphone.halted || iphone.stoppedAtJump, "not halted")
        assertEquals(setOf("on both", "only on the server"), iphone.names(), "exactly the server's list")
        assertEquals(big, r.cache.cursor(), "the cursor is the served number")
        assertEquals(listOf(cursor, 0L), r.server.pullsSince.takeLast(2), "the delta, then the full list")
        assertEquals(setOf("on both", "only on the server"), r.namesAtRest(), "and at rest")
        // It goes on: an ordinary step after it is taken.
        r.answering().answer = null
        r.serve(r.row("after", big + 1))
        iphone.sync().ok()
        assertEquals(setOf("on both", "only on the server", "after"), iphone.names())
    }

    /** What a new engine over the same copy reads after its hydrate: the copy at rest. */
    private suspend fun ItemRig.namesAtRest(): Set<String> = taking().also { it.hydrate() }.names()

    /** (b) A change that waited in the queue is sent before the pull, and the server's answer to it is in the copy. */
    @Test fun aWaitingChangeIsSentBeforeThePullAndTheServersAnswerToItIsInTheCopy() = runBlocking<Unit> {
        // A copy that survives the process: a change made offline waits in its queue.
        val r = ItemRig(DurableCache())
        val iphone = r.taking()
        val (kept) = r.holding(iphone, "kept")
        r.server.offline = true
        val waiting = iphone.save(null, r.doc.copy(name = "waiting")).ok()
        assertEquals(Written.QUEUED, waiting.outcome, "it waits in the queue")
        r.server.offline = false
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        r.restoredTo(listOf(kept), big)
        val pushesBefore = r.server.pushes.size

        iphone.sync().ok()
        assertEquals(listOf(waiting.itemId), r.server.pushes.drop(pushesBefore).flatten().map { it.itemId }, "the waiting change was sent")
        val onServer = r.server.itemRows.getValue(waiting.itemId)
        assertTrue(onServer.rev > big, "the server numbered it after its restore: ${onServer.rev}")
        val inCopy = iphone.items().single { it.itemId == waiting.itemId }
        assertEquals(onServer.rev, inCopy.rev, "the server's answer to it is in the copy")
        assertEquals("waiting", inCopy.doc.name)
        assertEquals(emptySet<String>(), iphone.pendingSyncItemIds(), "nothing waits any more")
        assertEquals(setOf("kept", "waiting"), iphone.names())
        assertEquals(onServer.rev, r.cache.cursor())
        assertNull(r.mark())
    }

    /** (c) An unsolicited full list that shows a restore is taken on the road of the full list, not refused as a rollback. */
    @Test fun anUnsolicitedFullListThatShowsARestoreIsTakenNotRefusedAsARollback() = runBlocking<Unit> {
        val r = ItemRig()
        val iphone = r.taking()
        r.holding(iphone, "lost by the server")
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        r.restoredTo(listOf(r.row("only on the server", big)), big, firstFull = true)

        iphone.sync().ok()
        assertTrue(iphone.notices().none { it.kind == ItemNotice.ROLLBACK }, "not said as an older copy")
        assertEquals(setOf("only on the server"), iphone.names())
        assertEquals(big, r.cache.cursor())
        assertEquals(listOf(cursor, 0L), r.server.pullsSince.takeLast(2), "the unsolicited list, then the full list asked for")
        assertNull(r.mark())
        assertFalse(iphone.halted)
    }

    /** (g) On the road of a `410`, the full list that shows the restore is the one taken: no second full list is asked for. */
    @Test fun onThe410RoadTheFullListThatShowsARestoreIsTakenWithoutAskingAgain() = runBlocking<Unit> {
        val r = ItemRig()
        val iphone = r.taking()
        r.holding(iphone, "lost by the server")
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        r.restoredTo(listOf(r.row("only on the server", big)), big)
        r.server.goneOnce = true
        val before = r.server.pullsSince.size

        iphone.sync().ok()
        assertEquals(listOf(cursor, 0L), r.server.pullsSince.drop(before), "the 410, then one full list")
        assertEquals(setOf("only on the server"), iphone.names())
        assertEquals(big, r.cache.cursor())
        assertNull(r.mark())
        assertFalse(iphone.halted)
    }

    /**
     * (d) A served number below the cursor is still a rollback, with its notice, and nothing is taken; on the delta road
     * and on the road of a `410`. The same engine then takes an ordinary step, so something could have been taken.
     */
    @Test fun aServedNumberBelowTheCursorIsStillARollbackAndNothingIsTaken() = runBlocking<Unit> {
        val r = ItemRig()
        val iphone = r.taking()
        r.holding(iphone, "held")
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(cursor - 1, items = listOf(r.row("from the older copy", cursor - 1))))
        val f = iphone.sync().failure()
        assertEquals(ItemFailure.Rollback(unsolicitedFull = false), f)
        assertTrue(iphone.notices().any { it.kind == ItemNotice.ROLLBACK }, "the rollback notice")
        assertEquals(setOf("held"), iphone.names(), "nothing taken")
        assertEquals(cursor, r.cache.cursor())

        r.server.goneOnce = true
        r.server.queue.add(r.fullList(listOf(r.row("from the older full list", cursor - 1)), rev = cursor - 1))
        assertIs<ItemFailure.Rollback>(iphone.sync().failure(), "after a 410 as well")
        assertEquals(setOf("held"), iphone.names(), "nothing taken")
        assertEquals(cursor, r.cache.cursor())
        assertNull(r.mark())
        assertFalse(iphone.halted)

        r.serve(r.row("ordinary", cursor + 1))
        iphone.sync().ok()
        assertEquals(setOf("held", "ordinary"), iphone.names(), "an ordinary step is taken")
    }

    /**
     * (e) A copy that already carries the stop's mark stays halted under an engine that takes what the server holds, and
     * sends nothing; the same engine over an unmarked copy sends its change and its pull.
     */
    @Test fun aCopyThatAlreadyCarriesTheMarkStaysHaltedAndSendsNothing() = runBlocking<Unit> {
        val r = ItemRig()
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(cursor + 1_000_000_000L).copy(lastJumpRev = cursor + 1_000_000_000L))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure(), "the engine that stops wrote the mark")
        val mark = r.mark()
        val calls = r.server.calls
        val iphone = r.taking()
        assertTrue(iphone.halted && iphone.stoppedAtJump, "halted from its start")
        iphone.hydrate()
        r.server.queue.add(r.fullList(listOf(r.row("served", cursor + 1_000_000_001L)), rev = cursor + 1_000_000_001L))
        assertEquals(ItemFailure.Halted, iphone.sync().failure())
        assertEquals(ItemFailure.Halted, iphone.save(null, r.doc.copy(name = "new")).failure(), "no write")
        assertEquals(calls, r.server.calls, "nothing was sent")
        assertEquals(cursor, r.cache.cursor())
        assertEquals(mark, r.mark(), "the mark stays")

        val unmarked = ItemRig()
        val other = unmarked.taking()
        val before = unmarked.server.calls
        other.save(null, unmarked.doc.copy(name = "new")).ok()
        other.sync().ok()
        assertTrue(unmarked.server.calls > before, "over an unmarked copy the same engine sends")
        assertTrue(unmarked.server.pushes.isNotEmpty())
    }

    /** (f) The host's setting stops by default, and there are exactly two values. */
    @Test fun theHostsSettingStopsByDefaultAndHasExactlyTwoValues() {
        assertEquals(listOf(AfterRestore.STOP, AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS), AfterRestore.entries.toList())
        val engine = AppEngine(
            AppPlatform.ANDROID, "Pixel", BearerTransport(emptyMap()), MemoryDeviceState(), MemoryDeviceState(), ItemRig(firstPull = false).crypto,
            { 0L }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
        )
        assertEquals(AfterRestore.STOP, engine.afterRestore)
    }
}
