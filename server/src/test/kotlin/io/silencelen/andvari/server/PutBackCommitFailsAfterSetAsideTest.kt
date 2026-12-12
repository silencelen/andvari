package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.BackupFixture.startRefusal
import io.silencelen.andvari.server.PutBackWorld.RESTORED
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `andvari admin restored` whose last step, the COMMIT, fails after the set-aside already moved a file: the act is rolled
 * back and the database is as it was, still refused, but the moved file stays in the set-aside folder. The run says so
 * (not "nothing was changed"), and a run after the cause is gone finishes and counts that file as set aside by an
 * earlier run.
 *
 * The COMMIT fails by SQLite's own check, with no hook in the product: the test adds to the put-back database a foreign
 * key checked at the commit (DEFERRABLE INITIALLY DEFERRED) that the run's own row of `changes` (the jump) breaks
 * through a trigger. The run has foreign keys on, so SQLite refuses the COMMIT and the transaction stays open for the
 * rollback. Removing those three objects is the fix before the run again.
 */
class PutBackCommitFailsAfterSetAsideTest {
    /** Every file in [dir] by name, with its bytes. */
    private fun files(dir: File): Map<String, List<Byte>> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    /** Runs [statements] on the stopped database [db], one by one. */
    private fun onDatabase(db: File, vararg statements: String) {
        connect(db).use { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } }
    }

    @Test
    fun restored_whoseCommitFailsAfterTheSetAside_saysTheFileStaysThere_andARunAgainCountsItAsEarlier() {
        val s = server()
        val blobs = File(config(s).blobDir).also { it.mkdirs() }
        nightly(s)
        // One file no row of the snapshot names, in the blobs folder.
        val x = uuid()
        val xBytes = TestKit.crypto.randomBytes(64).also { File(blobs, x).writeBytes(it) }.toList()
        putBack(s)
        onDatabase(
            s.db,
            "CREATE TABLE commit_breaker_parent(id INTEGER PRIMARY KEY)",
            "CREATE TABLE commit_breaker(pid INTEGER REFERENCES commit_breaker_parent(id) DEFERRABLE INITIALLY DEFERRED)",
            "CREATE TRIGGER commit_breaker_on_jump AFTER INSERT ON changes WHEN NEW.kind='counter' " +
                "BEGIN INSERT INTO commit_breaker(pid) VALUES(1); END",
        )
        assertEquals("header 1/1", header(s.db), "precondition: the put-back database is still in rollback mode")
        val unclaimed = PutBackSeam.unclaimedFolder(s)

        val r = restored(s)
        assertNotEquals(0, r.code, "`$RESTORED` must fail when its COMMIT fails; it went on:\n${r.out}\n${r.err}")
        assertTrue("the run failed (" in r.err, "the run says it failed: ${r.err}")
        assertTrue(
            "), and the database is back as it was, so the server still won't start. 1 file that isn't attached to " +
                "anything in the snapshot was already moved to ${unclaimed.path} and stays there. Run `andvari admin " +
                "restored` again (it's safe to run again)" in r.err,
            "the run says the file was moved, where, and that a run again is safe: ${r.err}",
        )
        assertFalse("nothing was changed" in r.err, "a run that moved a file never says nothing was changed: ${r.err}")
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
        assertTrue(RESTORED in (startRefusal(s.db) ?: ""), "the start still refuses the put-back snapshot")
        assertEquals(mapOf(x to xBytes), files(unclaimed), "the moved file is in the set-aside folder, with its bytes")
        assertFalse(File(blobs, x).exists(), "and not in the blobs folder")

        // The cause removed, the command runs again and finishes; the file is counted as set aside by an earlier run.
        onDatabase(s.db, "DROP TRIGGER commit_breaker_on_jump", "DROP TABLE commit_breaker", "DROP TABLE commit_breaker_parent")
        val again = restored(s)
        assertEquals(0, again.code, "${again.out} ${again.err}")
        assertTrue(PutBackSeam.saysMoved(again.out, 0), "the run again moved nothing: ${again.out}")
        assertTrue(
            again.out.lines().any {
                it == "  1 more file in ${unclaimed.path} was set aside by an earlier run, perhaps of another backup"
            },
            "the file the failed run moved is said apart: ${again.out}",
        )
        assertEquals(mapOf(x to xBytes), files(unclaimed), "nothing removed or written over")
        assertEquals("header 2/2", header(s.db), "the finished run switched the database to write-ahead mode")
    }
}
