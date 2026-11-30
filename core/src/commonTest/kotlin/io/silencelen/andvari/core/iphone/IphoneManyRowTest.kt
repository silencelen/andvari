package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * A row that holds an ordered list of entries ([IphoneRow.Many]): an entry's tap is told apart by its row's id and its
 * own id, never by its position, and goes through the same checks as every other tap of the form.
 */
class IphoneManyRowTest {
    private fun t(s: String) = IphoneText.Plain(s)

    /** The one entry [id] of the row [row] of [l]. */
    private fun entryOf(b: RowsBed, l: IphoneRowList, row: String, id: String): IphoneEntry =
        b.row<IphoneRow.Many>(l, row).entries.single { it.id == id }

    /** A row [row] of one entry for each of [ids], each of whose taps adds its own id to [acted] and ends its run. */
    private fun rowOf(f: IphoneForm, row: String, ids: List<String>, acted: MutableList<String>, enabled: (String) -> Boolean = { true }) =
        f.many(row, ids.map { id -> f.entry(row, id, t(id), t("$id under"), enabled(id)) { r -> acted += id; r.done() } })

    /**
     * The entries of a build into itself, with a hard end: from the 50th on, [open] says no, so that a form that lets a
     * build tap into a build again ends with a red case instead of looping.
     */
    private class Bound {
        var n = 0
            private set

        fun open(): Boolean = ++n < 50
    }

    private fun clean(b: RowsBed) {
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    // ---- 1: the entry, not the position ----

    @Test
    fun aKeptEntryTapActsOnItsOwnEntryAfterOneAboveItWentAndAfterANewOrder() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        var ids = listOf("a", "b", "c", "d")
        val l = f.list("many:moved", false, false, false) { listOf(rowOf(f, "m", ids, acted)) }
        val kept = entryOf(b, l, "m", "c").tap

        ids = listOf("b", "c", "d")
        kept.press(emptyMap())
        assertEquals(listOf("c"), acted, "one entry fewer above it: the same entry acts")

        ids = listOf("c", "d", "b")
        kept.press(emptyMap())
        assertEquals(listOf("c", "c"), acted, "the entries in another order: the same entry acts")
        clean(b)
    }

    // ---- 2: an entry the list no longer holds ----

    @Test
    fun aKeptEntryTapTheListBuiltNowNoLongerHoldsDoesNothingAndTellsTheChangeOnce() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        var ids = listOf("a", "b", "c")
        val l = f.list("many:gone", false, false, false) { listOf(rowOf(f, "m", ids, acted)) }
        val kept = entryOf(b, l, "m", "b").tap

        ids = listOf("a", "c")
        b.calls = 0
        kept.press(emptyMap())
        assertEquals(emptyList(), acted, "nothing acts")
        assertEquals(1, b.calls, "the change is told once")
        clean(b)
    }

    // ---- 3: one id twice ----

    @Test
    fun twoEntriesOfOneIdInOneRowNeitherActs() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val l = f.list("many:twice", false, false, false) { listOf(rowOf(f, "m", listOf("x", "x", "y"), acted)) }
        val twins = b.row<IphoneRow.Many>(l, "m").entries.filter { it.id == "x" }
        assertEquals(2, twins.size)
        for (e in twins) e.tap.press(emptyMap())
        assertEquals(emptyList(), acted, "neither of the two acts")
        entryOf(b, l, "m", "y").tap.press(emptyMap())
        assertEquals(listOf("y"), acted, "the entry of its own id in the same row acts")
        clean(b)
    }

    @Test
    fun oneEntryIdInTwoRowsOfDifferentIdsActsAsItsOwnInEach() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        fun row(row: String) = f.many(row, listOf(f.entry(row, "x", t("x"), null, true) { r -> acted += "$row/x"; r.done() }))
        val l = f.list("many:rows", false, false, false) { listOf(row("one"), row("two")) }
        entryOf(b, l, "two", "x").tap.press(emptyMap())
        entryOf(b, l, "one", "x").tap.press(emptyMap())
        assertEquals(listOf("two/x", "one/x"), acted, "each acts as its own row's entry")
        clean(b)
    }

    // ---- 4: another key, a disabled entry ----

    @Test
    fun nothingActsAfterTheFormFollowedAnotherKey() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val l = f.list("many:first", false, false, false) { listOf(rowOf(f, "m", listOf("a"), acted)) }
        val kept = entryOf(b, l, "m", "a").tap
        f.list("many:second", false, false, false) { emptyList() }
        kept.press(emptyMap())
        assertEquals(emptyList(), acted)
        clean(b)
    }

    @Test
    fun aDisabledEntryDoesNotAct() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val l = f.list("many:off", false, false, false) { listOf(rowOf(f, "m", listOf("a", "b"), acted) { it != "a" }) }
        assertEquals(false, entryOf(b, l, "m", "a").enabled)
        entryOf(b, l, "m", "a").tap.press(emptyMap())
        assertEquals(emptyList(), acted)
        clean(b)
    }

    @Test
    fun anEntryEnabledAtTheReadAndDisabledInTheListBuiltNowDoesNotAct() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        var on = true
        val l = f.list("many:turned", false, false, false) { listOf(rowOf(f, "m", listOf("a"), acted) { on }) }
        val kept = entryOf(b, l, "m", "a").tap
        on = false
        b.calls = 0
        kept.press(emptyMap())
        assertEquals(emptyList(), acted)
        assertEquals(1, b.calls, "the change is told once")
        clean(b)
    }

    // ---- 5: none, and many ----

    @Test
    fun aRowOfNoEntriesBuildsAndReads() {
        val b = RowsBed()
        val f = b.form
        val l = f.list("many:none", false, false, false) { listOf(f.many("m", emptyList())) }
        assertTrue(b.row<IphoneRow.Many>(l, "m").entries.isEmpty())
        clean(b)
    }

    @Test
    fun aRowOfFiveThousandEntriesReadsAndOneTapActsWithTwoBuildsInsideABound() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val ids = (0 until 5_000).map { "e$it" }
        var builds = 0
        val start = TimeSource.Monotonic.markNow()
        val l = f.list("many:long", false, false, false) {
            builds++
            listOf(rowOf(f, "m", ids, acted))
        }
        assertEquals(5_000, b.row<IphoneRow.Many>(l, "m").entries.size)
        entryOf(b, l, "m", "e4321").tap.press(emptyMap())
        val took = start.elapsedNow()
        assertEquals(listOf("e4321"), acted)
        assertEquals(2, builds, "one build for the read and one for the tap")
        assertTrue(took < 1_500.milliseconds, "a read and a tap of 5,000 entries took $took")
        clean(b)
    }

    // ---- 6: from inside a build ----

    @Test
    fun anEntryTapFromInsideABuildDoesNothingAndTheNextHonestTapActs() {
        val b = RowsBed()
        val f = b.form
        var building = false
        var acted = 0
        var insideBuild = 0
        var kept: IphoneTap? = null
        val bound = Bound()
        val l = f.list("many:inside", false, false, false) {
            building = true
            if (bound.open()) kept?.press(emptyMap())
            building = false
            listOf(f.many("m", listOf(f.entry("m", "a", t("a"), null, true) { r -> acted++; if (building) insideBuild++; r.done() })))
        }
        kept = entryOf(b, l, "m", "a").tap
        b.calls = 0
        val result = runCatching { assertNotNull(kept).press(emptyMap()) }
        assertTrue(result.isSuccess, "nothing thrown out of the tap")
        assertEquals(2, bound.n, "one build for the read and one for the tap, none from inside a build")
        assertEquals(0, insideBuild, "the action is not called from inside the build")
        assertEquals(1, acted, "the tap itself acts once, outside the build")
        assertEquals(2, b.calls, "its start and its end only: the tap inside the build tells nothing")

        assertNotNull(kept).press(emptyMap())
        assertEquals(2, acted, "the next honest tap acts")
        assertEquals(0, insideBuild)
        clean(b)
    }

    // ---- 7: one run in flight for each entry ----

    @Test
    fun aSecondTapOnAnEntryWhoseRunIsInFlightDoesNothingWhileAnotherEntryActs() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val runs = HashMap<String, IphoneRun>()
        val l = f.list("many:flight", false, false, false) {
            listOf(f.many("m", listOf("a", "b").map { id -> f.entry("m", id, t(id), null, true) { r -> acted += id; runs[id] = r } }))
        }
        val a = entryOf(b, l, "m", "a").tap
        val other = entryOf(b, l, "m", "b").tap

        a.press(emptyMap())
        a.press(emptyMap())
        assertEquals(listOf("a"), acted, "a second tap before the run ended does nothing")
        other.press(emptyMap())
        assertEquals(listOf("a", "b"), acted, "another entry acts")

        assertNotNull(runs["a"]).done()
        a.press(emptyMap())
        assertEquals(listOf("a", "b", "a"), acted, "once its run ended, the entry acts again")
        clean(b)
    }
}
