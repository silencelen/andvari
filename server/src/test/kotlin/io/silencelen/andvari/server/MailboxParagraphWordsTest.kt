package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The code mail's paragraph above its mailbox value carries the words of the fixture `proposed-words-server.tsv`
 * (key, a tab, the words), written from the wording page and never retyped, and the mail draws them right in both
 * of its parts.
 */
class MailboxParagraphWordsTest {
    private val fixture: Map<String, String> by lazy {
        val text = MailboxParagraphWordsTest::class.java.getResource("/proposed-words-server.tsv")!!.readText()
        text.split("\n").filter { it.isNotEmpty() }.associate { row ->
            val tab = row.indexOf('\t')
            assertTrue(tab > 0, row)
            row.substring(0, tab) to row.substring(tab + 1)
        }
    }

    private val value = "ABCD EFGH JKLM NPQR"

    private fun codeMail() = MailTemplates.render(
        "recovery_request_code", "me@example.com", "Home", "https://vault.example", "help@family.example",
        Mail.Ctx(null, 1_800_000_000_000L, mapOf("code" to "042137", "mailboxValue" to value)),
    )

    /** How often [part] stands in [whole], counted with a bound. */
    private fun timesIn(whole: String, part: String): Int {
        var n = 0
        var at = whole.indexOf(part)
        while (at >= 0 && n < 100) { n++; at = whole.indexOf(part, at + part.length) }
        return n
    }

    @Test
    fun theFixture_namesTheMailParagraphOnce_withWords() {
        assertEquals(setOf("MAILBOX_VALUE_PARAGRAPH"), fixture.keys)
        assertTrue(fixture.getValue("MAILBOX_VALUE_PARAGRAPH").isNotBlank())
    }

    @Test
    fun theParagraph_isTheFixturesWords_byteForByte() {
        assertEquals(fixture.getValue("MAILBOX_VALUE_PARAGRAPH"), MailTemplates.MAILBOX_VALUE_PARAGRAPH)
    }

    @Test
    fun thePlainPart_showsTheParagraphOnce_onItsOwnLine_aboveTheValue() {
        val lines = codeMail().text.lines()
        assertEquals(1, lines.count { it == MailTemplates.MAILBOX_VALUE_PARAGRAPH })
        val p = lines.indexOf(MailTemplates.MAILBOX_VALUE_PARAGRAPH)
        assertEquals("    $value", lines.drop(p + 1).first { it.isNotBlank() })
    }

    @Test
    fun theHtmlPart_showsTheParagraphOnce_escaped_neverRaw() {
        val html = codeMail().html
        val escaped = MailTemplates.escape(MailTemplates.MAILBOX_VALUE_PARAGRAPH)
        assertEquals(1, timesIn(html, escaped))
        if (escaped != MailTemplates.MAILBOX_VALUE_PARAGRAPH) assertFalse(MailTemplates.MAILBOX_VALUE_PARAGRAPH in html, html)
        assertEquals(1, timesIn(html, MailTemplates.escape(value)))
    }

    @Test
    fun theCodeMail_leavesNoNumberedSlotUnfilled() {
        val m = codeMail()
        val slot = Regex("\\{\\d+\\}")
        assertFalse(slot.containsMatchIn(m.text), m.text)
        assertFalse(slot.containsMatchIn(m.html), m.html)
    }
}
