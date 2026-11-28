package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's stop when the server serves the number of its last jump above this device's cursor, at its edges: the
 * number at the cursor and one above it, a long absence, a fresh device, the order in which the stop is written, and a
 * stop of the program between noticing and the mark.
 */
class RestoredStopEngineTest {
    private fun ItemRig.mark(): String? = cache.clientState(ItemStore.RESTORED_STOP)

    private fun ItemRig.names(): Set<String> = engine.items().mapTo(HashSet()) { it.doc.name }

    private fun ItemRig.row(name: String, rev: Long) = itemRow(id(), personal, personalKey, doc.copy(name = name), rev = rev)

    @Test
    fun aLastJumpAtTheCursorIsAnOrdinaryStepAndOneAboveStops() = runBlocking<Unit> {
        val r = ItemRig()
        val cursor = r.cache.cursor()
        val next = cursor + 1
        r.server.queue.add(r.response(next, items = listOf(r.row("ordinary", next))).copy(lastJumpRev = cursor))
        r.engine.sync().ok()
        assertEquals(next, r.cache.cursor(), "an ordinary step")
        assertEquals(setOf("ordinary"), r.names())
        assertNull(r.mark())
        assertFalse(r.engine.halted)

        val after = next + 1
        r.server.queue.add(r.response(after, items = listOf(r.row("not taken", after))).copy(lastJumpRev = next + 1))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure())
        assertEquals("$next $after", r.mark(), "the cursor and the number served")
        assertEquals(next, r.cache.cursor())
        assertEquals(setOf("ordinary"), r.names(), "nothing of the answer was applied")
        assertTrue(r.engine.halted && r.engine.stoppedAtJump)
    }

    /**
     * A device away while the server numbered 10^12 changes, and nothing was restored: the number of the last jump is at
     * its cursor, so the answer is an ordinary delta. Its twin, in the same state and served the same answer with only
     * that number one above its cursor, stops.
     */
    @Test
    fun aLongAbsenceFarAboveTheCursorWithTheLastJumpAtTheCursorIsAnOrdinaryDelta() = runBlocking<Unit> {
        val twin = ItemRig()
        val far = twin.cache.cursor() + 1_000_000_000_000L
        twin.server.queue.add(twin.response(far, items = listOf(twin.row("far", far))).copy(lastJumpRev = twin.cache.cursor() + 1))
        assertEquals(ItemFailure.Halted, twin.engine.sync().failure(), "the twin, served the number above its cursor, stops")
        assertEquals("${twin.cache.cursor()} $far", twin.mark())

        val r = ItemRig()
        val cursor = r.cache.cursor()
        assertEquals(twin.cache.cursor(), cursor, "the same state")
        r.server.queue.add(r.response(far, items = listOf(r.row("far", far))).copy(lastJumpRev = cursor))
        r.engine.sync().ok()
        assertEquals(far, r.cache.cursor(), "an ordinary delta")
        assertEquals(setOf("far"), r.names())
        assertNull(r.mark())
        assertFalse(r.engine.halted || r.engine.stoppedAtJump)
    }

    /**
     * The number of the last jump above the cursor stops the device although the counter moved by one, and although that
     * number is above the answer's own `rev`: the mark is written with the cursor and the served `rev`, nothing applied.
     */
    @Test
    fun theLastJumpAboveTheCursorStopsThoughTheCounterMovedByOne() = runBlocking<Unit> {
        val r = ItemRig()
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(cursor + 1, items = listOf(r.row("not taken", cursor + 1))).copy(lastJumpRev = cursor + 2))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure())
        assertEquals("$cursor ${cursor + 1}", r.mark(), "the cursor and the number served")
        assertEquals(cursor, r.cache.cursor())
        assertEquals(emptySet<String>(), r.names(), "nothing of the answer was applied")
        assertTrue(r.engine.halted && r.engine.stoppedAtJump)
    }

    @Test
    fun aFreshDeviceTakesAHugeNumberAsItsStart() = runBlocking<Unit> {
        val huge = 7_000_000_000L
        fun ItemRig.first() = response(huge, full = true, vaults = listOf(vaultRow(personal, personalKey, "personal", "Personal")), grants = listOf(personalGrant),
            items = listOf(row("first", huge))).copy(lastJumpRev = huge)
        // A device with a place of its own, served the same full list after a 410, stops.
        val twin = ItemRig()
        twin.server.goneOnce = true
        twin.server.queue.add(twin.first())
        assertEquals(ItemFailure.Halted, twin.engine.sync().failure(), "the twin with a cursor stops")

        val r = ItemRig(firstPull = false)
        r.server.queue.add(r.first())
        r.engine.sync().ok()
        assertEquals(huge, r.cache.cursor())
        assertEquals(setOf("first"), r.names())
        assertNull(r.mark())
        assertFalse(r.engine.halted)
    }

    /** Records what the engine had done when the stop's mark was written; fails that write once when [failNext]. */
    private class Watching(private val inner: VaultCache = InMemoryVaultCache()) : VaultCache by inner {
        var failNext = false
        var atMark: (() -> Unit)? = null
        override fun setClientState(key: String, value: String?) {
            if (key == ItemStore.RESTORED_STOP && value != null) {
                atMark?.invoke()
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("the program stopped here")
                }
            }
            inner.setClientState(key, value)
        }
    }

    @Test
    fun theMarkIsWrittenBeforeAnythingOfTheAnswerIsUsed() = runBlocking<Unit> {
        val cache = Watching()
        val r = ItemRig(cache)
        val held = r.id()
        r.serve(r.itemRow(held, r.personal, r.personalKey, r.doc.copy(name = "held"), rev = 6))
        r.engine.sync().ok()
        val cursor = r.cache.cursor()
        val reportsBefore = r.keys.reports.size
        val trailBefore = r.keys.trail.size
        var seen: Triple<Long, Int, Set<String>>? = null
        cache.atMark = { seen = Triple(r.cache.cursor(), r.keys.reports.size, r.names()) }
        val big = cursor + 1_000_000_000L
        r.server.queue.add(r.response(big, items = listOf(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "in the answer"), rev = big))).copy(lastJumpRev = big))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure())
        assertEquals(Triple(cursor, reportsBefore, setOf("held")), seen, "at the mark: the cursor not moved, the trust engine not told, no row applied")
        assertEquals(reportsBefore, r.keys.reports.size, "and the trust engine is never told")
        assertTrue(r.keys.trail.drop(trailBefore).none { it == "served" })
        assertEquals(listOf(cursor), r.server.pullsSince.takeLast(1), "one pull, no fetch of the full list after it")
    }

    @Test
    fun aStopOfTheProgramBetweenNoticingAndTheMarkLeavesNoMarkAndNothingAppliedAndTheNextStartLooksAgain() = runBlocking<Unit> {
        val cache = Watching()
        val r = ItemRig(cache)
        val held = r.id()
        r.serve(r.itemRow(held, r.personal, r.personalKey, r.doc.copy(name = "held"), rev = 6))
        r.engine.sync().ok()
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        val answer = r.response(big, items = listOf(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "in the answer"), rev = big))).copy(lastJumpRev = big)
        r.server.queue.add(answer)
        cache.failNext = true
        assertFailsWith<IllegalStateException> { r.engine.sync() }
        assertNull(r.mark(), "no mark")
        assertEquals(cursor, r.cache.cursor(), "and nothing of the answer applied")
        assertEquals(setOf("held"), r.names())
        assertFalse(r.engine.halted, "no mark, so this engine is not halted either")

        // The next start finds no mark, and looks again: the same answer stops it, with the mark.
        val again = r.restarted()
        assertFalse(again.halted)
        again.hydrate()
        r.server.queue.add(answer)
        assertEquals(ItemFailure.Halted, again.sync().failure())
        assertEquals("$cursor $big", r.mark())
        assertEquals(setOf("held"), again.items().mapTo(HashSet()) { it.doc.name })
        assertTrue(r.restarted().halted, "an engine over the marked copy is halted from its start")
    }

    /**
     * The mark comes first, then the halt: when the mark cannot be written, this engine is not halted, and its own next
     * sync looks at the answer again and stops with the mark.
     */
    @Test
    fun aMarkThatCannotBeWrittenLeavesThisEngineLiveAndItsNextSyncLooksAgain() = runBlocking<Unit> {
        val cache = Watching()
        val r = ItemRig(cache)
        val cursor = r.cache.cursor()
        val big = cursor + 1_000_000_000L
        val answer = r.response(big, items = listOf(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "in the answer"), rev = big))).copy(lastJumpRev = big)
        r.server.queue.add(answer)
        cache.failNext = true
        assertFailsWith<IllegalStateException> { r.engine.sync() }
        assertNull(r.mark())
        assertFalse(r.engine.halted, "no mark, so this engine is not halted")
        assertFalse(r.engine.stoppedAtJump)
        assertEquals(cursor, r.cache.cursor())
        val pulls = r.server.pullsSince.size
        r.server.queue.add(answer)
        assertEquals(ItemFailure.Halted, r.engine.sync().failure(), "the same engine looks again, and stops")
        assertEquals(listOf(cursor), r.server.pullsSince.drop(pulls), "its next sync pulled again, from the same cursor")
        assertEquals("$cursor $big", r.mark())
        assertTrue(r.engine.halted && r.engine.stoppedAtJump)
        assertEquals(emptySet<String>(), r.names(), "nothing of the answer was applied")
    }

    /**
     * The most negative 64-bit number as the served `rev` is a counter that went back: the rollback notice, no stop and
     * no mark. The number of the last jump beside it is negative too, below the cursor, so it is no stop either (on the
     * wire a negative number is not served at all). A twin served the same `rev` with that number above its cursor stops.
     */
    @Test
    fun theMostNegativeNumberIsARollbackNotAStop() = runBlocking<Unit> {
        val twin = ItemRig()
        twin.server.queue.add(twin.response(Long.MIN_VALUE).copy(lastJumpRev = twin.cache.cursor() + 1))
        assertEquals(ItemFailure.Halted, twin.engine.sync().failure(), "the twin, served the number above its cursor, stops")

        val r = ItemRig()
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(Long.MIN_VALUE).copy(lastJumpRev = Long.MIN_VALUE))
        val f = r.engine.sync().failure()
        assertTrue(f is ItemFailure.Rollback, "Long.MIN_VALUE is a rollback: got $f")
        assertNull(r.mark(), "no mark")
        assertFalse(r.engine.halted || r.engine.stoppedAtJump, "no stop")
        assertEquals(cursor, r.cache.cursor())
        assertTrue(r.engine.notices().any { it.kind == ItemNotice.ROLLBACK }, "the rollback notice")
    }

    @Test
    fun anEngineOverAMarkedCopySendsNothingAndChangesNothing() = runBlocking<Unit> {
        val r = ItemRig()
        val cursor = r.cache.cursor()
        r.server.queue.add(r.response(cursor + 1_000_000_000L).copy(lastJumpRev = cursor + 1_000_000_000L))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure())
        val calls = r.server.calls
        val again = r.restarted()
        assertTrue(again.halted && again.stoppedAtJump)
        again.hydrate()
        assertEquals(ItemFailure.Halted, again.sync().failure())
        assertEquals(ItemFailure.Halted, again.save(null, r.doc.copy(name = "new")).failure(), "no write")
        assertEquals(calls, r.server.calls, "nothing was sent")
        assertEquals(cursor, r.cache.cursor())
    }
}
