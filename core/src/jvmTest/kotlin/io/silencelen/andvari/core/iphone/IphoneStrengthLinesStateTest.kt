package io.silencelen.andvari.core.iphone

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/** The object Swift asks for the lines of a typed new master password keeps nothing between two calls. */
class IphoneStrengthLinesStateTest {
    private fun sig(lines: List<IphoneStrengthLine>): List<String> = lines.map { line ->
        when (val t = line.text) {
            is IphoneText.Ph -> "key ${t.placeholder.name} ${t.args} ${line.tone}"
            is IphoneText.Plain -> "shared ${t.text} ${line.tone}"
        }
    }

    @Test
    fun aCallAnswersByItsOwnTextAloneAndTheObjectHasNoField() {
        val first = "Tq7#mZ2!vR9xLp4%"
        val others = listOf("abababababababababab", "zqxjv", "Password1!Password1!", "", Char(0xD800).toString())
        val alone = sig(IphoneStrengthLines.lines(first))
        for (other in others) {
            IphoneStrengthLines.lines(other)
            assertEquals(alone, sig(IphoneStrengthLines.lines(first)), "after a text of ${other.length} characters")
        }
        val fields = IphoneStrengthLines::class.java.declaredFields.filter { !it.isSynthetic }
        assertEquals(listOf("INSTANCE"), fields.map { it.name }, "no field but the instance")
        assertEquals(true, Modifier.isStatic(fields.single().modifiers))
    }
}
