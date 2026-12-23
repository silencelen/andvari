package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The id the iPhone app is built under, as the spec file records it, against the project definition that builds the
 * app. The spec file is the one in-repo source of the store-build constants; this keeps the iPhone's id in it the one
 * the project really uses, and the same as the Android app's.
 */
class IphoneAppIdSpecTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "spec/public-instance.json").isFile && File(dir, "app-ios/project.yml").isFile) return@run dir
            dir = dir.parentFile
        }
        fail("no spec/public-instance.json above ${File("").absolutePath}")
    }

    private val specText: String = File(root, "spec/public-instance.json").readText()
    private val projectText: String = File(root, "app-ios/project.yml").readText()
    private val projectLines: List<String> = projectText.lines()

    private val spec = Json.parseToJsonElement(specText).jsonObject

    private val iosId: String = spec.getValue("ios").jsonObject.getValue("bundleId").jsonPrimitive.content
    private val androidId: String = spec.getValue("android").jsonObject.getValue("applicationId").jsonPrimitive.content

    private val identifierLine = Regex("""^\s*PRODUCT_BUNDLE_IDENTIFIER\s*:\s*(\S+)\s*$""")

    /** Every identifier [lines] set, with the name of the two-space target key it stands under. */
    private fun identifiersIn(lines: List<String>): List<Pair<String, String>> {
        val found = mutableListOf<Pair<String, String>>()
        var key = ""
        for (line in lines) {
            Regex("""^  (\w+):\s*$""").find(line)?.let { key = it.groupValues[1] }
            identifierLine.find(line)?.let { found += key to it.groupValues[1] }
        }
        return found
    }

    /** Every identifier the project sets, with the name of the two-space target key it stands under. */
    private val identifiers: List<Pair<String, String>> = identifiersIn(projectLines)

    /** The app the UI tests fill from: the one target with an identifier that no shipped build holds. */
    private val testHostTarget = "AndvariUITestHost"
    private val testHostId: String get() = "$iosId.uitesthost"

    @Test
    fun specIdIsTheIdOfTheAppTarget() {
        val app = identifiers.filter { it.first == "Andvari" }.map { it.second }
        assertEquals(listOf(iosId), app)
    }

    @Test
    fun specIdIsTheAndroidId() {
        assertEquals(androidId, iosId)
    }

    @Test
    fun everyIdentifierIsTheIdOrUnderIt() {
        // The app, its two extensions, the UI tests, the unit tests hosted in the app, and the app the UI tests fill
        // from (AndvariUITestHost), which no shipped build holds: theTestHostStaysOutOfTheShippedSchemeAndArchive.
        assertEquals(6, identifiers.size, "found $identifiers")
        for ((target, id) in identifiers) {
            assertTrue(id == iosId || id.startsWith("$iosId."), "$target is built under $id, not under $iosId")
        }
    }

    /**
     * What keeps the test host's identifier out of every shipped build, read from the project file [text]: that
     * identifier stands under the test host's own target only, and neither the Andvari scheme (the one that is
     * archived) nor any target it builds, nor any of their dependencies at any depth, is the test host.
     */
    private fun testHostProblems(text: String): List<String> {
        val problems = ArrayList<String>()
        val hostIds = identifiersIn(text.lines()).filter { it.second == testHostId }
        if (hostIds != listOf(testHostTarget to testHostId)) {
            problems += "$testHostId must stand once, under $testHostTarget only; found $hostIds"
        }
        val doc = try {
            IphoneProjectYml.parse(text)
        } catch (e: IphoneProjectYml.NotUnderstood) {
            return problems + "project.yml is not understood: ${e.message}"
        }
        val targets = doc["targets"] as? IphoneProjectYml.Mapping ?: return problems + "project.yml has no targets"
        if (testHostTarget !in targets.entries) problems += "project.yml has no $testHostTarget target"
        val scheme = ((((doc["schemes"] as? IphoneProjectYml.Mapping)?.get("Andvari") as? IphoneProjectYml.Mapping)
            ?.get("build") as? IphoneProjectYml.Mapping)?.get("targets") as? IphoneProjectYml.Mapping)
            ?: return problems + "project.yml has no build targets for the Andvari scheme"
        val reached = LinkedHashSet<String>()
        val waiting = ArrayDeque(scheme.entries.keys)
        while (waiting.isNotEmpty()) {
            val name = waiting.removeFirst()
            if (!reached.add(name)) continue
            val dependencies = (targets[name] as? IphoneProjectYml.Mapping)?.get("dependencies") as? IphoneProjectYml.Sequence
            for (item in dependencies?.items.orEmpty()) {
                ((item as? IphoneProjectYml.Mapping)?.get("target") as? IphoneProjectYml.Scalar)?.let { waiting += it.text }
            }
        }
        if (testHostTarget in reached) problems += "the Andvari scheme builds $testHostTarget; it reaches $reached"
        return problems
    }

    @Test
    fun theTestHostStaysOutOfTheShippedSchemeAndArchive() {
        assertEquals(emptyList(), testHostProblems(projectText))
    }

    @Test
    fun aCopyWhoseAndvariSchemeBuildsTheTestHostFails() {
        val anchor = "schemes:\n  Andvari:\n    build:\n      targets:\n        Andvari: all\n"
        val planted = projectText.replaceFirst(anchor, anchor + "        $testHostTarget: all\n")
        assertTrue(planted != projectText, "no Andvari scheme build targets to plant into")
        val found = testHostProblems(planted)
        assertTrue(found.any { it.startsWith("the Andvari scheme builds $testHostTarget") }, "found $found")
    }

    @Test
    fun aCopyWhoseAppDependsOnTheTestHostFails() {
        val anchor = "      - target: AndvariSafari\n"
        val planted = projectText.replaceFirst(anchor, "      - target: $testHostTarget\n$anchor")
        assertTrue(planted != projectText, "no dependency of the app to plant beside")
        val found = testHostProblems(planted)
        assertTrue(found.any { it.startsWith("the Andvari scheme builds $testHostTarget") }, "found $found")
    }

    @Test
    fun specHoldsNoOldNamespace() {
        assertFalse(specText.contains("com.silencelen"))
    }

    @Test
    fun projectSetsNoOldNamespaceForAnId() {
        val bad = projectLines.filter {
            (it.contains("PRODUCT_BUNDLE_IDENTIFIER") || it.contains("bundleIdPrefix")) && it.contains("com.silencelen")
        }
        assertTrue(bad.isEmpty(), "old namespace in $bad")
    }
}
