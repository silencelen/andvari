package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone UI tests take five macOS jobs for hours, on runners the required checks need too. So a push starts them
 * on the public branch alone: a push to a working branch starts nothing (its commits are tested once they reach the
 * public branch), no pull request starts them, and a run started by hand tests any branch, tag or commit. GitHub reads
 * the workflow, never this build, so its trigger lines are read here as text.
 */
class IphoneUiTestTriggersTest {
    /** The repository's root: the nearest folder above the working folder holding the workflow and the iPhone app. */
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, WORKFLOW).isFile && File(dir, "app-ios/project.yml").isFile) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no $WORKFLOW with app-ios/project.yml above ${File("").absolutePath}")
    }

    /** The lines of the workflow's top-level `on:` block, without its comments and blank lines. */
    private val triggers: List<String> by lazy {
        val lines = File(root, WORKFLOW).readLines()
        val start = lines.indexOf("on:")
        assertTrue(start >= 0, "the workflow has a top-level on: block")
        lines.drop(start + 1)
            .takeWhile { it.isBlank() || it.startsWith(" ") }
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
    }

    /** The lines under one event of the `on:` block, trimmed. */
    private fun block(event: String): List<String> {
        val at = triggers.indexOf("  $event:")
        assertTrue(at >= 0, "the workflow has the trigger $event: $triggers")
        return triggers.drop(at + 1).takeWhile { it.startsWith("   ") }.map { it.trim() }
    }

    @Test
    fun onlyAPushAndARunByHandStartTheUiTests() {
        val events = triggers.filter { it.startsWith("  ") && !it.startsWith("   ") }.map { it.trim() }
        assertEquals(listOf("push:", "workflow_dispatch:"), events, "no pull request or other event starts the tests")
    }

    @Test
    fun aPushStartsTheUiTestsOnThePublicBranchAlone() {
        assertEquals(listOf(PUSH_BRANCHES), block("push"), "the push trigger names the public branch and no other")
    }

    @Test
    fun aRunByHandStillTakesARefAndTheTestsToRun() {
        val keys = block("workflow_dispatch").filter { it.endsWith(":") }
        assertEquals(listOf("inputs:", "ref:", "only:"), keys, "a run by hand takes the same two inputs")
    }

    private companion object {
        const val WORKFLOW = ".github/workflows/ios-uitest.yml"

        /** The push trigger's one line, as the workflow writes it. */
        const val PUSH_BRANCHES = "branches: [public-next]"
    }
}
