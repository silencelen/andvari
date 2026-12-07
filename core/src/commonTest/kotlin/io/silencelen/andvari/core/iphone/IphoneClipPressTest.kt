package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ClientPolicyClamps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A press that hands Swift a text for the clipboard and the time after which the copy must be gone: both are made at the
 * tap, through the same press of the list built at the tap, and kept nowhere.
 */
class IphoneClipPressTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private fun all(l: IphoneRowList) = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    private fun pressOf(l: IphoneRowList, id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all(l).single { it.id == id }, id)

    private val ceilingMs = ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1000L

    /** Counts the calls of the two functions a clip press is made with. */
    private class Source(val makeText: () -> String? = { TEXT }, val makeMs: () -> Long = { 20_000L }) {
        var texts = 0
        var times = 0

        fun text(): String? = run { texts++; makeText() }

        fun time(): Long = run { times++; makeMs() }
    }

    private fun clipRow(f: IphoneForm, s: Source, enabled: Boolean = true, id: String = "c"): IphoneRow.Press =
        f.clipPress(id, t(id), null, IphonePressStyle.SECOND, enabled, { s.time() }) { s.text() }

    /** Builds over a nested list read at most this many times, so that a build that reads again cannot loop. */
    private class Entries {
        var n = 0
            private set

        fun open(): Boolean = ++n < 50
    }

    // ---- 1: made at the tap, not at a read, and kept nowhere ----

    @Test
    fun theTextIsMadeAtEachTapAndNeverAtARead() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        var l: IphoneRowList? = null
        repeat(20) { l = f.list("clip:reads", false, false, false) { listOf(clipRow(f, s)) } }
        assertEquals(0, s.texts, "twenty reads make no text")
        assertEquals(0, s.times, "twenty reads read no time")
        val tap = pressOf(assertNotNull(l), "c").tap
        val first = assertNotNull(tap.clip(), "the first tap gives the text")
        assertEquals(TEXT, first.text)
        assertEquals(1, s.texts, "one tap makes it once")
        val second = assertNotNull(tap.clip(), "the second tap gives it again")
        assertEquals(TEXT, second.text)
        assertEquals(2, s.texts, "a second tap makes it again: nothing is kept")
        assertEquals(2, s.times, "the time is read at each tap")
        b.crashes.none()
    }

    // ---- 2: a refused tap calls neither function ----

    @Test
    fun aTapWhoseScreenMovedOnGivesNothingAndCallsNothing() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        val kept = pressOf(f.list("clip:moved", false, false, false) { listOf(clipRow(f, s)) }, "c").tap
        f.list("clip:another", false, false, false) { listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }) }
        assertNull(kept.clip(), "the screen moved on")
        assertEquals(0, s.texts, "no text made")
        assertEquals(0, s.times, "no time read")
        b.crashes.none()
    }

    @Test
    fun aTapDrawnDisabledInTheNewestListGivesNothingAndCallsNothing() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        var enabled = true
        val kept = pressOf(f.list("clip:disabled", false, false, false) { listOf(clipRow(f, s, enabled)) }, "c").tap
        enabled = false
        val newest = pressOf(f.list("clip:disabled", false, false, false) { listOf(clipRow(f, s, enabled)) }, "c")
        assertFalse(newest.enabled, "the newest list draws it disabled")
        assertNull(kept.clip(), "the kept tap of the older list")
        assertNull(newest.tap.clip(), "the tap of the newest list")
        assertEquals(0, s.texts, "no text made")
        assertEquals(0, s.times, "no time read")
        b.crashes.none()
    }

    @Test
    fun aTapNeverReadInAListGivesNothingAndCallsNothing() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        val loose = clipRow(f, s)
        assertNull(loose.tap.clip(), "a tap never read in a list")
        assertEquals(0, s.texts, "no text made")
        assertEquals(0, s.times, "no time read")
        b.crashes.none()
    }

    @Test
    fun aTapMadeFromInsideABuildOfItsFormGivesNothingAndCallsNothing() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        val entries = Entries()
        var kept: IphoneTap? = null
        val inner = ArrayList<IphoneClip?>()
        val l = f.list("clip:inside", false, false, false) {
            if (entries.open()) kept?.let { inner += it.clip() }
            listOf(clipRow(f, s))
        }
        kept = pressOf(l, "c").tap
        f.list("clip:inside", false, false, false) {
            if (entries.open()) kept?.let { inner += it.clip() }
            listOf(clipRow(f, s))
        }
        assertEquals(1, inner.size, "the build tapped once")
        assertNull(inner.single(), "the tap inside the build gives nothing")
        assertEquals(0, s.texts, "no text made inside the build")
        assertEquals(0, s.times, "no time read inside the build")
        assertNull(b.m.wentWrong.value, "no fault")
        b.crashes.none()
    }

    // ---- 3: the end is the time at the tap, clamped ----

    @Test
    fun theTimeIsReadAtTheTapAndClamped() {
        val b = RowsBed()
        val f = b.form
        var ms = 5_000L
        val s = Source(makeMs = { ms })
        val tap = pressOf(f.list("clip:time", false, false, false) { listOf(clipRow(f, s)) }, "c").tap
        ms = 7_000L
        assertEquals(7_000L, assertNotNull(tap.clip()).goneAfterMs, "the time as it is at the tap")
        val cases = listOf(0L to 1_000L, -5L to 1_000L, Long.MIN_VALUE to 1_000L, ceilingMs + 1 to ceilingMs, Long.MAX_VALUE to ceilingMs, 1_000L to 1_000L, ceilingMs to ceilingMs)
        for ((given, expected) in cases) {
            ms = given
            assertEquals(expected, assertNotNull(tap.clip(), "$given").goneAfterMs, "$given comes back clamped")
        }
        b.crashes.none()
    }

    // ---- 4: no text ----

    @Test
    fun aNullOrAnEmptyTextGivesNothingAndTellsNothing() {
        val b = RowsBed()
        val f = b.form
        var text: String? = null
        val s = Source(makeText = { text })
        val tap = pressOf(f.list("clip:empty", false, false, false) { listOf(clipRow(f, s)) }, "c").tap
        b.calls = 0
        assertNull(tap.clip(), "a null text")
        assertNull(tap.clip(), "a null text again")
        text = ""
        assertNull(tap.clip(), "an empty text")
        assertEquals(3, s.texts, "made at each tap")
        assertEquals(0, b.calls, "nothing told to the view")
        assertNull(b.m.wentWrong.value, "no fault said")
        b.crashes.none()
    }

    // ---- 5: a throw is contained as a file's is ----

    private fun saidByAThrowingFile(): Any? {
        val b = RowsBed()
        val f = b.form
        val l = f.list("clip:file", false, false, false) {
            listOf(f.filePress("f", t("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> throw IllegalStateException("a fault") })
        }
        assertNull(pressOf(l, "f").tap.file(emptyMap()))
        val said = assertNotNull(b.m.wentWrong.value, "a file's throw is said")
        b.crashes.none()
        return said.line
    }

    @Test
    fun aThrowOfEitherFunctionGivesNothingAndIsToldAsAFilesThrow() {
        val expected = saidByAThrowingFile()
        val throwers = listOf(
            "text" to Source(makeText = { throw IllegalStateException("a fault") }),
            "time" to Source(makeMs = { throw IllegalStateException("a fault") }),
        )
        for ((what, s) in throwers) {
            val b = RowsBed()
            val f = b.form
            val tap = pressOf(f.list("clip:throw", false, false, false) { listOf(clipRow(f, s)) }, "c").tap
            val result = runCatching { tap.clip() }
            assertTrue(result.isSuccess, "$what: nothing thrown to the caller")
            assertNull(result.getOrNull(), "$what: no clip")
            val said = assertNotNull(b.m.wentWrong.value, "$what: the throw is said")
            assertEquals(expected, said.line, "$what: said as a file's throw is said")
            b.crashes.none()
        }
    }

    // ---- 6: the wrong call ----

    @Test
    fun aClipTapAnswersNoOtherCallAndNoOtherTapAnswersClip() {
        val b = RowsBed()
        val f = b.form
        val s = Source()
        var pressed = 0
        var files = 0
        val l = f.list("clip:wrong", false, false, false) {
            listOf(
                clipRow(f, s),
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
                f.filePress("f", t("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> files++; IphoneFile(byteArrayOf(1), "f") },
            )
        }
        val clip = pressOf(l, "c").tap
        b.calls = 0
        clip.press(emptyMap())
        assertEquals(0, s.texts, "press on a clip tap makes no text")
        assertEquals(0, s.times, "press on a clip tap reads no time")
        assertFalse(f.running("c"), "no run started")
        assertEquals(0, b.calls, "nothing told: no run started")
        assertNull(pressOf(l, "p").tap.clip(), "clip on a plain press")
        assertEquals(0, pressed, "the plain press's action did not run")
        assertFalse(f.running("p"), "no run of the plain press")
        assertNull(pressOf(l, "f").tap.clip(), "clip on a file press")
        assertEquals(0, files, "no file made")
        assertNull(clip.file(emptyMap()), "file on a clip tap")
        assertEquals(0, s.texts, "file on a clip tap makes no text")
        assertEquals(0, s.times, "file on a clip tap reads no time")
        b.crashes.none()
    }

    // ---- 7: the flags and the printed form ----

    @Test
    fun everyOtherPressGivesNoClipAndTheClipPressReturnsNoFile() {
        val b = RowsBed()
        val lists = b.pages() + listOf(FakeScene.FIRST_RUN, FakeScene.SIGN_IN, FakeScene.LOCKED, FakeScene.KIT_REVEAL).map { RowsBed(it).screens.rows }
        val presses = lists.flatMap { l -> all(l).filterIsInstance<IphoneRow.Press>() }
        assertTrue(presses.isNotEmpty(), "there are presses to look at")
        for (p in presses) assertEquals(p.id in setOf("presses.clip", "lists.field.plain.clip", "lists.field.masked.clip", "lists.field.shown.clip"), p.givesClip, "${p.id}: only the named clip presses give a clip")
        val f = b.form
        val s = Source()
        val l = f.list("clip:flags", false, false, false) {
            listOf(
                clipRow(f, s),
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() },
                f.filePress("f", t("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> IphoneFile(byteArrayOf(1), "f") },
            )
        }
        assertFalse(pressOf(l, "p").givesClip, "a plain press")
        assertFalse(pressOf(l, "f").givesClip, "a file press")
        val clip = pressOf(l, "c")
        assertTrue(clip.givesClip, "the clip press gives a clip")
        assertFalse(clip.returnsFile, "the clip press returns no file")
        val made = assertNotNull(clip.tap.clip())
        assertFalse(TEXT in made.toString(), "the printed clip does not hold its text")
        b.crashes.none()
    }

    private companion object {
        const val TEXT = "clip-text-7f3a"
    }
}
