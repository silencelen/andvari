package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.VaultLogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The approved words of the results that the iPhone draws through [IphoneOutcomeWords]: each row of the table is drawn
 * byte for byte where its result is said, and no result is drawn in words the table does not hold.
 */
class IphoneOutcomeWordsTest {

    private class Row(val type: String, val name: String, val words: String) {
        val value: String get() = "$type.$name"
    }

    private fun rows(): List<Row> {
        val text = assertNotNull(IphoneOutcomeWordsTest::class.java.getResource(TABLE), "the table $TABLE").readText(Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        assertTrue(lines.size in 2..MAX_ROWS, "the table's size: ${lines.size}")
        assertEquals(listOf("value", "words"), lines.first().split("\t"), "the table's header")
        return lines.drop(1).map { line ->
            val cells = line.split("\t")
            assertEquals(2, cells.size, "two cells: $line")
            val dot = cells[0].indexOf('.')
            assertTrue(dot > 0 && dot < cells[0].length - 1, "a value written Type.VALUE: ${cells[0]}")
            Row(cells[0].substring(0, dot), cells[0].substring(dot + 1), cells[1])
        }
    }

    private fun valueOf(key: Enum<*>): String = key.declaringJavaClass.simpleName + "." + key.name

    private fun marked(s: String): Boolean = s.contains('⟦') || s.contains('⟧')

    private fun assertSameWords(expected: Row, drawn: IphoneText?) {
        val line = assertNotNull(drawn, "${expected.value}: a line")
        val text = line.shown()
        assertFalse(marked(text), "${expected.value}: no bracket mark in $text")
        assertFalse(line.isPlaceholder, "${expected.value}: not a stand-in")
        assertEquals(expected.words, text, expected.value)
        assertTrue(expected.words.encodeToByteArray().contentEquals(text.encodeToByteArray()), "${expected.value}: the same bytes")
    }

    private val mapKeys: Map<String, Enum<*>> by lazy { IphoneOutcomeWords.refusals.keys.associateBy { valueOf(it) } }

    private val mapTypes: Set<String> by lazy { IphoneOutcomeWords.refusals.keys.map { it.declaringJavaClass.simpleName }.toSet() }

    @Test
    fun theTableIsWellFormed() {
        val rows = rows()
        assertEquals(rows.size, rows.map { it.value }.toSet().size, "each value once")
        for (r in rows) {
            for (mark in listOf('{', '}', '⟦', '⟧')) assertFalse(r.words.contains(mark), "${r.value}: no $mark in ${r.words}")
            assertTrue(r.words.isNotBlank(), "${r.value}: words")
        }
    }

    @Test
    fun everyRowOfAResultOfTheMapIsDrawnInItsWords() {
        val own = setOf(LinkDeviceEnd::class.java.simpleName, VaultLogState::class.java.simpleName)
        var seen = 0
        for (r in rows()) {
            assertTrue(r.type in mapTypes || r.type in own, "${r.value}: a type the iPhone says")
            if (r.type !in mapTypes) continue
            val key = assertNotNull(mapKeys[r.value], "${r.value}: a result of the map")
            assertSameWords(r, IphoneText.forResult(key as IntentResult, 0))
            seen++
        }
        assertTrue(seen > 0, "rows of the map's results")
    }

    @Test
    fun theLinksEndsAndTheVaultHistoryStatesAreDrawnInTheirWords() {
        var seen = 0
        for (r in rows()) {
            when (r.type) {
                LinkDeviceEnd::class.java.simpleName -> {
                    val e = assertNotNull(LinkDeviceEnd.entries.firstOrNull { it.name == r.name }, "${r.value}: a value")
                    assertSameWords(r, IphoneOutcomeWords.linkDeviceEnd(e))
                    seen++
                }
                VaultLogState::class.java.simpleName -> {
                    val s = assertNotNull(VaultLogState.entries.firstOrNull { it.name == r.name }, "${r.value}: a value")
                    assertSameWords(r, IphoneOutcomeWords.vaultLogState(s))
                    seen++
                }
            }
        }
        assertTrue(seen > 0, "rows of a link's end or a vault's history state")
    }

    /**
     * Words never stand in the code for a result the table does not hold. A result the page already says draws no line
     * ([IphoneOutcomeWords.saysNothing]); every other one draws a line. A vault history state may also be drawn in the
     * approved words the code names once ([IphoneApproved], a placeholder's words).
     */
    @Test
    fun everyResultDrawnWithoutAMarkIsARowOfTheTable() {
        val values = rows().map { it.value }.toSet()
        var quiet = 0
        for (key in IphoneOutcomeWords.refusals.keys + IphoneOutcomeWords.words.keys) {
            if (key as IntentResult in IphoneOutcomeWords.saysNothing) {
                quiet++
                continue
            }
            val text = assertNotNull(IphoneText.forResult(key, 0), "${valueOf(key)}: a line").shown()
            if (key in OWN_ENTRY) {
                assertTrue(text in approvedWords(), "${valueOf(key)}: drawn in approved words")
                continue
            }
            if (!marked(text)) assertTrue(valueOf(key) in values, "${valueOf(key)}: drawn in words the table holds")
        }
        assertEquals(IphoneOutcomeWords.saysNothing.size, quiet, "each result drawn as nothing is a result of the map")
        for (e in LinkDeviceEnd.entries) {
            if (e.sentence != null) continue
            val text = IphoneOutcomeWords.linkDeviceEnd(e).shown()
            if (!marked(text)) assertTrue(valueOf(e) in values, "${valueOf(e)}: drawn in words the table holds")
        }
        val approved = approvedWords()
        for (s in VaultLogState.entries) {
            if (s.sentence != null) continue
            val text = IphoneOutcomeWords.vaultLogState(s)?.shown() ?: continue
            if (!marked(text)) assertTrue(valueOf(s) in values || text in approved, "${valueOf(s)}: drawn in words the table holds")
        }
    }

    /** The approved words the code names once, outside the table: its own constants and its placeholders' words. */
    private fun approvedWords(): Set<String> = IphoneApproved::class.java.declaredFields
        .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .map { it.isAccessible = true; it.get(null) as String }
        .toSet() + IphonePlaceholder.entries.mapNotNull { it.words }

    /** Results that get no words of the table, and that the page does not already say, keep their own stand-in. */
    @Test
    fun resultsWithoutWordsKeepTheirStandIn() {
        val values = rows().map { it.value }.toSet()
        var seen = 0
        for ((key, gloss) in IphoneOutcomeWords.refusals) {
            if (valueOf(key) in values || key as IntentResult in IphoneOutcomeWords.saysNothing || key in OWN_ENTRY) continue
            val line = assertNotNull(IphoneText.forResult(key, 0), "${valueOf(key)}: a line")
            assertTrue(line.isPlaceholder, "${valueOf(key)}: a stand-in")
            assertEquals(gloss, assertIs<IphoneText.Ph>(line, valueOf(key)).ownGloss, valueOf(key))
            seen++
        }
        assertTrue(seen > 0, "results without words")
    }

    private companion object {
        const val TABLE = "/iphone-outcome-words-1.tsv"

        /** Results said by an entry of their own beside the table, as the desktop says them. */
        val OWN_ENTRY: Set<Any> = setOf(MoveResult.NOT_FINISHED)

        /** A bound on the table's rows, so a damaged table cannot run on. */
        const val MAX_ROWS = 400
    }
}
