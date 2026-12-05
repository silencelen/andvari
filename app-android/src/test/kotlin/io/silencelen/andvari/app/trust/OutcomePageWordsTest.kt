package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.VaultLogState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The outcomes the shared code gives no sentence for, said in the wording page's words, byte for byte as the fixture
 * holds them (one row per outcome: its type and name, a tab, its words; written by the wording tool, never retyped).
 * A row with no words is an outcome the page gives no line: nothing is drawn for it.
 */
class OutcomePageWordsTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/outcome-words-1.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    /** The outcome a row names, from the shared code's own enums. */
    private fun value(name: String): Enum<*> {
        val type = name.substringBefore('.')
        val c = Class.forName("io.silencelen.andvari.core.app.$type")
        return c.enumConstants.map { it as Enum<*> }.single { it.name == name.substringAfter('.') }
    }

    /** What the phone draws for [e], as each screen asks for it. */
    private fun drawn(e: Enum<*>): UiText? = when (e) {
        is LinkDeviceEnd -> OutcomeWords.linkDeviceEnd(e)
        is VaultLogState -> OutcomeWords.vaultLogState(e)
        else -> UiText.forResult(e as IntentResult, 30)
    }

    /** Outcomes whose page words name what the result alone does not carry; they keep their own placeholder. */
    private val held = setOf(
        "SignInAnswer.ANOTHER_ACCOUNT_KEPT",
        "SignUpStartResult.ANOTHER_ACCOUNT_KEPT",
        "CreateAccountResult.ANOTHER_ACCOUNT_KEPT",
        "LinkPasswordResult.ANOTHER_ACCOUNT_KEPT",
        "KitRecoverResult.ANOTHER_ACCOUNT_KEPT",
        "MoveResult.NOT_FINISHED",
    )

    @Test
    fun everyOutcomeWithPageWordsSaysThemByteForByte() {
        val worded = rows.filter { it.second.isNotEmpty() }
        assertEquals(114, worded.size, "one fixture row per outcome put in")
        for ((name, words) in worded) {
            val shown = assertNotNull(drawn(value(name)), name)
            assertFalse(shown.isPlaceholder, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(shown.shown().toByteArray(Charsets.UTF_8)), "$name: ${shown.shown()}")
        }
    }

    @Test
    fun everyOutcomeThePageGivesNoLineDrawsNothing() {
        val none = rows.filter { it.second.isEmpty() }.map { it.first }
        assertEquals(17, none.size, "one fixture row per outcome with no line")
        for (name in none) assertNull(UiText.forResult(value(name) as IntentResult, 30), name)
    }

    @Test
    fun onlyTheOperatorsOutcomesAndTheHeldOnesKeepTheirPlaceholders() {
        val kept = OutcomeWords.refusals.keys.map { it.javaClass.simpleName + "." + it.name }.toSet()
        assertEquals(23, kept.count { it.startsWith("OperatorResult.") }, "the operator's outcomes stay as they are")
        assertEquals(held, kept.filter { !it.startsWith("OperatorResult.") }.toSet())
        println("outcomes still drawn as the outcome placeholder: ${kept.size}")
        for (name in held) {
            val shown = assertNotNull(UiText.forResult(value(name) as IntentResult, 30), name)
            assertTrue(shown is UiText.Ph && shown.placeholder == Placeholder.OUTCOME, name)
        }
        for ((name, _) in rows) assertFalse(name in kept, "$name has words or no line, and no placeholder")
    }
}
