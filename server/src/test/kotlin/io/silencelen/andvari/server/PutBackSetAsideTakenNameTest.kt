package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.exists
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The same restore done twice: `andvari admin restored` set a file aside into the folder beside the blobs folder, then
 * the snapshot is put back again and the same file comes back into the blobs folder. The second run does not stop on
 * the name already taken there: the returning file is kept under the next free name (`<name>.1`, or `<name>.2` when
 * that one is taken too), the file already there keeps its bytes, the run says how many files it kept under new names,
 * and no file is removed or written over.
 */
class PutBackSetAsideTakenNameTest {
    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    /** A file of 64 random bytes under the name [name] in [dir]; its bytes. */
    private fun file(dir: File, name: String): List<Byte> =
        TestKit.crypto.randomBytes(64).also { File(dir, name).writeBytes(it) }.toList()

    @Test
    fun restored_doneAgain_keepsAReturningFileUnderTheNextFreeName_andOverwritesNothing() {
        val s = server()
        val blobs = File(config(s).blobDir).also { it.mkdirs() }
        nightly(s)
        val x = uuid()
        val y = uuid()
        // Two files no row of the snapshot names, set aside by the first run.
        file(blobs, x)
        file(blobs, y)
        putBack(s)
        val first = restored(s)
        assertEquals(0, first.code, "${first.out} ${first.err}")
        val unclaimed = PutBackSeam.unclaimedFolder(s)
        assertEquals(setOf(x, y), files(unclaimed).keys, "precondition: the first run set both files aside")
        // A file already under the first free name of one of them.
        file(unclaimed, "$y.1")
        val heldBefore = files(unclaimed)

        // The restore done again from the same snapshot: the database put back, and both files back in the blobs folder.
        putBack(s)
        val xBack = file(blobs, x)
        val yBack = file(blobs, y)
        val again = restored(s)
        assertEquals(0, again.code, "a name already taken must not stop the run:\n${again.out}\n${again.err}")

        val held = files(unclaimed)
        for ((name, bytes) in heldBefore) assertEquals(bytes, held[name], "$name keeps its bytes")
        assertEquals(xBack, held["$x.1"], "the returning file is kept under the next free name")
        assertEquals(yBack, held["$y.2"], "and under the one after it when that one is taken too")
        assertEquals(heldBefore.keys + setOf("$x.1", "$y.2"), held.keys, "no other file is added, and none is removed")
        assertFalse(exists(File(blobs, x)) || exists(File(blobs, y)), "no file is left in the blobs folder")
        assertTrue(
            again.out.lines().any {
                it == "  2 of them had the same name as a file already in ${unclaimed.path}, so they were kept under new names " +
                    "ending in .1, .2 and so on"
            },
            "the run says how many files it kept under new names:\n${again.out}",
        )
        assertEquals("header 2/2", header(s.db), "the finished run switched the database to write-ahead mode")
    }
}
