package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.server.Db
import io.silencelen.andvari.server.HostCli
import io.silencelen.andvari.server.IncompatibleDatabase
import io.silencelen.andvari.server.RestoredStart
import io.silencelen.andvari.server.ServerBackup
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `andvari admin restored` where files lie beside the database, by what the database's header says. Where the header does not say write-ahead mode (a put-back nightly snapshot), or a
 * rollback journal is among the files, the command prints the line every caller prints, unchanged. Where the header
 * says write-ahead mode and no journal lies there (a database the server has run on, or a forbidden copy of a live
 * database put back), the command alone prints a line of its own, which tells those two apart for the operator and
 * sends the first to `andvari admin status`. Nothing is changed in either case.
 */
class RestoredSecondRunTest {
    private companion object {
        /** The line every caller prints where files lie beside the database (approved wording, unchanged). */
        const val TODAY =
            "Left over beside the database: andvari.db-wal and andvari.db-shm. If the server is running, stop the server (and " +
                "anything else that has the database open) first. Whatever left them there: move andvari.db-wal and " +
                "andvari.db-shm out of this folder and keep them; copy the backup's andvari.db into place again (copy it, never " +
                "move it, and keep the backup until the restore has worked); then run `andvari admin restored` again. If you no " +
                "longer have the backup's andvari.db, move nothing and do not start the server. Nothing was changed."

        /** The command's own line over a database whose header says write-ahead mode (approved wording). */
        const val NEW =
            "Left over beside the database: andvari.db-wal and andvari.db-shm. If the server is running, stop the server (and " +
                "anything else that has the database open) first. If you have just put a copy of andvari.db back and the " +
                "server has not run on it since, that copy is one of a live andvari.db, not a nightly snapshot, and these files " +
                "are the replaced database's: do not run `andvari admin status`; move andvari.db-wal and andvari.db-shm out of " +
                "this folder and keep them, copy the nightly snapshot into place as andvari.db (copy it, never move it, and " +
                "keep it until the restore has worked), then run `andvari admin restored` again. Otherwise the server has run " +
                "on this database and these files hold its last changes: move nothing and copy nothing; run `andvari admin " +
                "status` once, which takes them into the database, then run `andvari admin restored` again. Nothing was changed."

        const val BOTH = "andvari.db-wal and andvari.db-shm"

        /** A run of words found only in the command's own line. */
        const val ONLY_NEW = "Otherwise the server has run on this database"

        /** The command's own line, the files named as found. */
        fun new(vararg names: String) = "andvari: " + NEW.replace(BOTH, names.joinToString(" and "))

        /** The line every caller prints, the files named as found. */
        fun today(vararg names: String) = "andvari: " + RestoredStart.leftoverBeside("andvari.db", names.toList())
    }

    private fun sha(f: File): String =
        if (!f.exists()) "missing" else MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    /** The database [db] and every file SQLite keeps beside it, each with its hash ("missing" where it is not there). */
    private fun state(db: File): Map<String, String> = listOf("", "-wal", "-shm", "-journal").associate { db.name + it to sha(File(db.path + it)) }

    private fun <T> open(path: String, block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$path").use(block)

    private fun Connection.long(sql: String): Long = createStatement().use { st -> st.executeQuery(sql).use { it.next(); it.getLong(1) } }

    private fun Connection.text(sql: String): String = createStatement().use { st -> st.executeQuery(sql).use { it.next(); it.getString(1) } }

    /** A copy of [s] put back in a new directory of its own, with an environment file naming it; [extra] runs on the directory first. */
    private fun World.putBack(s: Snapshot, label: String, extra: (File) -> Unit = {}): Pair<File, File> {
        val dir = Files.createTempDirectory(server.dir.toPath(), label).toFile()
        val db = s.db.copyTo(File(dir, "andvari.db"))
        val blobs = File(dir, "blobs").apply { mkdirs() }
        s.blobs.copyRecursively(blobs, overwrite = true)
        extra(dir)
        val env = File(dir, "andvari.env")
        env.writeText(server.envFile.readText())
        HostCli.editEnvFile(env, mapOf("ANDVARI_DB" to db.path, "ANDVARI_BLOB_DIR" to blobs.path))
        return db to env
    }

    /** The running server's database, a nightly snapshot and a plain copy of its file taken at the same time, and then forty saves more. */
    private class Forty(val live: File, val snapshot: Snapshot, val copyOfLive: Snapshot)

    private suspend fun World.fortyAfterASnapshot(): Forty {
        operator()
        val a = account(member("alice"))
        val v = assertNotNull(a.personalVaultId)
        for (i in 1..3) assertNull(a.putItem(v, doc("before $i")).second)
        a.synced()
        val config = HostCli.configFrom(server.envFile)
        val live = File(config.dbPath)
        val snapshot = takeSnapshot()
        val copyDir = Files.createTempDirectory(server.dir.toPath(), "copyOfLive").toFile()
        val copy = live.copyTo(File(copyDir, "andvari.db"))
        for (i in 1..40) assertNull(a.putItem(v, doc("after $i")).second)
        a.synced()
        assertTrue(File(live.path + "-wal").length() > 0 && File(live.path + "-shm").exists(), "the running server's write-ahead file")
        return Forty(live, snapshot, Snapshot(copy, snapshot.blobs))
    }

    /** The running server's files named by [suffixes] (of `-wal`, `-shm`), copied beside the put-back file in [dir]. */
    private fun besideFrom(live: File, dir: File, vararg suffixes: String) {
        for (s in suffixes) Files.copy(File(live.path + s).toPath(), File(dir, "andvari.db$s").toPath())
    }

    /** A Java process of its own on this test's class path, running [main] with [args]. */
    private fun javaChild(main: String, vararg args: String): ProcessBuilder {
        val java = File(System.getProperty("java.home"), "bin/java").path
        return ProcessBuilder(listOf(java, "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", System.getProperty("java.class.path"), main) + args).redirectErrorStream(true)
    }

    /**
     * A nightly snapshot put back with the replaced database's two files beside it (the header says rollback mode): the
     * command prints today's line, unchanged, and so does `andvari admin status`; no byte of the database or of the files
     * changes; and today's way out followed (the files moved out and kept, the snapshot copied into place again) runs.
     */
    @Test fun aNightlySnapshotPutBackBesideTheReplacedDatabasesFilesGetsTodaysLineAndItsWayRuns() = world {
        val f = fortyAfterASnapshot()
        val (db, env) = putBack(f.snapshot, "snapshotBeside") { besideFrom(f.live, it, "-wal", "-shm") }
        assertFalse(Db.headerSaysWriteAhead(db), "a nightly snapshot is in rollback mode")
        val before = state(db)
        val r = adminRestored(env)
        assertEquals(1, r.code, "${r.out} ${r.err}")
        assertEquals("andvari: $TODAY", r.err.trim())
        assertEquals(today("andvari.db-wal", "andvari.db-shm"), r.err.trim(), "the shared line, as every caller prints it")
        assertEquals(before, state(db), "no byte changed")
        val st = adminCommand(env, "status")
        assertEquals(1, st.code, "${st.out} ${st.err}")
        assertEquals("andvari: $TODAY", st.err.trim())
        assertEquals(before, state(db), "no byte changed by the status command either")

        val aside = Files.createTempDirectory(server.dir.toPath(), "aside").toFile()
        for (n in listOf("andvari.db-wal", "andvari.db-shm")) Files.move(File(db.parentFile, n).toPath(), File(aside, n).toPath())
        Files.copy(f.snapshot.db.toPath(), db.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val ok = adminRestored(env)
        assertEquals(0, ok.code, "${ok.out} ${ok.err}")
        assertEquals("ok", open(db.path) { it.text("PRAGMA integrity_check") })
        assertTrue(File(aside, "andvari.db-wal").isFile && File(aside, "andvari.db-shm").isFile, "the moved files are kept")
    }

    /**
     * A database the server has run on since the restore, the server stopped and the server killed (a process of its own
     * that opens it with the server's [Db], commits rows and never closes it): the write-ahead file and its `-shm` lie
     * beside it, its header says write-ahead mode and no journal lies there. The command prints its own line, letter for
     * letter, and changes no byte; the line's way for such a database (`andvari admin status` once, then the command
     * again) runs and loses nothing: every row the server committed is in the database afterwards.
     */
    @Test fun aDatabaseTheServerRanOnGetsTheCommandsOwnLineAndItsWayLosesNothingStoppedOrKilled() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        for ((label, kill) in listOf("stopped" to false, "killed" to true)) {
            val (db, env) = putBack(snapshot, label)
            val first = adminRestored(env)
            assertEquals(0, first.code, "$label: ${first.out} ${first.err}")
            val child = javaChild(UsedDatabaseChild::class.java.name, db.path, "25").start()
            val said = child.inputStream.bufferedReader().lineSequence().takeWhile { it != "ready" }.toList()
            assertTrue(child.isAlive, "$label: the child runs: $said")
            if (kill) child.destroyForcibly() else child.destroy()
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), label)
            assertTrue(File(db.path + "-wal").length() > 0 && File(db.path + "-shm").exists(), "$label: the server's write-ahead file lies there")
            assertTrue(Db.headerSaysWriteAhead(db), "$label: the header says write-ahead mode")

            val before = state(db)
            val r = adminRestored(env)
            assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
            assertEquals("andvari: $NEW", r.err.trim(), label)
            assertEquals(before, state(db), "$label: no byte changed")

            val st = adminCommand(env, "status")
            assertEquals(0, st.code, "$label: ${st.out} ${st.err}")
            assertFalse(File(db.path + "-wal").exists() || File(db.path + "-shm").exists(), "$label: the status command took the files in")
            val again = adminRestored(env)
            assertEquals(0, again.code, "$label: ${again.out} ${again.err}")
            assertEquals(25L, open(db.path) { it.long("SELECT COUNT(*) FROM meta WHERE key LIKE 'taken by the server %'") }, "$label: every row the server committed")
            assertEquals("ok", open(db.path) { it.text("PRAGMA integrity_check") }, label)
        }
    }

    /**
     * The files as found, under a header that says write-ahead mode (a copy of the live database put back, the replaced
     * database's files beside it, which the command cannot tell from a database the server has run on): only the
     * write-ahead file, only the `-shm`, both. The command's own line names what was found, and nothing changes. Under a
     * header that says rollback mode, today's line names what was found.
     */
    @Test fun theCommandsOwnLineNamesTheFilesAsFoundAndACopyOfALiveDatabaseGetsItWithNothingChanged() = world {
        val f = fortyAfterASnapshot()
        val sets = listOf(listOf("-wal"), listOf("-shm"), listOf("-wal", "-shm"))
        for (set in sets) {
            val names = set.map { "andvari.db$it" }.toTypedArray()
            val (db, env) = putBack(f.copyOfLive, "live${set.joinToString("")}") { besideFrom(f.live, it, *set.toTypedArray()) }
            assertTrue(Db.headerSaysWriteAhead(db), "$set: a copy of the live database is in write-ahead mode")
            val before = state(db)
            val r = adminRestored(env)
            assertEquals(1, r.code, "$set: ${r.out} ${r.err}")
            assertEquals(new(*names), r.err.trim(), "$set")
            assertEquals(before, state(db), "$set: no byte changed")

            val (sdb, senv) = putBack(f.snapshot, "snap${set.joinToString("")}") { besideFrom(f.live, it, *set.toTypedArray()) }
            val sBefore = state(sdb)
            val s = adminRestored(senv)
            assertEquals(1, s.code, "$set: ${s.out} ${s.err}")
            assertEquals(today(*names), s.err.trim(), "$set")
            assertEquals(sBefore, state(sdb), "$set: no byte changed")
        }
    }

    /**
     * Today's line, never the command's own, where the header says write-ahead mode and a rollback journal lies among the
     * files (with the write-ahead file and its `-shm`, and alone), and where the header cannot be read as one: a file
     * shorter than a header, and a file that is no database, each with the files beside it.
     */
    @Test fun aJournalUnderAWriteAheadHeaderAndAHeaderThatCannotBeReadGetTodaysLine() = world {
        val f = fortyAfterASnapshot()
        val journal = { dir: File -> File(dir, "andvari.db-journal").writeBytes(ByteArray(512) { 7 }) }
        val cases = listOf(
            Triple("journal with both", { dir: File -> besideFrom(f.live, dir, "-wal", "-shm"); journal(dir) }, arrayOf("andvari.db-wal", "andvari.db-shm", "andvari.db-journal")),
            Triple("journal alone", journal, arrayOf("andvari.db-journal")),
        )
        for ((label, extra, names) in cases) {
            val (db, env) = putBack(f.copyOfLive, label.replace(" ", ""), extra)
            assertTrue(Db.headerSaysWriteAhead(db), "$label: write-ahead header")
            val before = state(db)
            val r = adminRestored(env)
            assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
            assertEquals(today(*names), r.err.trim(), label)
            assertFalse(ONLY_NEW in r.err, label)
            assertEquals(before, state(db), "$label: no byte changed")
        }
        val unreadable = listOf(
            "tooShort" to { db: File -> db.writeBytes("SQLite format".encodeToByteArray()) },
            "noDatabase" to { db: File -> db.writeText("this is not a database at all, but a text file of some length ".repeat(100)) },
        )
        for ((label, write) in unreadable) {
            val (db, env) = putBack(f.copyOfLive, label) { besideFrom(f.live, it, "-wal", "-shm") }
            write(db)
            assertFalse(Db.headerSaysWriteAhead(db), "$label: the header does not say write-ahead mode")
            val before = state(db)
            val r = adminRestored(env)
            assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
            assertEquals("andvari: $TODAY", r.err.trim(), label)
            assertEquals(before, state(db), "$label: no byte changed")
        }
    }

    /**
     * The other callers never print the command's own line. Under a header that says write-ahead mode the shared guard
     * of the server's start, of `andvari admin status` and of the backup command refuses nothing; the status command
     * then opens the database and takes the files in; the backup command, with a rollback journal beside, refuses in its
     * own words. Under a header that says rollback mode the server's start and the status command refuse with today's
     * line, and the backup command with its own.
     */
    @Test fun theServersStartTheStatusCommandAndTheBackupCommandNeverPrintTheCommandsOwnLine() = world {
        val f = fortyAfterASnapshot()
        val (db, env) = putBack(f.copyOfLive, "wahStatus") { besideFrom(f.live, it, "-wal", "-shm") }
        Db.refuseForeignWriteAhead(db.path)
        val st = adminCommand(env, "status")
        assertEquals(0, st.code, "${st.out} ${st.err}")
        assertFalse(ONLY_NEW in st.out || ONLY_NEW in st.err || "Left over" in st.err, "${st.out} ${st.err}")

        val (jdb, jenv) = putBack(f.copyOfLive, "wahBackup") { dir ->
            besideFrom(f.live, dir, "-wal", "-shm")
            File(dir, "andvari.db-journal").writeBytes(ByteArray(512) { 7 })
        }
        val jBefore = state(jdb)
        val b = assertFailsWith<HostCli.Refused> {
            ServerBackup.command(HostCli.Args(listOf("backup", "--env-file", jenv.path)), jenv, ServerBackup.Seams(serverHolds = true))
        }
        assertTrue("andvari.db-journal lies beside the database" in b.message!!, b.message)
        assertFalse(ONLY_NEW in b.message!! || "Left over" in b.message!!, b.message)
        assertEquals(jBefore, state(jdb), "the backup command changed nothing")

        val (sdb, senv) = putBack(f.snapshot, "rollbackCallers") { besideFrom(f.live, it, "-wal", "-shm") }
        val sBefore = state(sdb)
        val start = assertFailsWith<IncompatibleDatabase> { Db(sdb.path).close() }
        assertEquals(TODAY, start.message)
        val ss = adminCommand(senv, "status")
        assertEquals(1, ss.code, "${ss.out} ${ss.err}")
        assertEquals("andvari: $TODAY", ss.err.trim())
        val sb = assertFailsWith<HostCli.Refused> {
            ServerBackup.command(HostCli.Args(listOf("backup", "--env-file", senv.path)), senv, ServerBackup.Seams(serverHolds = true))
        }
        assertFalse(ONLY_NEW in sb.message!!, sb.message)
        assertEquals(sBefore, state(sdb), "no caller changed a byte")
    }
}
