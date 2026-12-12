package io.silencelen.andvari.server

import java.io.File
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When a file cannot be set aside, the stop line names the side to fix. A copy that fails while writing names the file
 * in the blobs folder as its source and the file in the set-aside folder as its other file: that is the folder's side.
 * A file in the blobs folder that cannot be read or removed is the blobs folder's side.
 */
class PutBackStopSideTest {
    private val root = BackupFixture.newFolder("stop-side")
    private val blobs = File(root, "blobs")
    private val folder = File(root, RestoredStart.UNCLAIMED_FOLDER)
    private val source = File(blobs, "X").path
    private val target = File(folder, "X").path

    /** The start of the set-aside line for one file, up to the cause, for [folder]. */
    private val folderStart =
        RestoredStart.SET_ASIDE_FAILED_ONE.substringBefore("<folder>") + folder.path + " ("

    /** The start of the blobs folder's line for the file X, up to the cause. */
    private val sourceStart =
        RestoredStart.SOURCE_FAILED.substringBefore("<file>") + "X out of " + blobs.path + " ("

    private fun stop(e: Throwable): String = RestoredStart.stopOf(e, 1, folder, blobs)

    private fun assertFolderSide(line: String, cause: String) {
        assertTrue(line.startsWith(folderStart), "the set-aside line names the folder:\n$line")
        assertTrue("make ${folder.path} a folder andvari can write to" in line, "the advice names the folder:\n$line")
        assertTrue(cause in line, "the system's words are kept:\n$line")
        assertFalse(line.startsWith(RestoredStart.SOURCE_FAILED.substringBefore("<file>")), "not the source line:\n$line")
    }

    @Test
    fun aCopyThatCannotWriteForAQuota_isTheFoldersSide() {
        assertFolderSide(stop(FileSystemException(source, target, "Disk quota exceeded")), "Disk quota exceeded")
    }

    @Test
    fun aCopyThatCannotWriteForAFileSizeLimit_isTheFoldersSide() {
        assertFolderSide(stop(FileSystemException(source, target, "File too large")), "File too large")
    }

    @Test
    fun aFileThatCannotBeRead_isTheBlobsSide() {
        val line = stop(AccessDeniedException(source))
        assertTrue(line.startsWith(sourceStart), "the source line names the file and the blobs folder:\n$line")
        assertTrue(RestoredStart.REASON_SOURCE_NOT_ALLOWED in line, "the cause is the missing permission:\n$line")
        assertFalse(folder.path in line, "the set-aside folder is not named:\n$line")
    }

    @Test
    fun aFileThatCannotBeRemoved_isTheBlobsSide() {
        val line = stop(FileSystemException(source, null, "Operation not permitted"))
        assertTrue(line.startsWith(sourceStart), "the source line names the file and the blobs folder:\n$line")
        assertTrue("Operation not permitted" in line, "the system's words are kept:\n$line")
        assertFalse(folder.path in line, "the set-aside folder is not named:\n$line")
    }
}
