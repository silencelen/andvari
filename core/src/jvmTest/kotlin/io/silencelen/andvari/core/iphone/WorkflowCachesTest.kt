package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * GitHub lets a workflow run on any branch restore the caches saved on the default branch, main, where outside work
 * lands. So a run on main must never save a cache under a key that a run on another branch asks for: in a run on main
 * every cache key starts with "main-". GitHub also restores an entry whose key starts with the key asked for, so the
 * marker must come first in the key, and no workflow may use restore-keys. A run by hand that tests a commit it
 * names, rather than its own branch, starts every key with "ref-", the name it was given and a dash instead, so what
 * it saves never reaches a run that tests its own branch, and runs that name different commits by their ids never
 * share caches. The workflow that builds what is signed and shipped keeps no cache at all, and no step
 * keeps a cache of its own accord. Today only the iPhone workflows keep caches, but the rule holds for every workflow,
 * so each one is read. GitHub reads the workflows, never this build, so they are read here as text.
 */
class WorkflowCachesTest {
    /** The repository's root: the nearest folder above the working folder holding the workflows and the iPhone app. */
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, WORKFLOWS).isDirectory && File(dir, "app-ios/project.yml").isFile) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no $WORKFLOWS with app-ios/project.yml above ${File("").absolutePath}")
    }

    /** Every workflow, by file name, its lines trimmed. */
    private val workflows: Map<String, List<String>> by lazy {
        val files = File(root, WORKFLOWS).listFiles { f -> f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml")) }
            .orEmpty().sortedBy { it.name }
        assertTrue(files.size >= 3, "the workflows: ${files.map { it.name }}")
        files.associate { f -> f.name to f.readLines().map { it.trim() } }
    }

    /** The start of a workflow's cache keys: [GIVEN_REF_PREFIX] where a run by hand checks out a commit it names, else [MAIN_PREFIX]. */
    private fun prefixOf(lines: List<String>): String = if (GIVEN_REF_CHECKOUT in lines) GIVEN_REF_PREFIX else MAIN_PREFIX

    @Test
    fun everyCacheKeyIsKeptApartInARunOnMainAndInARunOfAGivenCommit() {
        val wrong = workflows.flatMap { (name, lines) ->
            val prefix = prefixOf(lines)
            lines.filter { it.startsWith("key: ") && !SAVE_OF_THE_RESTORED_KEY.matches(it) && !it.startsWith("key: $prefix") }
                .map { "$name: $it" }
        }
        assertEquals(emptyList(), wrong, "a cache key that a run on main, or a run of a given commit, could save and another run could restore")
        for (name in KEEPERS) {
            val lines = workflows.getValue(name)
            assertTrue(lines.any { it.startsWith("key: ${prefixOf(lines)}") }, "$name keeps its caches under keys that start with main- in a run on main that names no commit")
        }
        assertEquals(
            GIVEN_REF_PREFIX,
            prefixOf(workflows.getValue("ios-uitest.yml")),
            "ios-uitest.yml's run by hand tests the commit it names, so in such a run its keys start with ref- and that name",
        )
    }

    @Test
    fun noWorkflowUsesRestoreKeys() {
        val wrong = workflows.flatMap { (name, lines) -> lines.filter { it.startsWith("restore-keys:") }.map { "$name: $it" } }
        assertEquals(emptyList(), wrong, "restore-keys restores a cache by the start of its key alone, which the main- rule does not guard")
    }

    @Test
    fun theSignedBuildKeepsNoCache() {
        val lines = workflows.getValue(SIGNED)
        assertTrue(lines.none { "uses: actions/cache" in it }, "$SIGNED builds what is signed and shipped: no cache step")
        assertTrue(lines.none { it.startsWith("key: ") }, "$SIGNED builds what is signed and shipped: no cache key")
    }

    @Test
    fun noStepKeepsACacheOfItsOwnAccord() {
        val wrong = mutableListOf<String>()
        for ((name, lines) in workflows) {
            lines.forEachIndexed { i, line ->
                // setup-java, setup-python and setup-go keep a cache when given this input
                if (line.startsWith("cache:")) wrong += "$name: $line"
                // setup-gradle keeps Gradle's own folder in a cache unless told otherwise
                if ("gradle/actions/setup-gradle" in line) wrong += "$name: $line"
                // CodeQL keeps the build's dependencies in a cache only when this input or variable asks it to
                if (line.startsWith("dependency-caching:") || "CODEQL_ACTION_DEPENDENCY_CACHING" in line) wrong += "$name: $line"
                // setup-node keeps the package manager's cache unless its step says it must not
                if ("uses: actions/setup-node" in line) {
                    val rest = lines.drop(i + 1).takeWhile { !it.startsWith("- ") }
                    if ("package-manager-cache: false" !in rest) wrong += "$name: $line, with no package-manager-cache: false"
                }
            }
        }
        assertEquals(emptyList(), wrong, "a step that keeps a cache by itself, under no key this test reads")
    }

    private companion object {
        const val WORKFLOWS = ".github/workflows"

        /** The workflow whose build is signed and shipped. */
        const val SIGNED = "ios-unsigned.yml"

        /** The workflows that keep caches, each under keys that start with main- in a run on main that names no commit. */
        val KEEPERS = listOf("ios-core.yml", "ios-uitest.yml")

        /** The start of the keys of a workflow with no such run by hand: "main-" in a run on main, nothing in a run anywhere else. */
        const val MAIN_PREFIX = "\${{ github.ref == 'refs/heads/main' && 'main-' || '' }}"

        /** The checkout line of a run by hand that tests the commit named in its ref input. */
        const val GIVEN_REF_CHECKOUT = "ref: \${{ inputs.ref }}"

        /**
         * The start of the keys of a workflow whose run by hand can test a commit it names: in such a run, "ref-", the name
         * it was given and a dash, wherever it runs; in any other run, as [MAIN_PREFIX].
         */
        const val GIVEN_REF_PREFIX = "\${{ inputs.ref && format('ref-{0}-', inputs.ref) || github.ref == 'refs/heads/main' && 'main-' || '' }}"

        /** A save step that keeps the key its restore step made, so the key was checked where it was made. */
        val SAVE_OF_THE_RESTORED_KEY = Regex("""key: \$\{\{ steps\.[A-Za-z0-9_-]+\.outputs\.cache-primary-key }}""")
    }
}
