package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * scripts/build.sh makes the APK people install. It never builds with the passkeys testing property, whether that comes
 * as an argument or through the environment, and it says why before any build starts; with no such property it goes on
 * to the build as before. Each case runs a copy of the script in a folder of its own, with no Gradle beside it and a
 * stand-in `flock` first on the PATH that only records that a build would have started.
 */
class BuildScriptRefusesPasskeysTestingTest {
    private val script: File = listOf(File("../scripts/build.sh"), File("scripts/build.sh")).first { it.isFile }

    private class Ran(val code: Int, val err: String, val buildStarted: Boolean)

    private fun run(args: List<String>, env: Map<String, String> = emptyMap()): Ran {
        val base = File("build/tmp/build-script-cases").apply { mkdirs() }
        val dir = Files.createTempDirectory(base.toPath(), "case").toFile()
        File(dir, "scripts").mkdirs()
        val copy = script.copyTo(File(dir, "scripts/build.sh"))
        val bin = File(dir, "bin").apply { mkdirs() }
        val marker = File(dir, "build-started")
        File(bin, "flock").apply {
            writeText("#!/bin/sh\n: > '${marker.absolutePath}'\nexit 3\n")
            setExecutable(true)
        }
        val err = File(dir, "err.txt")
        val builder = ProcessBuilder(listOf("bash", copy.absolutePath) + args)
            .directory(dir).redirectOutput(File(dir, "out.txt")).redirectError(err)
        builder.environment().apply {
            clear()
            put("PATH", "${bin.absolutePath}:/usr/bin:/bin")
            put("HOME", dir.absolutePath)
            putAll(env)
        }
        val process = builder.start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("the script did not end within a minute")
        }
        return Ran(process.exitValue(), err.readText(), marker.exists())
    }

    private fun assertRefused(ran: Ran, how: String) {
        assertFalse(ran.buildStarted, "$how: no build starts")
        assertNotEquals(0, ran.code, "$how: the script fails")
        assertTrue("andvari.passkeysForTesting" in ran.err && "refus" in ran.err, "$how: it says why: ${ran.err}")
    }

    @Test
    fun withoutTheProperty_theBuildStartsAsBefore() {
        for (variant in listOf("release", "debug")) {
            val ran = run(listOf(variant))
            assertTrue(ran.buildStarted, "$variant: the build starts: ${ran.err}")
            assertFalse("andvari.passkeysForTesting" in ran.err, variant)
        }
    }

    @Test
    fun thePropertyAsAnArgument_isRefused() {
        for (variant in listOf("release", "debug")) {
            assertRefused(run(listOf(variant, "-Pandvari.passkeysForTesting=true")), "$variant with -P")
        }
    }

    @Test
    fun thePropertyThroughTheEnvironment_isRefused() {
        val ways = mapOf(
            "ANDVARI_PASSKEYS_FOR_TESTING" to "1",
            "ORG_GRADLE_PROJECT_andvari.passkeysForTesting" to "true",
            "GRADLE_OPTS" to "-Dorg.gradle.project.andvari.passkeysForTesting=true",
        )
        for ((name, value) in ways) assertRefused(run(listOf("release"), mapOf(name to value)), name)
    }
}
