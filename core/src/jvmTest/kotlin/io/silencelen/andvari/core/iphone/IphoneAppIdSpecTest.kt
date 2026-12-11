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
    private val projectLines: List<String> = File(root, "app-ios/project.yml").readText().lines()

    private val spec = Json.parseToJsonElement(specText).jsonObject

    private val iosId: String = spec.getValue("ios").jsonObject.getValue("bundleId").jsonPrimitive.content
    private val androidId: String = spec.getValue("android").jsonObject.getValue("applicationId").jsonPrimitive.content

    private val identifierLine = Regex("""^\s*PRODUCT_BUNDLE_IDENTIFIER\s*:\s*(\S+)\s*$""")

    /** Every identifier the project sets, with the name of the two-space target key it stands under. */
    private val identifiers: List<Pair<String, String>> = run {
        val found = mutableListOf<Pair<String, String>>()
        var key = ""
        for (line in projectLines) {
            Regex("""^  (\w+):\s*$""").find(line)?.let { key = it.groupValues[1] }
            identifierLine.find(line)?.let { found += key to it.groupValues[1] }
        }
        found
    }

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
        // The app, its two extensions, the UI tests and the unit tests hosted in the app.
        assertEquals(5, identifiers.size, "found $identifiers")
        for ((target, id) in identifiers) {
            assertTrue(id == iosId || id.startsWith("$iosId."), "$target is built under $id, not under $iosId")
        }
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
