package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The desktop's lines that waited for words and now carry the proposed words, byte for byte as the fixture holds them
 * (one line per entry: its name, a tab, its words; written by the wording tool from the wording page, never retyped),
 * and the callers that choose among them: one-forms for a count of one, a line per verdict button, the shared code's
 * sign-in line, and the master-password strength lines drawn through their entries with the text a person reads unchanged.
 */
class ProposedWordsDesktopTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-desktop.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun words(name: String): String = rows.single { it.first == name }.second

    private fun src(name: String): String = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    @Test
    fun everyLineCarriesTheProposedWordsByteForByte() {
        assertEquals(79, rows.size, "one fixture row per line put in")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each line once")
        for ((name, words) in rows) {
            val p = assertNotNull(Placeholder.entries.singleOrNull { it.name == name }, "$name is an entry")
            assertEquals(words, p.words, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words!!.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNoLongerShownAsAPlaceholder() {
        for ((name, _) in rows) {
            val p = Placeholder.entries.singleOrNull { it.name == name } ?: error("$name is no entry")
            val shown = UiText.ph(p, "a", "b", "c", "d")
            assertFalse(shown.isPlaceholder, name)
            assertFalse('⟦' in shown.shown(), name)
            assertFalse(Regex("""\{\d+\}""").containsMatchIn(shown.shown()), "$name: every slot filled")
        }
    }

    @Test
    fun aCountOfOneIsNeverSaidWithAPluralNoun() {
        val one = quitQuestionLine(QuitAsk(1)).shown()
        assertEquals(words("QUIT_WAITING_ONE"), one)
        assertFalse("1 changes" in one, one)
        assertEquals(words("QUIT_WAITING").replace("{0}", "3"), quitQuestionLine(QuitAsk(3)).shown())
        assertEquals(words("WAIT_ONE_SECOND"), waitText(1).shown())
        assertEquals(UiText.ph(Placeholder.WAIT_SECONDS, "2").shown(), waitText(2).shown())
        val tooMany = UiText.ph(Placeholder.TROUBLE_TOO_MANY, waitText(1).shown()).shown()
        assertFalse("1 seconds" in tooMany, tooMany)
    }

    @Test
    fun eachVerdictButtonSaysItsOwnWordsInTheOrderOfTheVerdicts() {
        val expected = listOf("HEALTH_VERDICT_OK", "HEALTH_VERDICT_BAD", "HEALTH_VERDICT_GONE", "HEALTH_VERDICT_BLOCKED").map { words(it) }
        assertEquals(expected, CHECK_VERDICTS.map { checkVerdictLine(it).shown() })
        assertEquals(4, expected.toSet().size, "four different buttons")
        assertTrue(Placeholder.entries.none { it.name == "HEALTH_VERDICT" }, "no line shared by the four buttons")
    }

    @Test
    fun theSignInButtonsSayTheSharedCodesSignIn() {
        assertTrue(Placeholder.entries.none { it.name == "SIGN_IN_BUTTON" }, "no line of the desktop's own for it")
        assertFalse(UiText.of(CopyKey.SERVER_SIGN_IN).isPlaceholder)
        val drawn = Regex("""UiText\.of\(CopyKey\.SERVER_SIGN_IN\)""")
        assertEquals(4, drawn.findAll(src("AccountEntryScreens.kt")).count(), "account entry")
        assertEquals(2, drawn.findAll(src("LinkAndRecoveryScreens.kt")).count(), "device link")
    }

    @Test
    fun theStrengthLinesAreDrawnThroughTheirEntriesAndReadAsBefore() {
        assertEquals(
            "Too weak for a master password (fair). Make it longer, or mix upper- and lower-case letters, digits and symbols.",
            UiText.ph(Placeholder.entries.single { it.name == "STRENGTH_TOO_WEAK" }, "fair").shown(),
        )
        assertEquals("strength: good — weaker than it looks", UiText.ph(Placeholder.entries.single { it.name == "STRENGTH_WEAKER_THAN_IT_LOOKS" }, "good").shown())
        assertEquals("strength: strong", UiText.ph(Placeholder.entries.single { it.name == "STRENGTH_LABEL" }, "strong").shown())
        assertEquals(
            "contains non-ASCII characters — fine here, but they can be hard to type on some devices; make sure you can reproduce it",
            UiText.ph(Placeholder.entries.single { it.name == "STRENGTH_NON_ASCII" }).shown(),
        )
        val lines = src("TrustUi.kt").substringAfter("private fun StrengthLines(").substringBefore("\n}\n")
        for (name in listOf("STRENGTH_TOO_WEAK", "STRENGTH_WEAKER_THAN_IT_LOOKS", "STRENGTH_LABEL", "STRENGTH_NON_ASCII")) {
            assertTrue("Placeholder.$name" in lines, "$name drawn through its entry")
        }
        assertFalse("Text(\"" in lines, "no sentence written into the drawing")
    }
}
