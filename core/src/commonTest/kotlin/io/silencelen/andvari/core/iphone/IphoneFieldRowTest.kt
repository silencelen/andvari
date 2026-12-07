package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A field row: the label over the value, with up to two presses held by the row. A hidden value is the mask and nothing
 * else; the presses inside the row are offered and reached as the presses inside a notice are.
 */
class IphoneFieldRowTest {
    private fun t(s: String) = IphoneText.Plain(s)

    /** Counts the runs of the eye press and the texts the clip press made. */
    private class Counts {
        var eyes = 0
        var clips = 0
    }

    private fun eye(f: IphoneForm, c: Counts, id: String = "f.eye", enabled: Boolean = true): IphoneRow.Press =
        f.press(id, t("eye"), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            c.eyes++
            run.done()
        }

    private fun clip(f: IphoneForm, c: Counts, id: String = "f.clip", enabled: Boolean = true): IphoneRow.Press =
        f.clipPress(id, t("clip"), null, IphonePressStyle.QUIET, enabled, { 20_000L }) {
            c.clips++
            HELD
        }

    /** Every text the row itself carries and the texts of the presses it holds. */
    private fun textsOf(r: IphoneRow.Field): List<IphoneText> =
        listOf(r.label, r.value) + listOfNotNull(r.eyePress, r.clipPress).flatMap { listOfNotNull(it.label, it.under) }

    @Test
    fun aHiddenValueIsTheMaskAndTheRowHoldsNoOtherText() {
        val b = RowsBed()
        val c = Counts()
        val r = b.form.secretField("f", t("label"), null, false, eye(b.form, c), clip(b.form, c))
        assertEquals(IphoneItemRows.MASK, assertIs<IphoneText.Plain>(r.value).text)
        assertTrue(r.masked)
        val texts = textsOf(r).map { it.shown() }
        assertFalse(texts.any { it.contains(HELD) }, "no text of the row holds the value: $texts")
        assertEquals(0, c.clips, "the clip text is not made by building the row")
        b.crashes.none()
    }

    @Test
    fun aShownValueIsItsTextAndAPlainFieldIsNeverMasked() {
        val b = RowsBed()
        val c = Counts()
        val shown = b.form.secretField("f", t("label"), t(HELD), true, eye(b.form, c))
        assertEquals(HELD, assertIs<IphoneText.Plain>(shown.value).text)
        assertFalse(shown.masked)
        assertTrue(shown.mono)
        val plain = b.form.field("p", t("label"), t("value"), false)
        assertFalse(plain.masked)
        assertEquals("value", assertIs<IphoneText.Plain>(plain.value).text)
        assertNull(plain.eyePress)
        assertNull(plain.clipPress)
        assertFalse(plain.clipDone)
    }

    @Test
    fun theValueIdIsTheRowsIdWithValueAndThePressesKeepTheirIds() {
        val b = RowsBed()
        val c = Counts()
        val r = b.form.secretField("f", t("label"), null, false, eye(b.form, c, "e1"), clip(b.form, c, "c1"), clipDone = true)
        assertEquals("f.value", r.valueId)
        assertEquals("e1", r.eyePress?.id)
        assertEquals("c1", r.clipPress?.id)
        assertTrue(r.clipDone)
        assertEquals("p.value", b.form.field("p", t("label"), t("value"), false).valueId)
    }

    @Test
    fun theInnerPressesAreReachedOnceEachThroughTheForm() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val l = f.list("field:taps", false, false, false) {
            listOf(f.secretField("f", t("label"), null, false, eye(f, c), clip(f, c)))
        }
        b.row<IphoneRow.Press>(l, "f.eye").tap.press(emptyMap())
        assertEquals(1, c.eyes, "the eye press ran once")
        assertEquals(0, c.clips, "the eye press made no clip")
        val made = assertNotNull(b.row<IphoneRow.Press>(l, "f.clip").tap.clip(), "the clip press gives its text at the tap")
        assertEquals(HELD, made.text)
        assertEquals(1, c.clips, "the clip text was made once")
        assertEquals(1, c.eyes, "the clip press ran no eye")
        val bare = f.list("field:taps", false, false, false) { listOf(f.field("bare", t("label"), t("value"), false)) }
        assertEquals(listOf("bare"), b.all(bare).map { it.id }, "a field with no press offers no press")
        b.crashes.none()
    }

    @Test
    fun theMakersRefuseAClipDoneWithoutClipAPlainPressAsClipAndAClipPressAsEye() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        assertFailsWith<IllegalArgumentException>("done without a clip press") { f.field("p", t("label"), t("value"), false, null, true) }
        assertFailsWith<IllegalArgumentException>("a plain press as the clip press") { f.field("p", t("label"), t("value"), false, eye(f, c)) }
        assertFailsWith<IllegalArgumentException>("a clip press as the eye press") { f.secretField("s", t("label"), null, false, clip(f, c)) }
        assertFailsWith<IllegalArgumentException>("done without a clip press, hidden") { f.secretField("s", t("label"), null, false, eye(f, c), null, true) }
    }

    @Test
    fun anInnerPressThatIsNotEnabledTakesNoTapAsItsOwnRowTakesNone() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val inside = f.list("field:off", false, false, false) {
            listOf(f.secretField("f", t("label"), null, false, eye(f, c, enabled = false), clip(f, c, enabled = false)))
        }
        b.row<IphoneRow.Press>(inside, "f.eye").tap.press(emptyMap())
        assertNull(b.row<IphoneRow.Press>(inside, "f.clip").tap.clip())
        val alone = f.list("field:off", false, false, false) { listOf(eye(f, c, enabled = false), clip(f, c, enabled = false)) }
        b.row<IphoneRow.Press>(alone, "f.eye").tap.press(emptyMap())
        assertNull(b.row<IphoneRow.Press>(alone, "f.clip").tap.clip())
        assertEquals(0, c.eyes, "no eye ran")
        assertEquals(0, c.clips, "no clip text made")
        b.crashes.none()
    }

    /** Two rows that claim one press at one place: neither is offered, inside two fields as for two rows of their own. */
    @Test
    fun twoFieldsOfOneIdWithOnePressIdOfferNeitherAsTwoRowsDo() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val fields = f.list("field:twice", false, false, false) {
            listOf(f.secretField("f", t("label"), null, false, eye(f, c)), f.secretField("f", t("label"), null, false, eye(f, c)))
        }
        val inFields = b.all(fields).filter { it.id == "f.eye" }
        assertEquals(2, inFields.size, "the bed: the press is drawn twice")
        for (p in inFields) assertIs<IphoneRow.Press>(p).tap.press(emptyMap())
        val rows = f.list("field:twice", false, false, false) { listOf(eye(f, c), eye(f, c)) }
        for (p in b.all(rows).filter { it.id == "f.eye" }) assertIs<IphoneRow.Press>(p).tap.press(emptyMap())
        assertEquals(0, c.eyes, "neither press ran, in the fields or as rows of their own")
        // One field of that id and the press of that id as a row of its own stand at two places: each is reached.
        val apart = f.list("field:twice", false, false, false) { listOf(f.secretField("f", t("label"), null, false, eye(f, c)), eye(f, c)) }
        for (p in b.all(apart).filter { it.id == "f.eye" }) assertIs<IphoneRow.Press>(p).tap.press(emptyMap())
        assertEquals(2, c.eyes, "each press at its own place ran once")
        b.crashes.none()
    }

    private companion object {
        const val HELD = "held-word-5c"
    }
}
