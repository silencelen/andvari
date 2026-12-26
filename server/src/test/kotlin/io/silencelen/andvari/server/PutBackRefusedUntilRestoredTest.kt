package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.Server
import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.copyAside
import io.silencelen.andvari.server.BackupFixture.exists
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.newFolder
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.BackupFixture.stoppedWriter
import io.silencelen.andvari.server.PutBackWorld.RESTORED
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import io.silencelen.andvari.server.PutBackWorld.tool
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A put-back nightly snapshot is in rollback mode; a database a running server has had open is always in write-ahead
 * mode. So the server can tell a put-back snapshot that `andvari admin restored` never ran on, and it must not serve
 * one: devices that synced after the snapshot would see no jump of the change counter, and where the snapshot's rules
 * forbid offline copies, each app's policy wipe would delete items the server had acknowledged after the snapshot.
 *
 * Pinned here: the server's start, and every command of the tool that opens the database, refuse a database that holds
 * anything and whose header does not say write-ahead mode, with one line that names `andvari admin restored`, and leave
 * every byte of the data folder and the settings file as it was. `andvari admin restored` takes such a file, and once it
 * has run the start and the other commands proceed. Controls: a new or empty database starts; a database a running
 * server left (its own write-ahead file beside it) starts with every save; a stopped run's own journal is taken back by
 * one opening, as the guide says, and the restore then goes through.
 */
class PutBackRefusedUntilRestoredTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** Every command of the tool that opens the database through the server's `Db`, as the operator types them. */
    private fun everyCommand(s: Server): List<List<String>> = listOf(
        listOf("admin", "status"), listOf("admin", "accounts"), listOf("admin", "operator"), listOf("admin", "audit"),
        listOf("admin", "disable", "bob@example.com"), listOf("admin", "enable", "bob@example.com"),
        listOf("admin", "signup", "open"), listOf("admin", "signup", "cap", "5"),
        listOf("admin", "quota", "--account", "bob@example.com", "--items", "5"),
        listOf("admin", "enrol-link"), listOf("admin", "setup-link"), listOf("admin", "reset-instance-identity"),
        listOf("setup", "--status"), listOf("setup", "--reset-setup"),
    ).map { it + listOf("--env-file", s.env.path) }

    /** A stopped server folder of this build whose database is its own nightly snapshot, put back as the guide says. */
    private fun putBackServer(): Server = server().also { s ->
        nightly(s)
        putBack(s)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Refused until `andvari admin restored` has run
    // ---------------------------------------------------------------------------------------------------------------

    /** The server's real start on a put-back snapshot: refused in one line that names the command, every byte as it was. */
    @Test
    fun theStart_refusesAPutBackSnapshot_namesTheCommand_andChangesNoByte() {
        val s = putBackServer()
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse a put-back snapshot that `$RESTORED` never ran on; it served it:\n$started")
        assertEquals(1, started.code, "$started")
        assertTrue(RESTORED in started.refusal, "the refusal names the command to run: $started")
        assertFalse("\tat " in started.toString(), "no stack trace: $started")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
        assertEquals("header 1/1", header(s.db))
    }

    /** The server's own `Db`, which the start opens: the same refusal, as the start's refusal type, before any change. */
    @Test
    fun theServersDb_refusesAPutBackSnapshot_beforeItSwitchesTheMode() {
        val s = putBackServer()
        val before = state(s)
        val failure = runCatching { Db(s.db.path).close() }.exceptionOrNull()
        assertNotNull(failure, "the server's Db must refuse a put-back snapshot that `$RESTORED` never ran on; it opened it")
        assertIs<IncompatibleDatabase>(failure, "the start's refusal type, which the start says in one line: $failure")
        assertTrue(RESTORED in (failure.message ?: ""), "${failure.message}")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    /**
     * Every command of the tool that opens the database: refused in one line that names the command, exit 1, every byte
     * as it was. A command that opened it first would switch the put-back file to write-ahead mode, after which neither
     * the start nor `andvari admin restored` could tell it from a database a server ran on.
     */
    @Test
    fun everyCommandThatOpensTheDatabase_refusesAPutBackSnapshot_andChangesNoByte() {
        val s = server()
        nightly(s)
        for (argv in everyCommand(s)) {
            putBack(s)
            val before = state(s)
            val r = tool(*argv.toTypedArray())
            assertTrue(RESTORED in r.err, "$argv must refuse a put-back snapshot and name `$RESTORED`: exit ${r.code}, out ${r.out}, err ${r.err}")
            assertEquals(1, r.code, "$argv: ${r.out} ${r.err}")
            assertEquals(1, r.err.trim().lines().size, "$argv: one line, no stack trace: ${r.err}")
            assertEquals(before, state(s), "$argv: the data folder and the settings file are byte for byte as they were")
        }
    }

    /** Control: `andvari admin backup` on a put-back snapshot refuses already (its header rule) and changes nothing. */
    @Test
    fun control_theBackupCommand_refusesAPutBackSnapshot_andChangesNoByte() {
        val s = putBackServer()
        val before = state(s)
        assertNotNull(BackupFixture.backup(s), "the backup command refuses a database whose header does not say write-ahead mode")
        assertEquals(before, state(s))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // After `andvari admin restored`
    // ---------------------------------------------------------------------------------------------------------------

    /** Control: `andvari admin restored` takes the put-back snapshot; then the start and the other commands proceed. */
    @Test
    fun control_afterRestored_theStartAndTheOtherCommandsProceed() {
        val s = putBackServer()
        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        Db(s.db.path).close()
        val status = tool("admin", "status", "--env-file", s.env.path)
        assertEquals(0, status.code, "${status.out} ${status.err}")
        val started = start(s)
        assertTrue(started.listened, "the start proceeds after `$RESTORED`:\n$started")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Controls: what starts today starts after the change
    // ---------------------------------------------------------------------------------------------------------------

    /** Control: a new database (no file) and an empty file start, and setup makes an instance. */
    @Test
    fun control_aNewOrEmptyDatabase_starts() {
        Db(File(newFolder("new"), "andvari.db").path).close()
        val empty = File(newFolder("empty"), "andvari.db").also { assertTrue(it.createNewFile()) }
        Db(empty.path).close()
        val s = server()
        Db(s.db.path).close()
    }

    /**
     * Control: a database a running server left (write-ahead mode, its own write-ahead file beside it holding a save the
     * server committed): the server's `Db` opens it, and the save is there.
     */
    @Test
    fun control_aDatabaseARunningServerLeft_startsWithEverySave() {
        val s = server()
        BackupFixture.hold(s)
        val running = assertNotNull(s.holder, "the fixture holds the database as a running server does")
        running.exec("INSERT INTO meta(key,value) VALUES(?,?)", "saved by the running server", "1")
        val left = copyAside(s.db)
        BackupFixture.letGo(s)
        assertTrue(exists(File(left.path + "-wal")), "the running server's write-ahead file lies beside the copy")
        assertEquals("header 2/2", header(left))
        Db(left.path).use { db ->
            assertEquals("1", db.read { c -> c.queryOne("SELECT value FROM meta WHERE key=?", "saved by the running server") { it.getString(1) } })
        }
    }

    /**
     * Control, the guide's journal case: a put-back snapshot with the journal of a stopped run beside it. `andvari admin
     * restored` refuses it and changes nothing (as today). One opening by another command takes the stopped run back
     * (the journal is gone, its half-written rows are not in the file), as the guide and the restored command's own
     * line say; then `andvari admin restored` goes through and the start proceeds. A refusal that opened nothing would
     * leave the operator with no way on.
     */
    @Test
    fun control_aStoppedRunsJournal_isTakenBackByOneOpening_andTheRestoreThenGoesThrough() {
        val s = server()
        nightly(s)
        val stopped = stoppedWriter(s.nightly)
        putBack(s, stopped)
        Files.copy(File(stopped.path + "-journal").toPath(), File(s.db.path + "-journal").toPath())
        val before = state(s)
        val refused = restored(s)
        assertEquals(1, refused.code, "${refused.out} ${refused.err}")
        assertEquals(before, state(s), "the refused run changed no byte")

        tool("admin", "status", "--env-file", s.env.path)
        assertFalse(exists(File(s.db.path + "-journal")), "one opening takes the stopped run back")
        connect(copyAside(s.db)).use { c ->
            assertEquals("a row of the fixture", c.queryOne("SELECT value FROM meta WHERE key='fixture'") { it.getString(1) })
            assertEquals(0L, c.queryOne("SELECT COUNT(*) FROM meta WHERE key LIKE 'written in the stopped transaction%'") { it.getLong(1) })
        }

        val r = restored(s)
        assertEquals(0, r.code, "the restore goes through once the stopped run was taken back: ${r.out} ${r.err}")
        Db(s.db.path).close()
    }
}
