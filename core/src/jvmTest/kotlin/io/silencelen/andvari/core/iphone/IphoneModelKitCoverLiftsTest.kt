package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app's model (`app-ios/Andvari/Model/IphoneModel.swift`) against the shape of its cover over everything:
 * the cover is put on only with the shared model's answer at a leaving (`wentAway()`, `backgrounded()`), and it is
 * taken off on every return of the scene to `.active`, after the shared model was told of the return. Back in front,
 * the kit's own rows are the cover, and their press that shows the kit again must be reachable.
 */
class IphoneModelKitCoverLiftsTest {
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

    /** The Swift source with its comments taken out, so that a write named in a comment counts for nothing. */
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

    /** The body of `sceneChanged`, from its opening brace to its closing one, and where it starts in [code]. */
    private val sceneChanged: Pair<Int, String> by lazy {
        val head = Regex("""\bfunc\s+sceneChanged\s*\(""").find(code) ?: fail("IphoneModel.swift has no func sceneChanged")
        val open = code.indexOf('{', head.range.last)
        assertTrue(open >= 0, "func sceneChanged has no body")
        open to code.substring(open, closing(code, open))
    }

    /** The `.active` case of `sceneChanged`: from its label to the next label of the same switch, and where it starts in [code]. */
    private val activeCase: Pair<Int, String> by lazy {
        val (start, body) = sceneChanged
        val label = Regex("""\bcase\s+\.active\s*:""").find(body) ?: fail("sceneChanged has no case .active")
        val after = label.range.last + 1
        val next = Regex("""\n\s*(case\s+\.|@unknown\s+default|default\s*:)""").find(body, after)
        val end = next?.range?.first ?: body.length
        (start + after) to body.substring(after, end)
    }

    private val lifts = Regex("""(?:\bself\.)?\bkitCovered\s*=(?!=)\s*false\b""")

    /** Every write of `kitCovered` in the file that is not its declaration: where it stands and what it takes. */
    private val writes: List<Pair<Int, String>> by lazy {
        Regex("""(\b(?:var|let)\s+)?(?:\bself\.)?\bkitCovered\s*=(?!=)\s*([^\n]+)""").findAll(code)
            .filter { it.groupValues[1].isEmpty() }
            .map { it.range.first to it.groupValues[2].trim() }
            .toList()
    }

    @Test
    fun theActiveCaseTakesTheCoverOffOnEveryReturn() {
        val (_, case) = activeCase
        val write = lifts.find(case) ?: fail("the .active case of sceneChanged never writes kitCovered = false")
        // At the case's own level: under no condition, so every return to .active takes the cover off.
        var depth = 0
        for (i in 0 until write.range.first) {
            when (case[i]) {
                '{' -> depth++
                '}' -> depth--
            }
        }
        assertTrue(depth == 0, "kitCovered = false stands under a condition of the .active case, at depth $depth")
    }

    @Test
    fun theCoverGoesOnlyAfterTheSharedModelHeardOfTheReturn() {
        val (_, case) = activeCase
        val told = Regex("""\breturnedToForeground\s*\(\s*\)""").find(case)
            ?: fail("the .active case of sceneChanged no longer tells the shared model of the return")
        val write = lifts.find(case) ?: fail("the .active case of sceneChanged never writes kitCovered = false")
        assertTrue(
            write.range.first > told.range.last,
            "kitCovered = false stands before returnedToForeground() in the .active case",
        )
    }

    @Test
    fun everyOtherWriteTakesTheSharedModelsAnswerAtALeaving() {
        val (start, case) = activeCase
        val lift = lifts.find(case)
        val liftAt = lift?.let { start + it.range.first }
        val others = writes.filter { (at, _) -> liftAt == null || at != liftAt }
        assertTrue(others.isNotEmpty(), "IphoneModel.swift writes kitCovered nowhere at a leaving")
        val answer = Regex("""^\w+\s*\.\s*(wentAway|backgrounded)\s*\(\s*\)$""")
        val stray = others.filter { (_, value) -> !answer.matches(value) }
        assertTrue(stray.isEmpty(), "writes of kitCovered that do not take wentAway() or backgrounded(): ${stray.map { it.second }}")
    }
}
