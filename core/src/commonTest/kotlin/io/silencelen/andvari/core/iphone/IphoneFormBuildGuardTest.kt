package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The build the form runs at a tap, a file request or a scan read is closed on both sides: a tap that arrives while it
 * builds does nothing (no build, no action, no change told), and walking the list it builds moves no tap handed out at
 * a read, so that a build returning the same row objects and a build making new ones behave alike.
 */
class IphoneFormBuildGuardTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private fun all(l: IphoneRowList) = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    private fun tapOf(l: IphoneRowList, id: String): IphoneTap = when (val r = all(l).first { it.id == id }) {
        is IphoneRow.Press -> r.tap
        is IphoneRow.Back -> r.tap
        is IphoneRow.Pick -> r.tap
        else -> error("$id is no tap")
    }

    private fun scanOf(l: IphoneRowList, id: String): IphoneScanRead = assertIs<IphoneRow.Scan>(all(l).first { it.id == id }).read

    private fun yes(f: IphoneForm) = f.press("y", t("y"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }

    private fun no(f: IphoneForm) = f.press("n", t("n"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }

    /**
     * The entries of a build into itself, with a hard end: from the 50th entry on, [open] says no, so that a form that
     * lets a build tap into a build again ends with a red case instead of looping. A throw would not end it: the form
     * contains a build's throw at a tap.
     */
    private class Entries {
        var n = 0
            private set

        fun open(): Boolean = ++n < 50
    }

    // ---- a build that taps its own kept tap ----

    @Test
    fun aBuildThatPressesItsOwnKeptPressEndsAndTheActionNeverRunsInsideTheBuild() {
        val b = RowsBed()
        val f = b.form
        var building = false
        var pressed = 0
        var insideBuild = 0
        var kept: IphoneTap? = null
        val entries = Entries()
        val l = f.list("guard:press", false, false, false) {
            building = true
            if (entries.open()) kept?.press(emptyMap())
            building = false
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; if (building) insideBuild++; r.done() })
        }
        kept = tapOf(l, "p")
        b.calls = 0
        val result = runCatching { assertNotNull(kept).press(emptyMap()) }
        assertTrue(result.isSuccess, "nothing thrown out of the tap")
        assertEquals(2, entries.n, "one build for the read and one for the tap, none from inside a build")
        assertEquals(0, insideBuild, "the action is not called from inside the build")
        assertEquals(1, pressed, "the tap itself acts once, outside the build")
        assertEquals(2, b.calls, "its start and its end only: the tap inside the build tells nothing")
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    @Test
    fun aBuildThatAsksItsOwnKeptFileEndsAndTheFileIsMadeOnceOutsideTheBuild() {
        val b = RowsBed()
        val f = b.form
        var building = false
        var made = 0
        var insideBuild = 0
        var kept: IphoneTap? = null
        val entries = Entries()
        val l = f.list("guard:file", false, false, false) {
            building = true
            if (entries.open()) kept?.file(emptyMap())
            building = false
            listOf(
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ ->
                    made++
                    if (building) insideBuild++
                    IphoneFile(byteArrayOf(1), "f")
                },
            )
        }
        kept = tapOf(l, "file")
        val result = runCatching { assertNotNull(kept).file(emptyMap()) }
        assertTrue(result.isSuccess, "nothing thrown out of the request")
        assertEquals(2, entries.n, "one build for the read and one for the request, none from inside a build")
        assertEquals("f", assertNotNull(result.getOrNull(), "the file of the request itself").name)
        assertEquals(0, insideBuild, "no file is made from inside the build")
        assertEquals(1, made, "made once")
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    @Test
    fun aBuildThatHandsItsOwnKeptScanACodeEndsAndTheCodeReachesTheReaderOnce() {
        val b = RowsBed()
        val f = b.form
        var building = false
        val got = ArrayList<String>()
        var insideBuild = 0
        var kept: IphoneScanRead? = null
        val entries = Entries()
        val l = f.list("guard:scan", false, false, false) {
            building = true
            if (entries.open()) kept?.read("inner")
            building = false
            listOf(f.scan("scan", t("scan"), true) { code -> got += code; if (building) insideBuild++ })
        }
        kept = scanOf(l, "scan")
        b.calls = 0
        val result = runCatching { assertNotNull(kept).read("outer") }
        assertTrue(result.isSuccess, "nothing thrown out of the read")
        assertEquals(2, entries.n, "one build for the list and one for the read, none from inside a build")
        assertEquals(0, insideBuild, "the reader is not called from inside the build")
        assertEquals(listOf("outer"), got, "only the read itself reaches the reader")
        assertEquals(0, b.calls, "the read inside the build tells nothing")
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    // ---- a build that taps another kept tap ----

    @Test
    fun aBuildThatTapsAnotherKeptTapOfTheFormDoesNothingThroughIt() {
        val b = RowsBed()
        val f = b.form
        var pressed = 0
        var qs = 0
        var files = 0
        val codes = ArrayList<String>()
        var q: IphoneTap? = null
        var file: IphoneTap? = null
        var scan: IphoneScanRead? = null
        val entries = Entries()
        val l = f.list("guard:other", false, false, false) {
            if (entries.open()) {
                q?.press(emptyMap())
                file?.file(emptyMap())
                scan?.read("inner")
            }
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
                f.press("q", t("q"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> qs++; r.done() },
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> files++; IphoneFile(byteArrayOf(1), "f") },
                f.scan("scan", t("scan"), true) { code -> codes += code },
            )
        }
        q = tapOf(l, "q")
        file = tapOf(l, "file")
        scan = scanOf(l, "scan")
        val p = tapOf(l, "p")
        b.calls = 0
        assertTrue(runCatching { p.press(emptyMap()) }.isSuccess, "nothing thrown out of the tap")
        assertEquals(2, entries.n, "one build for the read and one for the tap, none from inside a build")
        assertEquals(1, pressed, "the tap itself acts")
        assertEquals(0, qs, "the other press tapped inside the build does nothing")
        assertEquals(0, files, "no file is made inside the build")
        assertEquals(emptyList(), codes, "no code is handed inside the build")
        assertEquals(2, b.calls, "the tap's start and end only")
        assertFalse(f.running("q"), "no run of the other press")
        b.crashes.none()
    }

    // ---- the same row object handed back at another place ----

    /** A build at [shape] 0 draws p at the top and another p in the body of question q; at 1 only in that body. */
    private fun movedPress(sameObject: Boolean) {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        val pressed = ArrayList<String>()
        var cached: IphoneRow.Press? = null
        fun top(): IphoneRow.Press {
            val c = cached
            if (sameObject && c != null) return c
            return f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed += "top"; r.done() }.also { cached = it }
        }
        fun inBody() = f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed += "body"; r.done() }
        val l = f.list("guard:moved:$sameObject", false, false, false) {
            val o = f.press("o", t("o"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }
            if (shape == 0) {
                listOf(o, top(), IphoneRow.Ask("q", t("q"), listOf(inBody()), yes(f), no(f), true))
            } else {
                listOf(o, IphoneRow.Ask("q", t("q"), listOf(top()), yes(f), no(f), true))
            }
        }
        val kept = assertNotNull(cached).tap
        val o = tapOf(l, "o")
        shape = 1
        o.press(emptyMap())
        kept.press(emptyMap())
        assertEquals(emptyList(), pressed, "same object $sameObject: tapped at the top, the list built now draws it only in the question")
        assertEquals(listOf("top"), kept.place, "same object $sameObject: the kept tap keeps the place it was read at")
        shape = 0
        kept.press(emptyMap())
        assertEquals(listOf("top"), pressed, "same object $sameObject: at the top again, it acts at the top")
        b.crashes.none()
    }

    @Test
    fun aBuildThatReturnsTheSameRowObjectAtAnotherPlaceNeverActsWhereThePersonDidNotTap() = movedPress(sameObject = true)

    @Test
    fun aBuildThatMakesANewRowAtAnotherPlaceActsAlike() = movedPress(sameObject = false)

    // ---- the guard is let go ----

    @Test
    fun afterAGuardedBuildAndAfterABuildThatThrewTheNextTapActsAsBefore() {
        val b = RowsBed()
        val f = b.form
        var tapInside = false
        var throwing = false
        var pressed = 0
        var kept: IphoneTap? = null
        var scan: IphoneScanRead? = null
        val codes = ArrayList<String>()
        val entries = Entries()
        val l = f.list("guard:after", false, false, false) {
            if (tapInside && entries.open()) {
                kept?.press(emptyMap())
                scan?.read("inner")
            }
            if (throwing) throw IllegalStateException("the build failed")
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
                f.scan("scan", t("scan"), true) { code -> codes += code },
            )
        }
        kept = tapOf(l, "p")
        scan = scanOf(l, "scan")
        val p = assertNotNull(kept)
        val s = assertNotNull(scan)

        tapInside = true
        p.press(emptyMap())
        assertEquals(1, pressed, "the guarded build's own tap")
        tapInside = false
        p.press(emptyMap())
        s.read("after a guarded build")
        assertEquals(2, pressed, "after a guarded build the next tap acts")
        assertEquals(listOf("after a guarded build"), codes)

        tapInside = true
        throwing = true
        p.press(emptyMap())
        assertNotNull(b.m.wentWrong.value, "the throw is said as a fault")
        assertEquals(2, pressed, "nothing acts for the build that threw")
        tapInside = false
        throwing = false
        p.press(emptyMap())
        s.read("after a build that threw")
        assertEquals(3, pressed, "after a build that threw the next tap acts")
        assertEquals(listOf("after a guarded build", "after a build that threw"), codes)
        b.crashes.none()
    }

    // ---- an action, not a build, that taps ----

    @Test
    fun anActionThatTapsAnotherRowActsOnceAndOneThatTapsItselfRunsOnce() {
        val b = RowsBed()
        val f = b.form
        var pressed = 0
        var qs = 0
        var kept: IphoneTap? = null
        var q: IphoneTap? = null
        val l = f.list("guard:action", false, false, false) {
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                    pressed++
                    kept?.press(emptyMap())
                    q?.press(emptyMap())
                    r.done()
                },
                f.press("q", t("q"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> qs++; r.done() },
            )
        }
        kept = tapOf(l, "p")
        q = tapOf(l, "q")
        assertNotNull(kept).press(emptyMap())
        assertEquals(1, pressed, "the action that taps itself again runs once")
        assertEquals(1, qs, "a tap of another row from inside an action acts once")
        assertFalse(f.running("p"))
        assertFalse(f.running("q"))
        b.crashes.none()
    }
}
