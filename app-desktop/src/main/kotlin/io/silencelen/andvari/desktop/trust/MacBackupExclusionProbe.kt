package io.silencelen.andvari.desktop.trust

import java.nio.file.Files

/**
 * A probe for a run on macOS (the Gradle task `:app-desktop:macBackupExclusionProbe`): makes a fresh temporary folder,
 * marks it out of Time Machine through the app's own [excludeFromBackups], and prints `PROBE_DIR=<the folder>`, so that
 * `tmutil isexcluded` can be asked about it. It touches no account and no key. Elsewhere it prints `PROBE_SKIPPED`. It
 * always ends normally: the answer is what `tmutil` says of the folder.
 */
fun main() {
    macBackupExclusionProbe(System.getProperty("os.name").orEmpty(), ::println, { System.err.println(it) })
}

internal fun macBackupExclusionProbe(osName: String, out: (String) -> Unit, log: (String) -> Unit) {
    if (HeldKitPlace.os(osName) != HeldKitPlace.Os.MAC) {
        out("PROBE_SKIPPED")
        return
    }
    val dir = Files.createTempDirectory("andvari-exclusion-probe").toFile()
    excludeFromBackups(dir, mac = true, log = log)
    out("PROBE_DIR=" + dir.absolutePath)
}
