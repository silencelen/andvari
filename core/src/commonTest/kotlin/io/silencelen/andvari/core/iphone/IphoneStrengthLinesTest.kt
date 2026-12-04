package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.client.Strength
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The lines Swift draws under a field where a new master password is chosen, asked of the shared code with the typed
 * text. They are the Android app's lines for the same text: the same calls of [Strength], in the same order, each line
 * named by its key or, for what [Strength] answers itself, by that answer.
 */
class IphoneStrengthLinesTest {
    /** A line as its key (or the shared answer it carries), its values and its tone. */
    private fun sig(line: IphoneStrengthLine): String = when (val t = line.text) {
        is IphoneText.Ph -> "key ${t.placeholder.name} ${t.args} ${line.tone}"
        is IphoneText.Plain -> "shared ${t.text} ${line.tone}"
    }

    private fun answer(typed: String): List<String> = IphoneStrengthLines.lines(typed).map(::sig)

    /**
     * What the Android app's form draws for [typed], read from its code and built from the same calls: one first line
     * (below the master-password floor; else the strength with its caveat where a pattern cost a score; else the
     * strength), then the pattern's warning, then the caution about characters outside ASCII.
     */
    private fun android(typed: String): List<String> {
        if (typed.isEmpty()) return emptyList()
        val label = Strength.label(Strength.estimateStrength(typed))
        val pattern = Strength.patternWarning(typed)
        val out = mutableListOf<String>()
        out += when {
            !Strength.meetsMasterPasswordFloor(typed) -> "key ${IphonePlaceholder.STRENGTH_TOO_WEAK.name} [$label] ${IphoneTone.ERROR}"
            pattern != null -> "key ${IphonePlaceholder.STRENGTH_WEAKER_THAN_IT_LOOKS.name} [$label] ${IphoneTone.CAUTION}"
            else -> "key ${IphonePlaceholder.STRENGTH_LABEL.name} [$label] ${IphoneTone.PLAIN}"
        }
        if (pattern != null) out += "shared $pattern ${IphoneTone.CAUTION}"
        if (Strength.masterPasswordHasNonAscii(typed)) out += "key ${IphonePlaceholder.STRENGTH_NON_ASCII.name} [] ${IphoneTone.CAUTION}"
        return out
    }

    private val eAcute = Char(0xE9).toString()

    /** Below the floor, with no pattern and only ASCII. */
    private val under = "zqxjv"

    /** Over the floor, a doubled block. */
    private val overPattern = "Password1!Password1!"

    /** Over the floor, no pattern, only ASCII. */
    private val overPlain = "Tq7#mZ2!vR9xLp4%"

    /** Over the floor with a character outside ASCII. */
    private val overWide = "Tq7#mZ2!vR9xLp4%$eAcute"

    /** Below the floor and a pattern. */
    private val underPattern = "abababababababababab"

    /** Below the floor, a pattern and a character outside ASCII: every kind of line at once. */
    private val underAll = "abababababababababab$eAcute"

    /** Over the floor, a pattern and a character outside ASCII. */
    private val overAll = "Password1!Password1!$eAcute"

    @Test
    fun anEmptyTextAnswersNoLine() {
        assertEquals(emptyList(), IphoneStrengthLines.lines(""), "nothing under an empty field")
    }

    @Test
    fun eachKindOfTextAnswersTheLinesTheAndroidAppDraws() {
        // Each row says which branch of the Android form it stands for, checked here, so the table cannot drift.
        assertFalse(Strength.meetsMasterPasswordFloor(under))
        assertEquals(null, Strength.patternWarning(under))
        assertTrue(Strength.meetsMasterPasswordFloor(overPattern))
        assertTrue(Strength.patternWarning(overPattern) != null)
        assertTrue(Strength.meetsMasterPasswordFloor(overPlain))
        assertEquals(null, Strength.patternWarning(overPlain))
        assertFalse(Strength.masterPasswordHasNonAscii(overPlain))
        assertTrue(Strength.meetsMasterPasswordFloor(overWide))
        assertTrue(Strength.masterPasswordHasNonAscii(overWide))
        assertFalse(Strength.meetsMasterPasswordFloor(underPattern))
        assertTrue(Strength.patternWarning(underPattern) != null)

        val table = listOf(
            under to 1,
            overPattern to 2,
            overPlain to 1,
            overWide to 2,
            underPattern to 2,
        )
        for ((typed, count) in table) {
            val got = answer(typed)
            assertEquals(android(typed), got, "the lines of a text of ${typed.length} characters")
            assertEquals(count, got.size, "how many lines for a text of ${typed.length} characters")
        }
    }

    @Test
    fun theOrderIsTheAndroidAppsAndOnlyTheTooWeakLineIsAnError() {
        val all = IphoneStrengthLines.lines(underAll)
        assertEquals(
            listOf(IphonePlaceholder.STRENGTH_TOO_WEAK.name, "shared", IphonePlaceholder.STRENGTH_NON_ASCII.name),
            all.map { (it.text as? IphoneText.Ph)?.placeholder?.name ?: "shared" },
            "first line, the pattern's warning, the caution",
        )
        assertEquals(Strength.patternWarning(underAll), (all[1].text as IphoneText.Plain).text)
        val over = IphoneStrengthLines.lines(overAll)
        assertEquals(
            listOf(IphonePlaceholder.STRENGTH_WEAKER_THAN_IT_LOOKS.name, "shared", IphonePlaceholder.STRENGTH_NON_ASCII.name),
            over.map { (it.text as? IphoneText.Ph)?.placeholder?.name ?: "shared" },
        )
        for (typed in listOf(under, overPattern, overPlain, overWide, underPattern, underAll, overAll)) {
            for (line in IphoneStrengthLines.lines(typed)) {
                val tooWeak = (line.text as? IphoneText.Ph)?.placeholder == IphonePlaceholder.STRENGTH_TOO_WEAK
                assertEquals(tooWeak, line.tone == IphoneTone.ERROR, "the error tone is the too-weak line's alone")
            }
        }
    }

    @Test
    fun anyTextAnswersAndNothingIsThrown() {
        val long = StringBuilder()
        for (i in 0 until 100_000) long.append(Char(0x21 + (i * 7919) % 94))
        val combining = Char(0x0301).toString() + Char(0x0308) + Char(0x0327)
        val texts = listOf(
            long.toString(),
            Char(0xD800).toString(),
            Char(0xDC00).toString(),
            Char(0).toString(),
            combining,
            "   ",
            " \t ",
        )
        for (typed in texts) {
            val got = IphoneStrengthLines.lines(typed)
            assertTrue(got.isNotEmpty(), "a text of ${typed.length} characters answers its lines")
            assertEquals(android(typed), got.map(::sig), "a text of ${typed.length} characters")
        }
    }

    @Test
    fun noLineHoldsTheTypedText() {
        // The pattern's warning is one fixed answer of the shared code, so no line can carry what was typed.
        for (typed in listOf(under, "Zq8!Zq8!Zq8!Zq8!", overPlain, overWide, underAll, overAll)) {
            for (line in IphoneStrengthLines.lines(typed)) {
                assertFalse(typed in line.text.shown(), "a line shows nothing of a text of ${typed.length} characters")
                val args = (line.text as? IphoneText.Ph)?.args.orEmpty()
                assertTrue(args.none { typed in it }, "a line's values hold nothing of the text")
            }
        }
    }
}
