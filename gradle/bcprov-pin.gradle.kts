// The Bouncy Castle pin: every JVM and Android build of a module fails unless each bcprov jar on its runtime class
// paths is the one jar whose SHA-256 is below (bcprov-jdk18on 1.87, the ML-KEM-768 engine of core's JVM and Android
// targets). A different version, a rebuilt or substituted jar, or a second bcprov artifact pulled in by another library
// all fail the same way. Applied to every module from the root build; core must carry the jar.
//
// The check runs before every Kotlin compile task and every test task of the module, so no build, test run or
// release package is made on another jar.

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.security.MessageDigest

val bcprovPinnedSha256 = "12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa"
val bcprovPinnedClasspaths = listOf("runtimeClasspath", "jvmRuntimeClasspath", "debugRuntimeClasspath", "releaseRuntimeClasspath")

val checkBcprovPin = tasks.register("checkBcprovPin") {
    group = "verification"
    description = "Fails unless every bcprov jar on this module's runtime class paths has the pinned SHA-256."
    doLast {
        var checked = 0
        for (name in bcprovPinnedClasspaths) {
            val classpath = project.configurations.findByName(name) ?: continue
            if (!classpath.isCanBeResolved) continue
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
        logger.lifecycle("${project.path}: Bouncy Castle pin held for $checked jar(s)")
    }
}

tasks.matching { it.name != "checkBcprovPin" && (it is Test || (it.name.startsWith("compile") && it.name.contains("Kotlin"))) }
    .configureEach { dependsOn(checkBcprovPin) }
