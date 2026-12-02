package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A file a press made is told once what became of it, by the first of Swift's two calls; its bytes hold only zeros once
 * Swift copied them or its end was told; and the form tells a file it lets go without a list taking it that it was not
 * saved.
 */
class IphoneMadeFileEndTest {
    private fun zeros(file: IphoneFile, size: Int) = assertContentEquals(ByteArray(size), file.bytes, "only zeros")

    /** A form whose screen on show is [shown], with the runs of its presses kept by id and every end told, in order. */
    private class Bed(val key: String = "end:a") {
        val rows = RowsBed()
        var shown = key
        val form = IphoneForm(rows.m, { shown }, {}, {})
        val runs = HashMap<String, IphoneRun>()
        val ends = ArrayList<Pair<Int, IphoneFileEnd>>()

        fun file(n: Int) = IphoneFile(byteArrayOf(n.toByte(), 2, 3), "file-$n.bin") { ends += n to it }

        fun press(id: String) = form.press(id, IphoneText.Plain(id), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs[id] = r }

        fun list(key: String = this.key): IphoneRowList = form.list(key, false, false, false) { listOf(press("p"), press("q")) }

        fun start(id: String, list: IphoneRowList = list()): IphoneRun {
            rows.row<IphoneRow.Press>(list, id).tap.press(emptyMap())
            return assertNotNull(runs[id], "$id: the run started")
        }

        fun toldNotSavedOnce(n: Int) {
            assertEquals(1, ends.size, "one end told")
            assertEquals(n, ends.single().first, "told to file $n")
            assertIs<IphoneFileEnd.NotSaved>(ends.single().second)
        }
    }

    // ---- 1: the copy ----

    @Test
    fun aCopyLeavesOnlyZerosAndTellsNoEnd() {
        val got = ArrayList<IphoneFileEnd>()
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") { got += it }
        file.copied()
        zeros(file, 3)
        assertTrue(got.isEmpty(), "no end told")
        file.copied()
        zeros(file, 3)
        assertTrue(got.isEmpty(), "a second copy tells nothing either")
        assertEquals("a.bin", file.name)
    }

    @Test
    fun aCopyThenASaveTellsTheEndOnce() {
        val got = ArrayList<IphoneFileEnd>()
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") { got += it }
        file.copied()
        file.saved("chosen.bin")
        assertEquals("chosen.bin", assertIs<IphoneFileEnd.Saved>(got.single()).name)
        zeros(file, 3)
    }

    // ---- 2: the end is told once ----

    @Test
    fun aSaveTellsSavedWithItsNameOnceAndNothingAfter() {
        val got = ArrayList<IphoneFileEnd>()
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") { got += it }
        file.saved("chosen.bin")
        assertEquals("chosen.bin", assertIs<IphoneFileEnd.Saved>(got.single()).name)
        zeros(file, 3)
        file.notSaved()
        file.saved("other.bin")
        assertEquals(1, got.size, "nothing told after the first end")
        zeros(file, 3)
    }

    @Test
    fun aNotSavedTellsNotSavedOnceAndNothingAfter() {
        val got = ArrayList<IphoneFileEnd>()
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") { got += it }
        file.notSaved()
        assertIs<IphoneFileEnd.NotSaved>(got.single())
        zeros(file, 3)
        file.saved("chosen.bin")
        file.notSaved()
        assertEquals(1, got.size, "nothing told after the first end")
        zeros(file, 3)
    }

    // ---- 3: no end given ----

    @Test
    fun aFileWithNoEndTakesEveryCallAndEndsAsZeros() {
        val saved = IphoneFile(byteArrayOf(4, 5), "n.bin")
        saved.copied()
        saved.saved("n.bin")
        saved.notSaved()
        zeros(saved, 2)
        val notSaved = IphoneFile(byteArrayOf(4, 5), "n.bin")
        notSaved.notSaved()
        zeros(notSaved, 2)
        val savedOnly = IphoneFile(byteArrayOf(4, 5), "n.bin")
        savedOnly.saved("n.bin")
        zeros(savedOnly, 2)
    }

    // ---- 4: an end that throws ----

    @Test
    fun anEndThatThrowsOnASaveStaysInsideAndIsToldOnce() {
        var calls = 0
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") {
            calls++
            throw IllegalStateException("a fault")
        }
        file.saved("chosen.bin")
        assertEquals(1, calls)
        zeros(file, 3)
        file.notSaved()
        file.saved("chosen.bin")
        assertEquals(1, calls, "a later call tells nothing")
    }

    @Test
    fun anEndThatThrowsOnANotSavedStaysInsideAndIsToldOnce() {
        var calls = 0
        val file = IphoneFile(byteArrayOf(1, 2, 3), "a.bin") {
            calls++
            throw IllegalStateException("a fault")
        }
        file.notSaved()
        assertEquals(1, calls)
        zeros(file, 3)
        file.saved("chosen.bin")
        file.notSaved()
        assertEquals(1, calls, "a later call tells nothing")
    }

    // ---- 5: a newer file replaces a waiting one ----

    @Test
    fun aWaitingFileReplacedByANewerOneIsToldNotSaved() {
        val b = Bed()
        val first = b.start("p")
        val second = b.start("q")
        val older = b.file(1)
        first.doneWithFile(older)
        assertTrue(b.ends.isEmpty(), "a waiting file is told nothing")
        val newer = b.file(2)
        second.doneWithFile(newer)
        b.toldNotSavedOnce(1)
        zeros(older, 3)
        val after = b.list()
        assertSame(newer, after.takeFile(), "the newer file is the one taken")
        assertContentEquals(byteArrayOf(2, 2, 3), newer.bytes, "the taken file keeps its bytes")
        b.toldNotSavedOnce(1)
        b.rows.crashes.none()
    }

    // ---- 6: the form lets a file go ----

    @Test
    fun aWaitingFileUnderTheFormsResetIsToldNotSaved() {
        val b = Bed()
        val run = b.start("p")
        val file = b.file(1)
        run.doneWithFile(file)
        b.shown = "end:b"
        b.list("end:b")
        b.toldNotSavedOnce(1)
        zeros(file, 3)
        b.shown = b.key
        assertNull(b.list().takeFile())
        b.toldNotSavedOnce(1)
        b.rows.crashes.none()
    }

    @Test
    fun aWaitingFileUnderATakeForAnotherKeyIsToldNotSaved() {
        val b = Bed()
        val run = b.start("p")
        val file = b.file(1)
        run.doneWithFile(file)
        val waiting = b.list()
        b.shown = "end:b"
        assertNull(waiting.takeFile())
        b.toldNotSavedOnce(1)
        zeros(file, 3)
        b.shown = b.key
        assertNull(b.list().takeFile())
        b.toldNotSavedOnce(1)
        b.rows.crashes.none()
    }

    @Test
    fun aRunEndingAfterTheFormWasDroppedTellsItsFileNotSaved() {
        val b = Bed()
        val run = b.start("p")
        b.shown = "end:b"
        b.list("end:b")
        val file = b.file(1)
        run.doneWithFile(file)
        b.toldNotSavedOnce(1)
        zeros(file, 3)
        b.rows.crashes.none()
    }

    @Test
    fun aRunEndingWhileAnotherScreenIsOnShowTellsItsFileNotSaved() {
        val b = Bed()
        val run = b.start("p")
        b.shown = "end:b"
        val file = b.file(1)
        run.doneWithFile(file)
        b.toldNotSavedOnce(1)
        zeros(file, 3)
        b.shown = b.key
        assertNull(b.list().takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aFileHandedToARunAlreadyOverIsToldNotSaved() {
        val b = Bed()
        val run = b.start("p")
        run.done()
        val file = b.file(1)
        run.doneWithFile(file)
        b.toldNotSavedOnce(1)
        zeros(file, 3)
        assertNull(b.list().takeFile())
        b.rows.crashes.none()
    }

    @Test
    fun aTakenFileIsToldNothingByTheForm() {
        val b = Bed()
        val run = b.start("p")
        val file = b.file(1)
        run.doneWithFile(file)
        assertSame(file, b.list().takeFile())
        b.list()
        b.shown = "end:b"
        b.list("end:b")
        assertTrue(b.ends.isEmpty(), "the end is Swift's to tell")
        assertContentEquals(byteArrayOf(1, 2, 3), file.bytes)
        b.rows.crashes.none()
    }

    // ---- 7: a file made with no end, the way the item's page hands one ----

    @Test
    fun aFileWithNoEndHandedByARunIsTakenWholeAndZeroAfterItsCopy() {
        val b = Bed()
        val run = b.start("p")
        val made = IphoneFile(byteArrayOf(7, 8, 9), "item.txt")
        run.doneWithFile(made)
        val taken = assertNotNull(b.list().takeFile())
        assertSame(made, taken)
        assertContentEquals(byteArrayOf(7, 8, 9), taken.bytes)
        assertEquals("item.txt", taken.name)
        taken.copied()
        zeros(taken, 3)
        taken.saved("item.txt")
        zeros(taken, 3)
        b.rows.crashes.none()
    }

    // ---- the gallery's sample ----

    @Test
    fun theGallerySampleShowsALineOnlyOnceItsFileWasTold() {
        val rows = RowsBed()
        val form = IphoneForm(rows.m, { "gallery:presses" }, {}, {})
        val gallery = IphoneGallery(form)
        val before = gallery.page(2)
        assertTrue(before.rows.none { it.id == "presses.fileEnd.line" }, "no line before any end")
        rows.row<IphoneRow.Press>(before, "presses.fileEnd").tap.press(emptyMap())
        val file = assertNotNull(gallery.page(2).takeFile(), "the sample's file waits")
        file.copied()
        file.saved("chosen.txt")
        val after = gallery.page(2)
        assertIs<IphoneRow.Line>(after.rows.single { it.id == "presses.fileEnd.line" })
        assertEquals("presses.fileEnd.line", after.rows.last().id, "the line ends the page")
        rows.crashes.none()
    }
}
