package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a run may still do to its form after its wait: it changes the form only through the run itself ([IphoneRun.say],
 * [IphoneRun.setFlag], [IphoneRun.choose]), and only while the form was not dropped since the run began, the screen on
 * show is still the run's key and the run has not ended. The form's own functions stay shut outside a tap's own call.
 */
class IphoneFormRunTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private fun saidOf(f: IphoneForm): String? = (f.said as? IphoneText.Plain)?.text

    @Test
    fun aRunOfADroppedFormSetsNoFlagAndMakesNoPickOnTheFormNowOnShow() {
        val b = RowsBed()
        val f = b.form
        var late: IphoneRun? = null
        fun a() = f.list("run:a", false, false, false) {
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> late = r },
                f.press("own", t("own"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                    f.setFlag("own.flag", true)
                    f.choose("g", "own.pick")
                    r.done()
                },
            )
        }
        b.row<IphoneRow.Press>(a(), "p").tap.press(emptyMap())
        f.list("run:b", false, false, false) { emptyList() }
        b.row<IphoneRow.Press>(a(), "own").tap.press(emptyMap())
        assertTrue(f.flag("own.flag"))
        assertEquals("own.pick", f.chosen("g"))
        val run = assertNotNull(late)

        b.calls = 0
        run.setFlag("own.flag", false)
        run.setFlag("late.flag", true)
        run.choose("g", "late.pick")
        assertTrue(f.flag("own.flag"), "the form on show keeps its own flag")
        assertFalse(f.flag("late.flag"), "the dropped run sets no flag")
        assertEquals("own.pick", f.chosen("g"), "the form on show keeps its own pick")
        assertEquals(0, b.calls, "nothing is told as changed")

        f.setFlag("late.flag", true)
        f.choose("g", "late.pick")
        assertFalse(f.flag("late.flag"), "nor through the form after its wait")
        assertEquals("own.pick", f.chosen("g"), "nor a pick through the form after its wait")
        assertEquals(0, b.calls, "nothing is told as changed")
        b.crashes.none()
    }

    @Test
    fun aRunOfADroppedFormSaysNoLineWhileATapOfTheNewFormIsLive() {
        val b = RowsBed()
        val f = b.form
        var late: IphoneRun? = null
        fun a() = f.list("run:a", false, false, false) {
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> late = r },
                f.press("q", t("q"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                    assertNotNull(late).say(t("late"))
                    r.done()
                },
            )
        }
        b.row<IphoneRow.Press>(a(), "p").tap.press(emptyMap())
        f.list("run:b", false, false, false) { emptyList() }
        val again = a()
        assertNull(f.said)
        b.calls = 0
        b.row<IphoneRow.Press>(again, "q").tap.press(emptyMap())
        assertNull(f.said, "the dropped run's line is not said inside the live tap")
        assertEquals(2, b.calls, "only the live tap's start and end are told")
        b.crashes.none()
    }

    @Test
    fun aLiveRunsLineFlagAndPickLandAfterItsWaitAndEachIsToldOnceAsTheForm() {
        val crashes = Crashes()
        val (_, m) = openVault(crashes)
        val parts = ArrayList<String>()
        val screens = IphoneScreens(m, crashes.scope, { parts += it.name })
        val form = screens.form
        val key = screens.rows.screenKey
        var held: IphoneRun? = null
        val l = form.list(key, false, false, false) {
            listOf(form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r })
        }
        assertIs<IphoneRow.Press>(l.rows.single()).tap.press(emptyMap())
        val run = assertNotNull(held)
        fun told(what: String, expected: List<String>, act: () -> Unit) {
            parts.clear()
            act()
            assertEquals(expected, parts, what)
        }
        told("the run's line", listOf("FORM")) { run.say(t("late")) }
        told("the run's flag", listOf("FORM")) { run.setFlag("f", true) }
        told("the run's pick", listOf("FORM")) { run.choose("g", "one") }
        assertEquals("late", saidOf(form), "the line lands")
        assertTrue(form.flag("f"), "the flag lands")
        assertEquals("one", form.chosen("g"), "the pick lands")
        told("the same line, flag and pick again", emptyList()) {
            run.say(form.said)
            run.setFlag("f", true)
            run.choose("g", "one")
        }
        told("its end", listOf("FORM")) { run.done() }
        crashes.none()
    }

    @Test
    fun aRunWhoseScreenMovedBeforeTheNewListWasReadChangesNothing() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        var calls = 0
        val screens = IphoneScreens(m, crashes.scope, { calls++ })
        val form = screens.form
        val key = screens.rows.screenKey
        var held: IphoneRun? = null
        val l = form.list(key, false, false, false) {
            listOf(form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r })
        }
        assertIs<IphoneRow.Press>(l.rows.single()).tap.press(emptyMap())
        val run = assertNotNull(held)
        api.lock()
        assertNotEquals(key, IphoneScreenRows.keyOf(m.placeOf(m.snapshots.value)), "the lock is another key")
        calls = 0
        run.say(t("late"))
        run.setFlag("f", true)
        run.choose("g", "one")
        assertNull(form.said, "no line before the new list is read")
        assertFalse(form.flag("f"), "no flag before the new list is read")
        assertNull(form.chosen("g"), "no pick before the new list is read")
        assertEquals(0, calls, "nothing is told")
        screens.rows
        assertNull(form.said, "no line after the new list is read")
        assertFalse(form.flag("f"), "no flag after the new list is read")
        assertNull(form.chosen("g"), "no pick after the new list is read")
        crashes.none()
    }

    @Test
    fun aRunThatEndedSaysSetsAndPicksNothing() {
        val b = RowsBed()
        val f = b.form
        var held: IphoneRun? = null
        val l = f.list("run:ended", false, false, false) {
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r })
        }
        b.row<IphoneRow.Press>(l, "p").tap.press(emptyMap())
        val run = assertNotNull(held)
        run.done()
        b.calls = 0
        run.say(t("late"))
        run.setFlag("f", true)
        run.choose("g", "one")
        assertNull(f.said, "no line")
        assertFalse(f.flag("f"), "no flag")
        assertNull(f.chosen("g"), "no pick")
        assertEquals(0, b.calls, "nothing is told")
        b.crashes.none()
    }

    @Test
    fun theFormsOwnFunctionsStayShutOutsideATapWhileARunWaitsAndAfterItsChanges() {
        val b = RowsBed()
        val f = b.form
        var held: IphoneRun? = null
        val l = f.list("run:shut", false, false, false) {
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r })
        }
        b.row<IphoneRow.Press>(l, "p").tap.press(emptyMap())
        val run = assertNotNull(held)
        fun outside(what: String) {
            val before = f.said
            val calls = b.calls
            f.say(t("outside"))
            f.setFlag("outside.flag", true)
            f.choose("outside.group", "outside.pick")
            assertEquals(before, f.said, "no line through the form outside a tap $what")
            assertFalse(f.flag("outside.flag"), "no flag through the form outside a tap $what")
            assertNull(f.chosen("outside.group"), "no pick through the form outside a tap $what")
            assertEquals(calls, b.calls, "nothing is told $what")
        }
        outside("while a run waits")
        run.say(t("late"))
        run.setFlag("f", true)
        run.choose("g", "one")
        assertEquals("late", saidOf(f))
        outside("after the run's changes")
        run.done()
        outside("after the run ended")
        b.crashes.none()
    }

    @Test
    fun aRunAnsweredTwiceFreesItsPressOnceAndMakesItsChangesOnce() {
        val b = RowsBed()
        val f = b.form
        val answers = ArrayList<() -> Unit>()
        fun l() = f.list("run:twice", false, false, false) {
            listOf(
                f.input("i", t("i"), IphoneInputKind.PLAIN, false, false, false, true, null),
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, listOf("i")) { _, r ->
                    answers += {
                        r.say(t("answered"))
                        r.setFlag("f", true)
                        r.choose("g", "one")
                        r.answered(listOf("i"))
                    }
                },
                f.press("clear", t("clear"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                    f.setFlag("f", false)
                    f.choose("g", "two")
                    f.say(t("cleared"))
                    r.done()
                },
            )
        }
        b.row<IphoneRow.Press>(l(), "p").tap.press(mapOf("i" to "typed"))
        b.calls = 0
        answers.single().invoke()
        assertEquals(4, b.calls, "the line, the flag, the pick and the end, each told once")
        assertEquals("answered", saidOf(f))
        assertEquals(1, f.resetOf("i"), "the answer spends the input once")
        assertFalse(f.running("p"), "the press is free")

        b.row<IphoneRow.Press>(l(), "clear").tap.press(emptyMap())
        b.row<IphoneRow.Press>(l(), "p").tap.press(mapOf("i" to "typed again"))
        assertEquals(2, answers.size, "the free press starts a second run")
        assertTrue(f.running("p"))

        b.calls = 0
        answers[0].invoke()
        assertTrue(f.running("p"), "the first run's second answer does not free the second run's press")
        assertEquals("cleared", saidOf(f), "its line is not said again")
        assertFalse(f.flag("f"), "its flag is not set again")
        assertEquals("two", f.chosen("g"), "its pick is not made again")
        assertEquals(1, f.resetOf("i"), "the input is not spent again")
        assertEquals(0, b.calls, "nothing is told")
        b.crashes.none()
    }
}
