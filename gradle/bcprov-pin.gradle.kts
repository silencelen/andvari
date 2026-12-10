// The Bouncy Castle pin: every JVM and Android build of a module fails unless each bcprov jar on its runtime class
// paths, the test runtime class paths included, is the one jar whose SHA-256 is below (bcprov-jdk18on 1.87, the
// ML-KEM-768 engine of core's JVM and Android targets). A different version, a rebuilt or substituted jar, or a second
// bcprov artifact pulled in by another library (a test library such as Robolectric brings an older bcprov of its own)
// all fail the same way, unless dependency resolution lifts it to the pinned jar. Applied to every module from the root
// build; core must carry the jar.
//
// What the pin is and is not: a SHA-256 of the jar, fixed when the pin was set. It is not a signature check: Bouncy
// Castle's signature over that jar was checked once, by hand, when the pin was set, and the build does not check it
// again. It sees only module jars of Bouncy Castle's group whose name starts with bcprov; a shaded or repackaged copy
// of Bouncy Castle inside another jar, or a jar added as a file dependency, is not seen by it.
//
// Which class paths: those every module of a plugin kind is expected to have, by their names in this build (Kotlin
// multiplatform, Android application or library, Kotlin JVM). A module of that kind that lacks one of them fails the
// check, so a renamed class path cannot be skipped without a word. The instrumented-test class path of Android
// (debugAndroidTestRuntimeClasspath) is left out because it does not resolve offline on the build machine; those
// tests run on a device. This is a known gap: the jar that path would carry is not checked here.
//
// The check runs before every Kotlin compile task and every test task of the module, so no build, test run or
// release package is made on another jar.

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.security.MessageDigest

val bcprovPinnedSha256 = "12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa"

// Plugin id to the runtime class paths a module with that plugin must have.
val bcprovPinnedClasspathsByPlugin = linkedMapOf(
    "org.jetbrains.kotlin.multiplatform" to listOf("jvmRuntimeClasspath", "jvmTestRuntimeClasspath"),
    "com.android.application" to listOf(
        "debugRuntimeClasspath", "releaseRuntimeClasspath", "debugUnitTestRuntimeClasspath", "releaseUnitTestRuntimeClasspath",
    ),
    "com.android.library" to listOf(
        "debugRuntimeClasspath", "releaseRuntimeClasspath", "debugUnitTestRuntimeClasspath", "releaseUnitTestRuntimeClasspath",
    ),
    "org.jetbrains.kotlin.jvm" to listOf("runtimeClasspath", "testRuntimeClasspath"),
)

val checkBcprovPin = tasks.register("checkBcprovPin") {
    group = "verification"
    description = "Fails unless every bcprov jar on this module's runtime and test runtime class paths has the pinned SHA-256."
    doLast {
        val names = bcprovPinnedClasspathsByPlugin.filterKeys { project.pluginManager.hasPlugin(it) }.values.flatten().distinct()
        var checked = 0
        for (name in names) {
            val classpath = project.configurations.findByName(name)
                ?: throw GradleException("Bouncy Castle pin: ${project.path} has no class path named $name, which its plugins should make")
            if (!classpath.isCanBeResolved) {
                throw GradleException("Bouncy Castle pin: ${project.path}'s class path $name cannot be resolved, so it cannot be checked")
            }
            val jars = classpath.incoming.artifactView {
                componentFilter { id -> id is ModuleComponentIdentifier && id.group == "org.bouncycastle" && id.module.startsWith("bcprov") }
            }.files.files
            for (jar in jars) {
                val sha = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
                if (sha != bcprovPinnedSha256) {
                    throw GradleException(
                        "Bouncy Castle pin: ${jar.name} on ${project.path}'s $name has SHA-256 $sha, not the pinned $bcprovPinnedSha256",
                    )
                }
                checked++
            }
        }
        if (project.path == ":core" && checked == 0) {
            throw GradleException("Bouncy Castle pin: core's runtime class paths carry no bcprov jar")
        }
        logger.lifecycle("${project.path}: Bouncy Castle pin held for $checked jar(s) on ${names.joinToString(", ").ifEmpty { "no class path" }}")
    }
}

tasks.matching { it.name != "checkBcprovPin" && (it is Test || (it.name.startsWith("compile") && it.name.contains("Kotlin"))) }
    .configureEach { dependsOn(checkBcprovPin) }
