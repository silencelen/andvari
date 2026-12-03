package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.io.RandomAccessFile
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The phone's copy at rest (Android's own SQLite) when its file is damaged, by a power loss or a fault of the flash:
 * neither opening the copy nor reading its mark of a stop deletes the file or its journal files. The platform's
 * default answer to a damaged database is to delete it and open a fresh empty one, which would lose the queue of
 * changes not yet sent and the mark, and make the mark read "not stopped". A file that cannot be read stays as it was
 * and reads as unknown, as on the desktop. Where no file is there, the opening makes a fresh copy as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@ConscryptMode(ConscryptMode.Mode.OFF) // as AndroidCursorWindowTest says
class DamagedCopyKeptOnAndroidTest {
    private companion object {
        const val USER = "0a0a0a0a-0000-4000-8000-000000000001"
        const val VAULT = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        const val NAME = "vault-copy.db"

        /** The item engine's key of the stop's mark in a copy (`ItemStore.RESTORED_STOP`, internal to the shared code). */
        const val RESTORED_STOP = "restore.stopped"
    }

    private val dir: File = createTempDirectory("andvari-damaged").toFile()

    /** The copies of [dir]; their removal is never needed here and answers that nothing was removed. */
    private val files = SqliteVaultCacheFiles(dir.absolutePath) { false }

    private fun at(suffix: String = "") = File(dir, NAME + suffix)

    private fun garbage(size: Int, seed: Int): ByteArray = Random(seed).nextBytes(size)

    /**
     * 4 KB of garbage at the copy's path. No -wal is put beside it: one of garbage holds no frame SQLite can read, and
     * SQLite itself drops such a -wal when the connection that tried the file closes, on every platform.
     */
    private fun garbageCopy(): ByteArray {
        val main = garbage(4096, 1)
        at().writeBytes(main)
        return main
    }

    private fun queued(id: String) = Mutation(id, "put", "11111111-1111-4111-8111-000000000001", VAULT, 7, ItemUpload(1, emptyList(), "up-$id"))

    /** A real copy with the mark of a stop and one queued change, closed. */
    private fun goodCopy() {
        val cache = files.open(NAME, USER)
        try {
            cache.setClientState(RESTORED_STOP, "0 1000000000")
            cache.enqueue(queued("m-1"))
        } finally {
            cache.close()
        }
    }

    @Test
    fun readingTheMarkOfAGarbageFileKeepsItAndAnswersUnknown() {
        val main = garbageCopy()
        val mark = files.stopMarkedAt(NAME)
        assertNotEquals(false, mark, "a file that cannot be read never reads as not stopped")
        assertEquals(null, mark, "it reads as unknown")
        assertTrue(at().exists(), "the file stays")
        assertContentEquals(main, at().readBytes(), "byte for byte")
    }

    @Test
    fun openingAGarbageFileThrowsAndKeepsIt() {
        val main = garbageCopy()
        assertFails { files.open(NAME, USER).close() }
        assertTrue(at().exists(), "the file stays")
        assertContentEquals(main, at().readBytes(), "byte for byte")
    }

    @Test
    fun aWalLeftByAStopPartWayIsReadNotDropped() {
        // The copy's files as a power loss leaves them: the change is in the -wal, not yet in the database file.
        val cache = files.open(NAME, USER)
        val main: ByteArray
        val wal: ByteArray
        try {
            cache.setClientState(RESTORED_STOP, "0 1000000000")
            cache.enqueue(queued("m-1"))
            main = at().readBytes()
            wal = at("-wal").readBytes()
        } finally {
            cache.close()
        }
        assertTrue(wal.isNotEmpty(), "the change was in the -wal")
        at().writeBytes(main)
        at("-wal").writeBytes(wal)
        assertEquals(true, files.stopMarkedAt(NAME), "the mark in the -wal reads")
        val again = files.open(NAME, USER)
        try {
            assertEquals(listOf("m-1"), again.pending().map { it.mutationId }, "the queued change in the -wal is there")
        } finally {
            again.close()
        }
    }

    @Test
    fun withNoFileTheOpeningMakesAFreshCopy() {
        assertFalse(at().exists())
        val cache = files.open(NAME, USER)
        try {
            assertTrue(cache.pending().isEmpty(), "a fresh copy holds nothing")
        } finally {
            cache.close()
        }
        assertTrue(at().exists(), "the copy is made")
        assertEquals(false, files.stopMarkedAt(NAME), "and carries no mark")
    }

    @Test
    fun aGoodCopyOpensWithItsQueuedChange() {
        goodCopy()
        assertEquals(true, files.stopMarkedAt(NAME), "its mark reads")
        val cache = files.open(NAME, USER)
        try {
            assertEquals(listOf("m-1"), cache.pending().map { it.mutationId }, "the queued change is there")
        } finally {
            cache.close()
        }
    }

    @Test
    fun aDamagedPageBehindAGoodHeaderKeepsTheFileAndReadsUnknown() {
        goodCopy()
        val f = at()
        val header = f.readBytes()
        val pageSize = ((header[16].toInt() and 0xff) shl 8) or (header[17].toInt() and 0xff)
        assertTrue(pageSize >= 512 && f.length() > pageSize, "a header and at least one page more")
        RandomAccessFile(f, "rw").use {
            it.seek(pageSize.toLong())
            it.write(garbage((f.length() - pageSize).toInt(), 3))
        }
        val damaged = f.readBytes()
        assertEquals(null, files.stopMarkedAt(NAME), "the mark cannot be read")
        assertContentEquals(damaged, f.readBytes(), "the file stays byte for byte")
        assertFails { files.open(NAME, USER).close() }
        assertContentEquals(damaged, f.readBytes(), "opening it keeps it byte for byte")
    }

    @Test
    fun aFileCutToNothingIsNotDeleted() {
        at().writeBytes(ByteArray(0))
        // SQLite reads a file of no bytes as an empty database: it holds no mark, so the mark reads as not stopped
        // (as on the desktop), and the file stays.
        assertEquals(false, files.stopMarkedAt(NAME))
        assertTrue(at().exists(), "the file stays")
    }
}
