package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.NIGHT_1
import io.silencelen.andvari.server.BackupFixture.Server
import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.exists
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.services
import io.silencelen.andvari.server.PutBackWorld.state
import java.io.File
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * After a restore the blobs folder can hold attachment files that were uploaded after the snapshot: the database put
 * back has no row for them, and they are the server's only copy (a device's backup file holds no attached files, while
 * the item documents on the devices still hold each file's key). The hourly sweep removes a file no row names once it
 * is a day old, so the first sweep after the restore would destroy them.
 *
 * Pinned here: `andvari admin restored` moves every file in the blobs folder that no attachment row names into a folder
 * of its own beside it ([PutBackSeam.UNCLAIMED_FOLDER]), deletes none, says how many it moved, and leaves every file a
 * row names in place; after the restore, a sweep past the grace leaves the moved files where they are. Controls: a file
 * a row names is untouched; a refused run moves nothing.
 */
class PutBackUnclaimedFilesTest {
    private val day = Clock.DAY_MS

    private fun blobs(s: Server): File = File(config(s).blobDir).also { it.mkdirs() }

    /** An attachment row for [id], as an upload stores it (the sweep reads only the id, the item and the time). */
    private fun row(c: Connection, id: String) {
        c.exec(
            "INSERT INTO attachments(attachmentId,itemId,vaultId,size,sha256,header,createdAt) VALUES(?,?,?,?,?,?,?)",
            id, uuid(), uuid(), 64, sha256Hex(id), "AAAA", NIGHT_1,
        )
    }

    /** A file of 64 random bytes under the name [id] in [dir]; its bytes. */
    private fun file(dir: File, id: String): ByteArray = TestKit.crypto.randomBytes(64).also { File(dir, id).writeBytes(it) }

    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    /**
     * A file with a row in the snapshot, and a file uploaded after the snapshot (its row only in the replaced database,
     * the file two days old by the time the sweep runs): `andvari admin restored` moves the second to the unclaimed
     * folder with its bytes, says so, keeps the first in place, and deletes nothing; a sweep past the grace leaves it
     * there.
     */
    @Test
    fun restored_movesEveryFileNoRowNames_toTheUnclaimedFolder_andTheSweepNeverReachesIt() {
        val s = server()
        val blobs = blobs(s)
        val named = uuid()
        val namedBytes = file(blobs, named)
        connect(s.db).use { row(it, named) }
        val late = uuid()
        var lateBytes = ByteArray(0)
        nightly(s) {
            lateBytes = file(blobs, late)
            assertTrue(File(blobs, late).setLastModified(NIGHT_1 - day))
            connect(s.db).use { row(it, late) }
        }
        putBack(s)
        val before = files(blobs)
        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")

        val unclaimed = PutBackSeam.unclaimedFolder(s)
        assertTrue(File(unclaimed, late).isFile, "the file no row names is moved to ${unclaimed.path}: ${r.out}")
        assertContentEquals(lateBytes, File(unclaimed, late).readBytes(), "with its bytes")
        assertFalse(exists(File(blobs, late)), "and is no longer in the blobs folder")
        assertTrue(PutBackSeam.saysMoved(r.out, 1), "the command says how many files it moved: ${r.out}")
        assertContentEquals(namedBytes, File(blobs, named).readBytes(), "the file a row names stays in place")
        assertFalse(exists(File(unclaimed, named)))
        assertEquals(before, files(blobs) + files(unclaimed), "no file deleted, none renamed, no byte changed")

        // A sweep past the grace, on the restored server.
        s.at(NIGHT_1 + 3 * day)
        val svc = services(s)
        try {
            assertEquals(day, PutBackSeam.graceMs(svc), "the grace is one day")
            PutBackSeam.sweepFiles(svc)
        } finally {
            svc.close()
        }
        assertContentEquals(lateBytes, File(unclaimed, late).readBytes(), "the moved file is still there after a sweep past the grace")
    }

    /** Control: after `andvari admin restored`, every file a row names is where it was, with its bytes, and nothing is moved. */
    @Test
    fun control_restored_leavesEveryFileARowNames_inPlace() {
        val s = server()
        val blobs = blobs(s)
        val ids = (1..3).map { uuid() }
        val bytes = ids.associateWith { file(blobs, it) }
        connect(s.db).use { c -> ids.forEach { row(c, it) } }
        nightly(s)
        putBack(s)
        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        for (id in ids) assertContentEquals(bytes.getValue(id), File(blobs, id).readBytes(), "$id stays in place")
        assertEquals(emptyMap(), files(PutBackSeam.unclaimedFolder(s)), "nothing moved")
    }

    /** Control: a run of `andvari admin restored` that refuses (a file left beside the database) moves no file and changes no byte. */
    @Test
    fun control_aRefusedRun_movesNothing() {
        val s = server()
        val blobs = blobs(s)
        val late = uuid()
        nightly(s) { file(blobs, late) }
        putBack(s)
        assertTrue(File(s.db.path + "-shm").createNewFile(), "a file left beside the database")
        val before = state(s)
        val r = restored(s)
        assertEquals(1, r.code, "${r.out} ${r.err}")
        assertEquals(before, state(s), "no file moved, no byte changed")
        assertFalse(exists(PutBackSeam.unclaimedFolder(s)))
    }
}
