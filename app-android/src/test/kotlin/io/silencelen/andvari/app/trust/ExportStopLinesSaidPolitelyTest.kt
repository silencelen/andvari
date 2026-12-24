package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The export dialog's lines that stop or end an export are said once they stand in view, politely: the refusal before
 * the picker opens (the dialog's own check), the line for how an export stopped, and the line for how it ended. Each
 * comes after a press with no change of screen, so TalkBack would otherwise say nothing. A polite live region, so a
 * redraw does not say it again.
 *
 * This reads the dialog's source as the other export tests do: the refusal before the picker is handed to the body as
 * its stop line, and the body draws that line, the content's error and the done line with the one mark that says them.
 * [ExportEndAnnouncedTest] draws the dialog, and checks when each line is said.
 */
class ExportStopLinesSaidPolitelyTest {
    private val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultTransferScreens.kt").readText()
    private val panel = screens.substringAfter("internal fun ExportPanel(").substringBefore("\n}\n")
    private val body = screens.substringAfter("private fun ExportBody(").substringBefore("\n}\n")
    private val polite = "told"

    /** The one line of the body that draws [start]'s line. */
    private fun line(start: String): String {
        val lines = body.lines().filter { it.trimStart().startsWith(start) }
        assertEquals(1, lines.size, "one line draws $start: $lines")
        assertTrue("val told = Modifier.bringIntoViewRequester(place).askLive(if (said) LiveRegionMode.Polite else null)" in body, "the mark is polite")
        return lines.single()
    }

    @Test
    fun theRefusalBeforeThePickerIsAPoliteLiveRegion() {
        // The refusal is the dialog's stop line, handed to the body, which says it on the stop line's own row.
        assertTrue("val stop = refusedBeforePick?.let { UiText.Plain(it) }" in panel, "the refusal is the stop line")
        assertTrue("passphrase, { passphrase = it }, confirm, { confirm = it }, writing, stop, ends, column)" in panel, "the stop line goes to the body")
        assertTrue(polite in line("(stop ?: v.error"), "the refusal is said once, politely")
    }

    @Test
    fun theLineForHowAnExportStoppedIsAPoliteLiveRegion() {
        assertTrue(polite in line("(stop ?: v.error"), "the stop line is said once, politely")
    }

    @Test
    fun theLineForHowAnExportEndedIsAPoliteLiveRegion() {
        assertTrue(polite in line("v.done?.let"), "the outcome line is said once, politely")
    }
}
