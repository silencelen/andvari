package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultLogState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines a release build of the phone must carry in words: each takes the wording page's words byte for byte as the
 * fixture holds them (one line per name: `Placeholder.` and the name, a tab, its words; written by the wording tool
 * from the page, never retyped). A refusal that has no words of its own is said in the one refusal line, and every end
 * of a device link and every vault history state is said in words.
 */
class ReleaseGateWordsTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-8.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun bytes(s: String?) = s?.toByteArray(Charsets.UTF_8)

    /** The refusals that the phone meets only after another line has said them, or never: no words of their own. */
    private val withoutOwnWords: List<IntentResult> = listOf<IntentResult>(
        SignUpStartResult.ANOTHER_ACCOUNT_KEPT,
        CreateAccountResult.ANOTHER_ACCOUNT_KEPT,
        SignInAnswer.ANOTHER_ACCOUNT_KEPT,
        LinkPasswordResult.ANOTHER_ACCOUNT_KEPT,
        KitRecoverResult.ANOTHER_ACCOUNT_KEPT,
    ) + OperatorResult.entries.filter { !it.done && it.sentence == null && it.trouble == null }

    @Test
    fun theLinesCarryThePagesWordsByteForByte() {
        assertEquals(3, rows.size, "one fixture row per line")
        for ((name, words) in rows) {
            val shown = UiText.ph(Placeholder.valueOf(name.removePrefix("Placeholder.")))
            assertFalse(shown.isPlaceholder, name)
            assertTrue(bytes(words).contentEquals(bytes(shown.shown())), "$name: ${shown.shown()}")
        }
    }

    @Test
    fun theServerSetupScreenSaysItsLineWithNoNameInIt() {
        val words = rows.single { it.first == "Placeholder.NOT_BUILT_YET" }.second
        val source = File("src/main/kotlin/io/silencelen/andvari/app/trust/TrustApp.kt").readText(Charsets.UTF_8)
        assertTrue("Say(Placeholder.NOT_BUILT_YET)" in source, "the line is said with no value")
        assertTrue(bytes(words).contentEquals(bytes(UiText.ph(Placeholder.NOT_BUILT_YET).shown())))
    }

    @Test
    fun aRefusalWithNoWordsOfItsOwnIsSaidInTheRefusalLine() {
        val refusal = rows.single { it.first == "Placeholder.REFUSAL" }.second
        assertEquals(28, withoutOwnWords.size, "the kept-account refusals and the operator's own")
        for (r in withoutOwnWords) {
            assertNull(OutcomeWords.refusal(r), "$r: no line of a table")
            val shown = assertNotNull(UiText.forResult(r, 30), "$r")
            assertFalse(shown.isPlaceholder, "$r")
            assertTrue(bytes(refusal).contentEquals(bytes(shown.shown())), "$r: ${shown.shown()}")
        }
    }

    @Test
    fun aKeptAccountsRefusalIsSaidByItsOwnLineBeforeTheResult() {
        for (r in withoutOwnWords.filter { it !is OperatorResult }) assertNotNull(keptRefusal(r), "$r")
    }

    /** The operator's results are never asked on the phone: no source of the app names them. */
    @Test
    fun noSourceOfThePhoneNamesTheOperatorsResults() {
        val files = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
        assertTrue(files.any { it.name == "TrustModel.kt" }, "the walk reached the app's sources: ${files.size}")
        val name = Regex("""\bOperatorResult\b""")
        assertEquals(emptyList(), files.filter { name.containsMatchIn(it.readText(Charsets.UTF_8)) }.map { it.name })
    }

    @Test
    fun everyEndOfALinkAndEveryHistoryStateIsSaidInWords() {
        for (e in LinkDeviceEnd.entries) for (wait in listOf(0, 30)) {
            assertFalse(OutcomeWords.linkDeviceEnd(e, wait).isPlaceholder, "$e")
        }
        for (s in VaultLogState.entries) assertFalse(OutcomeWords.vaultLogState(s)?.isPlaceholder ?: false, "$s")
    }
}
