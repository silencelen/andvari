package io.silencelen.andvari.core.iphone

import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A build cannot change the form it is built for: a list read of a form from inside that form's own build (at a read or
 * at a tap) is refused and changes nothing of the form, and a tap, a file request or a scan read whose build dropped the
 * form does nothing. The guard is the form's own: a build may read the list of another form.
 */
class IphoneFormListInsideBuildTest {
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

    /** The generation the form builds its taps at now, read from a tap built outside any list (never offered). */
    private fun generationOf(f: IphoneForm): Int =
        f.press("generation", t("generation"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }.tap.generation

    /**
     * The entries of a build into itself, with a hard end: from the 50th entry on, [open] says no, so that a form that
     * lets a build read its own list again ends with a red case instead of looping.
     */
    private class Entries {
        var n = 0
            private set

        fun open(): Boolean = ++n < 50
    }

    /** A plain read of [key] and then a tap of its press act as on a form that never saw a refused build. */
    private fun readAndTapAct(b: RowsBed, f: IphoneForm, key: String) {
        var pressed = 0
        val l = f.list(key, false, false, false) {
            listOf(f.press("after", t("after"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        assertEquals(key, l.screenKey)
        assertEquals(key, f.key)
        tapOf(l, "after").press(emptyMap())
        assertEquals(1, pressed, "after the refused build a read and a tap act")
        assertFalse(f.running("after"), "its run ended")
        b.crashes.none()
    }

    // ---- a build that reads its own form's list ----

    @Test
    fun atAPlainReadABuildThatReadsItsOwnListIsRefusedAndBuildsOnce() {
        val b = RowsBed()
        val f = b.form
        val entries = Entries()
        var builds = 0
        var inner: Throwable? = null
        var build: (() -> List<IphoneRow>)? = null
        build = {
            builds++
            if (entries.open()) inner = runCatching { f.list("inside:read", false, false, false, assertNotNull(build)) }.exceptionOrNull()
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() })
        }
        val l = f.list("inside:read", false, false, false, assertNotNull(build))
        assertIs<IllegalStateException>(inner, "the list read inside the build is refused")
        assertEquals(1, builds, "the build ran once")
        assertEquals(1, entries.n, "the case's bound is not reached")
        assertEquals("inside:read", f.key)
        assertEquals(listOf("p"), l.rows.map { it.id }, "the read itself returns its rows")
        assertNull(b.m.wentWrong.value, "a refusal caught by the build is no fault")
        readAndTapAct(b, f, "inside:read")
    }

    @Test
    fun atATapABuildThatReadsItsOwnListIsRefusedTheTapDoesNothingAndTheFaultIsSaid() {
        val b = RowsBed()
        val f = b.form
        val entries = Entries()
        var inside = false
        var pressed = 0
        var inner: Throwable? = null
        var build: (() -> List<IphoneRow>)? = null
        build = {
            if (inside && entries.open()) {
                try {
                    f.list("inside:tap", false, false, false, assertNotNull(build))
                } catch (e: IllegalStateException) {
                    inner = e
                    throw e
                }
            }
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        val l = f.list("inside:tap", false, false, false, assertNotNull(build))
        val p = tapOf(l, "p")
        inside = true
        val result = runCatching { p.press(emptyMap()) }
        assertTrue(result.isSuccess, "the tap ends without a throw: ${result.exceptionOrNull()}")
        assertIs<IllegalStateException>(inner, "the list read inside the build at the tap is refused")
        assertEquals(1, entries.n, "the tap's build entered once: one refusal, told once, and the bound is not reached")
        assertEquals(0, pressed, "the action is not called")
        assertFalse(f.running("p"), "no run in flight")
        assertNotNull(b.m.wentWrong.value, "the refusal that left the build is said as a fault")
        inside = false
        p.press(emptyMap())
        assertEquals(1, pressed, "the tap of the read is still offered and acts now")
        readAndTapAct(b, f, "inside:tap")
    }

    @Test
    fun atATapABuildThatReadsTheListOfAnotherKeyLeavesTheFormAsItWasAndTheTapDoesNothing() {
        val b = RowsBed()
        val f = b.form
        val entries = Entries()
        var other = false
        var pressed = 0
        var otherBuilds = 0
        var inner: Throwable? = null
        val l = f.list("inside:A", false, false, false) {
            if (other && entries.open()) {
                try {
                    f.list("inside:B", false, false, false) { otherBuilds++; emptyList() }
                } catch (e: IllegalStateException) {
                    inner = e
                    throw e
                }
            }
            listOf(
                f.input("in", t("in"), IphoneInputKind.PLAIN, false, false, false, true, null),
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
            )
        }
        val p = tapOf(l, "p")
        f.typed("in", "hello")
        val generation = generationOf(f)
        val texts = HashMap(f.keptTexts)
        other = true
        p.press(emptyMap())
        assertIs<IllegalStateException>(inner, "the list of the other key is refused inside the build")
        assertEquals(1, entries.n, "the bound is not reached")
        assertEquals(0, otherBuilds, "the refused list builds nothing")
        assertEquals("inside:A", f.key, "the key is as before the tap")
        assertEquals(generation, generationOf(f), "the generation is as before the tap")
        assertEquals(texts, HashMap(f.keptTexts), "the echoed text is kept")
        assertEquals(0, pressed, "the tap does not act")
        assertFalse(f.running("p"))
        other = false
        p.press(emptyMap())
        assertEquals(1, pressed, "the tap of the read is still offered and acts now")
        readAndTapAct(b, f, "inside:A")
    }

    /** A build at a [kind] of key A that follows key B inside it: nothing acts, nothing of the fresh list is used. */
    private fun followInsideTheBuild(kind: String) {
        val b = RowsBed()
        val f = b.form
        val entries = Entries()
        var moving = false
        val got = ArrayList<String>()
        val l = f.list("inside:follow:$kind", false, false, false) {
            if (moving && entries.open()) f.follow("inside:elsewhere:$kind")
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> got += "press"; r.done() },
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> got += "file"; IphoneFile(byteArrayOf(1), "f") },
                f.scan("scan", t("scan"), true) { code -> got += "scan:$code" },
            )
        }
        val p = tapOf(l, "p")
        val file = tapOf(l, "file")
        val scan = scanOf(l, "scan")
        moving = true
        when (kind) {
            "press" -> p.press(emptyMap())
            "file" -> assertNull(file.file(emptyMap()), "no file of a dropped form")
            else -> scan.read("code")
        }
        assertEquals(1, entries.n, "$kind: one build, the bound is not reached")
        assertEquals("inside:elsewhere:$kind", f.key, "$kind: the form followed the other key inside the build")
        assertEquals(emptyList(), got, "$kind: nothing acts for a tap whose build dropped the form")
        assertFalse(f.running("p"), "$kind: no run in flight")
        assertNull(b.m.wentWrong.value, "$kind: no fault")
        moving = false
        readAndTapAct(b, f, "inside:follow:$kind")
    }

    @Test
    fun aPressWhoseBuildFollowsAnotherKeyDoesNotAct() = followInsideTheBuild("press")

    @Test
    fun aFileRequestWhoseBuildFollowsAnotherKeyMakesNoFile() = followInsideTheBuild("file")

    @Test
    fun aScanReadWhoseBuildFollowsAnotherKeyHandsNoCode() = followInsideTheBuild("scan")

    // ---- the guard is let go ----

    @Test
    fun afterAThrowInsideTheListsOwnBuildAReadAndATapActAsBefore() {
        val b = RowsBed()
        val f = b.form
        val own = runCatching { f.list("inside:throws", false, false, false) { throw IllegalArgumentException("the build failed") } }
        assertIs<IllegalArgumentException>(own.exceptionOrNull(), "the build's own throw leaves the read")
        readAndTapAct(b, f, "inside:throws")

        val entries = Entries()
        var build: (() -> List<IphoneRow>)? = null
        build = {
            if (entries.open()) f.list("inside:throws", false, false, false, assertNotNull(build))
            emptyList()
        }
        val refused = runCatching { f.list("inside:throws", false, false, false, assertNotNull(build)) }
        assertIs<IllegalStateException>(refused.exceptionOrNull(), "the refusal inside the build leaves the read")
        assertEquals(1, entries.n, "the bound is not reached")
        readAndTapAct(b, f, "inside:throws")
    }

    // ---- the guard is the form's own ----

    @Test
    fun aBuildOfOneFormMayReadTheListOfAnotherForm() {
        val b = RowsBed()
        val f = b.form
        val g = IphoneForm(b.m, null, {}, {})
        val entries = Entries()
        var tapping = false
        var pressed = 0
        var qs = 0
        var gBuilds = 0
        var q: IphoneTap? = null
        var gList: IphoneRowList? = null
        val l = f.list("own:F", false, false, false) {
            if (entries.open()) {
                val read = g.list("own:G", false, false, false) {
                    gBuilds++
                    listOf(g.press("q", t("q"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> qs++; r.done() })
                }
                gList = read
                if (tapping) q?.press(emptyMap()) else q = tapOf(read, "q")
            }
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        assertEquals("own:F", f.key)
        assertEquals("own:G", g.key)
        assertEquals(1, gBuilds, "the other form's list is built inside the read")
        assertEquals(listOf("q"), assertNotNull(gList).rows.map { it.id })
        tapping = true
        tapOf(l, "p").press(emptyMap())
        assertEquals(2, entries.n, "the read and the tap's build only")
        assertEquals(1, pressed, "the tap acts")
        assertEquals(1, qs, "a tap of the other form inside this form's build acts: the guard is the form's own")
        assertFalse(g.running("q"), "its run ended")
        assertEquals(3, gBuilds, "the other form's list read again at the tap, and that form's own build at its tap")
        assertEquals("own:F", f.key, "the form's own key stays")
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    // ---- taps inside a build, and the walk that writes nothing ----

    @Test
    fun aPickAndAWayBackTappedInsideABuildAtATapDoNothingAndActAfterwards() {
        val b = RowsBed()
        val f = b.form
        var inside = false
        var backs = 0
        var pressed = 0
        var pk: IphoneTap? = null
        var bk: IphoneTap? = null
        val entries = Entries()
        var builds = 0
        val l = f.list("inside:pickback", false, false, false) {
            builds++
            if (inside && entries.open()) {
                pk?.press(emptyMap())
                bk?.press(emptyMap())
            }
            listOf(
                f.pick("x", "g", t("x"), null, true),
                f.back("back", t("back"), true) { backs++ },
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
            )
        }
        pk = tapOf(l, "x")
        bk = tapOf(l, "back")
        val p = tapOf(l, "p")
        inside = true
        b.calls = 0
        p.press(emptyMap())
        assertEquals(2, builds, "the read and the tap's build only")
        assertEquals(1, pressed)
        assertNull(f.chosen("g"), "the pick inside the build chose nothing")
        assertEquals(0, backs, "the way back inside the build did nothing")
        assertFalse(f.running("back"))
        assertEquals(2, b.calls, "the tap's start and end only")
        inside = false
        assertNotNull(pk).press(emptyMap())
        assertEquals("x", f.chosen("g"), "after the guarded build the pick acts")
        assertNotNull(bk).press(emptyMap())
        assertEquals(1, backs, "after the guarded build the way back acts")
        b.crashes.none()
    }

    @Test
    fun aTapRefusedInsideABuildChangesNoTextTickPickOrRun() {
        val b = RowsBed()
        val f = b.form
        var inside = false
        val got = ArrayList<String>()
        var s: IphoneTap? = null
        var pk: IphoneTap? = null
        val entries = Entries()
        val l = f.list("inside:trace", false, false, false) {
            if (inside && entries.open()) {
                s?.press(mapOf("in" to "hello"))
                pk?.press(emptyMap())
            }
            listOf(
                f.input("in", t("in"), IphoneInputKind.PLAIN, false, false, false, true, null),
                f.tickRow("tk", t("tk"), true),
                f.pick("x", "g", t("x"), null, true),
                f.press("s", t("s"), null, IphonePressStyle.MAIN, true, false, listOf("in")) { given, _ -> got += "s:$given" },
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> got += "p"; r.done() },
            )
        }
        s = tapOf(l, "s")
        pk = tapOf(l, "x")
        val p = tapOf(l, "p")
        f.typed("in", "hello")
        f.tick("tk", true)
        val texts = HashMap(f.keptTexts)
        inside = true
        b.calls = 0
        p.press(emptyMap())
        assertEquals(listOf("p"), got, "only the outer tap acted")
        assertEquals(texts, HashMap(f.keptTexts), "no echoed text changed")
        assertTrue(f.ticked("tk"), "the tick is as it was")
        assertNull(f.chosen("g"), "no pick")
        assertFalse(f.running("s"), "the refused press is no run in flight")
        assertEquals(2, b.calls, "the outer tap's start and end only")
        inside = false
        assertNotNull(s).press(mapOf("in" to "hello"))
        assertEquals(listOf("p", "s:{in=hello}"), got, "the refused press is still offered and acts now")
        assertTrue(f.running("s"), "its run is in flight now")
        b.crashes.none()
    }

    @Test
    fun theSameTapObjectAtTwoPlacesOfTheFreshListActsAtItsReadPlaceAndAReadAtTwoPlacesPlacesItNowhere() {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        var pressed = 0
        var cached: IphoneRow.Press? = null
        fun top(): IphoneRow.Press = cached ?: f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() }.also { cached = it }
        val l = f.list("inside:twice", false, false, false) {
            if (shape == 0) listOf(top()) else listOf(top(), IphoneRow.Ask("q", t("q"), listOf(top()), yes(f), no(f), true))
        }
        val kept = tapOf(l, "p")
        assertEquals(listOf("top"), kept.place)
        shape = 1
        kept.press(emptyMap())
        // The fresh list draws the same object once at the top and once in the body: one claim at each place.
        assertEquals(1, pressed, "the fresh list offers it at the read place")
        assertEquals(listOf("top"), kept.place, "the walk at the tap did not write the place")
        f.list("inside:twice", false, false, false) { listOf(top(), IphoneRow.Ask("q", t("q"), listOf(top()), yes(f), no(f), true)) }
        assertNull(kept.place, "read at two places: no place")
        kept.press(emptyMap())
        assertEquals(1, pressed, "no place: no act")
        b.crashes.none()
    }

    @Test
    fun aTapEnabledAtTheReadButDisabledAtItsPlaceInTheFreshListDoesNotAct() {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        val pressed = ArrayList<String>()
        var cached: IphoneRow.Press? = null
        fun live(): IphoneRow.Press = cached ?: f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed += "live"; r.done() }.also { cached = it }
        fun dead() = f.press("p", t("p"), null, IphonePressStyle.MAIN, false, false, emptyList()) { _, r -> pressed += "dead"; r.done() }
        val l = f.list("inside:endis", false, false, false) {
            when (shape) {
                0 -> listOf(live())
                1 -> listOf(dead(), IphoneRow.Ask("q", t("q"), listOf(live()), yes(f), no(f), true))
                2 -> listOf(dead(), live())
                else -> listOf(live(), IphoneRow.Ask("q", t("q"), listOf(dead()), yes(f), no(f), true))
            }
        }
        val kept = tapOf(l, "p")
        for (n in 1..2) {
            shape = n
            kept.press(emptyMap())
            assertEquals(emptyList(), pressed, "shape $n: disabled at its place now, nothing acts")
            assertEquals(listOf("top"), kept.place, "shape $n: the place stays")
        }
        shape = 3
        kept.press(emptyMap())
        assertEquals(listOf("live"), pressed, "enabled at the read place, disabled elsewhere: acts as the live row")
        b.crashes.none()
    }

    @Test
    fun theSameScanObjectMovedToAnotherPlaceDoesNotReadAndKeepsItsPlace() {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        val got = ArrayList<String>()
        var cached: IphoneRow.Scan? = null
        fun sc(): IphoneRow.Scan = cached ?: f.scan("scan", t("scan"), true) { code -> got += code }.also { cached = it }
        val l = f.list("inside:scanmoved", false, false, false) {
            if (shape == 0) listOf(sc()) else listOf(IphoneRow.Ask("q", t("q"), listOf(sc()), yes(f), no(f), true))
        }
        val kept = scanOf(l, "scan")
        shape = 1
        kept.read("moved")
        assertEquals(emptyList(), got, "drawn only in the body now: no read")
        assertEquals(listOf("top"), kept.place, "the scan keeps the place it was read at")
        shape = 0
        kept.read("back")
        assertEquals(listOf("back"), got, "at the top again: it reads")
        b.crashes.none()
    }

    @Test
    fun aCancelledBuildAtATapLetsTheGuardGoForAPickAFileAndAScan() {
        val b = RowsBed()
        val f = b.form
        var cancel = false
        val got = ArrayList<String>()
        val l = f.list("inside:cancel", false, false, false) {
            if (cancel) throw CancellationException("cancelled")
            listOf(
                f.pick("x", "g", t("x"), null, true),
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> got += "file"; IphoneFile(byteArrayOf(1), "f") },
                f.scan("scan", t("scan"), true) { code -> got += code },
            )
        }
        val pk = tapOf(l, "x")
        val fl = tapOf(l, "file")
        val sc = scanOf(l, "scan")
        cancel = true
        assertTrue(runCatching { pk.press(emptyMap()) }.isFailure)
        assertTrue(runCatching { fl.file(emptyMap()) }.isFailure)
        assertTrue(runCatching { sc.read("c") }.isFailure)
        cancel = false
        pk.press(emptyMap())
        assertEquals("x", f.chosen("g"))
        assertEquals("f", fl.file(emptyMap())?.name)
        sc.read("after")
        assertEquals(listOf("file", "after"), got)
        b.crashes.none()
    }
}
