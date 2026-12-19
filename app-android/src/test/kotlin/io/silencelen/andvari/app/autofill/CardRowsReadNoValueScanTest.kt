package io.silencelen.andvari.app.autofill

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The offer road reads no card value, pinned on the main source as text (comments set aside, so only code counts):
 * - no main source of the Android app calls ContentFill's value read for a row (`ContentFill.release(`);
 * - FillPlan's card rows name neither that read nor the masked line's value-reading source;
 * - ContentFill's card line exists, reads only the working set's card lines (null once a lock overtakes it), and names
 *   no value read, no ask check and no recorded use.
 */
class CardRowsReadNoValueScanTest {
    private fun mainDir(): File {
        var d: File? = File("").absoluteFile
        while (d != null) {
            if (File(d, "app-android/src/main").isDirectory) return File(d, "app-android/src/main")
            if (d.name == "app-android" && File(d, "src/main").isDirectory) return File(d, "src/main")
            d = d.parentFile
        }
        error("rig: app-android/src/main not found from ${File("").absolutePath}")
    }

    private fun source(name: String): File =
        assertNotNull(mainDir().walkTopDown().singleOrNull { it.isFile && it.name == name }, "rig: one main source named $name")

    /** A line's code: a comment line is blank, and a trailing line comment is cut off. */
    private fun codeOf(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        val cut = line.indexOf("// ")
        return if (cut >= 0) line.substring(0, cut) else line
    }

    private fun code(text: String): String = text.lines().joinToString("\n") { codeOf(it) }

    /**
     * The text of the declaration that starts at [start] in [text], to its closing line at [indent]; with
     * [orBlankLine], a one-line declaration ends at the blank line after it.
     */
    private fun body(text: String, start: String, indent: String, orBlankLine: Boolean = false): String? {
        val at = text.indexOf(start)
        if (at < 0) return null
        val end = text.indexOf("\n$indent}\n", at)
        val blank = if (orBlankLine) text.indexOf("\n\n", at) else -1
        val stop = listOf(end, blank).filter { it >= 0 }.minOrNull() ?: text.length
        return text.substring(at, stop)
    }

    @Test
    fun noMainSourceCallsTheRowValueRead() {
        val calls = mainDir().walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> "ContentFill.release(" in codeOf(l) }.map { (i, _) -> "${f.name}:${i + 1}" }
        }.toList()
        assertEquals(emptyList(), calls, "no main source calls ContentFill.release(: found at $calls")
    }

    @Test
    fun fillPlansCardRowsNameNoValueRead() {
        val text = source("FillPlan.kt").readText()
        val rows = assertNotNull(body(text, "fun <I> cardRows(", "    "), "rig: FillPlan.cardRows is found")
        val named = listOf("release", "presentationLine").filter { it in code(rows) }
        assertEquals(emptyList(), named, "FillPlan.cardRows names a value-reading source: $named")
    }

    @Test
    fun contentFillsCardLineReadsOnlyTheCardLines() {
        val text = source("ContentFill.kt").readText()
        val line = assertNotNull(body(text, "fun cardLine(", "    ", orBlankLine = true), "ContentFill.cardLine exists")
        val code = code(line)
        val named = listOf("release", "fillOne", "fillCredential", "fillCardField", "passes(", "recordFill", "cardOf(", "cardItem(").filter { it in code }
        assertEquals(emptyList(), named, "ContentFill.cardLine names a value read, an ask check or a recorded use: $named, in:\n$code")
        assertTrue("fillCards()" in code, "ContentFill.cardLine reads the working set's cards (fillCards()), in:\n$code")
        assertTrue("overtakable(null)" in code, "ContentFill.cardLine gives null once a lock overtakes it, in:\n$code")
    }
}
