import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJvmToolOperationTask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.client.java) // the JVM HTTP engine for AndvariApi
    // The QR codes of the new path (the kit document, a device link, a connect link): onboarding and trust design
    // §0.3 "byte mode at error-correction level M". The catalog's encoder, the one recovery-cli already uses.
    implementation(libs.zxing.core)
    // The kept session is wrapped by the operating system's key store for this account
    // (Windows data protection; the Linux desktop's secret service through libsecret), for that wrap and nothing
    // else. One JNA version in the whole project: the catalog's `jna`, the one
    // core's libsodium binding already runs on; `jna-platform` (DPAPI's Crypt32Util) takes the same version.
    // One more use of the same `jna`, no new dependency: Windows'
    // SetWindowDisplayAffinity, which hides the app's windows from screen capture (ScreenCapture.kt).
    implementation(libs.jna)
    implementation(libs.jna.platform)
    // §4.2 namespacing gate tests (originKey byte-parity pins, adoption one-shot, scoped purges).
    testImplementation(libs.kotlin.test)
    // The shared code's own test server (FakeInstance and the helpers beside it, compiled against core's JVM variant),
    // so the tests can walk the real engine against it: on the test class paths only, never in the distribution.
    testImplementation(project(path = ":core", configuration = "testServerJvmElements"))
}

// The zero-key tripwire on this module's tests: test machinery, in the test source set only.
kotlin.sourceSets.getByName("test") {
    kotlin.srcDir(rootProject.file("core/src/jvmTripwire/kotlin"))
    resources.srcDir(rootProject.file("core/src/jvmTripwire/resources"))
}
apply(from = rootProject.file("gradle/zero-key-tripwire.gradle.kts"))

// The approved wording file, for a run that has one: its path in the environment variable ANDVARI_APPROVED_WORDING_FILE
// reaches the tests as the system property andvari.approvedWordingFile, and ApprovedCopyTest then checks every string
// the desktop carries against it. Without the variable that check is left out.
tasks.withType<Test>().configureEach {
    System.getenv("ANDVARI_APPROVED_WORDING_FILE")?.takeIf { it.isNotBlank() }?.let { systemProperty("andvari.approvedWordingFile", it) }
}

// The store-build constants of the public instance (onboarding and trust design §0.3) come from
// spec/public-instance.json, the one in-repo source ("every app's build reads this file"), as a small generated Kotlin
// object. A value that starts with "PLACEHOLDER:" does not exist yet: the app then bakes no public instance (and so
// offers no "Create an account on andvari"), and no installer can be made (checkStoreConstants, below).
val publicInstanceSpec: File = rootProject.file("spec/public-instance.json")
val generatedConstantsDir: File = layout.buildDirectory.dir("generated/andvariConstants/kotlin").get().asFile

fun readPublicInstance(): Map<String, String> {
    @Suppress("UNCHECKED_CAST")
    val root = groovy.json.JsonSlurper().parse(publicInstanceSpec) as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val pi = root["PUBLIC_INSTANCE"] as Map<String, Any?>
    return mapOf(
        "origin" to pi["origin"].toString(),
        "instanceId" to pi["instanceId"].toString(),
        "card0Hash" to pi["card0Hash"].toString(),
        "kind" to pi["kind"].toString(),
        "name" to pi["name"].toString(),
        "joinBase" to root["joinBase"].toString(),
    )
}

val generateBuildConstants = tasks.register("generateAndvariBuildConstants") {
    inputs.file(publicInstanceSpec)
    outputs.dir(generatedConstantsDir)
    doLast {
        val v = readPublicInstance()
        fun lit(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
        val baked = listOf("origin", "instanceId", "card0Hash", "kind").none { v.getValue(it).startsWith("PLACEHOLDER:") }
        val dir = File(generatedConstantsDir, "io/silencelen/andvari/desktop/trust")
        dir.mkdirs()
        File(dir, "BuildConstants.kt").writeText(
            """
            |// Generated from spec/public-instance.json by :app-desktop:generateAndvariBuildConstants. Do not edit.
            |package io.silencelen.andvari.desktop.trust
            |
            |internal object BuildConstants {
            |    /** False while any public-instance value is a placeholder: the build then bakes no public instance. */
            |    const val BAKES_PUBLIC_INSTANCE: Boolean = $baked
            |    const val PUBLIC_ORIGIN: String = ${lit(v.getValue("origin"))}
            |    const val PUBLIC_INSTANCE_ID: String = ${lit(v.getValue("instanceId"))}
            |    const val PUBLIC_CARD0_HASH: String = ${lit(v.getValue("card0Hash"))}
            |    const val PUBLIC_KIND: String = ${lit(v.getValue("kind"))}
            |    const val PUBLIC_NAME: String = ${lit(v.getValue("name"))}
            |    const val JOIN_BASE: String = ${lit(v.getValue("joinBase"))}
            |}
            |""".trimMargin(),
        )
    }
}
kotlin.sourceSets.getByName("main").kotlin.srcDir(generatedConstantsDir)
tasks.named("compileKotlin") { dependsOn(generateBuildConstants) }

// No installer or distributable is made while any store constant is a placeholder (spec/public-instance.json's own
// rule: "a store build MUST refuse to ship while any value starts with it"). Wired in front of every Compose packaging
// task (package*, create*Distributable, run*Distributable), so none can run past it; run
// `:app-desktop:checkStoreConstants` alone to see what it says. The desktop is not a store build (storeBuild = false),
// but it bakes the same public instance for the first screen, so the same rule holds.
val checkStoreConstants = tasks.register("checkStoreConstants") {
    inputs.file(publicInstanceSpec)
    doLast {
        val placeholders = readPublicInstance().filterValues { it.startsWith("PLACEHOLDER:") }.keys
        if (placeholders.isNotEmpty()) {
            throw GradleException("spec/public-instance.json still has placeholder values for $placeholders: no desktop installer may be made")
        }
    }
}
tasks.matching { it.name.startsWith("package") || it.name.contains("Distributable") }.configureEach { dependsOn(checkStoreConstants) }

// The same tasks refuse while any line a person reads still waits for its approved words (the root's
// checkReleaseWording, gradle/release-wording.gradle.kts). Compiling, running and testing the app do not.
tasks.matching { it.name.startsWith("package") || it.name.contains("Distributable") }.configureEach { dependsOn(":checkReleaseWording") }

// The Java runtime the installers bundle is pinned in release-jdk.properties: vendor Eclipse Adoptium (Temurin) and one
// exact runtime version. Compose packages the JDK named by compose.desktop.application.javaHome, which is the JVM that
// runs Gradle unless it is set. So when a package or distributable task is in the build, javaHome becomes the Eclipse
// Adoptium JDK 17 that Gradle's toolchains find, and checkReleaseRuntime runs the pin's check with that JDK. Gradle
// ranks the JVM it runs on first, so the build scripts run Gradle on the folder named by ANDVARI_RELEASE_JDK (as
// JAVA_HOME) and also name it with -Porg.gradle.java.installations.paths=<its folder>.
// Compiling and testing keep jvmToolchain(17) of any vendor: a build host that only compiles and tests has no Temurin
// and downloads no toolchain, and a vendor demand on the compile toolchain would stop every compile there.
val releaseJdkPin: File = project.file("release-jdk.properties")
val releaseJdkCheck: File = project.file("release-jdk-check/CheckReleaseRuntime.java")
gradle.taskGraph.whenReady {
    val packaging = allTasks.any { it.project == project && (it.name.startsWith("package") || it.name.contains("Distributable")) }
    if (packaging) {
        val launcher = try {
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(17))
                vendor.set(JvmVendorSpec.ADOPTIUM)
            }.get()
        } catch (e: Exception) {
            throw GradleException(
                "release packaging needs an Eclipse Adoptium JDK 17 and Gradle found none: set ANDVARI_RELEASE_JDK to its folder for scripts/build-windows.ps1 or scripts/build-linux.sh (or pass -Porg.gradle.java.installations.paths=<dir>)",
            )
        }
        compose.desktop.application.javaHome = launcher.metadata.installationPath.asFile.absolutePath
    }
}
// Runs CheckReleaseRuntime.java with the packaging JDK against the pin and any further arguments; its one line is the
// build's error when it refuses.
fun runReleaseRuntimeCheck(vararg more: String) {
    val bin = File(File(compose.desktop.application.javaHome), "bin")
    val java = File(bin, if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
    val proc = ProcessBuilder(listOf(java.path, releaseJdkCheck.path, releaseJdkPin.path) + more).redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText()
    if (proc.waitFor() != 0) {
        throw GradleException(out.lines().lastOrNull { it.isNotBlank() } ?: "the release runtime check failed")
    }
}
fun releaseJdkPinValue(key: String): Provider<String> = providers.provider {
    val p = Properties()
    releaseJdkPin.inputStream().use { p.load(it) }
    p.getProperty(key).orEmpty().trim()
}
val checkReleaseRuntime = tasks.register("checkReleaseRuntime") {
    inputs.file(releaseJdkPin)
    inputs.file(releaseJdkCheck)
    doLast { runReleaseRuntimeCheck() }
}
tasks.matching { it.name.startsWith("package") || it.name.contains("Distributable") }.configureEach { dependsOn(checkReleaseRuntime) }

// What the installers bundle is the runtime image jlink made (createRuntimeImage), not the JDK itself, and Gradle reuses
// that image while its inputs are unchanged. The packaging JDK's folder and the pin's vendor and runtime version are
// inputs of jlink and jpackage, so another JDK or another pin makes the image and the installers anew (the vendor is
// proven by checkReleaseRuntime on that JDK). checkBundledRuntime, after the image is made and before any package or
// distributable, refuses an image whose release file has no JAVA_VERSION equal to the pinned version, which jlink
// writes there from the image's own java.base: one left from a JDK of another version is refused.
tasks.withType<AbstractJvmToolOperationTask>().configureEach {
    inputs.property("packagingJdkHome", javaHome)
    inputs.property("runtimePinVendor", releaseJdkPinValue("vendor"))
    inputs.property("runtimePinVersion", releaseJdkPinValue("runtimeVersion"))
}
val checkBundledRuntime = tasks.register("checkBundledRuntime") {
    val images = tasks.withType<AbstractJLinkTask>()
    dependsOn(images)
    inputs.file(releaseJdkPin)
    inputs.file(releaseJdkCheck)
    doLast { images.forEach { runReleaseRuntimeCheck(it.destinationDir.get().asFile.path) } }
}
tasks.matching { it.name.startsWith("package") || it.name.contains("Distributable") }.configureEach { dependsOn(checkBundledRuntime) }

// The .deb's install and remove scripts are jpackage's own templates, which run the desktop menu step (xdg-desktop-menu)
// under "set -e". On a system with no desktop menu, such as a bare window manager or a server, that step ends with an
// error: the package is left half-installed, and it can't be removed either. The plugin can't give jpackage other
// scripts, so once jpackage has built the .deb, it is unpacked, each line of DEBIAN/postinst and DEBIAN/prerm that
// starts with "xdg-" is put between "set +e" and "set -e", and the .deb is packed again with the same dpkg-deb. The
// build fails if either script has no such line, or if the new .deb differs from jpackage's in anything but those two
// scripts: every other file of its control part, and the mode, owner, size, path and content of every file it installs.
val dpkgDeb = File("/usr/bin/dpkg-deb")
fun runDpkgDeb(vararg args: String): String {
    if (!dpkgDeb.canExecute()) throw GradleException("packing the .deb again needs ${dpkgDeb.path}, which is not there")
    val cmd = listOf(dpkgDeb.path) + args
    val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
    val out = proc.inputStream.bufferedReader().readText()
    if (proc.waitFor() != 0) {
        throw GradleException("${cmd.joinToString(" ")} failed: " + (out.lines().lastOrNull { it.isNotBlank() } ?: "no output"))
    }
    return out
}
fun sha256Hex(p: Path): String {
    val md = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(p).use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
// Every path a .deb installs, from its data part unpacked into `into`: "dir", "link <target>" or "file <sha256>".
fun debContents(deb: File, into: File): Map<String, String> {
    runDpkgDeb("-x", deb.path, into.path)
    val root = into.toPath()
    val rows = sortedMapOf<String, String>()
    Files.walk(root).use { paths ->
        paths.forEach { p ->
            if (p != root) {
                rows[root.relativize(p).toString()] = when {
                    Files.isSymbolicLink(p) -> "link " + Files.readSymbolicLink(p)
                    Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> "dir"
                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) -> "file " + sha256Hex(p)
                    else -> "other"
                }
            }
        }
    }
    if (rows.isEmpty()) throw GradleException("${deb.name} installs no files")
    return rows
}
fun wrapMenuSteps(script: String, name: String): String {
    val lines = script.split("\n")
    if (lines.none { it.trimStart().startsWith("xdg-") }) {
        throw GradleException("the .deb's $name has no xdg- line to wrap: jpackage's template has changed, look again")
    }
    if (lines.any { it.trimStart().startsWith("xdg-") && it.trimEnd().endsWith("\\") }) {
        throw GradleException("the .deb's $name has an xdg- line that goes on to the next line: it can't be wrapped as it is")
    }
    return lines.flatMap { line ->
        if (!line.trimStart().startsWith("xdg-")) {
            listOf(line)
        } else {
            val pad = line.takeWhile { it == ' ' || it == '\t' }
            listOf(pad + "set +e", line, pad + "set -e")
        }
    }.joinToString("\n")
}
// One line per installed file without its date: mode, owner, size and path.
fun debFileList(deb: File): List<String> =
    runDpkgDeb("-c", deb.path).lines().filter { it.isNotBlank() }.map { line ->
        val f = line.trim().split(Regex("\\s+"), limit = 6)
        if (f.size < 6) throw GradleException("dpkg-deb -c printed a line it can't read: $line")
        listOf(f[0], f[1], f[2], f[5]).joinToString(" ")
    }.also { if (it.isEmpty()) throw GradleException("dpkg-deb -c listed no files in ${deb.name}") }
// Removes the repack's temporary files and folders without following links: a link among them (a .deb may hold links,
// to a full path or up through "../") is removed as a link, and whatever it points to is never entered. A path it can't
// remove stops the build.
@OptIn(ExperimentalPathApi::class)
fun deleteTemps(temps: List<File>) = temps.forEach { it.toPath().deleteRecursively() }
// Runs before every .deb repack: a folder outside the files the clean-up removes must keep its file, although links
// reach it from inside them (one to a full path, one up through "../") and one of the paths removed is itself a link
// to it. The paths removed must be gone.
val checkDebTempsCleanUp = tasks.register("checkDebTempsCleanUp") {
    val dir = temporaryDir
    doLast {
        val outside = dir.resolve("outside")
        val tree = dir.resolve("tree")
        val linkItself = dir.resolve("link-itself")
        deleteTemps(listOf(tree, linkItself, outside))
        val kept = outside.resolve("kept.txt")
        outside.mkdirs()
        kept.writeText("kept")
        tree.resolve("a").mkdirs()
        tree.resolve("a/file.txt").writeText("removed")
        val fullPath = tree.resolve("a/full-path")
        val upPath = tree.resolve("a/up-path")
        Files.createSymbolicLink(fullPath.toPath(), outside.toPath().toAbsolutePath())
        Files.createSymbolicLink(upPath.toPath(), Path.of("../../outside"))
        Files.createSymbolicLink(linkItself.toPath(), outside.toPath().toAbsolutePath())
        val reached = listOf(fullPath, upPath, linkItself).map { it.resolve("kept.txt") }
        if (reached.any { !it.isFile || it.readText() != "kept" }) {
            throw GradleException("the .deb's clean-up check couldn't set up: its links don't reach the folder outside")
        }
        deleteTemps(listOf(tree, linkItself))
        if (!kept.isFile || kept.readText() != "kept") {
            throw GradleException("the .deb's clean-up deleted a file outside its temporary files, through a link")
        }
        if (tree.exists() || Files.exists(linkItself.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException("the .deb's clean-up left some of its temporary files behind")
        }
        deleteTemps(listOf(outside))
    }
}
tasks.withType<AbstractJPackageTask>().matching { it.targetFormat == TargetFormat.Deb }.configureEach {
    dependsOn(checkDebTempsCleanUp)
    val started = temporaryDir.resolve("deb-build-started")
    doFirst { started.writeText("") }
    doLast {
        val debs = destinationDir.get().asFile.listFiles().orEmpty()
            .filter { it.name.endsWith(".deb") && it.lastModified() >= started.lastModified() }
        if (debs.size != 1) {
            throw GradleException("expected one .deb made by this build in ${destinationDir.get()}, found ${debs.size}")
        }
        val deb = debs.single()
        val work = temporaryDir.resolve("deb-repack")
        val before = temporaryDir.resolve("deb-control-before")
        val after = temporaryDir.resolve("deb-control-after")
        val packed = temporaryDir.resolve(deb.name)
        val contentBefore = temporaryDir.resolve("deb-content-before")
        val contentAfter = temporaryDir.resolve("deb-content-after")
        val temps = listOf(work, before, after, packed, contentBefore, contentAfter)
        deleteTemps(temps)
        runDpkgDeb("-R", deb.path, work.path)
        val wrapped = listOf("postinst", "prerm").associateWith { name ->
            val f = work.resolve("DEBIAN/$name")
            wrapMenuSteps(f.readText(), name).also { f.writeText(it) }
        }
        runDpkgDeb("--root-owner-group", "-b", work.path, packed.path)
        runDpkgDeb("-e", deb.path, before.path)
        runDpkgDeb("-e", packed.path, after.path)
        val names = sortedSetOf<String>()
        before.list()?.let { names.addAll(it) }
        after.list()?.let { names.addAll(it) }
        for (name in names) {
            val b = before.resolve(name)
            val a = after.resolve(name)
            val same = b.isFile && a.isFile &&
                Files.getPosixFilePermissions(b.toPath()) == Files.getPosixFilePermissions(a.toPath()) &&
                when (name) {
                in wrapped -> a.readText() == wrapped[name] && wrapMenuSteps(b.readText(), name) == wrapped[name]
                else -> b.readBytes().contentEquals(a.readBytes())
            }
            if (!same) throw GradleException("the repacked .deb's control file $name differs from jpackage's")
        }
        if (debFileList(deb) != debFileList(packed)) {
            throw GradleException("the repacked .deb's file list differs from jpackage's (mode, owner, size or path)")
        }
        val installed = debContents(deb, contentBefore)
        if (installed != debContents(packed, contentAfter)) {
            throw GradleException("the repacked .deb installs other content than jpackage's")
        }
        packed.copyTo(deb, overwrite = true)
        deleteTemps(temps)
        logger.lifecycle("${deb.name}: menu steps wrapped; all ${installed.size} installed paths equal to jpackage's")
    }
}

// The JVM the app runs in, packaged and from the run task. The attach mechanism is off (no
// `jcmd <pid> GC.heap_dump` of an open vault by another program of the same user), and a crash leaves no core dump with
// the open keys. The error file (hs_err_pid*.log) goes inside the app's own directory only from the run task: jpackage
// expands $APPDIR, $BINDIR and $ROOTDIR in a launcher's options and HotSpot only %p, so the packaged app cannot name
// the per-user ~/.andvari-desktop there (a known gap).
val hardenedJvmArgs = listOf("-XX:+DisableAttachMechanism", "-XX:-CreateCoredumpOnCrash")
tasks.withType<JavaExec>().matching { it.name == "run" }.configureEach {
    jvmArgs("-XX:ErrorFile=" + File(File(System.getProperty("user.home"), ".andvari-desktop"), "hs_err_pid%p.log").path)
}

// A probe for a run on macOS: marks a fresh temporary folder out of Time Machine through the app's own code and prints
// `PROBE_DIR=<folder>`, so `tmutil isexcluded` can be asked about it; elsewhere it prints `PROBE_SKIPPED`. It touches no
// account and no key, and always ends with 0.
tasks.register<JavaExec>("macBackupExclusionProbe") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.silencelen.andvari.desktop.trust.MacBackupExclusionProbeKt")
}

compose.desktop {
    application {
        mainClass = "io.silencelen.andvari.desktop.MainKt"
        jvmArgs += hardenedJvmArgs
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)
            packageName = "andvari"
            packageVersion = "0.30.0"
            description = "andvari password manager"
            vendor = "silencelen"
            // H130 — real package metadata. jpackage does NOT leave an unset field blank: it
            // substitutes its own literal defaults into the deb templates, so the 0.26.3 artifact
            // shipped `Maintainer: silencelen <Unknown>`, a .desktop entry reading
            // `Categories=Unknown`, and a copyright file declaring `License: Unknown` for a
            // GPL-3.0-or-later program. That last one is the reason this block is not cosmetic:
            // the .deb is the one artifact we sign and serve, and it was misstating the licence
            // the code actually ships under.
            //
            // `copyright` feeds template.copyright's `Copyright:` line. Owner's wording, kept
            // verbatim — do not "improve" it into an SPDX expression; LICENSING.md is the table
            // and the full text rides along in `licenseFile` below.
            copyright = "Copyright (c) 2026 silencelen"
            // `licenseFile` feeds jpackage --license-file, which BOTH targets consume: on Linux it
            // becomes template.copyright's `License:` body (replacing the literal "Unknown"), and on
            // Windows the MSI grows a licence page the installer must page past. The extra MSI page
            // is deliberate and owner-accepted — a GPL client that hides its licence at install time
            // is the worse trade. rootProject.file: the canonical GPLv3 text lives at the repo root
            // (LICENSING.md §"Full texts"), never a per-module copy that could drift.
            // Known and accepted: jpackage splices the file's bytes into template.copyright with
            // `Files.readString` and NO RFC-822 continuation indent, so the resulting copyright file
            // is not machine-parseable DEP-5. It is still the right trade — the field states the
            // real licence instead of "Unknown", and jpackage installs under /opt, which is not the
            // path Debian's copyright-format tooling inspects anyway.
            licenseFile.set(rootProject.file("LICENSE"))
            // JDK modules the jlink runtime image must include — Compose's default set is
            // minimal and omits these, so without this the bundled runtime crashes at
            // startup: java.net.http (ktor Java HTTP engine), java.sql (sqlite-jdbc),
            // jdk.unsupported (JNA/lazysodium sun.misc.Unsafe). List from
            // `gradlew :app-desktop:suggestRuntimeModules`. Applies to BOTH .msi and .deb.
            // jdk.accessibility (design 2026-07-13 platform-fit §3): without it the minimized
            // runtime image CANNOT load the Java Access Bridge, so Windows screen-reader support is
            // broken at the packaging layer even after the user runs `jabswitch /enable`. Shipping a
            // runtime that can't load the bridge is strictly wrong; see docs/accessibility.md.
            // jdk.zipfs (the jar/zip NIO FileSystemProvider): lazysodium's resource-loader reads the
            // bundled libsodium out of its jar via a `jar:` URI (Paths.get -> ResourceLoader
            // .getFileFromFileSystem). Without this module the provider is absent and the load dies
            // with `FileSystemNotFoundException: Provider "jar" not installed` — but ONLY on Windows
            // AND only when the install path contains a space (Program Files): the no-space path and
            // Linux take a stream-based branch that never needs it, which is exactly why it passed
            // every dev/build-folder run and the .deb, and failed for every real MSI install.
            modules("java.instrument", "java.management", "java.net.http", "java.sql", "jdk.unsupported", "jdk.accessibility", "jdk.zipfs")
            // The dark-background brand mark (gold ᛅ on #14120E) rendered per platform: .ico
            // carries every taskbar/Start size, the Linux .png feeds the .desktop entry. Without
            // these jpackage ships a blank generic icon (the app had none before).
            // The sources are under assets/brand/ (icons/andvari.svg is a copy of the small tile
            // andvari-mark.svg), so this mark is the one the web favicon, the extension toolbar
            // and the phone launcher show. Regenerate with scripts/gen-brand-icons.sh; nothing
            // under icons/ is hand-edited.
            windows {
                iconFile.set(project.file("icons/andvari.ico"))
                // STABLE across releases → re-running a newer installer upgrades in
                // place instead of installing a second copy. NEVER change this.
                upgradeUuid = "5f2b9a1c-4d3e-4c7a-9b8f-1a2c3d4e5f60"
                menuGroup = "andvari"
                shortcut = true
            }
            linux {
                iconFile.set(project.file("icons/andvari.png"))
                // jpackage composes the deb control line as `Maintainer: <vendor> <<debMaintainer>>`
                // — which is why the default produced `silencelen <Unknown>`. So this field carries
                // the ADDRESS ONLY: putting "silencelen <addr>" here would nest the display name
                // twice and lintian's maintainer-address-malformed would still fire. The address is
                // the chosen fallback: SECURITY.md deliberately publishes no mailbox, and a
                // deb with no reachable maintainer is an error to every repo tool that reads it.
                debMaintainer = "silencelen@users.noreply.github.com"
                // Becomes DEPLOY_BUNDLE_CATEGORY → the freedesktop `Categories=` value in the
                // installed .desktop entry. "Unknown" is not a registered category, so GNOME/KDE
                // filed andvari under Other/Uncategorized (or hid it). Semicolon-TERMINATED because
                // Categories is a freedesktop string-list and the trailing `;` is part of the
                // grammar, not a typo.
                //
                // R21: `Utility` ALONE, not the `Utility;Security;` this first shipped as. Both
                // names are registered and the grammar was fine — the PAIRING was not. In the
                // freedesktop menu spec, `Security` is an Additional Category whose Related
                // Categories are `Settings;System`, so pairing it with `Utility` leaves
                // desktop-file-validate warning on exactly the entry the fix set out to make
                // clean. `Utility` is also the half that does the work (it files andvari under
                // Accessories); satisfying the table the other way would mean adding `System`,
                // which moves the app into System Tools menus for a tag no menu renders.
                menuGroup = "Utility;"
            }
        }
    }
}
