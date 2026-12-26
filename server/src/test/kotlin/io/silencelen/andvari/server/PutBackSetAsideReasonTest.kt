package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * When `andvari admin restored` cannot set the files aside, its stop line gives the cause in plain words, so that the
 * operator fixes the right thing: a file in the place of the folder, or a folder the command may not write in.
 */
class PutBackSetAsideReasonTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** The end of the stop line, after the cause, for the folder [folder]. */
    private fun advice(folder: File): String =
        "). The restore isn't finished, so the server still won't start: make ${folder.path} a folder andvari can write to, " +
            "with room on the disk, then run `andvari admin restored` again (it's safe to run again)"

    @Test
    fun restored_whereAFileStandsInThePlaceOfTheFolder_saysSo() {
        val s = server()
        val blobs = File(config(s).blobDir).also { it.mkdirs() }
        nightly(s)
        File(blobs, uuid()).writeBytes(TestKit.crypto.randomBytes(64))
        putBack(s)
        val unclaimed = PutBackSeam.unclaimedFolder(s)
        unclaimed.writeBytes(TestKit.crypto.randomBytes(16))
        val r = restored(s)
        assertNotEquals(0, r.code, "${r.out} ${r.err}")
        assertTrue(
            "1 file that isn't attached to anything in the snapshot into ${unclaimed.path} (it's a file, not a folder" + advice(unclaimed) in r.err,
            "the stop line says that a file stands where the folder should be:\n${r.err}",
        )
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
    }

    @Test
    fun restored_thatMayNotWriteTheFolder_saysSo() {
        val s = server()
        val parent = File(BackupFixture.newFolder("blobs-parent"), "srv").also { assertTrue(it.mkdirs()) }
        val blobs = File(parent, "blobs").also { assertTrue(it.mkdirs()) }
        HostCli.editEnvFile(s.env, mapOf("ANDVARI_BLOB_DIR" to blobs.path))
        nightly(s)
        File(blobs, uuid()).writeBytes(TestKit.crypto.randomBytes(64))
        putBack(s)
        val unclaimed = PutBackSeam.unclaimedFolder(s)
        Files.setPosixFilePermissions(parent.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        val r = try {
            BackupFixture.process("admin", "restored", "--env-file", s.env.path, before = BackupFixture.withoutOverride())
        } finally {
            Files.setPosixFilePermissions(parent.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        }
        assertNotEquals(0, r.code, "${r.out} ${r.err}")
        assertTrue(
            "1 file that isn't attached to anything in the snapshot into ${unclaimed.path} (andvari isn't allowed to write there" +
                advice(unclaimed) in r.err,
            "the stop line says that the command may not write there:\n${r.err}",
        )
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
    }
}
