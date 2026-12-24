package io.silencelen.andvari.app.trust

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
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
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How an export ended is shown and said. The dialog stays open after a saved file and after a failed one alike, and
 * only a line tells them apart. The line is the last one of a column that scrolls. With several vaults it comes up
 * below what the dialog shows, where a screen reader is given nothing to read.
 *
 * So at each end the dialog goes to the line, and only there the line becomes a polite live region. An end is a refusal
 * before the picker, the picker left without a place, or the end of the export itself. Each is told, also in the words
 * of the one before. Nothing is said while a file is being made or while another window is in front, and the line of a
 * file saved before is not said again. A person who scrolls up afterwards stays where they are, and a finger on the
 * column comes first.
 *
 * One line outlasts the next press: the one that asks the person to delete a new file that could not be emptied. It
 * stands until a later export has ended, and no line says that the file was removed.
 *
 * The dialog is the real one, over a content with a pretend server ([FakeVaultContent]). The test answers for the
 * system's picker, and a content provider opens real files as the picked documents.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExportEndAnnouncedTest {
    private val choose = UiText.ph(Placeholder.EXPORT_CHOOSE_PLACE).shown()
    private val working = UiText.ph(Placeholder.WORKING).shown()
    private val passphrase = "correct horse battery staple"

    /** Every window a test drew the export in. */
    private val windows = mutableListOf<ActivityController<WordsActivity>>()
    private lateinit var documents: Documents

    @Before
    fun setUp() {
        ComposeLiveness.rearm()
        documents = Robolectric.setupContentProvider(Documents::class.java, AUTHORITY)
        documents.dir = Files.createTempDirectory("andvari-export").toFile()
    }

    /** Nothing a test's drawing started outlives the test, nor does the mark that a press leaves before the picker. */
    @After
    fun closeEverything() {
        documents.held?.countDown()
        windows.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
        ExternalExcursion.clear()
        documents.dir.deleteRecursively()
    }

    /** The write failed, and the new file could not be emptied: the line asks the person to delete it. */
    @Test
    fun theDialogGoesToTheLineOfACsvFileThatCouldNotBeCleared() {
        val dialog = Drawn(exportOf(ExportKind.CSV))
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        documents.failing = true
        val line = UiText.ph(Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED_CSV).shown()
        assertTheDialogGoesTo(dialog, { line }) { dialog.picks(document()) }
    }

    /** In a low window the line is taller than what the dialog shows. The dialog then shows it from its start. */
    @Test
    @Config(qualifiers = "w360dp-h230dp-xxhdpi")
    fun aLineTallerThanWhatTheDialogShowsIsShownFromItsStart() {
        val dialog = Drawn(exportOf(ExportKind.CSV))
        val line = notCleared(dialog)
        val n = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once")
        assertTrue(n.size.height > dialog.height, "bed: the line is taller than what the dialog shows: ${dialog.where(n)}")
        assertTrue(dialog.top(n) in -1f..1f, "the line shows from its start: ${dialog.where(n)}")
        assertEquals(listOf<String?>(line), dialog.live(), "and is said there")
        assertEquals(line, assertNotNull(dialog.given(n), "in view, a screen reader is given the line").text?.toString(), "with all of its words")
    }

    /**
     * The line that asks to delete the file stands through all that comes before a later export has ended: the picker opened
     * again and left without a place, another choice of vaults, and the next file being made.
     */
    @Test
    fun theLineThatAsksToDeleteTheFileStandsUntilALaterExportHasEnded() {
        val c = exportOf(ExportKind.CSV)
        val dialog = Drawn(c)
        val line = notCleared(dialog)
        val said = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once").id

        dialog.opensPicker()
        assertFalse(dialog.draws(ExportCopy.READ_BACK_FAILED), "no line says that the file was removed")
        assertEquals(said, dialog.drawing(line)?.id, "the line stands while the picker is open, and is not said again")
        dialog.answers(null)
        assertTrue(dialog.until { dialog.live().isNotEmpty() && dialog.drawing(line)?.id != said }, "where the picker is left without a place, the line is said again")
        assertSaidInView(dialog, line)

        c.setExportVault(SHARED + "0", included = false)
        dialog.settle()
        assertNull(c.state.exporting?.error, "bed: another choice of vaults takes the content's own line away")
        assertNotNull(dialog.drawing(line), "the line stands over another choice of vaults")

        documents.failing = false
        documents.held = CountDownLatch(1)
        dialog.picks(document("another"))
        assertTrue(dialog.until { dialog.drawing(working) != null }, "bed: the next file is being made")
        dialog.settle()
        assertNotNull(dialog.drawing(working), "bed: the next run is not over")
        assertNotNull(dialog.drawing(line), "the line stands while the next file is being made")
        assertEquals(emptyList(), dialog.live(), "and no line is said then")
        documents.held?.countDown()
        assertTrue(dialog.until { c.state.exporting?.done != null && dialog.drawing(working) == null }, "bed: the next file is saved")
        dialog.settle()
        assertFalse(dialog.draws(line), "the line goes once a later export has ended")
        assertSaidInView(dialog, assertNotNull(c.state.exporting?.done))
    }

    /** The next run makes no file and gives no reason. The line that asks to delete the earlier file stays, and is said again. */
    @Test
    fun aRunThatMakesNoFileLeavesTheLineThatAsksToDeleteTheEarlierOne() {
        val c = exportOf(ExportKind.CSV)
        var makes = true
        val dialog = Drawn(object : VaultContent by c {
            override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? =
                if (makes) c.csvFile(acknowledged, plaintextAcknowledged) else null
        })
        val line = notCleared(dialog)
        val said = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once").id
        makes = false
        documents.held = CountDownLatch(1)
        dialog.picks(document("another"))
        assertTrue(dialog.until { dialog.drawing(working) != null }, "bed: the next run is on")
        documents.held?.countDown()
        assertTrue(dialog.until { dialog.drawing(working) == null }, "bed: the next run is over")
        dialog.settle()
        assertFalse(dialog.draws(ExportCopy.READ_BACK_FAILED), "no line says that the file was removed")
        assertSaidInView(dialog, line)
        assertTrue(dialog.drawing(line)?.id != said, "the line is said again for this end")
    }

    /**
     * The system can make the activity anew, for example when bold text is turned on in the system's settings. The dialog is
     * then drawn again over the same export, and the line that asks to delete the file still stands.
     */
    @Test
    fun theLineThatAsksToDeleteTheFileOutlastsAnActivityMadeAnew() {
        val c = exportOf(ExportKind.CSV)
        val line = notCleared(Drawn(c))
        val anew = Drawn(c, takenDown())
        assertNotNull(c.state.exporting?.error, "bed: the same export is open")
        assertFalse(anew.draws(ExportCopy.READ_BACK_FAILED), "no line says that the file was removed")
        assertNotNull(anew.drawing(line), "the line that asks to delete the file still stands")
    }

    @Test
    fun theDialogGoesToTheLineOfABackupThatWasNotSaved() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        dialog.type(passphrase)
        val line = UiText.ph(Placeholder.EXPORT_PICKED_NOT_EMPTY).shown()
        assertTheDialogGoesTo(dialog, { line }) { dialog.picks(document(holds = "a letter")) }
    }

    @Test
    fun theDialogGoesToTheLineOfASavedFile() {
        val c = exportOf(ExportKind.CSV)
        val dialog = Drawn(c)
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        assertTheDialogGoesTo(dialog, { c.state.exporting?.done }) { dialog.picks(document()) }
    }

    @Test
    fun theDialogGoesToTheLineOfARefusalBeforeThePicker() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        assertTheDialogGoesTo(dialog, { ExportCopy.PASSPHRASE_REQUIRED }) { dialog.press(choose) }
    }

    /** The second press is refused in the same words, and is an end of its own. */
    @Test
    fun theSameRefusalAtTheNextPressIsShownAndSaidAgain() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        dialog.press(choose)
        dialog.settle()
        assertTheDialogGoesTo(dialog, { ExportCopy.PASSPHRASE_REQUIRED }) { dialog.press(choose) }
    }

    /**
     * The content gives its reason before the run is over: the picker's new document is still to be removed. The line
     * then stands above "Working", and is said only at the end.
     */
    @Test
    fun noLineIsSaidWhileTheFileIsBeingMade() {
        val dialog = Drawn(exportOf(ExportKind.CSV, logins = 0))
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        documents.held = CountDownLatch(1)
        dialog.picks(document())
        val line = ExportCopy.NOTHING_TO_EXPORT
        assertTrue(dialog.until { dialog.drawing(line) != null && dialog.drawing(working) != null }, "bed: the reason stands above \"Working\"")
        dialog.settle()
        assertNotNull(dialog.drawing(working), "bed: the run is not over")
        assertEquals(emptyList(), dialog.live(), "no line is said while the file is being made")
        assertEquals(0f, dialog.range.value(), "and the dialog goes nowhere")
        ComposeLiveness.assertLive("no line is said while the file is being made")
        assertTheDialogGoesTo(dialog, { line }) { documents.held?.countDown() }
    }

    /**
     * The picker is left without a place, and that comes before the dialog's window is in front again. A screen reader
     * then reads the change of window, so the line waits until the window has been in front for a second.
     */
    @Test
    fun anEndThatComesWhileAnotherWindowIsInFrontIsSaidOnceTheDialogIsBack() {
        val dialog = Drawn(exportOf(ExportKind.CSV))
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        dialog.picks(null, back = false)
        val line = ExportCopy.WRITE_FAILED
        assertTrue(dialog.until { dialog.drawing(line) != null }, "bed: a line says that nothing was saved")
        dialog.settle()
        assertEquals(emptyList(), dialog.live(), "no line is said while another window is in front")
        ComposeLiveness.assertLive("no line is said while another window is in front")
        val shown = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once")
        assertTrue(dialog.inView(shown), "the dialog goes to the line without waiting: ${dialog.where(shown)}")

        // The keyboard can come up with the window, and then the line is out of view again.
        dialog.scrollUp()
        assertEquals(0f, dialog.range.value(), "bed: the dialog stands at its start")
        val clock = System.nanoTime()
        val runner = SystemClock.uptimeMillis()
        dialog.inFront(true)
        assertTrue(dialog.until { dialog.live().isNotEmpty() }, "the line is said once the dialog is back in front")
        // The wait runs either on the real clock or on this runner's own.
        val waited = maxOf(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - clock), SystemClock.uptimeMillis() - runner)
        assertTrue(waited >= 1_000, "but not before it has been in front for a second: $waited ms")
        assertSaidInView(dialog, line)

        // The picker is left once more. The words are the same, and they tell a new end.
        val said = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once").id
        dialog.picks(null)
        assertTrue(dialog.until { dialog.live().isNotEmpty() && dialog.drawing(line)?.id != said }, "the same words are said again for the next end")
        assertSaidInView(dialog, line)
    }

    /** A finger is moving the list as the end comes. The dialog leaves the list to it, and goes to the line afterwards. */
    @Test
    fun anEndThatComesWhileAFingerMovesTheListWaitsForIt() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        dialog.scrollUp()
        dialog.drags()
        assertTrue(dialog.range.value() > 0f, "bed: the finger moved the list")
        dialog.press(choose)
        dialog.settle()
        assertTheFingerIsWaitedFor(dialog, ExportCopy.PASSPHRASE_REQUIRED)
    }

    /** A finger comes down on the list while the dialog is on its way to the line, and stops it there. */
    @Test
    fun aFingerThatStopsTheDialogOnItsWayToTheLineIsWaitedFor() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        onTheWay(dialog) { dialog.finger(MotionEvent.ACTION_DOWN) }
        assertTheFingerIsWaitedFor(dialog, ExportCopy.PASSPHRASE_REQUIRED)
    }

    /** A tap stops the dialog on its way as well, and is over before anything can wait for it. */
    @Test
    fun aTapOnTheWayDoesNotKeepTheDialogFromTheLine() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        val line = ExportCopy.PASSPHRASE_REQUIRED
        var unread = 0
        onTheWay(dialog, each = { if (line in dialog.live() && dialog.drawing(line)?.let { dialog.given(it) } == null) unread++ }) {
            dialog.finger(MotionEvent.ACTION_DOWN)
            dialog.finger(MotionEvent.ACTION_UP)
        }
        dialog.settle()
        assertEquals(0, unread, "the line is a live region only where a screen reader is given it, never out of view")
        assertSaidInView(dialog, line)
    }

    @Test
    fun aPersonWhoScrollsUpAfterTheEndStaysThere() {
        val dialog = Drawn(exportOf(ExportKind.BACKUP))
        val line = ExportCopy.PASSPHRASE_REQUIRED
        assertTheDialogGoesTo(dialog, { line }) { dialog.press(choose) }
        val said = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once").id
        dialog.scrollUp()
        assertEquals(0f, dialog.range.value(), "bed: the person is back at the start")
        // What they type draws the dialog again, over the same end.
        dialog.type(passphrase)
        assertEquals(0f, dialog.range.value(), "the person stays where they scrolled to")
        assertEquals(said, dialog.drawing(line)?.id, "the line is not drawn anew, so it is not said again")
        ComposeLiveness.assertLive("the person stays where they scrolled to")
    }

    /** The line of the backup saved before still stands under the refusal. Said too, it would pass for an answer. */
    @Test
    fun theLineOfAFileSavedBeforeIsNotSaidBesideARefusal() {
        val c = exportOf(ExportKind.BACKUP)
        val dialog = Drawn(c)
        dialog.type(passphrase)
        val saved = savedBefore(dialog, c)
        dialog.press(choose)
        dialog.settle()
        assertNotNull(dialog.drawing(saved), "bed: the line of the file saved before still stands")
        assertEquals(listOf<String?>(ExportCopy.PASSPHRASE_REQUIRED), dialog.live(), "the refusal alone is said")
    }

    /**
     * A content can make no file and give no reason. The dialog then has a line of its own: nothing was saved. The line of
     * the file saved before still stands, and is not said as if it told of this run.
     */
    @Test
    fun theLineOfAFileSavedBeforeIsNotSaidForARunThatMadeNone() {
        val c = exportOf(ExportKind.CSV)
        var makes = true
        val dialog = Drawn(object : VaultContent by c {
            override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? =
                if (makes) c.csvFile(acknowledged, plaintextAcknowledged) else null
        })
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        val saved = savedBefore(dialog, c)
        makes = false
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        documents.held = CountDownLatch(1)
        dialog.picks(document("another"))
        assertTrue(dialog.until { dialog.drawing(working) != null }, "bed: the next run is on")
        dialog.settle()
        assertNotNull(dialog.drawing(working), "bed: the next run is not over")
        assertNotNull(dialog.drawing(saved), "bed: the line of the file saved before still stands")
        assertEquals(emptyList(), dialog.live(), "no line is said while the next file is being made")
        documents.held?.countDown()
        assertTrue(dialog.until { dialog.drawing(working) == null }, "bed: the next run is over")
        dialog.settle()
        assertNotNull(dialog.drawing(saved), "bed: the line of the file saved before still stands")
        assertNotNull(dialog.drawing(ExportCopy.NOT_SAVED), "a line says that nothing was saved")
        assertSaidInView(dialog, ExportCopy.NOT_SAVED)
    }

    /** A content with [logins] logins and eleven vaults, whose export's dialog scrolls. An export of [kind] is open. */
    private fun exportOf(kind: ExportKind, logins: Int = 1): FakeVaultContent {
        val c = FakeVaultContent()
        repeat(logins) { c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Shop $it", "ada", "pw$it", "https://shop.example") }
        repeat(10) { c.addSharedVault(SHARED + it, "Shared $it", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED) }
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(kind) }, "bed: the export opens")
        return c
    }

    /** The document the picker answers with: the new, empty one it makes, or an earlier one that [holds] something. */
    private fun document(name: String = "picked", holds: String = ""): Uri {
        File(documents.dir, name).writeText(holds)
        return Uri.parse("content://$AUTHORITY/$name")
    }

    /** Runs the export of [c] in [dialog] to a saved file. Answers the line that says so, which is said by then. */
    private fun savedBefore(dialog: Drawn, c: FakeVaultContent): String {
        dialog.picks(document())
        val over = dialog.until { c.state.exporting?.done?.let { dialog.drawing(it) } != null && dialog.drawing(working) == null }
        assertTrue(over, "bed: a file is saved, and a line says so")
        dialog.settle()
        val line = assertNotNull(c.state.exporting?.done, "bed: a file is saved, and a line says so")
        assertEquals(listOf<String?>(line), dialog.live(), "bed: the line of the saved file is said by now")
        return line
    }

    /**
     * Runs the CSV export of [dialog] to an end where the write failed and the new file could not be emptied. Answers the
     * line that asks the person to delete it.
     */
    private fun notCleared(dialog: Drawn): String {
        dialog.press(ExportCopy.CSV_PLAIN_TICK)
        documents.failing = true
        dialog.picks(document())
        val line = UiText.ph(Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED_CSV).shown()
        assertTrue(dialog.until { dialog.drawing(line) != null && dialog.drawing(working) == null }, "bed: the file could not be emptied, and a line asks to delete it")
        dialog.settle()
        return line
    }

    /** The system takes the activity down, to make it anew. Answers the state that it saves for the next one. */
    private fun takenDown(): Bundle {
        val saved = Bundle()
        windows.single().pause().stop().saveInstanceState(saved).destroy()
        windows.clear()
        return saved
    }

    /**
     * Presses the main action of [dialog], a backup's with no passphrase, which is refused. [touches] runs once, as soon as
     * the dialog is on its way to the line; [each] after every message of the main thread.
     */
    private fun onTheWay(dialog: Drawn, each: () -> Unit = {}, touches: () -> Unit) {
        dialog.scrollUp()
        dialog.press(choose)
        var on = false
        dialog.settle {
            if (!on && dialog.range.value() > 0f) {
                on = true
                touches()
            }
            each()
        }
        assertTrue(on, "the dialog sets out for the line")
    }

    /**
     * A finger is on the list of [dialog], and [line] is out of view. The line is not said there, and the dialog goes to it
     * once the finger lifts.
     */
    private fun assertTheFingerIsWaitedFor(dialog: Drawn, line: String) {
        val n = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once")
        assertTrue(dialog.top(n) >= dialog.height, "bed: the line is out of view: ${dialog.where(n)}")
        assertEquals(emptyList(), dialog.live(), "no line is said out of view")
        val held = dialog.range.value()
        dialog.settle()
        assertEquals(held, dialog.range.value(), "the list stays where the finger holds it")
        assertEquals(emptyList(), dialog.live(), "and still no line is said out of view")
        ComposeLiveness.assertLive("no line is said out of view")
        dialog.lifts()
        dialog.settle()
        assertSaidInView(dialog, line)
    }

    /**
     * [run] brings the export in [dialog] to an end, which [line] tells. The dialog goes to the line. There a screen
     * reader is given it, as a polite live region. It was none while out of view, and it is drawn anew as it becomes
     * one, once.
     */
    private fun assertTheDialogGoesTo(dialog: Drawn, line: () -> String?, run: () -> Unit) {
        // With a backup's fields in it, the dialog can open at the first of them, which stands below the vaults.
        dialog.scrollUp()
        assertEquals(0f, dialog.range.value(), "bed: the dialog stands at its start")
        fun drawn(): SemanticsNode? = line()?.let { dialog.drawing(it) }
        fun isLive(n: SemanticsNode): Boolean = SemanticsProperties.LiveRegion in n.config
        // The line as an end before this one left it: said, and out of view by now.
        val before = drawn()?.takeIf { isLive(it) }?.id
        run()
        // The nodes that drew the line while it was no live region, and those once it was one. And how often it was one
        // though a screen reader was given nothing.
        val plain = mutableSetOf<Int>()
        val live = mutableSetOf<Int>()
        var unread = 0
        fun look() {
            val n = drawn() ?: return
            if (n.id == before) return
            if (!isLive(n)) {
                plain += n.id
                return
            }
            live += n.id
            if (dialog.given(n) == null) unread++
        }
        assertTrue(dialog.until(::look) { drawn() != null && dialog.drawing(working) == null }, "bed: the export ended, and a line tells how")
        dialog.settle(::look)
        val n = assertNotNull(drawn(), "bed: the line is drawn, once")
        assertTrue(dialog.range.value() + dialog.top(n) >= dialog.height, "bed: from the dialog's start the line is out of view")
        assertSaidInView(dialog, assertNotNull(line()))
        assertEquals(0, unread, "the line is a live region only where a screen reader is given it, never out of view")
        // The window tells a screen reader of a newly drawn line by itself. Of a line that only changed, not always.
        val anew = plain.isNotEmpty() && live.size == 1 && plain.none { it in live }
        assertTrue(anew, "the line is drawn anew as it becomes a live region, once: first $plain, then $live")
    }

    /** [line] stands whole in what [dialog] shows. A screen reader is given all its words, as the one live region. */
    private fun assertSaidInView(dialog: Drawn, line: String) {
        val n = assertNotNull(dialog.drawing(line), "bed: the line is drawn, once")
        assertTrue(dialog.inView(n), "the dialog goes to the line that tells how the export ended: ${dialog.where(n)}")
        assertEquals(listOf<String?>(line), dialog.live(), "the line in view is said, and no other")
        val given = assertNotNull(dialog.given(n), "in view, a screen reader is given the line")
        assertEquals(line, given.text?.toString(), "and reads all of its words")
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, given.liveRegion, "politely")
    }

    /**
     * The export that [c] holds open, drawn in a phone's activity as the vault draws it, and read in its dialog's own
     * window: where a line stands in the column that scrolls, and what a screen reader is given of it. [saved] is what the
     * activity before this one saved, where the system makes the activity anew.
     */
    private inner class Drawn(c: VaultContent, saved: Bundle? = null) {
        private val picker = Picker()
        private val activity: WordsActivity =
            Robolectric.buildActivity(WordsActivity::class.java).run { if (saved == null) setup() else setup(saved) }.also { windows += it }.get()
        private val window: ViewRootForTest

        init {
            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity),
                    LocalActivityResultRegistryOwner provides picker,
                ) {
                    AndvariTheme {
                        val state by c.states.collectAsState()
                        state.exporting?.let { ExportPanel(c, it) }
                    }
                }
            }
            settle()
            window = assertNotNull(drawings().singleOrNull { root -> nodes(root).any { scrolls(it) } }, "bed: one window holds the column that scrolls")
            inFront(true)
        }

        /** The system tells the dialog's window that it is in front [now], or no longer. */
        fun inFront(now: Boolean) = window.view.rootView.dispatchWindowFocusChanged(now)

        /** Runs the main thread for about two seconds, longer than the scroll to a line takes. */
        fun settle(each: () -> Unit = {}) = repeat(120) { step(each) }

        /**
         * Runs the main thread until [so], for half a minute at most: a file is made and written on other threads. The
         * real clock keeps up with this runner's own, so a wait takes its time on whichever one it runs.
         */
        fun until(each: () -> Unit = {}, so: () -> Boolean): Boolean {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!so()) {
                if (System.nanoTime() > end) return false
                step(each)
                Thread.sleep(16)
            }
            return true
        }

        /**
         * Moves the clock 16 ms on, then runs what is due on the main thread, one message at a time: by itself this
         * runner runs a whole scroll in one step, and lays nothing out on the way. After each message the drawing is
         * laid out, as a phone does in each frame (a scroll moves what is placed, and only a layout places it anew);
         * then [each] runs. Moving the clock runs nothing by itself, so [each] sees what another thread posts, too.
         */
        @OptIn(ExperimentalComposeUiApi::class)
        private fun step(each: () -> Unit) {
            val looper = shadowOf(Looper.getMainLooper())
            ShadowSystemClock.advanceBy(Duration.ofMillis(16))
            var messages = 0
            while (!looper.isIdle) {
                assertTrue(messages++ < 20_000, "bed: the main thread comes to rest")
                looper.runOneTask()
                drawings().filter { it.view.isLaidOut }.forEach { it.measureAndLayoutForTest() }
                each()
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

        /** Whether anything draws [line] now. */
        fun draws(line: String): Boolean = nodes(window).any { DrawnForReading.textOf(it) == line }

        /** The lines that are live regions now. */
        fun live(): List<String?> = nodes(window).filter { SemanticsProperties.LiveRegion in it.config }.map { DrawnForReading.textOf(it) }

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

        /** Presses what draws [text], through the nearest node around it that takes a tap. */
        fun press(text: String) {
            val taps = generateSequence(drawing(text)) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }
            val config = assertNotNull(taps, "bed: \"$text\" is drawn, and takes a tap").config
            assertTrue(SemanticsProperties.Disabled !in config, "bed: \"$text\" can be pressed now")
            assertEquals(true, config[SemanticsActions.OnClick].action?.invoke(), "bed: \"$text\" is pressed")
        }

        /** Types [value] into both fields of a backup: its passphrase, and the passphrase again. */
        fun type(value: String) {
            val fields = nodes(window).filter { SemanticsActions.SetText in it.config }
            assertEquals(2, fields.size, "bed: a backup asks for its passphrase twice")
            fields.forEach { assertEquals(true, it.config[SemanticsActions.SetText].action?.invoke(AnnotatedString(value)), "bed: the field takes the words") }
            settle()
        }

        /** Presses the main action, which opens the picker in front of the dialog. */
        fun opensPicker() {
            settle()
            press(choose)
            inFront(false)
            settle()
        }

        /**
         * Answers for the picker: [place], or null where it is left without one. [back]: the dialog's window is in front
         * again right after.
         */
        fun answers(place: Uri?, back: Boolean = true) {
            picker.answers(place)
            if (back) inFront(true)
        }

        /** Opens the picker, and answers for it. */
        fun picks(place: Uri?, back: Boolean = true) {
            opensPicker()
            answers(place, back)
        }

        private var downAt = 0L
        private var fingerAt = 0f

        /** A finger's [action], [up] px above the middle of what the column shows. */
        fun finger(action: Int, up: Float = 0f) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downAt = now
            fingerAt = up
            val middle = column.boundsInRoot.center
            val event = MotionEvent.obtain(downAt, now, action, middle.x, middle.y - up, 0)
            window.view.dispatchTouchEvent(event)
            event.recycle()
        }

        /** A finger drags the list up a little, and stays on it. */
        fun drags() {
            finger(MotionEvent.ACTION_DOWN)
            settle()
            for (step in 1..5) {
                finger(MotionEvent.ACTION_MOVE, step * 40f)
                settle()
            }
        }

        /** The finger lifts where it is. */
        fun lifts() = finger(MotionEvent.ACTION_UP, fingerAt)
    }

    /** The system's picker as the dialog meets it: it is asked, and answers when the test says so. */
    private class Picker : ActivityResultRegistryOwner {
        private var asked: Int? = null

        override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked = requestCode
            }
        }

        fun answers(place: Uri?) {
            val request = assertNotNull(asked, "bed: the picker is open")
            asked = null
            assertTrue(activityResultRegistry.dispatchResult(request, place), "bed: the dialog takes the picker's answer")
        }
    }

    /** The provider of the picked documents: each is a file in [dir], opened as the content resolver asks. */
    class Documents : ContentProvider() {
        lateinit var dir: File

        /** Where a test sets it, every opening waits for it, half a minute at most. */
        @Volatile
        var held: CountDownLatch? = null

        /** The first opening for writing hands out a descriptor that takes no byte, and every later one is refused. */
        @Volatile
        var failing = false
        private var openedForWriting = 0

        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            held?.await(30, TimeUnit.SECONDS)
            val f = File(dir, checkNotNull(uri.lastPathSegment))
            val fails = failing && 'w' in mode
            if (!f.exists() || (fails && openedForWriting++ > 0)) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(f, if (fails) ParcelFileDescriptor.MODE_READ_ONLY else ParcelFileDescriptor.parseMode(mode))
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private companion object {
        const val AUTHORITY = "io.silencelen.andvari.test.exports"

        /** The ids of the ten shared vaults, without their last digit. */
        const val SHARED = "00000000-0000-4000-8000-00000000020"
    }
}
