package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app's model (`app-ios/Andvari/Model/IphoneModel.swift`) against the shape of its background case: on
 * every trip, the print's own included, the print panel and the sheets for saving a file are ended first, with no
 * condition around that call, and then the shared model is told once.
 */
class IphoneModelPrintAwayTest {
    private val modelFile: File = run {
        var dir: File? = File("").absoluteFile
        // Bounded by the depth of the path: every step goes one folder up.
        repeat(64) {
            val here = dir ?: return@repeat
            val file = File(here, "app-ios/Andvari/Model/IphoneModel.swift")
            if (file.isFile) return@run file
            dir = here.parentFile
        }
        fail("no app-ios/Andvari/Model/IphoneModel.swift above ${File("").absolutePath}")
    }

    /** The Swift source with its comments taken out, so that a call named in a comment counts for nothing. */
    private val code: String by lazy {
        modelFile.readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""//[^\n]*"""), " ")
    }

    /** The index just after the brace that closes the one opened at [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
        }
        fail("no closing brace for the one at $open")
    }

    /** The `.background` case of `sceneChanged`: from its label to the next label of the same switch. */
    private val backgroundCase: String by lazy {
        val head = Regex("""\bfunc\s+sceneChanged\s*\(""").find(code) ?: fail("IphoneModel.swift has no func sceneChanged")
        val open = code.indexOf('{', head.range.last)
        assertTrue(open >= 0, "func sceneChanged has no body")
        val body = code.substring(open, closing(code, open))
        val label = Regex("""\bcase\s+\.background\s*:""").find(body) ?: fail("sceneChanged has no case .background")
        val after = label.range.last + 1
        val next = Regex("""\n\s*(case\s+\.|@unknown\s+default|default\s*:)""").find(body, after)
        body.substring(after, next?.range?.first ?: body.length)
    }

    @Test
    fun everyTripEndsTheExportsBeforeTheSharedModelIsTold() {
        val case = backgroundCase
        val ends = Regex("""\bendExports\s*\(\s*\)""").findAll(case).toList()
        assertEquals(1, ends.size, "endExports() stands once in the .background case")
        val leaves = Regex("""\bleave\s*\(\s*\.(\w+)\s*\)""").findAll(case).toList()
        assertEquals(listOf("backgrounded"), leaves.map { it.groupValues[1] }, "the .background case leaves once, as backgrounded")
        assertTrue(ends.single().range.first < leaves.single().range.first, "endExports() comes before leave(.backgrounded)")
        val condition = Regex("""\b(if|guard|switch|while|for|repeat|defer)\b|[{}?]""").find(case)
        assertTrue(condition == null, "the .background case holds a condition or a block: ${condition?.value}")
        val direct = Regex("""\b(wentAway|backgrounded)\s*\(\s*\)""").find(case)
        assertTrue(direct == null, "the .background case calls the shared model again: ${direct?.value}")
    }

    @Test
    fun noSwiftFileReadsAnAnswerOfThePrintsTrip() {
        val app = modelFile.parentFile.parentFile
        val name = "backgroundedOnPrint"
        // Bounded: the walk does not go deeper than 32 folders below the app's own.
        val readers = app.walkTopDown().maxDepth(32).filter { it.isFile && it.readText().contains(name) }.map { it.path }.toList()
        assertEquals(emptyList(), readers, "a file under ${app.path} reads $name")
    }
}
