package io.silencelen.andvari.desktop.release

import java.io.File
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The release-only runtime check (release-jdk-check/CheckReleaseRuntime.java): the JVM that packages the app must be
 * the pinned vendor at the pinned runtime version, or the packaging stops with one plain line. Each case runs the
 * check with this test's own JVM against a pin file written for the case, so "matches" and "does not match" are both
 * driven by a real JVM's own properties.
 */
class ReleaseRuntimeCheckTest {
    private fun located(relative: String): File =
        listOf(File(relative), File("app-desktop/$relative")).firstOrNull { it.exists() }
            ?: error("could not locate $relative from ${File(".").absolutePath}")

    private val checkSource: File get() = located("release-jdk-check/CheckReleaseRuntime.java")
    private val thisVendor: String = System.getProperty("java.vendor")
    private val thisVersion: String = System.getProperty("java.runtime.version")

    private class Outcome(val exit: Int, val err: List<String>)

    /**
     * A runtime image folder as jlink leaves it, reduced to what the check reads: its `release` file with [lines], or
     * no `release` file at all when [lines] is null.
     */
    private fun fakeImage(lines: List<String>?): File {
        val image = File(Files.createTempDirectory("release-jdk-image").toFile(), "runtime")
        assertTrue(image.mkdirs(), "could not make $image")
        if (lines != null) File(image, "release").writeText(lines.joinToString("\n", postfix = "\n"))
        return image
    }

    private fun runCheck(vendor: String, version: String, image: File? = null): Outcome {
        // The pin of each case goes into the run's own temporary folder (the test task's java.io.tmpdir).
        val dir = Files.createTempDirectory("release-jdk-check").toFile()
        val pin = File(dir, "release-jdk.properties")
        val p = Properties()
        p.setProperty("vendor", vendor)
        p.setProperty("runtimeVersion", version)
        p.setProperty("sha256.windows-x64", "0".repeat(64))
        p.setProperty("sha256.linux-x64", "0".repeat(64))
        pin.outputStream().use { p.store(it, null) }
        val java = File(File(System.getProperty("java.home"), "bin"), "java").path
        val args = listOfNotNull(java, checkSource.absolutePath, pin.absolutePath, image?.absolutePath)
        val proc = ProcessBuilder(args)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue(proc.waitFor(120, TimeUnit.SECONDS), "the check did not end within two minutes")
        return Outcome(proc.exitValue(), err.lines().filter { it.isNotBlank() })
    }

    @Test
    fun aJvmThatMatchesThePinPasses() {
        val o = runCheck(thisVendor, thisVersion)
        assertEquals(0, o.exit, "a JVM that is the pinned vendor at the pinned version must pass: ${o.err}")
    }

    @Test
    fun anotherRuntimeVersionStopsThePackagingWithOneLine() {
        val o = runCheck(thisVendor, "$thisVersion-other")
        assertNotEquals(0, o.exit)
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
        assertTrue(o.err[0].contains("$thisVersion-other") && o.err[0].contains(thisVersion), o.err[0])
    }

    @Test
    fun anotherVendorStopsThePackagingWithOneLine() {
        val o = runCheck("Not $thisVendor", thisVersion)
        assertNotEquals(0, o.exit)
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
        assertTrue(o.err[0].contains("Not $thisVendor"), o.err[0])
    }

    @Test
    fun aPinStillMarkedAsNotSetStopsThePackaging() {
        val o = runCheck(thisVendor, "PLACEHOLDER: not set")
        assertNotEquals(0, o.exit)
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
    }

    @Test
    fun theCommittedPinNamesTheVendorAndEveryValueTheReleaseNeeds() {
        val p = Properties()
        located("release-jdk.properties").inputStream().use { p.load(it) }
        assertEquals("Eclipse Adoptium", p.getProperty("vendor"))
        for (key in listOf("runtimeVersion", "sha256.windows-x64", "sha256.linux-x64")) {
            val v = p.getProperty(key)
            assertTrue(!v.isNullOrBlank(), "the pin has no $key")
            assertTrue(v.startsWith("PLACEHOLDER:") || (if (key == "runtimeVersion") v.matches(pinnedVersionShape) else v.matches(Regex("[0-9a-f]{64}"))), "$key = $v")
        }
    }

    /** A Temurin 17 runtime version: three or four numbers, then the build number. */
    private val pinnedVersionShape = Regex("17\\.0\\.[0-9]+(\\.[0-9]+)?\\+[0-9]+")

    @Test
    fun thePinnedVersionShapeTakesThreeAndFourPartTemurinVersions() {
        for (v in listOf("17.0.20+8", "17.0.4.1+1", "17.0.21.1+2")) assertTrue(v.matches(pinnedVersionShape), v)
        for (v in listOf("17.0.20", "21.0.1+12", "17.0.20+8-LTS", "17.0.4.1.2+1")) assertTrue(!v.matches(pinnedVersionShape), v)
    }

    // The runtime image checks: what jpackage bundles is the image createRuntimeImage made, so the image's own
    // release file must name the pinned version, whatever JDK runs the packaging now. jlink writes JAVA_VERSION
    // there from java.base itself; any other field of the file is only copied from the JDK and is not read.

    @Test
    fun aRuntimeImageLeftFromAnotherJdkStopsThePackagingWithOneLine() {
        val image = fakeImage(
            listOf("IMPLEMENTOR=\"Ubuntu\"", "JAVA_RUNTIME_VERSION=\"17.0.21.1+2-1-24.04.1-Ubuntu\"", "JAVA_VERSION=\"17.0.21.1\""),
        )
        val o = runCheck("Eclipse Adoptium", "17.0.20+8", image)
        assertNotEquals(0, o.exit)
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
        assertTrue(o.err[0].contains("17.0.21.1") && o.err[0].contains("17.0.20"), o.err[0])
    }

    @Test
    fun aStaleRuntimeImageOfAnotherPatchIsRefusedWhateverItsCopiedFieldsSay() {
        // The second image carries copied fields that claim the pinned runtime; its java.base is another patch.
        for (lines in listOf(
            listOf("JAVA_VERSION=\"17.0.19\"", "MODULES=\"java.base\""),
            listOf("IMPLEMENTOR=\"Eclipse Adoptium\"", "JAVA_RUNTIME_VERSION=\"17.0.20+8\"", "JAVA_VERSION=\"17.0.19\""),
        )) {
            val image = fakeImage(lines)
            val o = runCheck("Eclipse Adoptium", "17.0.20+8", image)
            assertNotEquals(0, o.exit, "release lines $lines")
            assertEquals(1, o.err.size, "one plain line, got ${o.err}")
            assertTrue(o.err[0].contains(image.path) && o.err[0].contains("17.0.19") && o.err[0].contains("17.0.20"), o.err[0])
        }
    }

    @Test
    fun aRuntimeImageAsJlinkWritesItForThePinnedVersionPasses() {
        val image = fakeImage(listOf("JAVA_VERSION=\"17.0.20\"", "MODULES=\"java.base java.desktop\""))
        val o = runCheck("Eclipse Adoptium", "17.0.20+8", image)
        assertEquals(0, o.exit, "an image of the pinned version must pass: ${o.err}")
    }

    @Test
    fun aRuntimeImageThatDoesNotNameItsJavaVersionIsRefused() {
        // Copied fields alone, an empty version, and no release file at all.
        for (lines in listOf(
            listOf("IMPLEMENTOR=\"Eclipse Adoptium\"", "JAVA_RUNTIME_VERSION=\"17.0.20+8\"", "MODULES=\"java.base\""),
            listOf("JAVA_VERSION=\"\"", "MODULES=\"java.base\""),
            null,
        )) {
            val image = fakeImage(lines)
            val o = runCheck("Eclipse Adoptium", "17.0.20+8", image)
            assertNotEquals(0, o.exit, "release lines $lines")
            assertEquals(1, o.err.size, "one plain line, got ${o.err}")
            assertTrue(o.err[0].contains(image.path) && o.err[0].contains("17.0.20"), o.err[0])
        }
    }

    @Test
    fun aFourPartRuntimeVersionIsComparedWhole() {
        // 17.0.21.1+2 is the pinned release (its release file says JAVA_VERSION="17.0.21.1"); 17.0.4.1+1 an older four-part one.
        for ((pin, image, others) in listOf(
            Triple("17.0.4.1+1", "17.0.4.1", listOf("17.0.4", "17.0.4.2", "17.0.4.1.1")),
            Triple("17.0.21.1+2", "17.0.21.1", listOf("17.0.21", "17.0.20", "17.0.21.2", "17.0.21.1.1")),
        )) {
            val pinned = fakeImage(listOf("JAVA_VERSION=\"$image\"", "MODULES=\"java.base\""))
            val ok = runCheck("Eclipse Adoptium", pin, pinned)
            assertEquals(0, ok.exit, "an image of the pinned four-part version $pin must pass: ${ok.err}")
            for (other in others) {
                val o = runCheck("Eclipse Adoptium", pin, fakeImage(listOf("JAVA_VERSION=\"$other\"")))
                assertNotEquals(0, o.exit, "pin $pin, image version $other")
                assertEquals(1, o.err.size, "one plain line, got ${o.err}")
            }
        }
    }

    @Test
    fun anImageCheckAgainstAPinStillMarkedAsNotSetStopsThePackaging() {
        val image = fakeImage(listOf("IMPLEMENTOR=\"Eclipse Adoptium\"", "JAVA_RUNTIME_VERSION=\"17.0.20+8\""))
        val o = runCheck("Eclipse Adoptium", "PLACEHOLDER: not set", image)
        assertNotEquals(0, o.exit)
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
        assertTrue(o.err[0].contains("runtimeVersion"), o.err[0])
    }

    @Test
    fun theRuntimeImageIsRemadeForAnotherJdkAndCheckedBeforeEveryPackage() {
        val build = located("build.gradle.kts").readText()
        for (input in listOf("packagingJdkHome", "runtimePinVendor", "runtimePinVersion")) {
            assertTrue(
                Regex("""withType<AbstractJvmToolOperationTask>\(\)\.configureEach \{[^}]*inputs\.property\("$input"""").containsMatchIn(build),
                "every jlink and jpackage task must take $input as an input",
            )
        }
        assertTrue(
            !build.contains("freeArgs") && !build.contains("--release-info"),
            "nothing in the build may hand jlink an argument of its own: a raw folder path with a space breaks it",
        )
        assertTrue(
            Regex("""tasks\.matching \{ it\.name\.startsWith\("package"\) \|\| it\.name\.contains\("Distributable"\) \}\.configureEach \{ dependsOn\(checkBundledRuntime\) \}""")
                .containsMatchIn(build),
            "every package and distributable task must depend on checkBundledRuntime",
        )
    }

    @Test
    fun theRefusalsOfThePackagingJdkNameTheVariableTheBuildScriptsRead() {
        val o = runCheck(thisVendor, "$thisVersion-other")
        assertEquals(1, o.err.size, "one plain line, got ${o.err}")
        assertTrue(o.err[0].contains("ANDVARI_RELEASE_JDK"), o.err[0])
        val build = located("build.gradle.kts").readText()
        val noneFound = build.lines().single { it.contains("Gradle found none") }
        assertTrue(noneFound.contains("ANDVARI_RELEASE_JDK"), noneFound)
    }

    @Test
    fun onlyThePackagingTasksRunTheCheck() {
        val build = located("build.gradle.kts").readText()
        assertTrue(
            Regex("""tasks\.matching \{ it\.name\.startsWith\("package"\) \|\| it\.name\.contains\("Distributable"\) \}\.configureEach \{ dependsOn\(checkReleaseRuntime\) \}""")
                .containsMatchIn(build),
            "every package and distributable task must depend on checkReleaseRuntime",
        )
        assertTrue(!Regex("""withType<Test>\(\)[^\n]*checkReleaseRuntime""").containsMatchIn(build), "a test run must not depend on the check")
    }
}
