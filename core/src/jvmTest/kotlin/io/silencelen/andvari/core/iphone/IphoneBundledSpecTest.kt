package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.client.pin.PublicInstanceSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app reads the public instance's spec (`spec/public-instance.json`) from the root of its bundle when it
 * starts, and takes its join base from it: without that file the join base is empty and no invite link is the app's.
 * Android and the desktop read the same file at build time. `app-ios/scripts/prepare.sh` copies it into the app's
 * folder before the Xcode project is made; the copy is ignored by git, so the spec stays one file. Swift and the Xcode
 * project cannot be built here, so this holds the script, the project file, the unsigned build's bundle check and the
 * spec's values against each other.
 */
class IphoneBundledSpecTest {
    /** The repository's root: the nearest folder above the working folder that holds both the spec and the iPhone app. */
    private val bundledSpecRoot: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "spec/public-instance.json").isFile && File(dir, "app-ios/project.yml").isFile) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no spec/public-instance.json with app-ios/project.yml above ${File("").absolutePath}")
    }

    private val bundledSpecFile: File get() = File(bundledSpecRoot, "spec/public-instance.json")
    private val bundledSpecAppFolder: File get() = File(bundledSpecRoot, "app-ios")

    private val bundledSpecJson: JsonObject by lazy { Json.parseToJsonElement(bundledSpecFile.readText()).jsonObject }

    private fun bundledSpecString(o: JsonObject?, key: String): String? =
        (o?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A YAML line with its comment taken out (a `#` at the start or after a space), trailing spaces dropped. */
    private fun bundledSpecUncommented(line: String): String {
        val hash = Regex("""(^|\s)#""").find(line) ?: return line.trimEnd()
        return line.substring(0, hash.range.first).trimEnd()
    }

    /** The blocks of `targets:` in `project.yml`, by the target's name at two spaces of indent, comments taken out. */
    private val bundledSpecTargetBlocks: Map<String, List<String>> by lazy {
        val lines = File(bundledSpecAppFolder, "project.yml").readLines().map { bundledSpecUncommented(it) }
        val start = lines.indexOf("targets:")
        assertTrue(start >= 0, "project.yml has a targets: key")
        val blocks = LinkedHashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        val head = Regex("""^ {2}([A-Za-z][A-Za-z0-9_-]*):$""")
        for (line in lines.drop(start + 1)) {
            if (line.isBlank()) continue
            if (!line.startsWith(" ")) break
            val name = head.matchEntire(line)?.groupValues?.get(1)
            if (name != null) {
                current = mutableListOf()
                blocks[name] = current
            } else {
                current?.add(line)
            }
        }
        blocks
    }

    private fun bundledSpecIndent(line: String): Int = line.length - line.trimStart().length

    /** The source paths a target's block names, as `- path: <p>` entries or as `sources: [<p>, ...]`. */
    private fun bundledSpecSourcePaths(block: List<String>): List<String> {
        val entries = block.mapNotNull { Regex("""^-\s+path:\s*(\S+)$""").matchEntire(it.trim())?.groupValues?.get(1) }
        val inline = block.mapNotNull { Regex("""^sources:\s*\[([^\]]*)]$""").matchEntire(it.trim())?.groupValues?.get(1) }
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return entries + inline
    }

    /**
     * Where `app-ios/scripts/prepare.sh` copies the spec file, read from the folder it runs in (the repository's root,
     * which it enters before its first step): the one `cp` line whose source is `spec/public-instance.json`.
     */
    private val bundledSpecCopy: File by lazy {
        val lines = File(bundledSpecAppFolder, "scripts/prepare.sh").readLines().map { bundledSpecUncommented(it).trim() }
        val enter = lines.indexOf("cd \"\$REPO\"")
        assertTrue(enter >= 0, "prepare.sh runs in the repository's root")
        val copy = Regex("""^cp\s+(\S+)\s+(\S+)$""")
        val found = lines.withIndex().mapNotNull { (i, line) ->
            val m = copy.matchEntire(line) ?: return@mapNotNull null
            val from = File(bundledSpecRoot, m.groupValues[1]).canonicalFile
            if (from != bundledSpecFile.canonicalFile) return@mapNotNull null
            assertTrue(i > enter, "the copy is made after prepare.sh enters the repository's root")
            File(bundledSpecRoot, m.groupValues[2]).canonicalFile
        }
        assertEquals(1, found.size, "prepare.sh copies spec/public-instance.json once")
        found.single()
    }

    @Test
    fun theAndvariTargetTakesTheBundledSpecAsAResourceAtTheRoot() {
        val dest = bundledSpecCopy
        assertEquals("public-instance.json", dest.name, "the copy keeps the name the app reads")
        val block = bundledSpecTargetBlocks["Andvari"] ?: fail("project.yml has no target Andvari")
        val folders = bundledSpecSourcePaths(block).map { File(bundledSpecAppFolder, it).canonicalFile }
        assertTrue(
            dest.parentFile in folders,
            "the copy lies at the top of a folder the target Andvari takes, so it lands at the bundle's root",
        )
        assertFalse(block.any { "public-instance.json" in it }, "the target Andvari excludes no such file")
        assertFalse(block.any { it.trim().startsWith("buildPhase:") }, "the target's folder keeps its default phases")
    }

    @Test
    fun noOtherTargetNamesTheBundledSpec() {
        val dest = bundledSpecCopy
        val others = bundledSpecTargetBlocks.filterKeys { it != "Andvari" }
        assertTrue(others.isNotEmpty(), "project.yml has targets besides Andvari")
        for ((name, block) in others) {
            assertFalse(block.any { "public-instance.json" in it }, "the target $name names the spec file")
            for (path in bundledSpecSourcePaths(block)) {
                val folder = File(bundledSpecAppFolder, path).canonicalFile
                assertFalse(
                    dest == folder || dest.startsWith(folder),
                    "the target $name takes $path, which holds the copy",
                )
            }
        }
    }

    @Test
    fun noCopyOfTheBundledSpecIsKeptUnderTheApp() {
        val dest = bundledSpecCopy
        val copies = bundledSpecAppFolder.walkTopDown()
            .maxDepth(32)
            .take(500_000)
            .filter { it.name == "public-instance.json" }
            .map { it.canonicalFile }
            .toList()
        assertTrue(copies.all { it == dest }, "the only such file under app-ios is the copy prepare.sh makes: $copies")
        val ignored = File(bundledSpecAppFolder, ".gitignore").readLines().map { it.trim() }
        val relative = dest.relativeTo(bundledSpecAppFolder.canonicalFile).invariantSeparatorsPath
        assertTrue(relative in ignored, "app-ios/.gitignore keeps the copy out of the repository")
    }

    @Test
    fun theUnsignedBuildComparesTheBundledSpecWithTheRepositorysFile() {
        val lines = File(bundledSpecRoot, ".github/workflows/ios-unsigned.yml").readLines()
        val start = lines.indexOfFirst { it.trim() == "- name: Check the bundle" }
        assertTrue(start >= 0, "the workflow has a step Check the bundle")
        val dash = bundledSpecIndent(lines[start])
        val step = lines.drop(start + 1).takeWhile { it.isBlank() || bundledSpecIndent(it) > dash }
        val code = step.map { it.trim() }.filter { !it.startsWith("#") }
        assertTrue(
            code.any { "cmp -s" in it && "\$APP/public-instance.json" in it && "spec/public-instance.json" in it },
            "the step compares the built app's public-instance.json with spec/public-instance.json",
        )
    }

    /**
     * The UI-test build keeps what the prepare script made and, when nothing the script reads has changed, takes it
     * back without running the script: each list of kept paths that names the script's Safari files names its copy
     * of the bundled spec too, or such a build would carry no spec.
     */
    @Test
    fun theUiTestBuildKeepsTheBundledSpecWithWhatThePrepareScriptMade() {
        val lines = File(bundledSpecRoot, ".github/workflows/ios-uitest.yml").readLines().map { it.trim() }
        val lists = lines.indices.filter { lines[it] == "path: |" }
            .map { at -> lines.drop(at + 1).takeWhile { it.isNotBlank() && ":" !in it } }
        val made = lists.filter { "app-ios/AndvariSafari/web" in it }
        assertEquals(2, made.size, "the lists that take back and keep what the prepare script made")
        for (list in made) {
            assertTrue("app-ios/Andvari/public-instance.json" in list, "the copy of the spec is kept beside the Safari files: $list")
        }
        assertEquals(made[0], made[1], "what is kept is what is taken back")
    }

    @Test
    fun theBundledSpecGivesTheJoinBaseThatMakesAnInviteTheAppsLink() {
        val spec = assertNotNull(PublicInstanceSpec.parse(bundledSpecFile.readText()), "the spec file parses")
        val joinBase = assertNotNull(spec.joinBase, "the spec has a join base")
        val invite = assertNotNull(
            bundledSpecString(bundledSpecJson["linkPaths"] as? JsonObject, "invite"),
            "the spec has an invite path",
        )
        val address = joinBase.removeSuffix("/") + invite + "#abcDEFxyz"
        assertTrue(AppLinkRule.isAppLink(address, joinBase), "an invite made of the spec's join base is the app's link")
        assertFalse(AppLinkRule.isAppLink(address, ""), "with no join base no invite is the app's link")
    }

    @Test
    fun theCutoverSpecBakesThePublicInstance() {
        val spec = assertNotNull(PublicInstanceSpec.parse(bundledSpecFile.readText()), "the spec file parses")
        assertEquals(emptyList(), spec.placeholders, "no value of the spec is a placeholder")
        val baked = assertNotNull(spec.baked, "the spec bakes the public instance")
        assertEquals("https://vault.andvaripass.com", baked.origin)
        assertEquals("public", baked.kind)
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").matches(baked.instanceId), "the instance id is a lower-case uuid")
        assertTrue(Regex("^[0-9a-f]{64}$").matches(baked.card0Hash), "the hash of card 0 is 64 lower-case hex characters")
    }

    @Test
    fun theBundledSpecsJoinHostIsTheAppsAssociatedDomain() {
        val joinBase = assertNotNull(bundledSpecString(bundledSpecJson, "joinBase"), "the spec has a join base")
        assertTrue(joinBase.startsWith("https://"), "the join base is https")
        val host = joinBase.removePrefix("https://").removeSuffix("/")
        val entitlements = File(bundledSpecAppFolder, "Andvari/Andvari.entitlements").readText()
        val domains = Regex("""<string>\s*applinks:([^<\s]+)\s*</string>""").findAll(entitlements)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(listOf(host), domains, "the app's associated domain is the join base's host")
        val ios = (bundledSpecJson["appLinks"] as? JsonObject)?.get("ios") as? JsonObject
        assertEquals("applinks:$host", bundledSpecString(ios, "associatedDomain"), "the spec names the same domain")
    }
}
