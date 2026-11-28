package io.silencelen.andvari.core.app.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The phone's cache files read the mark of a stop without making a file. The composition asks for the mark wherever a
 * vault would be in memory, and the server's rules may forbid a copy at rest there: a question about a copy that is not
 * there leaves no database file behind it.
 */
class SqliteCacheFilesStopMarkTest {
    @Test
    fun theMarkOfACopyThatIsNotThereIsFalseAndMakesNoFile() {
        val dir = Files.createTempDirectory("andvari-stop-mark-").toFile()
        // As the phone builds them: a folder, a rename that never replaces, a removal, and the platform's existence
        // check. This case calls neither the rename nor the removal, so both stand in without touching a file.
        val files = SqliteVaultCacheFiles(dir.absolutePath, { _, _ -> false }, { _ -> false }, { path -> File(path).exists() })
        val name = "vault-cache-absent.db"

        assertEquals(false, files.stopMarked(name, "user-1"), "a copy that is not there carries no mark")
        assertFalse(File(dir, name).exists(), "no file is at that path afterwards")
        assertEquals(emptyList(), dir.list()!!.toList(), "nothing was made beside it either")
    }
}
