package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The model, a watcher over it that counts its calls and keeps the parts they named, and the engine's fake that can be
 * made to fault. [unreadable]: whether the saved sign-in could not be read at the start, as the model is told.
 */
internal class RowsBed(scene: FakeScene = FakeScene.FIRST_RUN, unreadable: () -> Boolean = { false }) {
    val crashes = Crashes()
    val api = FaultyEngine(fake(scene))

    /** The model's clock, which only a case moves. */
    var now = 0L
    val m = model(api, crashes, { now }, unreadable)
    var calls = 0
    val parts = ArrayList<IphoneScreenPart>()
    val screens = IphoneScreens(m, crashes.scope, { part ->
        calls++
        parts += part
    })
    /** The gallery's form: the gallery's pages and a case's own lists are built over it. */
    val form: IphoneForm get() = screens.galleryForm

    /** Every row of [list], those inside an ask and a notice too. */
    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    /** Every page of the gallery as it is drawn now. */
    fun pages(): List<IphoneRowList> = (0 until screens.galleryPages).map { screens.gallery(it) }
}

/** The parts of a gallery line: its plain words say what the row shows, part by part. */
private fun parts(t: IphoneText): List<String> = assertIs<IphoneText.Plain>(t).text.split(IphoneGallery.PARTS)

/**
 * The iPhone's screens as rows ([IphoneRowList]): ids, the taps' containment, what a press gets, one run in flight,
 * the form, and the list of a screen that is not drawn yet. Over the gallery of rows and the engine's fake.
 */
class IphoneRowsTest {
    // The gallery's pages are read one at a time: each is a screen key of its own, so reading another drops the form.
    private val pressesPage = 2
    private val inputsPage = 3
    private val asksPage = 4

    private fun presses(b: RowsBed): IphoneRowList = b.screens.gallery(pressesPage)

    /** The row [make] builds, drawn alone by a list read of [key] over the gallery's form: a tap is offered only so. */
    private fun <T : IphoneRow> listed(b: RowsBed, key: String = "rows:own", make: () -> T): T {
        var made: T? = null
        b.form.list(key, false, false, false) { listOf(make().also { made = it }) }
        return assertNotNull(made)
    }

    // ---- ids ----

    /** Attack: a row without an id, or two rows of one list under one id (an ask's rows and a notice's presses count). */
    @Test
    fun everyRowOfEveryListHasAnIdOfItsOwn() {
        val b = RowsBed()
        b.row<IphoneRow.Press>(b.screens.gallery(asksPage), "asks.over.open").tap.press(emptyMap())
        val over = b.screens.gallery(asksPage)
        assertNotNull(b.all(over).firstOrNull { it is IphoneRow.Ask && it.over }, "the question over the screen is open")
        val lists = listOf(over) + b.pages() + listOf(FakeScene.FIRST_RUN, FakeScene.SIGN_IN, FakeScene.LOCKED, FakeScene.KIT_REVEAL).map { RowsBed(it).screens.rows }
        for (l in lists) {
            val ids = b.all(l).map { it.id }
            assertTrue(ids.none { it.isBlank() }, "${l.screenKey}: no blank id")
            assertEquals(ids.size, ids.toSet().size, "${l.screenKey}: every id once: $ids")
        }
    }

    // ---- the taps' containment ----

    /** Attack: a tap whose action throws throws into Swift, says nothing, says it at every press, or stays in flight. */
    @Test
    fun aFaultOfATapIsContainedAndSaidOnce() {
        val b = RowsBed()
        var runs = 0
        val press = listed(b) {
            b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ ->
                runs++
                throw IllegalStateException("a fault")
            }
        }
        press.tap.press(emptyMap())
        val said = assertNotNull(b.m.wentWrong.value, "the fault is said")
        assertEquals(ModelLine.WENT_WRONG, said.line)
        assertFalse(b.form.running("p"), "the run ended")
        press.tap.press(emptyMap())
        assertEquals(2, runs, "it can be pressed again")
        assertSame(said, b.m.wentWrong.value, "said once")
        b.crashes.none()
    }

    /** Attack: a file or a camera read that throws escapes, or a file of a fault is offered. */
    @Test
    fun aFaultOfAFileOrAReadIsContained() {
        val b = RowsBed()
        val file = listed(b) { b.form.filePress("f", IphoneText.Plain("f"), IphonePressStyle.MAIN, true, emptyList()) { _ -> throw IllegalStateException("a fault") } }
        assertNull(file.tap.file(emptyMap()), "no file")
        assertNotNull(b.m.wentWrong.value, "the fault is said")
        listed(b) { b.form.scan("s", IphoneText.Plain("s"), true) { _ -> throw IllegalStateException("a fault") } }.read.read("text")
        b.crashes.none()
    }

    /** Attack: the lock met by a tap is said otherwise than a plain call says it. */
    @Test
    fun theLockLeavesATapAsItLeavesAPlainCall() {
        val plain = RowsBed()
        plain.api.fault = { KeysGoneException() }
        plain.api.failing = 1
        plain.screens.actions.back()
        val expected = assertNotNull(ownSaid(plain.api, plain.m), "a plain call says the lock")

        val b = RowsBed()
        val press = listed(b) { b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> throw KeysGoneException() } }
        press.tap.press(emptyMap())
        assertEquals(expected, ownSaid(b.api, b.m), "the tap says the lock as the plain call does")
        assertNull(b.m.wentWrong.value, "the lock is not a fault")
        assertFalse(b.form.running("p"), "the run ended")
        plain.crashes.none()
        b.crashes.none()
    }

    /** Attack: a cancellation is swallowed by a tap while a plain call lets it go, or it leaves the press in flight. */
    @Test
    fun aCancellationLeavesATapAsItLeavesAPlainCall() {
        val plain = RowsBed()
        plain.api.fault = { CancellationException("cancelled") }
        plain.api.failing = 1
        assertIs<CancellationException>(runCatching { plain.screens.actions.back() }.exceptionOrNull(), "a plain call")

        val b = RowsBed()
        var runs = 0
        val press = listed(b) {
            b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ ->
                runs++
                throw CancellationException("cancelled")
            }
        }
        assertIs<CancellationException>(runCatching { press.tap.press(emptyMap()) }.exceptionOrNull(), "a tap")
        assertNull(b.m.wentWrong.value, "nothing is said")
        runCatching { press.tap.press(emptyMap()) }
        assertEquals(2, runs, "not left in flight")
    }

    // ---- what a press gets ----

    /** Attack: a press gets a text it does not name, or runs while one it names is missing or blank. */
    @Test
    fun aPressGetsExactlyTheTextsItNames() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = b.form.list("rows:own", false, false, false) {
            listOf("a", "b", "c").map { b.form.input(it, IphoneText.Plain(it), IphoneInputKind.PLAIN, false, false, false, false, null) } +
                b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, listOf("a", "c")) { typed, run ->
                    got += typed
                    run.done()
                }
        }
        val press = b.row<IphoneRow.Press>(list, "p")
        press.tap.press(mapOf("a" to "1", "b" to "2", "c" to "3", "z" to "9"))
        assertEquals(listOf(mapOf("a" to "1", "c" to "3")), got.toList())
        press.tap.press(mapOf("a" to "1", "c" to "  "))
        press.tap.press(mapOf("a" to "1", "b" to "2"))
        press.tap.press(mapOf("c" to "3"))
        press.tap.press(emptyMap())
        assertEquals(1, got.size, "a missing or blank text: nothing runs")
    }

    /** Attack: the gallery's press that names two of three inputs gets the third. */
    @Test
    fun theGallerysPressGetsTwoOfThreeInputs() {
        val b = RowsBed()
        val l = b.screens.gallery(inputsPage)
        b.row<IphoneRow.Press>(l, "inputs.three.send").tap.press(mapOf("inputs.three.a" to "x", "inputs.three.b" to "y", "inputs.three.c" to "z"))
        val said = b.row<IphoneRow.Line>(b.screens.gallery(inputsPage), "inputs.said")
        assertEquals(listOf("inputs.three.a inputs.three.c"), parts(said.text).drop(1))
    }

    /** Attack: a press that is not enabled, or busy, runs all the same. */
    @Test
    fun aPressThatIsNotEnabledOrBusyDoesNothing() {
        val b = RowsBed()
        val l = presses(b)
        b.row<IphoneRow.Press>(l, "presses.disabled").tap.press(emptyMap())
        b.row<IphoneRow.Press>(l, "presses.busy").tap.press(emptyMap())
        assertTrue(b.all(presses(b)).none { it.id == "presses.said" }, "nothing ran")
        b.row<IphoneRow.Press>(presses(b), "presses.main").tap.press(emptyMap())
        assertTrue(b.all(presses(b)).any { it.id == "presses.said" }, "an enabled press of the newest list runs")
    }

    // ---- one run in flight ----

    /** Attack: a second press before the first answered starts the action again, or the press stays dead after it. */
    @Test
    fun aPressRunsOnceUntilItIsAnswered() {
        val b = RowsBed()
        val runs = ArrayList<IphoneRun>()
        val press = listed(b) { b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run -> runs += run } }
        press.tap.press(emptyMap())
        press.tap.press(emptyMap())
        assertEquals(1, runs.size, "one run in flight")
        runs[0].done()
        press.tap.press(emptyMap())
        assertEquals(2, runs.size, "runs again after the answer")
    }

    /** Attack: the gallery's waiting press is not shown busy while it runs, or a press of its newer row starts it again. */
    @Test
    fun theGallerysWaitingPressIsBusyUntilAnswered() {
        val b = RowsBed()
        b.row<IphoneRow.Press>(presses(b), "presses.slow").tap.press(emptyMap())
        val l = presses(b)
        val slow = b.row<IphoneRow.Press>(l, "presses.slow")
        assertTrue(slow.busy, "busy while in flight")
        slow.tap.press(emptyMap())
        b.row<IphoneRow.Press>(l, "presses.slow.answer").tap.press(emptyMap())
        assertFalse(b.row<IphoneRow.Press>(presses(b), "presses.slow").busy, "answered")
        assertFalse(b.form.running("presses.slow"))
    }

    // ---- the form ----

    /** Attack: a tick is not in the next list, calls Swift more than once or not at all, or an unknown id keeps a state. */
    @Test
    fun aTickShowsInTheNextListAndCallsOnce() {
        val b = RowsBed()
        b.screens.gallery(inputsPage)
        b.calls = 0
        b.screens.tick("inputs.tick", true)
        assertEquals(1, b.calls, "one call")
        val l = b.screens.gallery(inputsPage)
        assertTrue(b.row<IphoneRow.Tick>(l, "inputs.tick").on)
        assertEquals("on", parts(b.row<IphoneRow.Line>(l, "inputs.tick.line").text).last())
        b.screens.tick("inputs.tick", true)
        b.screens.tick("inputs.tick.disabled", true)
        b.screens.tick("no such tick", true)
        assertEquals(1, b.calls, "no change, no call")
        assertFalse(b.row<IphoneRow.Tick>(b.screens.gallery(inputsPage), "inputs.tick.disabled").on)
    }

    /** Attack: a pick does not change its line, or a pick that is not enabled is chosen. */
    @Test
    fun aPickChangesItsLine() {
        val b = RowsBed()
        b.row<IphoneRow.Pick>(presses(b), "presses.pick.two").tap.press(emptyMap())
        val l = presses(b)
        assertTrue(b.row<IphoneRow.Pick>(l, "presses.pick.two").chosen)
        assertFalse(b.row<IphoneRow.Pick>(l, "presses.pick.one").chosen)
        assertEquals("presses.pick.two", parts(b.row<IphoneRow.Line>(l, "presses.pick.line").text).last())
        b.row<IphoneRow.Pick>(l, "presses.pick.disabled").tap.press(emptyMap())
        assertTrue(b.row<IphoneRow.Pick>(presses(b), "presses.pick.two").chosen, "the disabled choice was not taken")
    }

    /** Attack: an echo does not change the row that depends on it, or a text of another id (a secret above all) is kept. */
    @Test
    fun onlyAnEchoedInputIsKeptAndChangesItsRow() {
        val b = RowsBed()
        val before = b.screens.gallery(inputsPage)
        b.calls = 0
        b.screens.typed("inputs.kind.password", "a secret")
        b.screens.typed("inputs.kind.new_password", "a secret")
        b.screens.typed("inputs.three.a", "plain but not echoed")
        b.screens.typed("no such input", "text")
        assertEquals(0, b.calls, "nothing changed")
        assertTrue(b.form.keptTexts.isEmpty(), "nothing kept: ${b.form.keptTexts.keys}")
        assertEquals(
            before.rows.map { (it as? IphoneRow.Title)?.text?.shown() },
            b.screens.gallery(inputsPage).rows.map { (it as? IphoneRow.Title)?.text?.shown() },
        )
        b.screens.typed("inputs.echo", "hello")
        assertEquals(1, b.calls)
        assertEquals("hello", parts(b.row<IphoneRow.Title>(b.screens.gallery(inputsPage), "inputs.echo.title").text).last())
        assertEquals(setOf("inputs.echo"), b.form.keptTexts.keys)
    }

    /** Attack: a secret kind asked to echo is echoed all the same. */
    @Test
    fun aSecretKindIsNeverEchoed() {
        val b = RowsBed()
        for (kind in IphoneInputKind.entries.filter { it.secret }) {
            val input = b.form.input("s", IphoneText.Plain("s"), kind, false, false, false, true, null)
            assertFalse(input.echo, "$kind")
            b.form.list("a list", false, false, false) { listOf(input) }
            b.screens.typed("s", "a secret")
            assertTrue(b.form.keptTexts.isEmpty(), "$kind is kept nowhere")
        }
    }

    /** Attack: another screen keeps the form, or an answer of a run of the dropped form changes the new one. */
    @Test
    fun anotherScreenKeyDropsTheForm() {
        val b = RowsBed()
        b.screens.gallery(inputsPage)
        b.screens.tick("inputs.tick", true)
        b.screens.typed("inputs.echo", "hello")
        b.screens.gallery(asksPage)
        val l = b.screens.gallery(inputsPage)
        assertFalse(b.row<IphoneRow.Tick>(l, "inputs.tick").on, "the tick is dropped")
        assertTrue(b.form.keptTexts.isEmpty(), "the echo is dropped")

        val runs = ArrayList<IphoneRun>()
        listed(b, l.screenKey) { b.form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run -> runs += run } }.tap.press(emptyMap())
        b.screens.gallery(asksPage)
        b.calls = 0
        runs.single().answered(listOf("inputs.reset"))
        assertEquals(0, b.form.resetOf("inputs.reset"), "the new form is not changed")
        assertEquals(0, b.calls)
    }

    /** Attack: the reset number does not go up after the answer, or goes up after a fault that was contained. */
    @Test
    fun theResetNumberGoesUpAfterTheAnswerAndNotAfterAFault() {
        val b = RowsBed()
        val typed = mapOf("inputs.reset" to "text")
        val start = b.row<IphoneRow.Input>(b.screens.gallery(inputsPage), "inputs.reset").reset
        b.row<IphoneRow.Press>(b.screens.gallery(inputsPage), "inputs.reset.fault").tap.press(typed)
        assertNotNull(b.m.wentWrong.value, "the fault is said")
        assertEquals(start, b.row<IphoneRow.Input>(b.screens.gallery(inputsPage), "inputs.reset").reset, "a fault spends nothing")
        b.row<IphoneRow.Press>(b.screens.gallery(inputsPage), "inputs.reset.answer").tap.press(typed)
        assertEquals(start + 1, b.row<IphoneRow.Input>(b.screens.gallery(inputsPage), "inputs.reset").reset, "the answer spends the text")
        b.crashes.none()
    }

    // ---- the screens ----

    /** Attack: the key follows the screen object, or two kinds of screen, or two phases, share one key. */
    @Test
    fun theScreenKeyIsThePhaseAndTheScreensClass() {
        val one = RowsBed(FakeScene.SIGN_IN_CHOICE)
        val two = RowsBed(FakeScene.SIGN_IN_CHOICE)
        assertNotSame(one.api.snapshot.entry, two.api.snapshot.entry)
        assertEquals(one.screens.rows.screenKey, two.screens.rows.screenKey)
        val other = RowsBed(FakeScene.SIGN_IN)
        assertNotEquals(one.screens.rows.screenKey, other.screens.rows.screenKey)
        val locked = RowsBed(FakeScene.LOCKED)
        assertEquals(AppPhase.LOCKED, locked.api.snapshot.phase)
        assertNotEquals(one.screens.rows.screenKey, locked.screens.rows.screenKey)
        assertNotEquals(
            IphoneScreenRows.keyOf(Place(AppPhase.ENTRY, one.api.snapshot.entry!!::class)),
            IphoneScreenRows.keyOf(Place(AppPhase.LOCKED, one.api.snapshot.entry!!::class)),
        )
    }

    /** Attack: a screen is drawn without its line that says it is not drawn yet, or its id does not name the screen. */
    @Test
    fun aScreenNotDrawnYetSaysSo() {
        val b = RowsBed(FakeScene.KIT_CONFIRM)
        val place = b.m.placeOf(b.api.snapshot)
        val screen = assertNotNull(place.screen, "the bed: a place with a screen")
        val l = IphoneScreenRows.notDrawn(b.screens.form, place)
        val line = assertIs<IphoneRow.Line>(l.rows.single())
        assertEquals("notDrawn." + screen.simpleName, line.id)
        assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, assertIs<IphoneText.Ph>(line.text).placeholder)
    }
}
