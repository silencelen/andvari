package io.silencelen.andvari.desktop

import java.io.File
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * In the light theme, text in gold (`primary`), red (`error`) and green (`tertiary`) reads as small text, 4.5 to 1 at
 * least (WCAG 2), on a card (`surfaceContainerHighest`), in a dialog (`surfaceContainerHigh`) and on the page
 * (`background`, `surface`), each surface read from the theme itself. The dark theme keeps its three.
 */
class LightTextColoursTest {
    private val source = File("src/main/kotlin/io/silencelen/andvari/desktop/Main.kt").readText()
    private val light = source.substringAfter("private val LightColors = lightColorScheme(").substringBefore("\n)\n")
    private val dark = source.substringAfter("private val DarkColors = darkColorScheme(").substringBefore("\n)\n")

    private fun colour(scheme: String, name: String): Int {
        val found = Regex("\\b$name = (Color\\(0xFF([0-9A-Fa-f]{6})\\)|\\w+)").find(scheme) ?: error("no $name in the scheme")
        val hex = found.groupValues[2].ifEmpty {
            val constant = found.groupValues[1]
            Regex("val $constant = Color\\(0xFF([0-9A-Fa-f]{6})\\)").find(source)?.groupValues?.get(1) ?: error("no value for $constant")
        }
        return hex.toInt(16)
    }

    private fun luminance(rgb: Int): Double {
        fun channel(c: Int): Double = (c / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * channel(rgb shr 16 and 0xFF) + 0.7152 * channel(rgb shr 8 and 0xFF) + 0.0722 * channel(rgb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun theLightGoldRedAndGreenAreTheDarkerOnes() {
        assertEquals(0x7D5E14, colour(light, "primary"))
        assertEquals(0xA33A28, colour(light, "error"))
        assertEquals(0x42672F, colour(light, "tertiary"))
    }

    @Test
    fun eachReadsAsSmallTextOnTheCardTheDialogAndThePage() {
        for (text in listOf("primary", "error", "tertiary")) {
            for (ground in listOf("surfaceContainerHighest", "surfaceContainerHigh", "background", "surface")) {
                val ratio = contrast(colour(light, text), colour(light, ground))
                println("CONTRAST|light $text on $ground|${"%.2f".format(ratio)}")
                assertTrue(ratio >= 4.5, "light $text on $ground: $ratio to 1")
            }
        }
    }

    @Test
    fun theDarkThemeKeepsItsGoldRedAndGreen() {
        assertEquals(0xD0A94A, colour(dark, "primary"))
        assertEquals(0xD97F6F, colour(dark, "error"))
        assertEquals(0x7FA86A, colour(dark, "tertiary"))
    }
}
