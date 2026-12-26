package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The vault's top bar keeps its five icons, and each gets its words: as a long-press tooltip (Material's `TooltipBox`
 * with a `PlainTooltip` that shows the icon's own label, placed by the plain tooltip's position provider, with a
 * remembered state), and as the screen reader's label on the icon, as before. The import icon is an arrow coming in
 * (`FileDownload`), as the web vault's import is, not one going up, which reads as upload or export. Read from the
 * source, as the other tests of the bar read it.
 */
class BarWordsTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /** A top-level function's text: from its head to the brace that closes it at the start of a line. */
    private fun around(text: String, head: String): String {
        val start = text.indexOf(head)
        assertTrue(start >= 0, "$head is gone")
        val end = text.indexOf("\n}\n", start)
        assertTrue(end > start, "$head has no end")
        return text.substring(start, end + 2)
    }

    private fun bar() = around(src("VaultHome.kt"), "internal fun VaultTopBar(")

    /** Each action's label, in the bar's order: import, health, sharing, the trash, settings. */
    private val words = listOf("IMPORT_CSV", "HEALTH", "SHARING", "TRASH", "SETTINGS")

    /** The Icon whose content description is [word]'s label; its first group is the icon it draws. */
    private fun icon(text: String, word: String): MatchResult? =
        Regex("""Icon\(Icons\.Default\.(\w+), (contentDescription = )?UiText\.ph\(Placeholder\.$word\)\.shown\(\)\)""").find(text)

    /** How many brackets and braces are still open at the end of [text], with [open] of them open at its start. */
    private fun depth(text: String, open: Int = 0) = open + text.count { it == '(' || it == '{' } - text.count { it == ')' || it == '}' }

    @Test
    fun eachBarIconHasItsWordsAsALongPressTooltip() {
        val boxes = bar().split(Regex("""(?<!\w)TooltipBox\("""))
        assertEquals(5, boxes.size - 1, "one TooltipBox for each of the five icons")
        for ((i, word) in words.withIndex()) {
            val box = boxes[i + 1]
            assertEquals(1, Regex("""IconButton\(""").findAll(box).count(), "$word: one IconButton in its TooltipBox")
            val head = box.substringBefore("IconButton(")
            assertTrue(depth(head, open = 1) > 0, "$word: the IconButton stands inside the TooltipBox")
            assertTrue("TooltipDefaults.rememberPlainTooltipPositionProvider(" in head, "$word: placed by Material's plain tooltip position provider")
            assertTrue("rememberTooltipState(" in head, "$word: a remembered tooltip state")
            val plain = assertNotNull(Regex("""(?<!\w)PlainTooltip\s*[({]""").find(head), "$word: a PlainTooltip")
            assertTrue("UiText.ph(Placeholder.$word)" in head.substring(plain.range.last), "$word: the tooltip shows the icon's own label")
            assertNotNull(icon(box, word), "$word: the IconButton in that TooltipBox draws the icon with that label")
        }
    }

    /** A guard, green at the base too: the label stays the icon's content description. */
    @Test
    fun theScreenReaderLabelStaysOnTheIcon() {
        val bar = bar()
        for (word in words) {
            val icons = Regex("""Icon\(Icons\.Default\.\w+, (contentDescription = )?UiText\.ph\(Placeholder\.$word\)\.shown\(\)\)""").findAll(bar).count()
            assertEquals(1, icons, "$word: its icon keeps UiText.ph(Placeholder.$word).shown() as its content description")
        }
    }

    @Test
    fun importIsAnArrowComingIn() {
        assertEquals("FileDownload", icon(bar(), "IMPORT_CSV")?.groupValues?.get(1), "the import icon is an arrow coming in")
        assertTrue("FileUpload" !in src("VaultHome.kt"), "VaultHome.kt holds no FileUpload, an arrow going up")
    }

    /** A guard, green at the base too: import is drawn only when offered; import, health and the trash wait while the vault works. */
    @Test
    fun eachActionKeepsItsConditionAndHold() {
        val bar = bar()
        val offered = bar.indexOf("a.importCsv?.let")
        assertTrue(offered >= 0, "import is drawn only when offered: a.importCsv?.let")
        val importIcon = assertNotNull(icon(bar, "IMPORT_CSV"), "the import icon is drawn")
        assertTrue(offered < importIcon.range.first, "the import icon comes after a.importCsv?.let")
        val inLet = bar.substring(offered, importIcon.range.first)
        assertTrue(depth(inLet) > 0, "the import icon is inside a.importCsv?.let")
        assertTrue("Icon(Icons." !in inLet, "nothing else is drawn only when import is offered")
        for (word in words) {
            val drawn = assertNotNull(icon(bar, word), "$word: its icon is drawn")
            val button = bar.lastIndexOf("IconButton(", drawn.range.first)
            assertTrue(button >= 0, "$word: its icon is in an IconButton")
            val args = bar.substring(button, drawn.range.first)
            if (word == "SHARING" || word == "SETTINGS") assertTrue("enabled" !in args, "$word: pressable while the vault works, as before")
            else assertTrue("enabled = a.enabled" in args, "$word: keeps enabled = a.enabled")
        }
    }
}
