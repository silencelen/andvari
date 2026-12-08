package io.silencelen.andvari.core.iphone

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A press that asks the phone for one file the person chooses: its tap gives the room the phone may read, and each of
 * its three answers starts the press's run as a press does, once, with what came. Bytes that start no run, or that are
 * longer than the room, are overwritten with zeros before the call returns. Nothing else of the form's presses moves.
 */
class IphoneFormAskFileTest {
    private val pressesPage = 2

    private fun filled(n: Int, b: Byte = 7) = ByteArray(n) { b }

    private fun zeros(a: ByteArray) = a.all { it == 0.toByte() }

    /** A form whose screen on show is [shown], with one press that asks a file and one ordinary press. */
    private class Bed(val key: String = "ask:a") {
        val rows = RowsBed()
        var shown = key
        val form = IphoneForm(rows.m, { shown }, {}, {})
        var room = 16L
        var enabled = true
        var offered = true
        val got = ArrayList<IphoneAsked>()
        val runs = ArrayList<IphoneRun>()
        val pressed = ArrayList<Map<String, String>>()

        fun ask() = form.fileAskPress("a", IphoneText.Plain("a"), null, IphonePressStyle.MAIN, enabled, { room }) { asked, run ->
            got += asked
            runs += run
        }

        fun plain() = form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { typed, run ->
            pressed += typed
            run.done()
        }

        fun list(k: String = key): IphoneRowList = form.list(k, false, false, false) { if (offered) listOf(ask(), plain()) else listOf(plain()) }

        fun row(l: IphoneRowList = list()): IphoneRow.Press = rows.row(l, "a")
    }

    // ---- 1: the mark, the room, a chosen file ----

    @Test
    fun aPressThatAsksAFileCarriesTheMarkGivesTheRoomNowAndRunsOnceWithTheChosenFile() {
        val b = Bed()
        val row = b.row()
        assertTrue(row.asksFile, "the press asks a file")
        assertFalse(row.returnsFile)
        assertFalse(row.givesClip)
        assertFalse(row.busy)
        assertFalse(b.rows.row<IphoneRow.Press>(b.list(), "p").asksFile, "an ordinary press does not")
        assertEquals(16L, row.tap.fileRoom())
        b.room = 1024
        assertEquals(1024L, row.tap.fileRoom(), "the room is read at the ask")
        b.room = -5
        assertEquals(0L, row.tap.fileRoom(), "no room below nothing")
        b.room = 3
        val bytes = byteArrayOf(1, 2, 3)
        row.tap.fileChosen("chosen.bin", bytes)
        assertEquals(1, b.got.size, "the action ran once")
        val read = assertIs<IphoneAsked.Read>(b.got.single())
        assertEquals("chosen.bin", read.name)
        assertSame(bytes, read.bytes, "the action gets the very bytes")
        assertContentEquals(byteArrayOf(1, 2, 3), bytes, "bytes within the room are left as they came")
        assertTrue(b.form.running("a"), "in flight")
        assertTrue(b.row().busy, "drawn busy while in flight")
        assertTrue(b.pressed.isEmpty(), "no other press ran")
        b.runs.single().done()
        assertFalse(b.row().busy, "free after the end")
        assertEquals(1, b.got.size)
        b.rows.crashes.none()
    }

    // ---- 2: too large, not read, and bytes over the room ----

    @Test
    fun tooLargeAndNotReadEachRunTheActionOnceWithTheirValue() {
        val b = Bed()
        b.row().tap.fileTooLarge(5_000L)
        assertEquals(5_000L, assertIs<IphoneAsked.TooLarge>(b.got.single()).size)
        assertTrue(b.row().busy, "busy while in flight")
        b.runs.single().done()
        b.row().tap.fileNotRead()
        assertEquals(2, b.got.size, "the second answer ran once")
        assertSame(IphoneAsked.NotRead, b.got[1])
        assertTrue(b.form.running("a"))
        b.runs[1].done()
        assertFalse(b.form.running("a"))
        b.rows.crashes.none()
    }

    @Test
    fun bytesLongerThanTheRoomGiveTooLargeWithTheirLengthAndAreZeroed() {
        val b = Bed()
        b.room = 4
        val over = filled(5)
        b.row().tap.fileChosen("over.bin", over)
        assertEquals(5L, assertIs<IphoneAsked.TooLarge>(b.got.single()).size, "their length")
        assertTrue(zeros(over), "the bytes hold only zeros")
        b.runs.single().done()
        val exact = filled(4)
        b.row().tap.fileChosen("exact.bin", exact)
        assertEquals(4, assertIs<IphoneAsked.Read>(b.got[1]).bytes.size, "a file of the room's length is read")
        assertFalse(zeros(exact))
        b.runs[1].done()
        b.room = 0
        val one = filled(1)
        b.row().tap.fileChosen("one.bin", one)
        assertEquals(1L, assertIs<IphoneAsked.TooLarge>(b.got[2]).size, "no room: any byte is too many")
        assertTrue(zeros(one))
        b.rows.crashes.none()
    }

    // ---- 3: never twice ----

    @Test
    fun aSecondAnswerWhileTheRunIsInFlightStartsNothingAndItsBytesAreZeroed() {
        val b = Bed()
        val kept = b.row().tap
        val first = filled(3, 1)
        kept.fileChosen("first.bin", first)
        assertEquals(1, b.got.size)
        val fresh = b.row().tap
        assertEquals(0L, kept.fileRoom(), "no room while in flight")
        assertEquals(0L, fresh.fileRoom(), "no room while in flight")
        for (tap in listOf(kept, fresh)) {
            val second = filled(3, 2)
            tap.fileChosen("second.bin", second)
            assertTrue(zeros(second), "a second array is zeroed")
            tap.fileTooLarge(9L)
            tap.fileNotRead()
        }
        assertEquals(1, b.got.size, "nothing else started")
        assertContentEquals(filled(3, 1), first, "the first run's bytes are the action's own")
        b.runs.single().done()
        b.row().tap.fileNotRead()
        assertEquals(2, b.got.size, "free again after the end")
        b.rows.crashes.none()
    }

    // ---- 4: refused ----

    /** [tap] may not act: no room, and none of its answers runs the action; chosen bytes are zeroed. */
    private fun refused(b: Bed, tap: IphoneTap, what: String) {
        val before = b.got.size
        assertEquals(0L, tap.fileRoom(), "$what: no room")
        val bytes = filled(3)
        tap.fileChosen("refused.bin", bytes)
        assertTrue(zeros(bytes), "$what: the bytes are zeroed")
        tap.fileTooLarge(9L)
        tap.fileNotRead()
        assertEquals(before, b.got.size, "$what: the action was never called")
        assertFalse(b.form.running("a"), "$what: nothing in flight")
    }

    @Test
    fun aDisabledTapIsRefused() {
        val b = Bed()
        b.enabled = false
        val row = b.row()
        assertTrue(row.asksFile)
        assertFalse(row.enabled)
        refused(b, row.tap, "disabled")
        b.rows.crashes.none()
    }

    @Test
    fun aTapOfAListTheFormNoLongerFollowsIsRefused() {
        val b = Bed()
        val tap = b.row().tap
        b.shown = "ask:other"
        refused(b, tap, "the screen on show moved on")
        b.shown = b.key
        val again = b.row().tap
        b.shown = "ask:b"
        b.list("ask:b")
        refused(b, again, "the form followed another key")
        b.shown = b.key
        b.list()
        refused(b, again, "the form was dropped and read again")
        b.rows.crashes.none()
    }

    @Test
    fun aTapTheNewestListNoLongerOffersIsRefused() {
        val b = Bed()
        val tap = b.row().tap
        b.offered = false
        refused(b, tap, "the list built at the tap no longer offers it")
        b.list()
        refused(b, tap, "the newest list read no longer offers it")
        b.offered = true
        val read = b.row().tap
        b.enabled = false
        refused(b, read, "the list built at the tap draws it disabled")
        b.rows.crashes.none()
    }

    // ---- 5: nothing else moved ----

    @Test
    fun theOtherPressesBehaveAsBeforeAndCarryNoMark() {
        val b = RowsBed()
        val form = IphoneForm(b.m, null, {}, {})
        val typed = ArrayList<Map<String, String>>()
        var waiting: IphoneRun? = null
        val clipText = "clip-text"
        fun list() = form.list("others", false, false, false) {
            listOf(
                form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { t, run ->
                    typed += t
                    run.done()
                },
                form.filePress("f", IphoneText.Plain("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> IphoneFile(byteArrayOf(4, 5), "made.bin") },
                form.clipPress("c", IphoneText.Plain("c"), null, IphonePressStyle.QUIET, true, { 5_000L }) { clipText },
                form.press("w", IphoneText.Plain("w"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run -> waiting = run },
            )
        }
        val l = list()
        for (id in listOf("p", "f", "c", "w")) {
            val row = b.row<IphoneRow.Press>(l, id)
            assertFalse(row.asksFile, "$id carries no mark")
            assertEquals(0L, row.tap.fileRoom(), "$id gives no room")
        }
        b.row<IphoneRow.Press>(l, "p").tap.press(emptyMap())
        assertEquals(listOf(emptyMap<String, String>()), typed, "the ordinary press ran once")
        val file = assertNotNull(b.row<IphoneRow.Press>(list(), "f").tap.file(emptyMap()))
        assertContentEquals(byteArrayOf(4, 5), file.bytes)
        assertTrue(b.row<IphoneRow.Press>(list(), "f").returnsFile)
        val clip = assertNotNull(b.row<IphoneRow.Press>(list(), "c").tap.clip())
        assertEquals(clipText, clip.text)
        assertTrue(b.row<IphoneRow.Press>(list(), "c").givesClip)
        b.row<IphoneRow.Press>(list(), "w").tap.press(emptyMap())
        assertNotNull(waiting).doneWithFile(IphoneFile(byteArrayOf(6), "after.bin"))
        val after = list()
        assertContentEquals(byteArrayOf(6), assertNotNull(after.takeFile()).bytes, "a run that ends with a file as before")
        val l2 = list()
        for (id in listOf("p", "f", "c", "w")) {
            val bytes = filled(2)
            val tap = b.row<IphoneRow.Press>(l2, id).tap
            tap.fileChosen("not-asked.bin", bytes)
            tap.fileTooLarge(3L)
            tap.fileNotRead()
            assertTrue(zeros(bytes), "$id: a file handed to a press that asks none is zeroed")
        }
        assertEquals(1, typed.size, "no answer ran the ordinary press")
        assertFalse(form.running("w"))
        b.crashes.none()
    }

    @Test
    fun thePressThatAsksAFileDoesNothingAsAnOrdinaryFileOrClipPress() {
        val b = Bed()
        val tap = b.row().tap
        tap.press(emptyMap())
        assertNull(tap.file(emptyMap()))
        assertNull(tap.clip())
        assertTrue(b.got.isEmpty(), "nothing ran")
        assertFalse(b.form.running("a"))
        b.rows.crashes.none()
    }

    @Test
    fun noPressOfTheGalleryButTheOneThatAsksAFileCarriesTheMark() {
        val b = RowsBed()
        val marked = ArrayList<String>()
        for (page in b.pages()) {
            for (r in b.all(page)) if (r is IphoneRow.Press && r.asksFile) marked += r.id
        }
        assertEquals(listOf("presses.fileAsked"), marked)
        b.crashes.none()
    }

    // ---- 6: the gallery ----

    private fun saidArgs(b: RowsBed): List<String> {
        val line = b.all(b.screens.gallery(pressesPage)).filterIsInstance<IphoneRow.Line>().single { it.id == "presses.said" }
        return assertIs<IphoneText.Plain>(line.text).text.split(IphoneGallery.PARTS)
    }

    private fun asked(b: RowsBed): IphoneRow.Press = b.row(b.screens.gallery(pressesPage), "presses.fileAsked")

    @Test
    fun theGalleryPressStandsLastAndEverythingAboveItStands() {
        val b = RowsBed()
        val ids = b.all(b.screens.gallery(pressesPage)).map { it.id }
        assertEquals("presses.fileEnd", ids.last(), "the sample of a file's end ends the page")
        assertEquals("presses.fileAsked", ids[ids.size - 2], "directly above that sample")
        assertEquals("presses.fileAfterRun", ids[ids.size - 3], "directly under the press that returns a file after its run")
        assertEquals(1, ids.count { it == "presses.fileAsked" })
        assertEquals(
            listOf("presses.title", "presses.main", "presses.second", "presses.quiet", "presses.danger", "presses.choice", "presses.under", "presses.disabled", "presses.busy", "presses.bar.leading", "presses.bar.trailing", "presses.bar.disabled", "presses.slow", "presses.slow.answer", "presses.file", "presses.clip", "presses.gap", "presses.pick.one", "presses.pick.two", "presses.pick.three", "presses.pick.disabled", "presses.pick.line", "presses.fileAfterRun"),
            ids.dropLast(2),
            "every row above it in its old order",
        )
        val row = asked(b)
        assertTrue(row.asksFile)
        assertTrue(row.enabled)
        assertFalse(row.returnsFile)
        assertFalse(row.givesClip)
        assertEquals(1024L, row.tap.fileRoom())
        b.crashes.none()
    }

    @Test
    fun theGalleryRunSaysTheKindOfAnswerAndTheLengthOnly() {
        val b = RowsBed()
        val name = "a-chosen-name.txt"
        asked(b).tap.fileChosen(name, filled(5, 65))
        assertFalse(b.form.running("presses.fileAsked"), "the run ended")
        val read5 = saidArgs(b)
        assertEquals("5", read5.last(), "the length")
        asked(b).tap.fileChosen(name, filled(7, 65))
        val read7 = saidArgs(b)
        assertEquals("7", read7.last())
        assertEquals(read5.dropLast(1), read7.dropLast(1), "only the length differs between two read files")
        asked(b).tap.fileChosen(name, filled(1025, 65))
        val over = saidArgs(b)
        asked(b).tap.fileTooLarge(2_048L)
        val large = saidArgs(b)
        asked(b).tap.fileNotRead()
        val notRead = saidArgs(b)
        assertEquals(over, large, "too large is said alike, whatever its size")
        assertNotEquals(read5.dropLast(1), large)
        assertNotEquals(read5.dropLast(1), notRead)
        assertNotEquals(large, notRead)
        for (args in listOf(read5, read7, large, notRead)) {
            for (a in args) {
                assertFalse(name in a || "AAAAA" in a || "2048" in a || "1025" in a, "neither the name, the bytes nor a size over the room: $args")
            }
        }
        assertFalse(b.form.running("presses.fileAsked"))
        b.crashes.none()
    }

    // ---- the room of the newest build, a reader that answers its own tap, a build that is cancelled ----

    @Test
    fun aKeptTapIsMeasuredByTheRoomOfTheNewestBuildNotByItsOwn() {
        val rows = RowsBed()
        val form = IphoneForm(rows.m, null, {}, {})
        var room = 16L
        val got = ArrayList<IphoneAsked>()
        fun list() = form.list("k", false, false, false) {
            val built = room
            listOf(form.fileAskPress("a", IphoneText.Plain("a"), null, IphonePressStyle.MAIN, true, { built }) { asked, run ->
                got += asked
                run.done()
            })
        }
        val kept = rows.row<IphoneRow.Press>(list(), "a").tap
        room = 4
        assertEquals(4L, kept.fileRoom(), "the room of the newest build")
        val bytes = filled(5, 9)
        kept.fileChosen("x", bytes)
        assertEquals(5L, assertIs<IphoneAsked.TooLarge>(got.single()).size)
        assertTrue(zeros(bytes), "bytes past the newest room are zeroed")
        rows.crashes.none()
    }

    @Test
    fun aRoomReaderThatAnswersItsOwnTapStartsOneRunAndTheOtherBytesAreZeroed() {
        val rows = RowsBed()
        val form = IphoneForm(rows.m, null, {}, {})
        val names = ArrayList<String>()
        var inner: IphoneTap? = null
        var reenter = 1
        val innerBytes = filled(2, 5)
        fun list() = form.list("k", false, false, false) {
            listOf(form.fileAskPress("a", IphoneText.Plain("a"), null, IphonePressStyle.MAIN, true, {
                if (reenter > 0) {
                    reenter--
                    inner?.fileChosen("inner", innerBytes)
                }
                16L
            }) { asked, _ -> names += (asked as? IphoneAsked.Read)?.name ?: asked.toString() })
        }
        val tap = rows.row<IphoneRow.Press>(list(), "a").tap
        inner = tap
        val outer = filled(3)
        tap.fileChosen("outer", outer)
        assertEquals(listOf("inner"), names, "one run")
        assertTrue(form.running("a"))
        assertTrue(zeros(outer), "the refused bytes are zeroed")
        rows.crashes.none()
    }

    @Test
    fun aBuildCancelledAtTheAnswerLeavesTheBytesZeroed() {
        val rows = RowsBed()
        val form = IphoneForm(rows.m, null, {}, {})
        var cancel = false
        val got = ArrayList<IphoneAsked>()
        fun list() = form.list("k", false, false, false) {
            if (cancel) throw CancellationException("cancelled")
            listOf(form.fileAskPress("a", IphoneText.Plain("a"), null, IphonePressStyle.MAIN, true, { 16L }) { asked, run ->
                got += asked
                run.done()
            })
        }
        val tap = rows.row<IphoneRow.Press>(list(), "a").tap
        cancel = true
        val bytes = filled(3)
        val thrown = runCatching { tap.fileChosen("c", bytes) }.exceptionOrNull()
        assertIs<CancellationException>(thrown, "the cancellation leaves the call")
        assertTrue(zeros(bytes), "zeroed when the throw leaves")
        assertTrue(got.isEmpty(), "no run")
    }
}
