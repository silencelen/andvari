package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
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
}
