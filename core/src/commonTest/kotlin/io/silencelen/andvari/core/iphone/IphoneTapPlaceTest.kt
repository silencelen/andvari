package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A tap is offered by exactly one row of the newest list, at its place: two rows of one list that claim one offer are
 * neither of them offered, the place of a row (at the top, inside a question's body or answers, inside a notice) is part
 * of what is offered, and a tap built outside a list read is never offered.
 */
class IphoneTapPlaceTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private fun press(b: RowsBed, id: String, log: MutableList<String>, tag: String) =
        b.form.press(id, t(id), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run -> log += "$tag:$id"; run.done() }

    private fun ask(b: RowsBed, id: String, body: List<IphoneRow>, log: MutableList<String>, tag: String) =
        IphoneRow.Ask(id, t(id), body, press(b, "$id.yes", log, tag), press(b, "$id.no", log, tag), true)

    @Test
    fun twoPressesOfOneIdInOneListAreNeitherOffered() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val l = b.form.list("place:a", false, false, false) { listOf(press(b, "p", log, "first"), press(b, "p", log, "second")) }
        val (first, second) = l.rows.filterIsInstance<IphoneRow.Press>()
        first.tap.press(emptyMap())
        assertEquals(emptyList(), log.toList(), "a tap of the first row runs no action")
        second.tap.press(emptyMap())
        assertEquals(emptyList(), log.toList(), "a tap of the second row runs no action")
    }

    @Test
    fun aPressAndABackOfOneIdInOneListAreTwoOffers() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val l = b.form.list("place:a", false, false, false) {
            listOf(press(b, "p", log, "press"), b.form.back("p", t("p"), true) { log += "back:p" })
        }
        l.rows.filterIsInstance<IphoneRow.Press>().single().tap.press(emptyMap())
        l.rows.filterIsInstance<IphoneRow.Back>().single().tap.press(emptyMap())
        assertEquals(listOf("press:p", "back:p"), log.toList(), "each acts as itself")
    }

    @Test
    fun aPressHeldFromTheTopDoesNothingWhereTheNewestListHasItOnlyInsideAQuestionsBody() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val a = b.form.list("place:a", false, false, false) { listOf(press(b, "p", log, "old")) }
        b.form.list("place:a", false, false, false) { listOf(ask(b, "q", listOf(press(b, "p", log, "new")), log, "new")) }
        a.rows.filterIsInstance<IphoneRow.Press>().single().tap.press(emptyMap())
        assertEquals(emptyList(), log.toList())
    }

    @Test
    fun aPressHeldFromInsideAQuestionsBodyDoesNothingWhereTheNewestListHasItOnlyAtTheTop() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val a = b.form.list("place:a", false, false, false) { listOf(ask(b, "q", listOf(press(b, "p", log, "old")), log, "old")) }
        b.form.list("place:a", false, false, false) { listOf(press(b, "p", log, "new")) }
        b.row<IphoneRow.Press>(a, "p").tap.press(emptyMap())
        assertEquals(emptyList(), log.toList())
    }

    @Test
    fun aNoticesDismissHeldDoesNothingWhereTheNewestListHasThatIdAsAPressAtTheTop() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val a = b.form.list("place:a", false, false, false) {
            listOf(IphoneRow.Notice("n", t("n"), IphoneTone.PLAIN, false, press(b, "n.close", log, "old"), null))
        }
        b.form.list("place:a", false, false, false) { listOf(press(b, "n.close", log, "new")) }
        b.row<IphoneRow.Press>(a, "n.close").tap.press(emptyMap())
        assertEquals(emptyList(), log.toList())
    }

    @Test
    fun aPressThatStaysAtItsPlaceAcrossTwoReadsStillActsOnce() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val a = b.form.list("place:a", false, false, false) { listOf(press(b, "p", log, "old")) }
        b.form.list("place:a", false, false, false) { listOf(press(b, "p", log, "new")) }
        a.rows.filterIsInstance<IphoneRow.Press>().single().tap.press(emptyMap())
        assertEquals(listOf("new:p"), log.toList(), "it acts once, as the newest list's press")
    }

    @Test
    fun aPressInsideAQuestionsBodyStillActsAfterTheSameQuestionIsReadAgain() {
        val b = RowsBed()
        val log = ArrayList<String>()
        val a = b.form.list("place:a", false, false, false) { listOf(ask(b, "q", listOf(press(b, "p", log, "old")), log, "old")) }
        b.form.list("place:a", false, false, false) { listOf(ask(b, "q", listOf(press(b, "p", log, "new")), log, "new")) }
        b.row<IphoneRow.Press>(a, "p").tap.press(emptyMap())
        b.row<IphoneRow.Press>(a, "q.yes").tap.press(emptyMap())
        assertEquals(listOf("new:p", "new:q.yes"), log.toList())
    }

    @Test
    fun aTapBuiltOutsideAnyListReadDoesNothing() {
        val b = RowsBed()
        val log = ArrayList<String>()
        b.form.list("place:a", false, false, false) { emptyList() }
        val outside = press(b, "p", log, "outside")
        outside.tap.press(emptyMap())
        assertEquals(emptyList(), log.toList())
    }

    @Test
    fun noListTheProductBuildsHasTwoRowsThatClaimOneOffer() {
        val b = RowsBed()
        val lists = (0 until b.screens.galleryPages).map { b.screens.gallery(it) } + b.screens.rows
        assertEquals(b.screens.galleryPages + 1, lists.size, "the gallery's pages and the screen on show")
        for (l in lists) {
            val claims = ArrayList<List<String>>()
            placed(l.rows, listOf("top")) { r, place ->
                val offer = when (r) {
                    is IphoneRow.Press -> r.tap.offer
                    is IphoneRow.Back -> r.tap.offer
                    is IphoneRow.Pick -> r.tap.offer
                    is IphoneRow.Scan -> r.read.offer
                    else -> null
                }
                if (offer != null) claims += offer + place
            }
            val twice = claims.groupBy { it }.filterValues { it.size > 1 }.keys
            assertTrue(twice.isEmpty(), "${l.screenKey}: two rows claim $twice")
        }
    }

    /** Every row of [rows] with its place, told here from the shape of the rows alone. */
    private fun placed(rows: List<IphoneRow>, place: List<String>, each: (IphoneRow, List<String>) -> Unit) {
        for (r in rows) {
            each(r, place)
            when (r) {
                is IphoneRow.Ask -> {
                    placed(r.body, listOf("body", r.id), each)
                    each(r.yes, listOf("yes", r.id))
                    each(r.no, listOf("no", r.id))
                }
                is IphoneRow.Notice -> {
                    r.dismiss?.let { each(it, listOf("dismiss", r.id)) }
                    r.action?.let { each(it, listOf("action", r.id)) }
                }
                else -> Unit
            }
        }
    }
}
