package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A press whose run ends by handing its form one file: the form holds that one file until a list built after it began to
 * wait takes it, once; it lets it go when the form is dropped, follows another key or a newer file comes. Nothing else
 * of the form's presses moves.
 */
class IphoneFormFileAfterRunTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private val pressesPage = 2

    private fun made(n: Int) = IphoneFile(byteArrayOf(n.toByte(), 2, 3), "file-$n.bin")

    /** A form whose screen on show is [shown], with the runs of its presses kept by id. */
    private class Bed(val key: String = "after:a") {
        val rows = RowsBed()
        var shown = key
        var calls = 0
        val form = IphoneForm(rows.m, { shown }, {}, { calls++ })
        val runs = HashMap<String, IphoneRun>()

        fun press(id: String) = form.press(id, IphoneText.Plain(id), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs[id] = r }

        fun list(key: String = this.key): IphoneRowList = form.list(key, false, false, false) { listOf(press("p"), press("q")) }

        fun start(id: String, list: IphoneRowList = list()): IphoneRun {
            rows.row<IphoneRow.Press>(list, id).tap.press(emptyMap())
            return assertNotNull(runs[id], "$id: the run started")
        }
    }

    // ---- 1: the run ends with a file, which is taken once ----

    @Test
    fun aRunThatEndsWithAFileGivesItOnceToTheListBuiltAfter() {
        val b = Bed()
        val before = b.list()
        assertEquals(0, before.fileMark, "no file ever waited")
        val run = b.start("p", before)
        val inFlight = b.list()
        assertTrue(b.rows.row<IphoneRow.Press>(inFlight, "p").busy, "busy while in flight")
        val file = made(1)
        b.calls = 0
        run.doneWithFile(file)
        assertEquals(1, b.calls, "the end is told once")
        val after = b.list()
        assertFalse(b.rows.row<IphoneRow.Press>(after, "p").busy, "free after the end")
        assertNotEquals(before.fileMark, after.fileMark, "the number changed")
        val taken = assertNotNull(after.takeFile(), "the take gives the file")
        assertContentEquals(byteArrayOf(1, 2, 3), taken.bytes)
        assertEquals("file-1.bin", taken.name)
        assertNull(after.takeFile(), "a second take gives nothing")
        assertNull(b.list().takeFile(), "nor a list built after the take")
        b.rows.crashes.none()
    }

    // ---- 2: only the first end counts ----

    @Test
    fun doneAndThenAFileHoldsNoFile() {
        val b = Bed()
        val run = b.start("p")
        val mark = b.list().fileMark
        run.done()
        run.doneWithFile(made(1))
        val after = b.list()
        assertEquals(mark, after.fileMark, "the number did not move")
        assertNull(after.takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aFileAndThenDoneKeepsTheFile() {
        val b = Bed()
        val run = b.start("p")
        val file = made(1)
        run.doneWithFile(file)
        run.done()
        run.answered(emptyList())
        assertSame(file, b.list().takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aFileAndThenAThrowKeepsTheFile() {
        val b = Bed()
        val file = made(1)
        val l = b.form.list(b.key, false, false, false) {
            listOf(b.form.press("t", t("t"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                r.doneWithFile(file)
                throw IllegalStateException("a fault")
            })
        }
        b.rows.row<IphoneRow.Press>(l, "t").tap.press(emptyMap())
        assertFalse(b.form.running("t"), "the run is over")
        val after = b.form.list(b.key, false, false, false) { emptyList() }
        assertSame(file, after.takeFile(), "the first end counts")
        b.rows.crashes.none()
    }

    @Test
    fun twoFilesKeepTheFirst() {
        val b = Bed()
        val run = b.start("p")
        val first = made(1)
        run.doneWithFile(first)
        val mark = b.list().fileMark
        run.doneWithFile(made(2))
        val after = b.list()
        assertEquals(mark, after.fileMark, "the second end moved nothing")
        assertSame(first, after.takeFile())
        b.rows.crashes.none()
    }

    // ---- 3: let go ----

    @Test
    fun aDroppedFormLetsTheFileGo() {
        val b = Bed()
        val run = b.start("p")
        run.doneWithFile(made(1))
        val waiting = b.list()
        b.shown = "after:b"
        assertNull(waiting.takeFile(), "the screen on show is another")
        b.shown = b.key
        assertNull(b.list().takeFile(), "the file was let go")
        b.rows.crashes.none()
    }

    @Test
    fun anotherScreenKeyLetsTheFileGo() {
        val b = Bed()
        val run = b.start("p")
        run.doneWithFile(made(1))
        val waiting = b.list()
        b.shown = "after:b"
        val other = b.list("after:b")
        assertNull(other.takeFile(), "the list of the other key")
        assertNull(waiting.takeFile(), "the list of the key left")
        b.shown = b.key
        assertNull(b.list().takeFile(), "back on the first key")
        b.rows.crashes.none()
    }

    @Test
    fun aRunEndingAfterTheKeyChangedHoldsNoFile() {
        val b = Bed()
        val run = b.start("p")
        val mark = b.list().fileMark
        b.shown = "after:b"
        b.list("after:b")
        run.doneWithFile(made(1))
        b.shown = b.key
        val back = b.list()
        assertEquals(mark, back.fileMark, "the number did not move")
        assertNull(back.takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aRunEndingWhileAnotherScreenIsOnShowHoldsNoFile() {
        val b = Bed()
        val run = b.start("p")
        val mark = b.list().fileMark
        b.shown = "after:b"
        run.doneWithFile(made(1))
        b.shown = b.key
        val back = b.list()
        assertEquals(mark, back.fileMark, "the number did not move")
        assertNull(back.takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aNewerFileReplacesAnOlderOneNeverTaken() {
        val b = Bed()
        val first = b.start("p")
        val second = b.start("q")
        first.doneWithFile(made(1))
        val one = b.list().fileMark
        val newer = made(2)
        second.doneWithFile(newer)
        val after = b.list()
        assertNotEquals(one, after.fileMark, "the number changed again")
        assertSame(newer, after.takeFile(), "the newer file")
        assertNull(after.takeFile(), "and only it")
        b.rows.crashes.none()
    }

    // ---- 4: any list read after the file began to wait takes it, once in all ----

    @Test
    fun aSecondReadBeforeTheTakeDoesNotLeaveTheFileWaiting() {
        val b = Bed()
        val run = b.start("p")
        val file = made(1)
        run.doneWithFile(file)
        val first = b.list()
        b.form.say(t("a line"))
        val second = b.list()
        assertEquals(first.fileMark, second.fileMark, "the second read carries the same number")
        b.calls = 0
        assertSame(file, first.takeFile(), "the first list takes it")
        assertEquals(0, b.calls, "the take tells no change")
        assertNull(second.takeFile(), "once in all")
        assertNull(first.takeFile(), "and once only")
        assertNull(b.list().takeFile(), "nor a list read after the take")
        b.rows.crashes.none()
    }

    @Test
    fun onlyAListBuiltAfterTheEndTakes() {
        val b = Bed()
        val run = b.start("p")
        val older = b.list()
        val file = made(1)
        run.doneWithFile(file)
        assertNull(older.takeFile(), "a list built before the end")
        val newest = b.list()
        assertNull(older.takeFile(), "still not the older list")
        assertSame(file, newest.takeFile(), "the list built after")
        b.rows.crashes.none()
    }

    @Test
    fun ofTwoListsBuiltAfterTheEndTheFirstTakesAndTheSecondGetsNothing() {
        val b = Bed()
        val run = b.start("p")
        val file = made(1)
        run.doneWithFile(file)
        val first = b.list()
        val second = b.list()
        assertSame(file, first.takeFile(), "the first")
        assertNull(second.takeFile(), "once in all")
        b.rows.crashes.none()
    }

    @Test
    fun ofTwoListsBuiltAfterTheEndTheSecondTakesAndTheFirstGetsNothing() {
        val b = Bed()
        val run = b.start("p")
        val file = made(1)
        run.doneWithFile(file)
        val first = b.list()
        val second = b.list()
        assertSame(file, second.takeFile(), "the second")
        assertNull(first.takeFile(), "once in all")
        b.rows.crashes.none()
    }

    // ---- 5: nothing else moved ----

    @Test
    fun theFilePressAndTheClipPressStillActInTheTap() {
        val b = RowsBed()
        val f = b.form
        var files = 0
        var clips = 0
        fun build() = listOf(
            f.filePress("f", t("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> files++; made(7) },
            f.clipPress("c", t("c"), null, IphonePressStyle.SECOND, true, { 5_000L }) { clips++; "clip-7" },
        )
        val l = f.list("after:others", false, false, false) { build() }
        val file = assertNotNull(b.row<IphoneRow.Press>(l, "f").tap.file(emptyMap()), "the file is made in the tap")
        assertContentEquals(byteArrayOf(7, 2, 3), file.bytes)
        assertEquals(1, files)
        assertEquals("clip-7", assertNotNull(b.row<IphoneRow.Press>(l, "c").tap.clip()).text)
        assertEquals(1, clips)
        val again = f.list("after:others", false, false, false) { build() }
        assertEquals(l.fileMark, again.fileMark, "neither moved the number")
        assertNull(again.takeFile(), "neither left a file waiting")
        b.crashes.none()
    }

    @Test
    fun aRunThatEndsByDoneLeavesTheNumber() {
        val b = Bed()
        val run = b.start("p")
        val mark = b.list().fileMark
        run.done()
        val after = b.list()
        assertEquals(mark, after.fileMark)
        assertNull(after.takeFile())
        b.rows.crashes.none()
    }

    // ---- 6: the gallery ----

    @Test
    fun theGalleryPressRunsAndHandsTheGallerysFile() {
        val b = RowsBed()
        val ids = b.all(b.screens.gallery(pressesPage)).map { it.id }
        val at = ids.indexOf("presses.fileAfterRun")
        assertTrue(at >= 0, "the press stands on the page")
        assertEquals(1, ids.count { it == "presses.fileAfterRun" })
        assertEquals(ids.size - 3, at, "directly above the press that asks a file")
        assertEquals("presses.fileAsked", ids[ids.size - 2], "the press that asks a file stands under it")
        assertEquals("presses.fileEnd", ids.last(), "the sample of a file's end ends the page")
        val press = b.row<IphoneRow.Press>(b.screens.gallery(pressesPage), "presses.fileAfterRun")
        assertFalse(press.returnsFile, "an ordinary press")
        assertFalse(press.givesClip, "an ordinary press")
        val expected = assertNotNull(b.row<IphoneRow.Press>(b.screens.gallery(pressesPage), "presses.file").tap.file(emptyMap()))
        val before = b.screens.gallery(pressesPage)
        b.row<IphoneRow.Press>(before, "presses.fileAfterRun").tap.press(emptyMap())
        assertFalse(b.form.running("presses.fileAfterRun"), "the run ended at once")
        val after = b.screens.gallery(pressesPage)
        assertNotEquals(before.fileMark, after.fileMark, "the number changed")
        val taken = assertNotNull(after.takeFile(), "the take gives the file")
        assertContentEquals(expected.bytes, taken.bytes)
        assertEquals(expected.name, taken.name)
        assertNull(after.takeFile(), "once")
        b.crashes.none()
    }
}
