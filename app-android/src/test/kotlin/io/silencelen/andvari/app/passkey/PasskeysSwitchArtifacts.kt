package io.silencelen.andvari.app.passkey

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Small real artifacts for the passkeys switch check: an APK or an app bundle (AAB) whose resource table holds
 * `bool/passkeys_switch` with the values given (by values folder, e.g. "values" and "values-v34"), or none at all.
 * Like the app, each also holds `bool/passkeys_enabled` (false, and from Android 14 on the switch itself) and a manifest
 * whose passkey provider service takes its `android:enabled` from it. They are made with the Android SDK's own aapt2,
 * the tool the check reads them with, so the check is tried on the table a real build writes and not on a picture of
 * it. Each also holds another bool that is true, which the check must not mistake for the switch, and one XML file
 * resource, so that a bundle module, like a real one, keeps files under res/ that its resource table names.
 */
internal object PasskeysSwitchArtifacts {
    /** The app's own `passkeys_enabled`: off below Android 14, the switch from 14 on. */
    val APP_ENABLED: Map<String, String> = mapOf("values" to "false", "values-v34" to "@bool/passkeys_switch")

    /** The app manifest's `android:enabled` of the passkey provider service. */
    const val APP_SERVICE_ENABLED: String = "@bool/passkeys_enabled"

    private val homes: List<File>
        get() = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"), "/opt/android-sdk").map(::File)

    private val aapt2: File by lazy {
        homes.flatMap { home -> File(home, "build-tools").listFiles().orEmpty().sortedBy { it.name }.map { File(it, "aapt2") } }
            .firstOrNull { it.canExecute() }
            ?: error("no aapt2 under build-tools of ANDROID_HOME, ANDROID_SDK_ROOT or /opt/android-sdk")
    }

    private val androidJar: File by lazy {
        homes.flatMap { home -> File(home, "platforms").listFiles().orEmpty().sortedBy { it.name }.reversed().map { File(it, "android.jar") } }
            .firstOrNull { it.isFile }
            ?: error("no platforms/*/android.jar under ANDROID_HOME, ANDROID_SDK_ROOT or /opt/android-sdk")
    }

    /** A build-tools folder with aapt2, zipalign and apksigner, as a release build uses them. */
    private val buildTools: File by lazy {
        homes.flatMap { home -> File(home, "build-tools").listFiles().orEmpty().sortedBy { it.name }.reversed() }
            .firstOrNull { File(it, "aapt2").canExecute() && File(it, "zipalign").canExecute() && File(it, "lib/apksigner.jar").isFile }
            ?: error("no build-tools with aapt2, zipalign and lib/apksigner.jar under ANDROID_HOME, ANDROID_SDK_ROOT or /opt/android-sdk")
    }

    /** The command that runs the SDK's apksigner with the JDK this test runs on. */
    val apksigner: List<String>
        get() = listOf(File(System.getProperty("java.home"), "bin/java").path, "-jar", File(buildTools, "lib/apksigner.jar").path)

    /** Runs [command] to its end, at most a minute, and returns what it printed; it must exit 0. */
    private fun run(command: List<String>): String {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("${File(command.first()).name} did not end within a minute")
        }
        val said = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.exitValue(), "${File(command.first()).name} ${command.drop(1).take(2)}: $said")
        return said
    }

    private fun tool(args: List<String>) {
        run(listOf(aapt2.path) + args)
    }

    /**
     * [unsigned] aligned by zipalign and signed by apksigner with the v1, v2 and v3 schemes, as a release build signs, as
     * [name] in [dir]. The key is a throwaway one, made once per folder by the JDK's keytool.
     */
    fun signed(dir: File, unsigned: File, name: String): File {
        val store = File(dir, "throwaway-key.p12")
        if (!store.isFile) {
            run(
                listOf(
                    File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-keystore", store.path,
                    "-storetype", "PKCS12", "-storepass", "pw-a1b", "-keypass", "pw-a1b", "-alias", "k", "-keyalg", "RSA",
                    "-keysize", "2048", "-validity", "2", "-dname", "CN=switch-case",
                ),
            )
        }
        val aligned = File(Files.createTempDirectory(dir.toPath(), "align").toFile(), "aligned.apk")
        run(listOf(File(buildTools, "zipalign").path, "-p", "-f", "4", unsigned.path, aligned.path))
        val out = File(dir, name)
        run(
            apksigner + listOf(
                "sign", "--ks", store.path, "--ks-pass", "pass:pw-a1b", "--ks-key-alias", "k",
                "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                "--out", out.path, aligned.path,
            ),
        )
        val verified = run(apksigner + listOf("verify", "-v", out.path))
        for (scheme in listOf("v1 scheme (JAR signing)", "v2 scheme (APK Signature Scheme v2)", "v3 scheme (APK Signature Scheme v3)")) {
            assertTrue("Verified using $scheme: true" in verified, "signed with $scheme: $verified")
        }
        return out
    }

    private fun bools(res: File, file: String, name: String, values: Map<String, String>) {
        for ((folder, value) in values) {
            File(res, folder).mkdirs()
            File(res, "$folder/$file.xml").writeText("<resources><bool name=\"$name\">$value</bool></resources>\n")
        }
    }

    /**
     * Links one module's resources and manifest in [dir]: binary (an APK) or, with [proto], the protocol buffer form a
     * bundle keeps. [serviceEnabled] is the provider service's `android:enabled` text, or null to leave it out;
     * [serviceLabel], when given, is its `android:label` as written in the manifest's XML; [extraBools] are more bools
     * by name and value, in the default configuration.
     */
    private fun link(
        dir: File,
        out: File,
        proto: Boolean,
        switch: Map<String, String>,
        enabled: Map<String, String>,
        serviceEnabled: String?,
        serviceLabel: String? = null,
        extraBools: Map<String, String> = emptyMap(),
    ) {
        val work = Files.createTempDirectory(dir.toPath(), "res").toFile()
        val res = File(work, "res")
        File(res, "values").mkdirs()
        val others = mapOf("another_switch" to "true") + extraBools
        File(res, "values/other.xml").writeText(
            "<resources>" + others.entries.joinToString("") { (n, v) -> "<bool name=\"$n\">$v</bool>" } + "</resources>\n",
        )
        File(res, "xml").mkdirs()
        File(res, "xml/switch_case.xml").writeText("<switch-case xmlns:android=\"http://schemas.android.com/apk/res/android\"/>\n")
        bools(res, "passkeys", "passkeys_switch", switch)
        bools(res, "passkeys_enabled", "passkeys_enabled", enabled)
        val serviceAttributes = serviceEnabled?.let { " android:enabled=\"$it\"" }.orEmpty() +
            serviceLabel?.let { " android:label=\"$it\"" }.orEmpty()
        val manifest = File(work, "AndroidManifest.xml")
        manifest.writeText(
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example.switchcase\">\n" +
                "  <application>\n" +
                "    <service android:name=\"com.example.switchcase.Provider\"$serviceAttributes android:exported=\"true\"\n" +
                "        android:permission=\"android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE\">\n" +
                "      <intent-filter><action android:name=\"android.service.credentials.CredentialProviderService\"/></intent-filter>\n" +
                "    </service>\n" +
                "  </application>\n" +
                "</manifest>\n",
        )
        val compiled = File(work, "compiled.zip")
        tool(listOf("compile", "--dir", res.path, "-o", compiled.path))
        val format = if (proto) listOf("--proto-format") else emptyList()
        tool(listOf("link") + format + listOf("-I", androidJar.path, "-o", out.path, "--manifest", manifest.path, compiled.path))
    }

    /**
     * Makes [name] (ending .apk or .aab) in [dir] with `bool/passkeys_switch` set per values folder in [switch], and
     * `bool/passkeys_enabled` per [enabled] (the app's own unless given; plain false when there is no switch to name).
     */
    fun make(
        dir: File,
        name: String,
        switch: Map<String, String>,
        enabled: Map<String, String> = if (switch.isEmpty()) mapOf("values" to "false") else APP_ENABLED,
        serviceEnabled: String? = APP_SERVICE_ENABLED,
        serviceLabel: String? = null,
    ): File {
        val out = File(dir, name)
        if (name.endsWith(".apk")) {
            link(dir, out, proto = false, switch, enabled, serviceEnabled, serviceLabel)
            return out
        }
        return bundle(dir, name, mapOf("base" to switch), enabled, serviceEnabled, serviceLabel)
    }

    /**
     * Makes the bundle [name] in [dir] with one module per entry of [modules]: its name and its switch values. Each
     * module keeps its manifest, its resource table and its res/ files, except the parts [leaveOut] names for it
     * ("res" for the files, "resources.pb" for the table). [patchManifest], when given, rewrites each module's manifest
     * bytes before they go into the bundle.
     */
    fun bundle(
        dir: File,
        name: String,
        modules: Map<String, Map<String, String>>,
        enabled: Map<String, String> = APP_ENABLED,
        serviceEnabled: String? = APP_SERVICE_ENABLED,
        serviceLabel: String? = null,
        extraBools: Map<String, String> = emptyMap(),
        leaveOut: Map<String, Set<String>> = emptyMap(),
        patchManifest: ((ByteArray) -> ByteArray)? = null,
    ): File {
        val out = File(dir, name)
        // A bundle keeps each module's resource table at <module>/resources.pb, its manifest under <module>/manifest/
        // and its file resources under <module>/res/.
        ZipOutputStream(out.outputStream()).use { bundle ->
            for ((module, switch) in modules) {
                val linked = File(Files.createTempDirectory(dir.toPath(), "mod").toFile(), "proto.zip")
                link(dir, linked, proto = true, switch, enabled, serviceEnabled, serviceLabel, extraBools)
                val left = leaveOut[module].orEmpty()
                ZipFile(linked).use { zip ->
                    for (entry in zip.entries().toList().filter { !it.isDirectory }) {
                        val to = when {
                            entry.name == "AndroidManifest.xml" -> "$module/manifest/AndroidManifest.xml"
                            entry.name == "resources.pb" && "resources.pb" !in left -> "$module/resources.pb"
                            entry.name.startsWith("res/") && "res" !in left -> "$module/${entry.name}"
                            else -> null
                        } ?: continue
                        var bytes = zip.getInputStream(entry).use { it.readBytes() }
                        if (entry.name == "AndroidManifest.xml" && patchManifest != null) bytes = patchManifest(bytes)
                        bundle.putNextEntry(ZipEntry(to))
                        bundle.write(bytes)
                        bundle.closeEntry()
                    }
                }
            }
        }
        return out
    }

    /** One entry of a zip written by [zip]: its header name, its bytes and its extra field, if any. */
    class Entry(val name: String, val bytes: ByteArray, val extra: ByteArray? = null)

    /** The entries of the zip [file] that are not folders, in their order. */
    fun entries(file: File): List<Entry> = ZipFile(file).use { zip ->
        zip.entries().toList().filter { !it.isDirectory }.map { entry -> Entry(entry.name, zip.getInputStream(entry).use { it.readBytes() }) }
    }

    /**
     * Writes [entries] to the zip [name] in [dir], then replaces in the file's bytes each key of [renames] by its value,
     * a text of the same length: so a name the zip writer refuses, such as one listed twice, can still be written. The
     * names are written as Latin-1, so no entry carries the UTF-8 flag, under which unzip would not read a Unicode field.
     */
    fun zip(dir: File, name: String, entries: List<Entry>, renames: Map<String, String> = emptyMap()): File {
        val out = File(dir, name)
        ZipOutputStream(out.outputStream(), Charsets.ISO_8859_1).use { zip ->
            for (entry in entries) {
                // Stored, with its size and CRC in the entry's own header, as an archiver that does not stream writes it.
                val crc = CRC32().apply { update(entry.bytes) }.value
                zip.putNextEntry(
                    ZipEntry(entry.name).apply {
                        method = ZipEntry.STORED
                        size = entry.bytes.size.toLong()
                        compressedSize = size
                        this.crc = crc
                        entry.extra?.let { extra = it }
                    },
                )
                zip.write(entry.bytes)
                zip.closeEntry()
            }
        }
        var bytes = out.readBytes()
        for ((old, new) in renames) {
            val from = old.toByteArray()
            val to = new.toByteArray()
            require(from.size == to.size) { "a rename keeps the length" }
            val at = (0..bytes.size - from.size).filter { i -> from.indices.all { bytes[i + it] == from[it] } }
            assertEquals(2, at.size, "the name $old is written twice, in its entry and in the central directory")
            bytes = bytes.copyOf().also { copy -> at.forEach { to.copyInto(copy, it) } }
        }
        out.writeBytes(bytes)
        return out
    }

    /**
     * An Info-ZIP Unicode Path (id 0x7075) or Unicode Comment (id 0x6375) extra field: version 1, the CRC-32 of the
     * header's own text [header], then [text], which unzip uses in place of the header's.
     */
    fun unicodeField(id: Int, header: String, text: String): ByteArray {
        val crc = CRC32().apply { update(header.toByteArray()) }.value
        val data = text.toByteArray()
        val size = 5 + data.size
        val head = byteArrayOf(
            id.toByte(), (id shr 8).toByte(), size.toByte(), (size shr 8).toByte(), 1,
            crc.toByte(), (crc shr 8).toByte(), (crc shr 16).toByte(), (crc shr 24).toByte(),
        )
        return head + data
    }

    /**
     * [bytes] with the one occurrence of [old] that does not follow an `@` replaced by [new], padded with `p` to the
     * same length, so that a length-prefixed string of a protocol buffer stays whole.
     */
    fun replaceStoredName(bytes: ByteArray, old: String, new: String): ByteArray {
        val from = old.toByteArray()
        val to = new.toByteArray()
        require(to.size <= from.size) { "the new name is longer than the old" }
        val at = (1..bytes.size - from.size).filter { i ->
            bytes[i - 1] != '@'.code.toByte() && from.indices.all { bytes[i + it] == from[it] }
        }
        assertEquals(1, at.size, "the stored name $old occurs once, not after an @")
        val padded = to + ByteArray(from.size - to.size) { 'p'.code.toByte() }
        return bytes.copyOf().also { padded.copyInto(it, at.single()) }
    }
}
