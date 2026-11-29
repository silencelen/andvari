package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.Trouble
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every result of the shared code that carries the stop's trouble is said in the approved line, with or without a wait. */
class IphoneStoppedResultsSayTheLineTest {

    private fun resultEnums(): List<Class<*>> {
        val where = File(IntentResult::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = "io/silencelen/andvari/core/app/"
        val names = if (where.isDirectory) {
            where.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.map { it.relativeTo(where).invariantSeparatorsPath }.toList()
        } else {
            ZipFile(where).use { z -> z.entries().asSequence().map { it.name }.toList() }
        }
        return names.filter { it.startsWith(prefix) && it.endsWith(".class") && '$' !in it && "/fake/" !in it }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, IntentResult::class.java.classLoader) }
            .filter { it.isEnum && IntentResult::class.java.isAssignableFrom(it) }
    }

    @Test
    fun everyStoppedResultSaysTheApprovedLine() {
        val line = IphoneText.of(CopyKey.RESTORED_NOT_ASKED).shown()
        var n = 0
        resultEnums().forEach { c ->
            c.enumConstants.map { it as IntentResult }.filter { it.trouble == Trouble.SERVER_STOPPED }.forEach { r ->
                n++
                for (wait in listOf(0, 30)) {
                    val said = IphoneSentences.said(Said(Place(AppPhase.ENTRY, null), r, Words.ofResult(), retryAfterSeconds = wait))?.shown()
                    assertEquals(line, said, "${c.simpleName}.$r (wait $wait)")
                }
            }
        }
        assertTrue(n >= 25, "found only $n")
    }
}
