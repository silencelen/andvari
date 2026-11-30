package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How long a tap and a run live: a tap acts only from the list on show, a run in flight keeps its press busy until it
 * ends whatever is read in between, the gallery and the model's screen keep a form each, and a secret is never echoed.
 */
class IphoneFormLifeTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private val wordsPage = 0
    private val pressesPage = 2
    private val inputsPage = 3

    private fun saysNothing(b: RowsBed, list: IphoneRowList) = assertTrue(b.all(list).none { it.id.endsWith(".said") }, "the page on show says nothing")

    // ---- a tap belongs to its list ----

    @Test
    fun aHeldPressOfAnEarlierPageDoesNothingOnThePageOnShow() {
        val b = RowsBed()
        val held = b.row<IphoneRow.Press>(b.screens.gallery(inputsPage), "inputs.reset.answer")
        b.screens.gallery(wordsPage)
        b.calls = 0
        held.tap.press(mapOf("inputs.reset" to "typed"))
        assertEquals(0, b.calls, "nothing is called")
        assertEquals(0, b.form.resetOf("inputs.reset"), "no reset number moves")
        saysNothing(b, b.screens.gallery(wordsPage))
    }

    @Test
    fun aHeldPickOfAnEarlierPageChoosesNothing() {
        val b = RowsBed()
        val held = b.row<IphoneRow.Pick>(b.screens.gallery(pressesPage), "presses.pick.one")
        b.screens.gallery(wordsPage)
        b.calls = 0
        held.tap.press(emptyMap())
        assertEquals(0, b.calls, "nothing is called")
        assertNull(b.form.chosen("presses.pick"), "nothing is chosen")
        saysNothing(b, b.screens.gallery(wordsPage))
    }

    @Test
    fun aHeldFilePressOfAnEarlierPageMakesNoFile() {
        val b = RowsBed()
        val held = b.row<IphoneRow.Press>(b.screens.gallery(pressesPage), "presses.file")
        b.screens.gallery(wordsPage)
        b.calls = 0
        assertNull(held.tap.file(emptyMap()), "no file is made")
        assertEquals(0, b.calls, "nothing is called")
        saysNothing(b, b.screens.gallery(wordsPage))
    }

    @Test
    fun aHeldScanOfAnEarlierPageHandsItsCodeToNobody() {
        val b = RowsBed()
        val held = b.row<IphoneRow.Scan>(b.screens.gallery(inputsPage), "inputs.scan")
        b.screens.gallery(wordsPage)
        b.calls = 0
        held.read.read("a code")
        assertEquals(0, b.calls, "nothing is called")
        assertNull(b.form.said, "nothing is said")
        saysNothing(b, b.screens.gallery(wordsPage))
    }

    @Test
    fun aPressOfOneKeyPressedAfterAnotherKeyWasReadStartsNoRun() {
        val b = RowsBed()
        var runs = 0
        val a = b.form.list("life:a", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> runs++ })
        }
        b.form.list("life:b", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() })
        }
        b.calls = 0
        b.row<IphoneRow.Press>(a, "p").tap.press(emptyMap())
        assertEquals(0, runs, "no run")
        assertFalse(b.form.running("p"), "nothing in flight in the new form")
        assertEquals(0, b.calls, "nothing is called")
    }

    @Test
    fun aPressOfTheModelsScreenPressedAfterTheScreenMovedStartsNoRun() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        val screens = IphoneScreens(m, crashes.scope, { })
        val key = screens.rows.screenKey
        var runs = 0
        val l = screens.form.list(key, false, false, false) {
            listOf(screens.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs++; r.done() })
        }
        assertEquals(AppPhase.UNLOCKED, m.snapshots.value.phase, "the vault is open")
        api.lock()
        assertNotEquals(key, IphoneScreenRows.keyOf(m.placeOf(m.snapshots.value)), "the lock is another key")
        b(l).tap.press(emptyMap())
        assertEquals(0, runs, "the press of the open vault does not run on the lock's screen")
        crashes.none()
    }

    private fun b(l: IphoneRowList): IphoneRow.Press = l.rows.filterIsInstance<IphoneRow.Press>().single()

    // ---- a tap lives as long as its screen offers it ----

    @Test
    fun aPressHeldFromTheSameScreenReadTwiceWithNothingChangedRunsOnce() {
        val b = RowsBed()
        val runs = ArrayList<IphoneRun>()
        fun l() = b.form.list("life:same", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs += r })
        }
        val held = b.row<IphoneRow.Press>(l(), "p").tap
        l()
        held.press(emptyMap())
        held.press(emptyMap())
        assertEquals(1, runs.size, "the held press runs, once")
        assertTrue(b.form.running("p"))
    }

    @Test
    fun aQuestionsYesHeldOverTheScreenStillActsAfterATickRedrewTheScreen() {
        val b = RowsBed()
        var yes = 0
        fun l() = b.form.list("life:ask", false, false, false) {
            listOf(
                b.form.tickRow("t", t("t"), true),
                IphoneRow.Ask(
                    "q",
                    t("q"),
                    emptyList(),
                    b.form.press("q.yes", t("yes"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> yes++; r.done() },
                    b.form.press("q.no", t("no"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() },
                    true,
                ),
            )
        }
        val held = b.row<IphoneRow.Press>(l(), "q.yes").tap
        b.form.tick("t", true)
        assertTrue(b.row<IphoneRow.Tick>(l(), "t").on, "the tick changed the form")
        held.press(emptyMap())
        assertEquals(1, yes, "the held yes acts")
    }

    @Test
    fun aHeldPressThatTheScreenNowDrawsDisabledOrNoLongerHasDoesNothing() {
        val b = RowsBed()
        var runs = 0
        var enabled = true
        var has = true
        fun l() = b.form.list("life:offer", false, false, false) {
            if (has) {
                listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, r -> runs++; r.done() })
            } else {
                listOf(b.form.press("other", t("other"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() })
            }
        }
        val held = b.row<IphoneRow.Press>(l(), "p").tap
        enabled = false
        l()
        b.calls = 0
        held.press(emptyMap())
        assertEquals(0, runs, "a press drawn disabled now does not run")
        assertEquals(0, b.calls, "nothing is called")
        has = false
        l()
        held.press(emptyMap())
        assertEquals(0, runs, "a press no longer drawn does not run")
        assertEquals(0, b.calls, "nothing is called")
    }

    @Test
    fun aHeldPickChoosesOnlyAnOptionTheScreenStillOffers() {
        val b = RowsBed()
        var options = listOf("one", "two")
        fun l() = b.form.list("life:pick", false, false, false) {
            options.map { b.form.pick(it, "g", t(it), null, true) }
        }
        val first = l()
        val one = b.row<IphoneRow.Pick>(first, "one").tap
        val two = b.row<IphoneRow.Pick>(first, "two").tap
        options = listOf("one")
        l()
        one.press(emptyMap())
        assertEquals("one", b.form.chosen("g"), "an option still offered is chosen")
        b.calls = 0
        two.press(emptyMap())
        assertEquals("one", b.form.chosen("g"), "an option no longer offered is not chosen")
        assertEquals(0, b.calls, "nothing is called")
    }

    @Test
    fun aPressHeldBeforeItsKeyWasLeftAndReadAgainDoesNothingAndTheNewPressActs() {
        val b = RowsBed()
        var runs = 0
        fun a() = b.form.list("life:a", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs++; r.done() })
        }
        val held = b.row<IphoneRow.Press>(a(), "p").tap
        b.form.list("life:b", false, false, false) { emptyList() }
        val fresh = b.row<IphoneRow.Press>(a(), "p").tap
        b.calls = 0
        held.press(emptyMap())
        assertEquals(0, runs, "the press held before the key was left does not run")
        assertEquals(0, b.calls, "nothing is called")
        fresh.press(emptyMap())
        assertEquals(1, runs, "the press of the key read again runs")
    }

    @Test
    fun aHeldScanAndAHeldFilePressThatTheScreenStillOffersAct() {
        val b = RowsBed()
        val got = ArrayList<String>()
        fun l() = b.form.list("life:scanfile", false, false, false) {
            listOf(
                b.form.scan("s", t("s"), true) { got += it },
                b.form.filePress("f", t("f"), IphonePressStyle.MAIN, true, emptyList()) { IphoneFile(byteArrayOf(1), "f.txt") },
            )
        }
        val first = l()
        val scan = b.row<IphoneRow.Scan>(first, "s").read
        val file = b.row<IphoneRow.Press>(first, "f").tap
        l()
        scan.read("a code")
        assertEquals(listOf("a code"), got, "the held scan hands its code to the reader")
        assertNotNull(file.file(emptyMap()), "the held file press makes its file")
    }

    // ---- a tick and an echoed text are sent through their row ----

    private fun tickAndEcho(form: IphoneForm, key: String) = form.list(key, false, false, false) {
        listOf(
            form.tickRow("t", t("t"), true),
            form.input("e", t("e"), IphoneInputKind.PLAIN, false, false, false, true, null),
        )
    }

    @Test
    fun aTickAndAnEchoedTextHeldFromAnotherKeyChangeNothingAndCallNothing() {
        val b = RowsBed()
        val a = tickAndEcho(b.form, "life:a")
        val tick = b.row<IphoneRow.Tick>(a, "t").tap
        val text = assertNotNull(b.row<IphoneRow.Input>(a, "e").tap)
        tickAndEcho(b.form, "life:b")
        b.calls = 0
        tick.tick(true)
        text.typed("hello")
        assertFalse(b.form.ticked("t"), "the other key's tick is not ticked")
        assertNull(b.form.keptTexts["e"], "the other key keeps no text")
        assertEquals(0, b.calls, "nothing is called")
    }

    @Test
    fun aTickAndAnEchoedTextOfTheModelsScreenSentAfterTheScreenMovedChangeNothing() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        var calls = 0
        val screens = IphoneScreens(m, crashes.scope, { calls++ })
        val l = tickAndEcho(screens.form, screens.rows.screenKey)
        val tick = b(l, "t").tap
        val text = assertNotNull(assertIs<IphoneRow.Input>(l.rows.single { it.id == "e" }).tap)
        api.lock()
        calls = 0
        tick.tick(true)
        text.typed("hello")
        assertFalse(screens.form.ticked("t"), "the tick of the open vault is not ticked")
        assertNull(screens.form.keptTexts["e"], "no text is kept")
        assertEquals(0, calls, "nothing is called")
        crashes.none()
    }

    private fun b(l: IphoneRowList, id: String): IphoneRow.Tick = assertIs<IphoneRow.Tick>(l.rows.single { it.id == id })

    @Test
    fun aTickAndAnEchoedTextHeldFromTheSameScreenReadAgainStillAct() {
        val b = RowsBed()
        val first = tickAndEcho(b.form, "life:same")
        val tick = b.row<IphoneRow.Tick>(first, "t").tap
        val text = assertNotNull(b.row<IphoneRow.Input>(first, "e").tap)
        tickAndEcho(b.form, "life:same")
        tick.tick(true)
        text.typed("hello")
        assertTrue(b.form.ticked("t"), "the held tick ticks")
        assertEquals("hello", b.form.keptTexts["e"], "the held input's text is kept")
    }

    // ---- a run in flight lives until it ends ----

    @Test
    fun aRunInFlightKeepsItsPressBusyAcrossAReturnToItsKeyAndItsLateAnswerChangesNothing() {
        val b = RowsBed()
        val runs = ArrayList<IphoneRun>()
        fun a() = b.form.list("life:a", false, false, false) {
            listOf(
                b.form.input("i", t("i"), IphoneInputKind.PLAIN, false, false, false, true, null),
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, listOf("i")) { _, r -> runs += r },
            )
        }
        b.row<IphoneRow.Press>(a(), "p").tap.press(mapOf("i" to "typed"))
        assertEquals(1, runs.size)
        b.form.list("life:b", false, false, false) { emptyList() }
        val back = b.row<IphoneRow.Press>(a(), "p")
        assertTrue(back.busy, "the press is drawn busy on the return")
        back.tap.press(mapOf("i" to "typed"))
        assertEquals(1, runs.size, "no second run")
        assertTrue(b.form.running("p"))

        runs.single().answered(listOf("i"))
        val after = a()
        assertFalse(b.row<IphoneRow.Press>(after, "p").busy, "the press is free once its run ended")
        assertEquals(0, b.form.resetOf("i"), "no reset number of the form on show moved")
        assertEquals(0, b.row<IphoneRow.Input>(after, "i").reset)
        assertNull(b.form.said, "nothing was said by it")
    }

    // ---- the gallery and the model's screen keep a form each ----

    @Test
    fun readingTheGalleryKeepsTheModelsScreenRunAndEchoedText() {
        val b = RowsBed()
        val form = b.screens.form
        val key = b.screens.rows.screenKey
        var runs = 0
        fun screen() = form.list(key, false, false, false) {
            listOf(
                form.input("e", t("e"), IphoneInputKind.PLAIN, false, false, false, true, null),
                form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> runs++ },
            )
        }
        b.row<IphoneRow.Press>(screen(), "p").tap.press(emptyMap())
        b.screens.typed("e", "hello")
        assertEquals("hello", form.keptTexts["e"])
        b.screens.gallery(wordsPage)
        val next = screen()
        assertTrue(b.row<IphoneRow.Press>(next, "p").busy, "the press is still busy")
        assertEquals("hello", form.keptTexts["e"], "the echoed text is still there")
        b.row<IphoneRow.Press>(next, "p").tap.press(emptyMap())
        assertEquals(1, runs)
    }

    @Test
    fun readingTheModelsScreenKeepsTheGallerysRunInFlight() {
        val b = RowsBed()
        b.row<IphoneRow.Press>(b.screens.gallery(pressesPage), "presses.slow").tap.press(emptyMap())
        b.screens.gallery(inputsPage)
        b.screens.tick("inputs.tick", true)
        b.screens.rows
        assertTrue(b.row<IphoneRow.Tick>(b.screens.gallery(inputsPage), "inputs.tick").on, "the tick is still there")
        b.screens.rows
        val back = b.row<IphoneRow.Press>(b.screens.gallery(pressesPage), "presses.slow")
        assertTrue(back.busy, "the gallery's press is still busy")
    }

    // ---- a secret is never echoed ----

    @Test
    fun aSecretInputBuiltWithEchoOnKeepsNoTypedText() {
        val b = RowsBed()
        for (kind in IphoneInputKind.entries.filter { it.secret }) {
            val id = "secret." + kind.name.lowercase()
            b.form.list("life:$id", false, false, false) {
                listOf(IphoneRow.Input(id, t(id), kind, false, true, false, true, 0, null))
            }
            b.form.typed(id, "hunter2")
            assertNull(b.form.keptTexts[id], "$kind keeps nothing")
        }
    }

    // ---- one run in flight for one press ----

    @Test
    fun theSameTapOfOneListPressedTwiceBeforeItsAnswerStartsOneRun() {
        val b = RowsBed()
        val runs = ArrayList<IphoneRun>()
        val l = b.form.list("life:once", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> runs += r })
        }
        val tap = b.row<IphoneRow.Press>(l, "p").tap
        tap.press(emptyMap())
        tap.press(emptyMap())
        assertEquals(1, runs.size, "one run")
    }

    @Test
    fun aDisabledScanHandsWhatItReadsToNobody() {
        val b = RowsBed()
        val got = ArrayList<String>()
        val l = b.form.list("life:scan", false, false, false) {
            listOf(b.form.scan("s", t("s"), false) { got += it })
        }
        b.calls = 0
        b.row<IphoneRow.Scan>(l, "s").read.read("a code")
        assertTrue(got.isEmpty(), "the reader got nothing")
        assertEquals(0, b.calls)
    }

    // ---- a change of the form is told as its own part ----

    @Test
    fun aChangeOfTheFormIsToldOnceAsTheFormAndAChangeOfTheSnapshotAsTheSnapshot() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        val parts = ArrayList<String>()
        val screens = IphoneScreens(m, crashes.scope, { parts += it.name })
        fun told(what: String, expected: List<String>, act: () -> Unit) {
            parts.clear()
            act()
            assertEquals(expected, parts, what)
        }
        screens.gallery(inputsPage)
        told("a tick", listOf("FORM")) { screens.tick("inputs.tick", true) }
        told("the same tick again", emptyList()) { screens.tick("inputs.tick", true) }
        told("a tick of no tick on show", emptyList()) { screens.tick("no.such.tick", true) }
        told("an echoed text", listOf("FORM")) { screens.typed("inputs.echo", "a") }
        told("the same text again", emptyList()) { screens.typed("inputs.echo", "a") }
        val pick = assertIs<IphoneRow.Pick>(walked(screens.gallery(pressesPage)).single { it.id == "presses.pick.one" })
        told("a pick: its run's start, the pick and its run's end", listOf("FORM", "FORM", "FORM")) { pick.tap.press(emptyMap()) }

        val form = screens.galleryForm
        var held: IphoneRun? = null
        val l = form.list("life:told", false, false, false) {
            listOf(form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r })
        }
        val press = assertIs<IphoneRow.Press>(l.rows.single())
        told("the start of a press's run", listOf("FORM")) { press.tap.press(emptyMap()) }
        told("its answer", listOf("FORM")) { assertNotNull(held).answered(emptyList()) }

        parts.clear()
        api.lock()
        assertTrue("SNAPSHOT" in parts, "a change of the snapshot is told as the snapshot: $parts")
        assertFalse("FORM" in parts, "and not as the form: $parts")
        crashes.none()
    }

    @Test
    fun aRunWhoseFormWasDroppedSaysNoLineOnTheFormNowOnShow() {
        val b = RowsBed()
        var goOn: (() -> Unit)? = null
        val a = b.form.list("life:a", false, false, false) {
            listOf(b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                goOn = {
                    b.form.say(t("the run's late line"))
                    r.done()
                }
            })
        }
        b.row<IphoneRow.Press>(a, "p").tap.press(emptyMap())
        fun shown() = b.form.list("life:b", false, false, false) {
            b.form.said?.let { listOf(IphoneRow.Line("b.said", it, IphoneLineLook.QUIET)) } ?: emptyList()
        }
        shown()
        b.calls = 0
        assertNotNull(goOn).invoke()
        assertNull(b.form.said, "nothing is said")
        assertEquals(0, b.calls, "nothing is called")
        saysNothing(b, shown())
    }

    private fun walked(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
}
