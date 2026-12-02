package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An input that starts with a text: its row holds a tap and no text, and the tap asks the reader of its id in the newest
 * list read, at the call only, while the form holds the tap and that list draws exactly one input of that id with a
 * start. Anything else answers null and asks no reader.
 */
class IphoneFormStartTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private val inputsPage = 3

    /** A reader that counts its calls and answers [answer]. */
    private class Reader(private val answer: String?) {
        var calls = 0

        fun read(): String? {
            calls++
            return answer
        }
    }

    private fun input(form: IphoneForm, id: String, kind: IphoneInputKind = IphoneInputKind.PLAIN, start: (() -> String?)?): IphoneRow.Input =
        form.input(id, t(id), kind, false, false, false, !kind.secret, null, start = start)

    private fun startOf(b: RowsBed, list: IphoneRowList, id: String): IphoneStartTap = assertNotNull(b.row<IphoneRow.Input>(list, id).start, "$id: a start")

    /** Attack: the reader asked when the list is built, or the tap answering anything but the reader's answer. */
    @Test
    fun anInputOnShowAnswersItsReaderAtTheAskAndNotAtTheBuild() {
        val b = RowsBed()
        val r = Reader("Ada")
        val reader: () -> String? = r::read
        fun read() = b.form.list("start:one", false, false, false) { listOf(input(b.form, "name", start = reader)) }
        val list = read()
        assertEquals(0, r.calls, "the build asks nothing")
        val tap = startOf(b, list, "name")
        assertEquals(0, r.calls, "the row asks nothing")
        assertEquals("Ada", tap.start())
        assertEquals(1, r.calls, "asked once, at the call")
        read()
        assertEquals(1, r.calls, "a read again asks nothing")
        assertEquals("Ada", tap.start(), "the tap of an earlier read of the same screen answers through the newest list")
        assertEquals(2, r.calls)
        b.crashes.none()
    }

    /** Attack: a tap of a form dropped since answering, or asking its reader. */
    @Test
    fun aTapOfAnEarlierFormAnswersNothingAndAsksNothing() {
        val b = RowsBed()
        val r = Reader("Ada")
        val reader: () -> String? = r::read
        fun read(key: String) = b.form.list(key, false, false, false) { listOf(input(b.form, "name", start = reader)) }
        val old = startOf(b, read("start:a"), "name")
        read("start:b")
        assertNull(old.start(), "another screen was read since")
        val again = read("start:a")
        assertNull(old.start(), "the screen was left and read again")
        assertEquals(0, r.calls, "no reader was asked")
        assertEquals("Ada", startOf(b, again, "name").start(), "the tap of the newest read answers")
        assertEquals(1, r.calls)
        b.crashes.none()
    }

    /** Attack: a tap answering while the screen on show is of another key. */
    @Test
    fun aTapAfterTheScreenOnShowChangedAnswersNothing() {
        val b = RowsBed()
        var shown = "start:a"
        val form = IphoneForm(b.m, { shown }, {}, {})
        val r = Reader("Ada")
        val reader: () -> String? = r::read
        val tap = startOf(b, form.list("start:a", false, false, false) { listOf(input(form, "name", start = reader)) }, "name")
        shown = "start:other"
        assertNull(tap.start(), "another screen on show")
        assertEquals(0, r.calls, "no reader was asked")
        shown = "start:a"
        assertEquals("Ada", tap.start(), "its screen on show again")
        assertEquals(1, r.calls)
        b.crashes.none()
    }

    /** Attack: a tap answering for an input the newest list no longer draws, or draws without a start. */
    @Test
    fun aTapWhoseInputTheNewestListDrawsNotOrWithoutAStartAnswersNothing() {
        val b = RowsBed()
        val r = Reader("Ada")
        val reader: () -> String? = r::read
        var drawn = true
        var started = true
        fun read() = b.form.list("start:drawn", false, false, false) {
            if (drawn) listOf(input(b.form, "name", start = if (started) reader else null)) else emptyList()
        }
        val tap = startOf(b, read(), "name")
        drawn = false
        read()
        assertNull(tap.start(), "the newest list draws no such input")
        drawn = true
        started = false
        val bare = read()
        assertNull(b.row<IphoneRow.Input>(bare, "name").start, "the bed: drawn without a start")
        assertNull(tap.start(), "the newest list draws the input without a start")
        assertEquals(0, r.calls, "no reader was asked")
        started = true
        read()
        assertEquals("Ada", tap.start(), "drawn with a start again")
        assertEquals(1, r.calls)
        b.crashes.none()
    }

    /** Attack: one of two inputs of one id answering, with its own reader or the other's. */
    @Test
    fun anIdDrawnTwiceInOneListAnswersNothing() {
        val b = RowsBed()
        val one = Reader("Ada")
        val two = Reader("Bea")
        val first: () -> String? = one::read
        val second: () -> String? = two::read
        val twice = b.form.list("start:twice", false, false, false) { listOf(input(b.form, "name", start = first), input(b.form, "name", start = second)) }
        val taps = b.all(twice).mapNotNull { (it as? IphoneRow.Input)?.start }
        assertEquals(2, taps.size, "the bed: two inputs with a start")
        for (tap in taps) assertNull(tap.start(), "two inputs of one id")
        val mixed = b.form.list("start:twice", false, false, false) { listOf(input(b.form, "name", start = first), input(b.form, "name", start = null)) }
        val left = b.all(mixed).mapNotNull { (it as? IphoneRow.Input)?.start }
        assertEquals(1, left.size, "the bed: one of the two with a start")
        for (tap in left + taps) assertNull(tap.start(), "one input of the id with a start and one without")
        assertEquals(0, one.calls + two.calls, "no reader was asked")
        b.crashes.none()
    }

    /** Attack: a reader's throw leaving the form, said twice or not at all, or stopping a later ask. */
    @Test
    fun aReaderThatThrowsAnswersNothingIsSaidOnceAndTheNextAskWorks() {
        val b = RowsBed()
        var fail = true
        var calls = 0
        val list = b.form.list("start:fault", false, false, false) {
            listOf(
                input(b.form, "name") {
                    calls++
                    if (fail) throw IllegalStateException() else "Ada"
                },
            )
        }
        assertNull(b.m.wentWrong.value, "the bed: nothing is said yet")
        val tap = startOf(b, list, "name")
        assertNull(tap.start(), "a reader that throws answers nothing")
        val said = assertNotNull(b.m.wentWrong.value, "the fault is said")
        fail = false
        assertEquals("Ada", tap.start(), "the next ask works")
        assertSame(said, b.m.wentWrong.value, "the fault is said once")
        assertEquals(2, calls)
        b.crashes.none()
    }

    /** Attack: a secret kind refused a start, or echoed because it has one. */
    @Test
    fun aSecretKindMayStartWithATextAndIsStillNotEchoed() {
        for (kind in IphoneInputKind.entries.filter { it.secret }) {
            val b = RowsBed()
            val list = b.form.list("start:secret", false, false, false) {
                listOf(b.form.input("pw", t("pw"), kind, false, true, false, true, null) { "k9-start" })
            }
            val row = b.row<IphoneRow.Input>(list, "pw")
            assertFalse(row.echo, "$kind: the row refuses an echo")
            assertNull(row.tap, "$kind: no echo's tap")
            assertEquals("k9-start", assertNotNull(row.start, "$kind: a start").start(), "$kind: the start answers")
            assertTrue(b.form.keptTexts.isEmpty(), "$kind: the form keeps no text")
            b.crashes.none()
        }
    }

    /** Attack: a start's tap on an input built without one, or a start changing another value of the row. */
    @Test
    fun anInputWithoutAStartHasNoStartAndIsOtherwiseTheSame() {
        val b = RowsBed()
        val label = t("x")
        val list = b.form.list("start:same", false, false, false) {
            listOf(
                b.form.input("a", label, IphoneInputKind.EMAIL, true, true, true, true, "b"),
                b.form.input("b", label, IphoneInputKind.EMAIL, true, true, true, true, "b") { "Ada" },
                b.form.input("c", label, IphoneInputKind.EMAIL, true, true, true, true, "b", start = null),
            )
        }
        val plain = b.row<IphoneRow.Input>(list, "a")
        val started = b.row<IphoneRow.Input>(list, "b")
        val none = b.row<IphoneRow.Input>(list, "c")
        assertNull(plain.start, "no start given")
        assertNull(none.start, "a null start given")
        assertNotNull(started.start, "a start given")
        for (other in listOf(started, none)) {
            assertEquals(
                listOf(plain.label, plain.kind, plain.mono, plain.eye, plain.strength, plain.echo, plain.reset, plain.returnKey, plain.tap != null),
                listOf(other.label, other.kind, other.mono, other.eye, other.strength, other.echo, other.reset, other.returnKey, other.tap != null),
                "${other.id}: every other value as without a start",
            )
        }
        b.crashes.none()
    }

    /** Attack: the gallery's started input missing, drawn twice or on another page, or another input given a start. */
    @Test
    fun theGalleryDrawsTheStartedInputOnceOnTheInputsPage() {
        val b = RowsBed()
        for ((n, page) in b.pages().withIndex()) {
            val started = b.all(page).filterIsInstance<IphoneRow.Input>().filter { it.start != null }.map { it.id }
            assertEquals(if (n == inputsPage) listOf("inputs.start", "inputs.lines") else emptyList(), started, "page $n: the inputs with a start")
        }
        val inputs = b.screens.gallery(inputsPage)
        val ids = b.all(inputs).map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no id twice on the inputs page")
        val row = b.row<IphoneRow.Input>(inputs, "inputs.start")
        assertEquals(IphoneInputKind.PLAIN, row.kind)
        assertFalse(row.echo, "not echoed")
        assertNull(row.tap, "no echo's tap")
        assertEquals(IphoneGallery.START_TEXT, assertNotNull(row.start, "a start").start(), "the gallery's own start text")
        b.crashes.none()
    }
}
