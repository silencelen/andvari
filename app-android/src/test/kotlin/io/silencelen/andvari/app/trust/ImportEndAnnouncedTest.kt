package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.net.NoAnswerKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How a CSV import ended is said once when its line appears, politely: the line of an import that stopped, and the line
 * of one that is done, which also tells of a row the server did not accept. Each comes after the Import press with no
 * change of screen, so TalkBack would otherwise say neither. A polite live region, so a redraw does not say it again.
 * Where the closing line follows, it alone is said: the done line above it is then no live region.
 *
 * Under a long plan the line comes up below what the dialog shows, where a person can miss it and a screen reader is
 * given nothing to read. So the dialog goes to it as it comes, and it is a live region only once it stands in view. Where
 * two lines tell the end and do not both fit, the dialog goes to where the first one starts, but always as far as the
 * second one's first row. It goes there once, and never while the person moves the plan: a person who scrolls up
 * afterwards stays where they are.
 *
 * The import runs on the content, over its pretend server, and each line is looked for as the content's view holds it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImportEndAnnouncedTest {
    /** A file whose one row can be imported. */
    private val good = "name,url,username,password\nShop,https://shop.example,ada,pw1\n"

    /** [good] and a second row with too few fields, which can't be read. */
    private val oneUnreadable = good + "Mail,ada\n"

    /** 25 logins of one site and username under one long name: the plan renames all but the first, and names 20 of those. */
    private val longPlan = "name,url,username,password\n" +
        (1..25).joinToString("") { "A shop kept under the whole long title its page had on the day the browser first offered to save it,https://shop.example,ada,pw$it\n" }

    /** [longPlan] and 25 rows with too few fields, which can't be read: the plan lists 20 of them. */
    private val longPlanWithUnreadable = longPlan + (1..25).joinToString("") { "Mail $it,ada\n" }

    /**
     * The done line where the server did not accept two of the rows. The pretend server takes every row, so the test puts
     * this line in itself.
     */
    private val twoRefused = "Added 23 items to \u201cPersonal\u201d. The server didn't accept 2 rows. Add them by hand from the CSV file if you need them, " +
        "then delete the file: it holds your passwords in plain text."

    /** Every window a test drew the import in. */
    private val opened = mutableListOf<ActivityController<WordsActivity>>()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    /** Each of those windows is closed before the test ends, so nothing its drawing started outlives the test. */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The content with [csv] read, its plan open, and nothing imported yet. */
    private fun planOf(csv: String): FakeVaultContent {
        val c = FakeVaultContent()
        assertEquals(ActionResult.Ok, runBlocking { c.importCsv(csv.encodeToByteArray()) }, "bed: the file is read")
        return c
    }

    /** The press on Import, run to its end. */
    private fun imported(c: FakeVaultContent) = assertEquals(ActionResult.Ok, runBlocking { c.confirmImport() }, "bed: the import ran")

    /** The content once [csv] was read and Import was pressed; [before] scripts the pretend server ahead of the press. */
    private fun afterImport(csv: String, before: (FakeVaultContent) -> Unit = {}): FakeVaultContent = planOf(csv).also {
        before(it)
        imported(it)
    }

    private fun viewOf(c: FakeVaultContent): CsvImportView = assertNotNull(c.state.csvImport, "bed: the import is open")

    /** The import as it is drawn from [v], with the frames after it: a line is a live region only once it stands in view. */
    private fun drawn(c: FakeVaultContent, v: CsvImportView) = DrawnForReading(1f) { ImportView(c, c.state, v) }

    /** The live region of the one text that draws [line]. */
    private fun DrawnForReading.regionOf(line: String): LiveRegionMode? = node(line).config.getOrNull(SemanticsProperties.LiveRegion)

    @Test
    fun theLineOfAnImportThatStoppedIsAPoliteLiveRegion() {
        val c = afterImport(good) { it.failNextWith(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT)) }
        val v = viewOf(c)
        assertNull(v.done, "bed: the import is not done")
        val line = assertNotNull(v.error, "bed: the import stopped")
        assertEquals(LiveRegionMode.Polite, drawn(c, v).regionOf(line), "why the import stopped is said once, politely")
    }

    /**
     * No closing line follows when no row was left out, so the done line is all that is said of the end. A row the
     * server did not accept is told of in that same line.
     */
    @Test
    fun theDoneLineWithNoClosingLineAfterItIsAPoliteLiveRegion() {
        val c = afterImport(good)
        val v = viewOf(c)
        assertNull(importClosingLine(v), "bed: no closing line follows")
        val line = assertNotNull(v.done, "bed: the import is done")
        assertEquals(LiveRegionMode.Polite, drawn(c, v).regionOf(line), "that the import is done is said once, politely")
    }

    /** Two lines that come at one moment have no set order, so the done line is not said beside the closing line. */
    @Test
    fun theDoneLineIsNotSaidOverTheClosingLineThatFollowsIt() {
        val c = afterImport(oneUnreadable)
        val v = viewOf(c)
        val closing = assertNotNull(importClosingLine(v), "bed: a row was left out, so the closing line stands")
        val line = assertNotNull(v.done, "bed: the import is done")
        val drawn = drawn(c, v)
        assertEquals(LiveRegionMode.Polite, drawn.regionOf(closing), "bed: the closing line is said by now")
        assertNull(drawn.regionOf(line), "the done line is no live region where the closing line is said")
    }

    @Test
    fun theClosingLineKeepsItsOwnPoliteLiveRegion() {
        val c = afterImport(oneUnreadable)
        val v = viewOf(c)
        val line = assertNotNull(importClosingLine(v), "bed: a row was left out, so the closing line stands")
        assertEquals(LiveRegionMode.Polite, drawn(c, v).regionOf(line), "the closing line is said once, politely")
    }

    @Test
    fun theDialogGoesToTheLineOfAnImportThatStopped() {
        assertTheDialogGoesTo(longPlanWithUnreadable, before = { it.failNextWith(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT)) }) { v ->
            assertNull(v.done, "bed: the import is not done")
            v.error
        }
    }

    @Test
    fun theDialogGoesToTheDoneLineWhereNoClosingLineFollowsIt() {
        assertTheDialogGoesTo(longPlan) { v ->
            assertNull(importClosingLine(v), "bed: no closing line follows")
            v.done
        }
    }

    @Test
    fun theDialogGoesToTheClosingLineWithTheDoneLineAboveIt() {
        assertTheDialogGoesTo(longPlanWithUnreadable, above = { it.done }) { v -> importClosingLine(v) }
    }

    /**
     * With large text or in a low window, the done line and the closing line can be taller together than what the dialog
     * shows. It then shows the done line from its start, and the closing line under it as far as that fits: a screen reader
     * is given all of its words.
     */
    @Test
    fun whereBothLinesDoNotFitTheDialogGoesToWhereTheFirstOneStarts() {
        val (first, second) = heightsOfTheTwoLines()
        val c = planOf(longPlanWithUnreadable)
        val low = columnOf(c, first + second / 2)
        imported(c)
        low.settle()
        val done = assertNotNull(low.drawing(assertNotNull(viewOf(c).done, "bed: the import is done")), "bed: the done line is drawn, once")
        assertTrue(first + second > low.height, "bed: the two lines do not both fit in what shows")
        assertTrue(low.top(done) in -1f..1f, "the done line shows from its start: ${low.where(done)}")
        assertSaidWhereItStarts(low, CsvImportView.NOT_IMPORTED_CLOSING)
    }

    /**
     * The done line alone can fill a very low window. It can end with the advice to delete the file, so the closing line,
     * which says to check it for rows that were not imported, still starts in view: only then is it said.
     */
    @Test
    fun whereTheDoneLineAloneFillsTheDialogTheClosingLineStillStartsInView() {
        val refused: (CsvImportView) -> CsvImportView = { if (it.done == null) it else it.copy(done = twoRefused) }
        val (first, _) = heightsOfTheTwoLines(refused)
        val c = planOf(longPlanWithUnreadable)
        val low = columnOf(c, first, refused)
        imported(c)
        low.settle()
        val done = assertNotNull(low.drawing(twoRefused), "bed: the done line is drawn, once")
        assertEquals(low.height, done.size.height, "bed: the done line alone fills what shows")
        assertSaidWhereItStarts(low, CsvImportView.NOT_IMPORTED_CLOSING)
    }

    /**
     * A finger is moving the plan as the import ends. The dialog leaves the plan to it, and goes to the lines once it lifts.
     * Until then the closing line stands out of view, where a screen reader is given nothing, so it is not said.
     */
    @Test
    fun anEndThatComesWhileAFingerMovesThePlanWaitsForIt() {
        val c = planOf(longPlanWithUnreadable)
        val dialog = dialogOf(c)
        dialog.dragAndHold()
        val held = dialog.range.value()
        assertTrue(held > 0f, "bed: the finger moved the plan")
        imported(c)
        dialog.settle()
        val waiting = assertNotNull(dialog.drawing(CsvImportView.NOT_IMPORTED_CLOSING), "bed: the closing line is drawn, once")
        assertTrue(dialog.top(waiting) >= dialog.height, "bed: the closing line is out of view: ${dialog.where(waiting)}")
        assertNull(waiting.config.getOrNull(SemanticsProperties.LiveRegion), "the closing line is not said while it is out of view")
        assertEquals(held, dialog.range.value(), "the plan stays where the finger holds it")
        ComposeLiveness.assertLive("the plan stays where the finger holds it")
        dialog.lift()
        assertSaidWhereItStarts(dialog, CsvImportView.NOT_IMPORTED_CLOSING)
    }

    /**
     * A finger comes down on the plan while the dialog is on its way to the lines, and stops it there. The closing line is
     * not said out of view, and the dialog goes on once the finger lifts.
     */
    @Test
    fun aFingerThatStopsTheDialogOnItsWayToTheLinesIsWaitedFor() {
        val c = planOf(longPlanWithUnreadable)
        val dialog = dialogOf(c)
        imported(c)
        var down = false
        dialog.settle {
            if (!down && dialog.range.value() > 0f) {
                down = true
                dialog.hold()
            }
        }
        assertTrue(down, "bed: the dialog sets out for the lines")
        val waiting = assertNotNull(dialog.drawing(CsvImportView.NOT_IMPORTED_CLOSING), "bed: the closing line is drawn, once")
        assertTrue(dialog.top(waiting) >= dialog.height, "bed: the closing line is out of view: ${dialog.where(waiting)}")
        assertNull(waiting.config.getOrNull(SemanticsProperties.LiveRegion), "the closing line is not said while it is out of view")
        ComposeLiveness.assertLive("the closing line is not said while it is out of view")
        dialog.lift()
        assertSaidWhereItStarts(dialog, CsvImportView.NOT_IMPORTED_CLOSING)
    }

    /** The done line names the vault. A vault renamed on another device changes its words, and that is no new end. */
    @Test
    fun aVaultRenamedAfterTheEndPullsNobodyDownAgain() {
        val (first, second) = heightsOfTheTwoLines()
        val renamed = mutableStateOf(false)
        val c = planOf(longPlanWithUnreadable)
        val plan = columnOf(c, first + second) { if (renamed.value) it.copy(done = it.done?.replace(it.vaultName, "Home")) else it }
        imported(c)
        plan.settle()
        assertTrue(plan.range.value() > 0f, "bed: the plan went to the lines")
        plan.scrollUp()
        assertEquals(0f, plan.range.value(), "bed: the person scrolls up to the start")
        renamed.value = true
        plan.settle()
        val v = viewOf(c)
        assertNotNull(plan.drawing(assertNotNull(v.done, "bed: the import is done").replace(v.vaultName, "Home")), "bed: the done line names the vault anew")
        assertEquals(0f, plan.range.value(), "the person stays where they scrolled to")
        ComposeLiveness.assertLive("the person stays where they scrolled to")
    }

    /**
     * Draws the dialog of [csv]'s import from its plan to its end, [before] scripting the pretend server ahead of the run.
     * [telling] is the line that tells the end, from the view the content then holds; [above] a line right above it that
     * shows with it. The dialog goes to the line. There a screen reader is given it, as a polite live region, which it was
     * not while out of view. A person who scrolls up afterwards stays there.
     */
    private fun assertTheDialogGoesTo(csv: String, before: (FakeVaultContent) -> Unit = {}, above: (CsvImportView) -> String? = { null }, telling: (CsvImportView) -> String?) {
        val c = planOf(csv)
        val dialog = dialogOf(c)
        assertEquals(0f, dialog.range.value(), "bed: the dialog opens at its start")
        before(c)
        imported(c)
        val v = viewOf(c)
        val line = assertNotNull(telling(v), "bed: the import ended, and a line tells how")
        // The nodes that drew the line while it was no live region, and once it was one; and how often it was one though a
        // screen reader was given nothing.
        val plain = mutableSetOf<Int>()
        val live = mutableSetOf<Int>()
        var unread = 0
        dialog.settle {
            val n = dialog.drawing(line) ?: return@settle
            if (n.config.getOrNull(SemanticsProperties.LiveRegion) == null) {
                plain += n.id
            } else {
                live += n.id
                if (dialog.given(n) == null) unread++
            }
        }
        val n = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once")
        assertTrue(dialog.range.value() + dialog.top(n) >= dialog.height, "bed: from the dialog's start the line is out of view")
        assertTrue(dialog.inView(n), "the dialog goes to the line that tells how the import ended: ${dialog.where(n)}")
        above(v)?.let {
            val over = assertNotNull(dialog.drawing(it), "bed: the line above it is drawn, once")
            assertTrue(over.size.height + n.size.height <= dialog.height, "bed: both lines fit in what the dialog shows")
            assertTrue(dialog.inView(over), "the line right above it shows with it: ${dialog.where(over)}")
        }
        assertSaidWhereItStarts(dialog, line)
        assertEquals(0, unread, "the line is a live region only where a screen reader is given it, never out of view")
        // The window tells a screen reader of a newly drawn line by itself; of a line that only changed, not always.
        assertTrue(plain.isNotEmpty() && plain.none { it in live }, "the line is drawn anew as it becomes a live region: first $plain, then $live")

        dialog.scrollUp()
        assertEquals(0f, dialog.range.value(), "the person scrolls up to the start")
        // The dialog is drawn again, over the same end.
        c.setQuery("a")
        dialog.settle()
        assertEquals(0f, dialog.range.value(), "the person stays where they scrolled to")
        ComposeLiveness.assertLive("the person stays where they scrolled to")
    }

    /** [line] starts in what [shown] shows. There a screen reader is given all of its words, as a polite live region. */
    private fun assertSaidWhereItStarts(shown: Drawn, line: String) {
        val n = assertNotNull(shown.drawing(line), "bed: the line is drawn, once")
        assertTrue(shown.top(n) >= -1f && shown.top(n) < shown.height, "the line starts in view: ${shown.where(n)}")
        val given = assertNotNull(shown.given(n), "in view, a screen reader is given the line")
        assertEquals(line, given.text?.toString(), "and reads all of its words")
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, given.liveRegion, "the line in view is a polite live region")
    }

    /** The import [c] holds open, as the vault draws it: its dialog. */
    private fun dialogOf(c: FakeVaultContent) = Drawn {
        val state by c.states.collectAsState()
        state.csvImport?.let { ImportDialog(c, state, it) }
    }

    /**
     * The same import in a column that scrolls, [height] px high: what a dialog shows of its plan where large text or a low
     * window leaves it no more. [view] is what is drawn of the import the content holds.
     */
    private fun columnOf(c: FakeVaultContent, height: Int, view: (CsvImportView) -> CsvImportView = { it }) = Drawn {
        val state by c.states.collectAsState()
        val high = with(LocalDensity.current) { height.toDp() }
        Column(Modifier.size(280.dp, high).verticalScroll(rememberScrollState())) { state.csvImport?.let { ImportView(c, state, view(it)) } }
    }

    /** How high the done line and the closing line stand in such a column, in px. */
    private fun heightsOfTheTwoLines(view: (CsvImportView) -> CsvImportView = { it }): Pair<Int, Int> {
        val c = afterImport(longPlanWithUnreadable)
        val roomy = columnOf(c, 1_500, view)
        val v = view(viewOf(c))
        fun high(line: String?): Int = assertNotNull(roomy.drawing(assertNotNull(line, "bed: the import is done, and a row was left out")), "bed: the line is drawn, once").size.height
        return high(v.done) to high(importClosingLine(v))
    }

    /**
     * What [draws] draws in a phone's activity, read in its own window: where a line stands in the column that scrolls, and
     * what a screen reader is given of it.
     */
    private inner class Drawn(draws: @Composable () -> Unit) {
        private val activity: WordsActivity = Robolectric.buildActivity(WordsActivity::class.java).setup().also { opened += it }.get()
        private val window: ViewRootForTest

        init {
            activity.setContent {
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity)) { AndvariTheme { draws() } }
            }
            settle()
            window = assertNotNull(drawings().singleOrNull { root -> nodes(root).any { scrolls(it) } }, "bed: one window holds the column that scrolls")
        }

        /**
         * Runs the main thread for about two seconds, longer than the scroll to a line takes, one message at a time: by
         * itself this runner runs a whole scroll in one step, and lays nothing out on the way. After each message the
         * drawing is laid out, as a phone does in each frame (a scroll moves what is placed, and only a layout places it
         * anew); then [each] runs.
         */
        @OptIn(ExperimentalComposeUiApi::class)
        fun settle(each: () -> Unit = {}) {
            val looper = shadowOf(Looper.getMainLooper())
            fun laidOut() {
                drawings().filter { it.view.isLaidOut }.forEach { it.measureAndLayoutForTest() }
                each()
            }
            var messages = 0
            repeat(120) {
                while (!looper.isIdle) {
                    assertTrue(messages++ < 20_000, "bed: the main thread comes to rest")
                    looper.runOneTask()
                    laidOut()
                }
                looper.idleFor(Duration.ofMillis(16))
                laidOut()
            }
        }

        /** The drawings in every window of this activity: its own, and a dialog's over it. */
        private fun drawings(): List<ViewRootForTest> {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            val mine = views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
            return (listOf(activity.window.decorView) + mine).distinct().flatMap { roots(it) }
        }

        private fun ofThisActivity(context: Context?): Boolean =
            generateSequence(context) { (it as? ContextWrapper)?.baseContext }.any { it === activity }

        private fun roots(v: View): List<ViewRootForTest> = buildList {
            if (v is ViewRootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun nodes(root: ViewRootForTest): List<SemanticsNode> = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)

        private fun scrolls(n: SemanticsNode): Boolean = SemanticsProperties.VerticalScrollAxisRange in n.config

        private val column: SemanticsNode get() = nodes(window).single { scrolls(it) }

        /** How far the column is scrolled, and how far it can be, in px. */
        val range: ScrollAxisRange get() = column.config[SemanticsProperties.VerticalScrollAxisRange]

        /** The height of what the column shows, in px. */
        val height: Int get() = column.size.height

        /** The one node that draws [line] now; null where none does, or more than one. */
        fun drawing(line: String): SemanticsNode? = nodes(window).singleOrNull { DrawnForReading.textOf(it) == line }

        /** How far [n]'s top stands under the top of what the column shows, in px, read with no clipping. */
        fun top(n: SemanticsNode): Float = n.positionInRoot.y - column.positionInRoot.y

        /** Whether [n] stands whole in what the column shows, to a pixel. */
        fun inView(n: SemanticsNode): Boolean = top(n) >= -1f && top(n) + n.size.height <= height + 1f

        fun where(n: SemanticsNode): String = "it stands from ${top(n)} to ${top(n) + n.size.height} px, and the column shows 0 to $height px"

        /** What a screen reader is given of [n]; null: nothing. */
        fun given(n: SemanticsNode): AccessibilityNodeInfo? =
            assertNotNull(window.view.accessibilityNodeProvider, "bed: the window answers a screen reader").createAccessibilityNodeInfo(n.id)

        /** Scrolls the column up to its start through its own scroll action, as a screen reader does. */
        fun scrollUp() {
            val scroll = assertNotNull(column.config.getOrNull(SemanticsActions.ScrollBy)?.action, "bed: the column takes a scroll")
            scroll(0f, -2f * range.value())
            settle()
        }

        private var downAt = 0L

        /** The finger's [action], [up] px above the middle of what the column shows. */
        private fun touch(action: Int, up: Float) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downAt = now
            val middle = column.boundsInRoot.center
            val event = MotionEvent.obtain(downAt, now, action, middle.x, middle.y - up, 0)
            window.view.dispatchTouchEvent(event)
            event.recycle()
            settle()
        }

        /** A finger comes down on the plan, and stays there. */
        fun hold() = touch(MotionEvent.ACTION_DOWN, 0f)

        /** A finger drags the plan up a little, and stays on it. */
        fun dragAndHold() {
            touch(MotionEvent.ACTION_DOWN, 0f)
            for (step in 1..5) touch(MotionEvent.ACTION_MOVE, step * 40f)
        }

        /** That finger lifts where it is. */
        fun lift() = touch(MotionEvent.ACTION_UP, 200f)
    }
}
