package io.silencelen.andvari.core.app.fake

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The demo vault's source gives no quoted text to a name a scan takes for a stored value. */
class DemoVaultSourceTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).absoluteFile.parentFile.parentFile

    @Test
    fun noNameOfAStoredValueHoldsAQuotedText() {
        val file = File(repo, "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/fake/DemoVault.kt")
        val lines = file.readLines()
        assertTrue(lines.size > 20, "the file was read")
        val named = Regex("(?i)\\w*(password|secret|token) = \"")
        val offenders = lines.mapIndexedNotNull { i, line -> if (named.containsMatchIn(line)) "${i + 1}: ${line.trim()}" else null }
        assertEquals(emptyList(), offenders)
    }
}
