package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.Server
import io.silencelen.andvari.server.BackupFixture.exists
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.BackupFixture.startRefusal
import io.silencelen.andvari.server.PutBackWorld.RESTORED
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.state
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `andvari admin restored` sets aside the files no attachment row of the put-back database names before it keeps
 * anything: where it cannot (the folder beside the blobs folder cannot be made, or a file cannot be moved into it), the
 * hourly sweep would later remove those files, so the run stops. It exits non-zero, says which folder to fix and that
 * the command is safe to run again, and switches nothing: the database is still in rollback mode, byte for byte as it
 * was, so the start still refuses it, and every file is still in the blobs folder. A run after the folder is fixed
 * succeeds and sets the files aside.
 *
 * The folder cannot be made because the folder that holds the blobs folder cannot be written. The command runs as a
 * process of its own through [BackupFixture.withoutOverride], so that the folder's mode binds it also when the tests
 * run as root (root otherwise writes past a folder's mode).
 */
class PutBackSetAsideFailsTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    private fun mode(dir: File, mode: String) {
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString(mode))
    }

    /** `andvari admin restored` on [s] as the host runs it, in a process of its own bound by every file's mode. */
    private fun restoredAsTheServersUser(s: Server): BackupFixture.Ran =
        BackupFixture.process("admin", "restored", "--env-file", s.env.path, before = BackupFixture.withoutOverride())

    @Test
    fun restored_thatCannotSetTheFilesAside_exitsNonZero_switchesNothing_andARunAfterTheFixSucceeds() {
        val s = server()
        // The blobs folder in a folder of its own, outside the data folder: only the set-aside needs that folder written.
        val parent = File(BackupFixture.newFolder("blobs-parent"), "srv").also { assertTrue(it.mkdirs()) }
        val blobs = File(parent, "blobs").also { assertTrue(it.mkdirs()) }
        HostCli.editEnvFile(s.env, mapOf("ANDVARI_BLOB_DIR" to blobs.path))
        assertEquals(blobs.path, config(s).blobDir, "precondition: the settings name the blobs folder")
        nightly(s) {
            for (i in 1..2) File(blobs, uuid()).writeBytes(TestKit.crypto.randomBytes(64))
        }
        putBack(s)
        val unclaimed = PutBackSeam.unclaimedFolder(s)
        assertEquals(parent.absoluteFile, unclaimed.absoluteFile.parentFile, "precondition: the set-aside folder is beside the blobs folder")
        val filesBefore = files(blobs)
        assertEquals(2, filesBefore.size, "precondition: two files no row of the snapshot names")
        val before = state(s)

        mode(parent, "r-xr-xr-x")
        val r = try {
            restoredAsTheServersUser(s)
        } finally {
            mode(parent, "rwxr-xr-x")
        }
        assertNotEquals(0, r.code, "`$RESTORED` must fail when it cannot set the files aside; it went on:\n${r.out}\n${r.err}")
        val folder = unclaimed.path
        assertTrue(
            "could not set aside 2 files that aren't attached to anything in the snapshot into $folder (" in r.err,
            "the command says which files it could not set aside, and where: ${r.err}",
        )
        assertTrue(
            "). The restore isn't finished, so the server still won't start: make $folder a folder andvari can write to, " +
                "with room on the disk, then run `andvari admin restored` again (it's safe to run again)" in r.err,
            "the command says what to fix and that it is safe to run again: ${r.err}",
        )
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
        assertEquals(filesBefore, files(blobs), "every file is still in the blobs folder, with its bytes")
        assertFalse(exists(unclaimed), "no set-aside folder was made")
        assertTrue(RESTORED in (startRefusal(s.db) ?: ""), "the start still refuses the put-back snapshot")

        // The folder fixed, the command runs again and finishes.
        val again = restored(s)
        assertEquals(0, again.code, "${again.out} ${again.err}")
        assertTrue(PutBackSeam.saysMoved(again.out, 2), "the run after the fix says how many files it moved: ${again.out}")
        assertEquals(filesBefore, files(unclaimed), "every file is in the set-aside folder, with its bytes")
        assertEquals(emptyMap(), files(blobs), "and none is left in the blobs folder")
        assertEquals("header 2/2", header(s.db), "the finished run switched the database to write-ahead mode")
    }
}
