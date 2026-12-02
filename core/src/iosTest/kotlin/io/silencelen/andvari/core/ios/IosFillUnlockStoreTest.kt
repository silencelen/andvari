@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.ios

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [FileFillUnlock]: the file that holds the record the app hands its extensions. Runs on the simulator only (written on
 * Linux, where it is compiled and never run).
 */
class IosFillUnlockStoreTest {
    private val fm get() = NSFileManager.defaultManager

    private fun scratch(): String {
        val dir = NSTemporaryDirectory() + "andvari-fill-unlock-" + NSUUID().UUIDString
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        return dir
    }

    private fun drop(dir: String) {
        fm.removeItemAtPath(dir, error = null)
    }

    private fun bytes(n: Int, seed: Int): ByteArray = ByteArray(n) { (it * 31 + seed).toByte() }

    @Test
    fun aWriteIsReadBackWholeAndASecondWriteReplacesIt() {
        val dir = scratch()
        try {
            val path = "$dir/record.json"
            val store = FileFillUnlock(path, FileClasses.OPEN_OR_NEW)
            assertNull(store.read())
            val one = bytes(40, 1)
            assertTrue(store.write(one))
            assertContentEquals(one, store.read())
            val two = bytes(9, 2)
            assertTrue(store.write(two))
            assertContentEquals(two, store.read())
            assertFalse(fm.fileExistsAtPath("$path.tmp"))
        } finally {
            drop(dir)
        }
    }

    @Test
    fun aDeleteLeavesNothingAndAnswersTrue() {
        val dir = scratch()
        try {
            val path = "$dir/record.json"
            val store = FileFillUnlock(path, FileClasses.OPEN_OR_NEW)
            assertTrue(store.write(bytes(16, 3)))
            assertTrue(store.delete())
            assertNull(store.read())
            assertFalse(fm.fileExistsAtPath(path))

            // Nothing there: still true.
            assertTrue(store.delete())

            // A temporary file a write left behind goes with the delete.
            assertTrue(fm.createFileAtPath("$path.tmp", contents = bytes(4, 4).toNSData(), attributes = null))
            assertTrue(store.delete())
            assertFalse(fm.fileExistsAtPath("$path.tmp"))
            assertFalse(fm.fileExistsAtPath(path))
        } finally {
            drop(dir)
        }
    }

    @Test
    fun aWriteMakesItsFolderAndAnUnwritablePathAnswersFalse() {
        val dir = scratch()
        try {
            val deep = FileFillUnlock("$dir/a/b/record.json", FileClasses.OPEN_OR_NEW)
            val one = bytes(12, 5)
            assertTrue(deep.write(one))
            assertContentEquals(one, deep.read())

            // A path under a plain file: no folder can be made there.
            assertTrue(fm.createFileAtPath("$dir/plain", contents = bytes(3, 6).toNSData(), attributes = null))
            val blocked = FileFillUnlock("$dir/plain/record.json", FileClasses.OPEN_OR_NEW)
            assertFalse(blocked.write(bytes(8, 7)))
            assertNull(blocked.read())
            assertTrue(blocked.delete())
        } finally {
            drop(dir)
        }
    }

    @Test
    fun theWrittenFileIsExcludedFromBackup() {
        val dir = scratch()
        try {
            val path = "$dir/record.json"
            assertTrue(FileFillUnlock(path, FileClasses.OPEN_OR_NEW).write(bytes(10, 8)))
            val values = NSURL.fileURLWithPath(path).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), error = null)
            val excluded = values?.get(NSURLIsExcludedFromBackupKey)
            assertTrue(excluded == true || (excluded as? NSNumber)?.boolValue == true, "$excluded")
        } finally {
            drop(dir)
        }
    }
}
