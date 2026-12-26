package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.Server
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
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `andvari admin restored` that can move some of the files no row names but not one of them: it exits non-zero and
 * keeps nothing, so the database is byte for byte as it was and still refused; the files it moved are in the folder
 * beside the blobs folder and the one it could not move is still in the blobs folder, none lost. Once that file can be
 * moved, a run again finishes; the number it prints counts the files that run moved, and a line of its own says how many
 * an earlier run (the stopped one) had set aside. The stop names the file in the blobs folder that could not be moved and
 * that folder, as the failure is there.
 *
 * The one file belongs to another user, in a blobs folder of that user where only a file's owner may move it out (the
 * sticky mode).
 * The command runs as a process of its own as root without the capabilities that pass over a folder's or a file's mode
 * or owner, so that the file's owner binds it as it binds the server's user.
 */
class PutBackSetAsidePartialTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    /** `andvari admin restored` on [s] in a process of its own as root, bound by every folder's and file's mode and owner. */
    private fun restoredBound(s: Server): BackupFixture.Ran =
        BackupFixture.process(
            "admin", "restored", "--env-file", s.env.path,
            before = listOf(
                "setpriv",
                "--inh-caps=-dac_override,-dac_read_search,-fowner",
                "--bounding-set=-dac_override,-dac_read_search,-fowner",
            ),
        )

    @Test
    fun restored_thatCannotMoveOneFile_keepsNothing_losesNoFile_namesTheFile_andTheRunAfterCountsItsOwnMoves() {
        assumeTrue("a file of another user needs root to make", Files.getAttribute(Path.of("/proc/self"), "unix:uid") == 0)
        val s = server()
        // The blobs folder outside the data folder, so that the data folder holds only what the database changes.
        val parent = File(BackupFixture.newFolder("blobs-parent"), "srv").also { assertTrue(it.mkdirs()) }
        val blobs = File(parent, "blobs").also { assertTrue(it.mkdirs()) }
        HostCli.editEnvFile(s.env, mapOf("ANDVARI_BLOB_DIR" to blobs.path))
        nightly(s)
        val ids = List(3) { uuid() }.sorted()
        for (id in ids) File(blobs, id).writeBytes(TestKit.crypto.randomBytes(64))
        putBack(s)
        val all = files(blobs)
        val before = state(s)

        // The middle one by name, so that files before and after it are moved.
        val held = File(blobs, ids[1]).toPath()
        Files.setAttribute(held, "unix:uid", 65534)
        Files.setPosixFilePermissions(held, PosixFilePermissions.fromString("rw-------"))
        // A folder of the other user, open to all to write in, where only a file's owner (or the folder's) moves it out.
        Files.setAttribute(blobs.toPath(), "unix:uid", 65534)
        Files.setAttribute(blobs.toPath(), "unix:mode", "1777".toInt(8))
        val r = restoredBound(s)
        assertNotEquals(0, r.code, "`$RESTORED` must fail when a file cannot be moved; it went on:\n${r.out}\n${r.err}")
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
        assertTrue(RESTORED in (startRefusal(s.db) ?: ""), "the start still refuses the put-back snapshot")
        val unclaimed = PutBackSeam.unclaimedFolder(s)
        assertEquals(all, files(blobs) + files(unclaimed), "no file lost, no byte changed:\n${r.err}")
        assertEquals(setOf(ids[1]), files(blobs).keys, "only the file that could not be moved is left in the blobs folder")
        // The failure is the file in the blobs folder, which the command may not read: the line names that file and the
        // blobs folder, and sends the operator there, not to the set-aside folder, which was written to as it should be.
        val blobsPath = blobs.absoluteFile.path
        assertTrue(
            "could not move ${ids[1]} out of $blobsPath (andvari isn't allowed to read or remove it). The restore isn't " +
                "finished, so the server still won't start: make sure andvari can read and remove the files in $blobsPath, " +
                "then run `andvari admin restored` again (it's safe to run again)" in r.err,
            "the command names the file it could not move out of the blobs folder, and what to fix there: ${r.err}",
        )
        assertTrue(unclaimed.path !in r.err, "the line does not send the operator to the set-aside folder: ${r.err}")

        // That file fixed, the command runs again and finishes.
        Files.setAttribute(held, "unix:uid", 0)
        val again = restored(s)
        assertEquals(0, again.code, "${again.out} ${again.err}")
        assertTrue(PutBackSeam.saysMoved(again.out, 1), "the count holds the files this run moved: ${again.out}")
        assertTrue(
            again.out.lines().any {
                it == "  2 more files in ${unclaimed.path} were set aside by an earlier run, perhaps of another backup"
            },
            "the files the stopped run moved are said on a line of their own:\n${again.out}",
        )
        assertEquals(all, files(unclaimed), "every file is in the set-aside folder, with its bytes")
        assertEquals(emptyMap(), files(blobs), "and none is left in the blobs folder")
    }
}
