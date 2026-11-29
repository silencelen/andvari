package io.silencelen.andvari.core.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shared code turns an instant into a calendar date only inside [CalendarDay], because Kotlin/Native's calendar holds
 * fewer years than the JVM's and a suite on the JVM cannot see a time that throws on the iPhone.
 */
class CalendarConversionGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).absoluteFile.parentFile.parentFile
    private val common = File(repo, "core/src/commonMain")
    private val home = "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/CalendarDay.kt"

    private val conversion = Regex(
        """\.toLocalDateTime\(|\.toInstant\(|\.atStartOfDayIn\(|periodUntil\(|\.daysUntil\(|\.monthsUntil\(|\.yearsUntil\(|\.offsetIn\(|\.until\("""
    )

    /** Each code line (comments left out) of a shared source that converts an instant, as "path:line". */
    private fun conversionsOutsideHome(): List<String> =
        common.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            val path = file.relativeTo(repo).invariantSeparatorsPath
            if (path == home) emptySequence()
            else file.readText().lineSequence().mapIndexedNotNull { i, line ->
                val code = line.trim()
                val comment = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
                if (!comment && conversion.containsMatchIn(code.substringBefore(" // "))) "$path:${i + 1}" else null
            }
        }.toList()

    @Test fun noSharedSourceConvertsAnInstantOutsideTheTotalDay() {
        assertTrue(File(repo, home).isFile, "the total day lives at $home")
        assertEquals(emptyList(), conversionsOutsideHome())
    }

    @Test fun theTotalDayItselfConverts() {
        assertTrue(conversion.containsMatchIn(File(repo, home).readText()), "the pattern finds the conversion it guards")
    }
}
