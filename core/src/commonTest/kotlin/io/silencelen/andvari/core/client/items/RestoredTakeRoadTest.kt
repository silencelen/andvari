package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The road an item engine built to take what the server holds after a restore ([AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS])
 * opens, against what a `410` already opens on a device built with the default: a full list below the cursor after a
 * jump is still a rollback; a server that only pretends a restore gets exactly what a `410` with the same full list gets
 * from the default; the default stops on the same pretence; and a number of a jump that is not above the cursor is an
 * ordinary step.
 */
class RestoredTakeRoadTest {
    private val take = AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS

    private fun ItemRig.taking(): ItemEngine = ItemEngine(server, keys, gate, cache, userId, crypto, { now }, afterRestore = take)

    private fun ItemRig.mark(): String? = cache.clientState(ItemStore.RESTORED_STOP)

    private fun ItemEngine.names(): Set<String> = items().mapTo(HashSet()) { it.doc.name }

    private fun ItemRig.row(name: String, rev: Long) = itemRow(id(), personal, personalKey, doc.copy(name = name), rev = rev)

    private fun ItemRig.fullList(rows: List<SyncItem>, rev: Long): SyncResponse =
        response(rev, full = true, vaults = listOf(vaultRow(personal, personalKey, "personal", "Personal")), grants = listOf(personalGrant), items = rows)

    /** [engine] holding [names], each served and taken; answers their rows. */
    private suspend fun ItemRig.holding(engine: ItemEngine, vararg names: String): List<SyncItem> = names.map { n ->
        val row = row(n, server.rev + 1)
        serve(row)
        engine.sync().ok()
        row
    }

    /**
     * After a jumped delta, the full list asked for is below the cursor: still a rollback, with its notice; nothing is
     * taken, the cursor stays, no mark is written and the copy is not halted. The pulls were the delta's, then 0.
     */
    @Test fun aFullListBelowTheCursorAfterAJumpIsStillARollback() = runBlocking<Unit> {
        val r = ItemRig()
        val phone = r.taking()
        r.holding(phone, "held")
        val cursor = r.cache.cursor()
        val before = r.server.pullsSince.size
        r.server.queue.add(r.response(cursor + 5, items = listOf(r.row("in the jumped delta", cursor + 5))).copy(lastJumpRev = cursor + 5))
        r.server.queue.add(r.fullList(listOf(r.row("from the older full list", cursor - 1)), rev = cursor - 1).copy(lastJumpRev = cursor + 5))
        assertEquals(ItemFailure.Rollback(unsolicitedFull = false), phone.sync().failure())
        assertEquals(listOf(cursor, 0L), r.server.pullsSince.drop(before))
        assertTrue(phone.notices().any { it.kind == ItemNotice.ROLLBACK }, "the rollback notice")
        assertEquals(setOf("held"), phone.names(), "nothing taken")
        assertEquals(cursor, r.cache.cursor())
        assertNull(r.mark())
        assertFalse(phone.halted)
    }

    /**
     * A server that only pretends a restore (a jumped delta, then a full list that leaves one item out) to a device that
     * takes what the server holds, against the same full list after a `410` to a device built with the default and no
     * number of a jump: both end the same, the left-out item gone on both, the same notices, the same cursor, no mark.
     */
    @Test fun aPretendedRestoreGivesWhatA410GivesTheDefault() = runBlocking<Unit> {
        val a = ItemRig()
        val phone = a.taking()
        val (keptA, _) = a.holding(phone, "kept", "left out")
        val cursorA = a.cache.cursor()
        a.server.queue.add(a.response(cursorA + 10).copy(lastJumpRev = cursorA + 10))
        a.server.queue.add(a.fullList(listOf(keptA), rev = cursorA + 10).copy(lastJumpRev = cursorA + 10))
        phone.sync().ok()

        val b = ItemRig()
        val default = b.engine
        val (keptB, _) = b.holding(default, "kept", "left out")
        val cursorB = b.cache.cursor()
        assertEquals(cursorA, cursorB)
        b.server.goneOnce = true
        b.server.queue.add(b.fullList(listOf(keptB), rev = cursorB + 10))
        default.sync().ok()

        assertEquals(setOf("kept"), phone.names(), "taken: the left-out item is gone")
        assertEquals(setOf("kept"), default.names(), "a 410 to the default: the left-out item is gone too")
        assertEquals(default.notices().map { it.kind }, phone.notices().map { it.kind }, "the same notices")
        assertEquals(a.cache.cursor(), b.cache.cursor())
        assertNull(a.mark())
        assertNull(b.mark())
        assertFalse(phone.halted || default.halted)
    }

    /** The same pretended restore to a device built with the default: it stops, with the mark, and takes nothing. */
    @Test fun theDefaultStopsOnTheSamePretendedRestore() = runBlocking<Unit> {
        val r = ItemRig()
        val default = r.engine
        r.holding(default, "kept", "left out")
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(cursor + 10).copy(lastJumpRev = cursor + 10))
        assertEquals(ItemFailure.Halted, default.sync().failure())
        assertEquals(setOf("kept", "left out"), default.names())
        assertEquals(cursor, r.cache.cursor())
        assertNotNull(r.mark())
    }

    /** A served number of a jump at or below the cursor is an ordinary step: the delta is taken, no full list is asked for. */
    @Test fun aJumpNumberNotAboveTheCursorIsAnOrdinaryStep() = runBlocking<Unit> {
        val r = ItemRig()
        val phone = r.taking()
        r.holding(phone, "held")
        val cursor = r.cache.cursor()
        val before = r.server.pullsSince.size
        r.server.queue.add(r.response(cursor + 1, items = listOf(r.row("next", cursor + 1))).copy(lastJumpRev = cursor))
        phone.sync().ok()
        assertEquals(listOf(cursor), r.server.pullsSince.drop(before), "no full list")
        assertEquals(setOf("held", "next"), phone.names())
    }
}
