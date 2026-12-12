package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari admin restored` where the folder beside the blobs folder already holds files an earlier run set aside, files
 * no row of the put-back database names: the count line says only the files this run moved, and a line of its own under
 * it says how many were there already. Nothing in that folder is removed or written over.
 */
class PutBackSetAsideEarlierRunTest {
    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    /** A file of 64 random bytes under the name [name] in [dir]; its bytes. */
    private fun file(dir: File, name: String): List<Byte> =
        TestKit.crypto.randomBytes(64).also { File(dir, name).writeBytes(it) }.toList()

    @Test
    fun restored_withFilesFromAnEarlierRun_countsOnlyItsOwnMoves_andSaysTheEarlierOnesApart() {
        val s = server()
        val blobs = File(config(s).blobDir).also { it.mkdirs() }
        nightly(s)
        // One file no row of the snapshot names, in the blobs folder.
        val x = uuid()
        val xBytes = file(blobs, x)
        putBack(s)
        // Two files an earlier run set aside, which no row names either.
        val unclaimed = PutBackSeam.unclaimedFolder(s).also { assertTrue(it.mkdirs()) }
        file(unclaimed, uuid())
        file(unclaimed, uuid())
        val heldBefore = files(unclaimed)

        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        assertTrue(PutBackSeam.saysMoved(r.out, 1), "the count line says the one file this run moved:\n${r.out}")
        assertTrue(
            r.out.lines().any {
                it == "  2 more files in ${unclaimed.path} were set aside by an earlier run, perhaps of another backup"
            },
            "the files already there are said apart:\n${r.out}",
        )
        assertEquals(heldBefore + mapOf(x to xBytes), files(unclaimed), "nothing removed or written over, the moved file added")
    }
}
