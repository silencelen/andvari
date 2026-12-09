package io.silencelen.andvari.desktop.trust

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.UserDefinedFileAttributeView
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The folder of the device state, where a recovery kit's waiting check is kept sealed, is marked out of Time Machine on
 * macOS at every start of the app's home, with the mark `tmutil addexclusion` writes.
 */
class StateFolderOutOfBackupsTest {
    @Test
    fun theMarksValueIsTheBinaryListOfTheBackupDaemonsName() {
        val v = timeMachineExcludeValue()
        assertEquals(61, v.size)
        assertEquals("bplist00", v.copyOfRange(0, 8).decodeToString())
        assertEquals("com.apple.backupd", v.copyOfRange(11, 28).decodeToString())
        assertEquals(0x1C, v.last().toInt())
        assertEquals("com.apple.metadata:com_apple_backup_excludeItem", TIME_MACHINE_EXCLUDE)
    }

    @Test
    fun theHomeMarksItsStateFolderAtEveryStart() {
        val src = listOf(File("src/main/kotlin/io/silencelen/andvari/desktop/trust/DesktopStores.kt"),
            File("app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/trust/DesktopStores.kt")).first { it.isFile }.readText()
        val init = src.substringAfter("class DesktopHome(").substringAfter("init {").substringBefore("}")
        assertTrue(init.contains("excludeFromBackups(dir, log = log)"), init)
    }

    @Test
    fun onlyMacOsGetsTheMarkAndWhereTheFileSystemTakesItTheValueReadsBack() {
        val dir = Files.createTempDirectory("state-folder").toFile()
        assertFalse(excludeFromBackups(dir, mac = false))
        val view = Files.getFileAttributeView(dir.toPath(), UserDefinedFileAttributeView::class.java)
        val logged = ArrayList<String>()
        val written = excludeFromBackups(dir, mac = true, log = { logged += it })
        if (written) {
            val buf = ByteBuffer.allocate(view.size(TIME_MACHINE_EXCLUDE))
            view.read(TIME_MACHINE_EXCLUDE, buf)
            assertContentEquals(timeMachineExcludeValue(), buf.array())
        } else {
            // A file system without user attributes here: the failure is said, never thrown.
            assertTrue(view == null || logged.size == 1, "$logged")
        }
    }
}
