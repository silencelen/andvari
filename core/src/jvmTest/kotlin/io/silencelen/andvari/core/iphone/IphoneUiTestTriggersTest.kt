package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone UI tests take five macOS jobs for hours, on runners the required checks need too. So they start only when
 * there is something new for them to test: a push to the public branch, or a pull request into it, that changes a file
 * the jobs build from or run against; each night on main, where outside work lands; and a run started by hand, which
 * tests any branch, tag or commit. A push to any other branch starts nothing, and so does a pull request into any other
 * branch, main included. GitHub reads the workflow, never this build, so its trigger lines are read here as text.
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

    /** The workflow's lines, trimmed. */
    private val lines: List<String> by lazy { File(root, WORKFLOW).readLines().map { it.trim() } }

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
    fun aPushAPullRequestTheNightAndARunByHandStartTheUiTests() {
        val events = triggers.filter { it.startsWith("  ") && !it.startsWith("   ") }.map { it.trim() }
        assertEquals(listOf("push:", "pull_request:", "schedule:", "workflow_dispatch:"), events, "no other event starts the tests")
    }

    @Test
    fun aPushStartsTheUiTestsOnThePublicBranchAloneAndOnlyWhenItChangesWhatTheJobsRead() {
        assertEquals(listOf(PUSH_BRANCHES, "paths:") + PATHS.map { "- $it" }, block("push"), "the push trigger: the public branch, and these paths")
    }

    @Test
    fun aPullRequestStartsThemOnlyIntoThePublicBranchAndOnTheSamePaths() {
        assertEquals(listOf(PUSH_BRANCHES, "paths:") + PATHS.map { "- $it" }, block("pull_request"), "the pull request trigger: into the public branch, and the push's paths")
    }

    /** The caches of a run on main, the night's among them, are kept apart by WorkflowCachesTest, which reads every workflow's cache keys. */
    @Test
    fun theNightIsOneSchedule() {
        val night = block("schedule")
        assertEquals(1, night.size, "one schedule: $night")
        assertTrue(night.single().startsWith("- cron: "), "the schedule is one cron line: $night")
    }

    @Test
    fun theRunsMayOnlyReadTheRepositoryAndUseNoSecret() {
        val all = File(root, WORKFLOW).readLines()
        val granted = all.filter { it.trimStart().startsWith("permissions:") }
        assertEquals(listOf("permissions:"), granted, "one permissions block, at the top level, for every job")
        val block = all.drop(all.indexOf("permissions:") + 1)
            .takeWhile { it.isBlank() || it.startsWith(" ") }
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
            .map { it.trim() }
        assertEquals(listOf("contents: read"), block, "the runs' token may read the repository and do nothing else")
        assertTrue(all.none { "secrets." in it }, "the workflow uses no secret: a night run runs main's code, where outside work lands")
    }

    @Test
    fun thePathsHoldEveryFileTheCacheKeysName() {
        val named = Regex("hashFiles\\(([^)]*)\\)").findAll(lines.joinToString("\n"))
            .flatMap { m -> Regex("'([^']+)'").findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .toList()
        assertTrue(named.isNotEmpty(), "the cache keys name the files they are built from")
        val missed = named.filter { file -> PATHS.none { covers(it, file) } }
        assertEquals(emptyList(), missed, "every file a cache key names starts the tests when it changes")
    }

    @Test
    fun aRunByHandStillTakesARefAndTheTestsToRun() {
        val keys = block("workflow_dispatch").filter { it.endsWith(":") }
        assertEquals(listOf("inputs:", "ref:", "only:"), keys, "a run by hand takes the same two inputs")
    }

    /**
     * Whether the trigger path [path] takes in what a cache key's [file] names: the same path; a folder and everything
     * under it (a path that ends in a slash and two stars); or every file with a given ending (two stars, then the ending).
     */
    private fun covers(path: String, file: String): Boolean {
        val bare = path.removeSurrounding("'")
        return bare == file ||
            (bare.endsWith("/**") && file.startsWith(bare.removeSuffix("**"))) ||
            (bare.startsWith("**.") && file.endsWith(bare.removePrefix("**")))
    }

    private companion object {
        const val WORKFLOW = ".github/workflows/ios-uitest.yml"

        /** The branch line of the push trigger, and of the pull request trigger, as the workflow writes it. */
        const val PUSH_BRANCHES = "branches: [public-next]"

        /** The paths of the push and pull request triggers, in the workflow's order and spelling. */
        val PATHS = listOf(
            ".github/workflows/ios-uitest.yml",
            "app-ios/**",
            "core/**",
            "server/**",
            "tools/uitest-seed/**",
            "tools/andvari-cli/**",
            "extension/**",
            "spec/**",
            "docs/self-hosting.md",
            "deploy/**",
            "scripts/ci/build-libsodium-ios.sh",
            "gradlew",
            "gradle/**",
            "gradle.properties",
            "'**.gradle.kts'",
        )
    }
}
