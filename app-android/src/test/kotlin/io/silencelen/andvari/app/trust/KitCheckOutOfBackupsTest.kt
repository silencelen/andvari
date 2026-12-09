package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A Settings kit's waiting check is kept in the engine's device state, sealed. On Android that state lives in the app's
 * no-backup folder, which no cloud backup and no device-to-device transfer ever reads, and the backup rules add nothing
 * that would take it there.
 */
class KitCheckOutOfBackupsTest {
    private fun sourceFile(relative: String): File =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.isFile }
            ?: error("could not locate $relative from ${File(".").absolutePath}")

    @Test
    fun theDeviceStateThatKeepsTheCheckLivesInTheNoBackupFolder() {
        val seam = sourceFile("src/main/kotlin/io/silencelen/andvari/app/trust/TrustSeam.kt").readText()
        assertTrue(seam.contains("val dir = File(app.noBackupFilesDir, \"ovh\")"), "the engine's folder is in noBackupFilesDir")
        assertTrue(seam.contains("val state = JsonDeviceState(PlainStateFile(File(dir, \"device-state.json\")))"), "the device state is a file in that folder")
        assertTrue(Regex("""AppEngine\([\s\S]*?\bstate = state,""").containsMatchIn(seam), "the engine's device state is that state")
    }

    @Test
    fun theBackupRulesTakeNothingIntoABackupAndBackupIsOff() {
        val manifest = sourceFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        for (rules in listOf("src/main/res/xml/data_extraction_rules.xml", "src/main/res/xml/backup_rules.xml")) {
            val text = sourceFile(rules).readText()
            assertFalse(text.contains("<include"), "$rules includes nothing")
            assertFalse(text.contains("no_backup") || text.contains("device-state"), "$rules names no no-backup path")
        }
    }
}
