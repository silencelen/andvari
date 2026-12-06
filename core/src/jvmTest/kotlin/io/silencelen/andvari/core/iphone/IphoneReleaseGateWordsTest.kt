package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultLogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines a release build of the iPhone must carry in words: each takes the wording page's words byte for byte as the
 * fixture holds them (one line per name: `IphonePlaceholder.` and the name, a tab, its words; written by the wording
 * tool from the page, never retyped). A refusal that has no words of its own is said in the one refusal line, or by the
 * line said before it, and every end of a device link and every vault history state is said in words.
 */
class IphoneReleaseGateWordsTest {
    private val rows: List<Pair<String, String>> by lazy {
        assertNotNull(IphoneReleaseGateWordsTest::class.java.getResource(FIXTURE), FIXTURE).readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }
    }

    private fun bytes(s: String?) = s?.encodeToByteArray()

    private val keptAccount: List<IntentResult> = listOf(
        SignUpStartResult.ANOTHER_ACCOUNT_KEPT,
        CreateAccountResult.ANOTHER_ACCOUNT_KEPT,
        SignInAnswer.ANOTHER_ACCOUNT_KEPT,
        LinkPasswordResult.ANOTHER_ACCOUNT_KEPT,
        KitRecoverResult.ANOTHER_ACCOUNT_KEPT,
    )

    @Test
    fun theLinesCarryThePagesWordsByteForByte() {
        assertEquals(2, rows.size, "one fixture row per line")
        for ((name, words) in rows) {
            val shown = IphoneText.ph(IphonePlaceholder.valueOf(name.removePrefix("IphonePlaceholder.")))
            assertFalse(shown.isPlaceholder, name)
            assertTrue(bytes(words).contentEquals(bytes(shown.shown())), "$name: ${shown.shown()}")
        }
    }

    @Test
    fun aRefusalWithNoWordsOfItsOwnIsSaidInTheRefusalLine() {
        val refusal = rows.single { it.first == "IphonePlaceholder.REFUSAL" }.second
        // The operator's refusals with no sentence of the design's (the rest carry a sentence, a trouble or are done).
        val results = keptAccount + OperatorResult.entries.filter { !it.done && it.sentence == null && it.trouble == null }
        assertEquals(28, results.size, "the kept-account refusals and the operator's own")
        for (r in results + MoveResult.NOT_FINISHED) {
            assertNull(IphoneOutcomeWords.refusal(r), "$r: no line of a table")
            assertFalse(r as Enum<*> in IphoneOutcomeWords.refusals, "$r: no gloss of its own")
        }
        for (r in results) {
            val shown = assertNotNull(IphoneText.forResult(r, 30), "$r")
            assertFalse(shown.isPlaceholder, "$r")
            assertTrue(bytes(refusal).contentEquals(bytes(shown.shown())), "$r: ${shown.shown()}")
        }
    }

    @Test
    fun theRefusalsSaidBeforeTheResultAreCaughtThere() {
        for (r in keptAccount) assertNotNull(keptRefusal(r), "$r: the model's own line")
        assertTrue(OperatorResult::class.java in IphoneReleaseWording.NOT_ASKED_ON_THE_IPHONE, "the operator's results")
        val moved = assertNotNull(IphoneText.forResult(MoveResult.NOT_FINISHED, 30))
        assertEquals(IphoneText.ph(IphonePlaceholder.MOVE_NOT_FINISHED_AGAIN).shown(), moved.shown())
    }

    @Test
    fun everyEndOfALinkAndEveryHistoryStateIsSaidInWords() {
        for (e in LinkDeviceEnd.entries) for (wait in listOf(0, 30)) {
            assertFalse(IphoneOutcomeWords.linkDeviceEnd(e, wait).isPlaceholder, "$e")
        }
        for (s in VaultLogState.entries) assertFalse(IphoneOutcomeWords.vaultLogState(s)?.isPlaceholder ?: false, "$s")
    }

    private companion object {
        const val FIXTURE = "/iphone-proposed-words-6.tsv"
    }
}
