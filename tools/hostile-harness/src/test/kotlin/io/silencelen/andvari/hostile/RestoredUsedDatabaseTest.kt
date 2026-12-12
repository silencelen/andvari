package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.server.Clock
import io.silencelen.andvari.server.Db
import io.silencelen.andvari.server.HostCli
import io.silencelen.andvari.server.RestoredStart
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `andvari admin restored` over a database the server has used: the command's own line for a write-ahead header, the
 * rows the real server saved surviving that line's way (server killed and server stopped cleanly), the states between
 * (missing database, empty write-ahead file, half a header, a database path that is a link), and the clock line when
 * the host's clock is far behind or far ahead.
 */
class RestoredUsedDatabaseTest {
    private companion object {
        /** The command's own line over a database whose header says write-ahead mode, both files found. */
        const val NEW =
            "andvari: Left over beside the database: andvari.db-wal and andvari.db-shm. If the server is running, stop the server (and " +
                "anything else that has the database open) first. If you have just put a copy of andvari.db back and the " +
                "server has not run on it since, that copy is one of a live andvari.db, not a nightly snapshot, and these files " +
                "are the replaced database's: do not run `andvari admin status`; move andvari.db-wal and andvari.db-shm out of " +
                "this folder and keep them, copy the nightly snapshot into place as andvari.db (copy it, never move it, and " +
                "keep it until the restore has worked), then run `andvari admin restored` again. Otherwise the server has run " +
                "on this database and these files hold its last changes: move nothing and copy nothing; run `andvari admin " +
                "status` once, which takes them into the database, then run `andvari admin restored` again. Nothing was changed."
    }

    private fun sha(f: File): String =
        if (!f.exists()) "missing" else if (Files.isSymbolicLink(f.toPath())) "link" else MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    /** The database [db] and every file SQLite keeps beside it, each with its hash ("missing" where it is not there). */
    private fun state(db: File): Map<String, String> = listOf("", "-wal", "-shm", "-journal").associate { db.name + it to sha(File(db.path + it)) }

    private fun <T> open(path: String, block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$path").use(block)

    private fun Connection.rowsOf(table: String): List<String> = createStatement().use { st ->
        st.executeQuery("SELECT * FROM \"$table\"").use { rs ->
            val n = rs.metaData.columnCount
            buildList { while (rs.next()) add((1..n).joinToString("|") { rs.getString(it) ?: "-" }) }.sorted()
        }
    }

    /** Every table of the database with all its rows. */
    private fun Connection.everything(): Map<String, List<String>> =
        createStatement().use { st -> st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } } }
            .associateWith { rowsOf(it) }

    /** An environment file in [dir] naming [db] and a blob folder. */
    private fun World.envFor(dir: File, db: File, blobs: File = File(dir, "blobs").apply { mkdirs() }): File {
        val env = File(dir, "andvari.env")
        env.writeText(server.envFile.readText())
        HostCli.editEnvFile(env, mapOf("ANDVARI_DB" to db.path, "ANDVARI_BLOB_DIR" to blobs.path))
        return env
    }

    /** Runs [block] with the server's clock moved to [at], and puts the clock back afterwards. */
    private fun <T> World.atClock(at: Long, block: () -> T): T {
        val was = server.now()
        server.advance(at - was)
        try {
            return block()
        } finally {
            server.advance(was - server.now())
        }
    }

    /** Every row the server held [before] is still there [after], apart from what the command itself changes. */
    private fun assertKept(label: String, before: Map<String, List<String>>, after: Map<String, List<String>>) {
        val counted = setOf("sessions", "devices", "links", "recovery_requests")
        for ((t, rows) in before) {
            val now = assertNotNull(after[t], "$label: table $t")
            when (t) {
                "device_links", "sqlite_sequence" -> {}
                in counted -> assertEquals(rows.size, now.size,"$label: rows of $t")
                "changes" -> assertTrue(now.containsAll(rows), "$label: every change row kept (${rows.size} before, ${now.size} after)")
                "meta" -> {
                    val own = setOf(RestoredStart.LAST_JUMP_KEY, RestoredStart.RECORD_KEY)
                    val kept = rows.filter { it.substringBefore('|') !in own }
                    assertTrue(now.containsAll(kept), "$label: every setting kept")
                }
                else -> assertEquals(rows, now, "$label: table $t as the server left it")
            }
        }
    }

    /**
     * 40 saves made after the snapshot lie in the live database's write-ahead file. Killed: the three files are copied
     * while the server is idle; the command prints its own line, changes no byte, and `andvari admin status` followed by
     * the command keeps every row. Stopped cleanly: the server has left the database; the command then follows whatever
     * it prints.
     */
    @Test fun realServerSavesSurviveTheCommandsLineKilledAndStoppedCleanly() = world {
        operator()
        val a = account(member("alice"))
        val v = assertNotNull(a.personalVaultId)
        for (i in 1..3) assertNull(a.putItem(v, doc("before $i")).second)
        a.synced()
        val snapshot = takeSnapshot()
        for (i in 1..40) assertNull(a.putItem(v, doc("after $i")).second)
        a.synced()
        val config = HostCli.configFrom(server.envFile)
        val live = File(config.dbPath)
        assertTrue(File(live.path + "-wal").length() > 0, "the live write-ahead file holds the saves")
        val before = open(live.path) { it.everything() }

        val kdir = Files.createTempDirectory(server.dir.toPath(), "killed").toFile()
        for (s in listOf("-wal", "-shm", "")) Files.copy(File(live.path + s).toPath(), File(kdir, "andvari.db$s").toPath())
        val kdb = File(kdir, "andvari.db")
        val kenv = envFor(kdir, kdb)
        assertTrue(Db.headerSaysWriteAhead(kdb))
        val kBefore = state(kdb)
        val r = adminRestored(kenv)
        assertEquals(1, r.code, "${r.out} ${r.err}")
        assertEquals(NEW, r.err.trim(), "the command's own line, letter for letter")
        assertEquals(kBefore, state(kdb), "killed: no byte changed")
        val st = adminCommand(kenv, "status")
        assertEquals(0, st.code, "${st.out} ${st.err}")
        assertFalse(File(kdb.path + "-wal").exists(), "status took the write-ahead file in")
        val again = adminRestored(kenv)
        assertEquals(0, again.code, "${again.out} ${again.err}")
        assertKept("killed", before, open(kdb.path) { it.everything() })

        restoreFrom(snapshot) { env -> adminRestored(env) }
        val lenv = envFor(Files.createTempDirectory(server.dir.toPath(), "stopped").toFile(), live, File(config.blobDir))
        val lBefore = state(live)
        val first = adminRestored(lenv)
        if (first.code != 0) {
            assertEquals(lBefore, state(live), "stopped: no byte changed")
            assertTrue("Otherwise the server has run on this database" in first.err, first.err)
            assertEquals(0, adminCommand(lenv, "status").code)
            val second = adminRestored(lenv)
            assertEquals(0, second.code, "${second.out} ${second.err}")
        }
        assertKept("stopped", before, open(live.path) { it.everything() })
    }

    /**
     * A missing database with the files beside it (the line every caller prints, nothing made); a write-ahead header with
     * an empty write-ahead file (the command's own line, then its way runs); a header with byte 18 = 2 and byte 19 = 1
     * (the line every caller prints); a database path that is a link (the link sentence, then the command's own line).
     */
    @Test fun statesBesideTheDatabaseMissingEmptyWalHalfHeaderAndLink() = world {
        operator()
        val a = account(member("alice"))
        val v = assertNotNull(a.personalVaultId)
        for (i in 1..5) assertNull(a.putItem(v, doc("x $i")).second)
        a.synced()
        val live = File(HostCli.configFrom(server.envFile).dbPath)
        val both = listOf("andvari.db-wal", "andvari.db-shm")

        val mdir = Files.createTempDirectory(server.dir.toPath(), "missing").toFile()
        for (s in listOf("-wal", "-shm")) Files.copy(File(live.path + s).toPath(), File(mdir, "andvari.db$s").toPath())
        val mdb = File(mdir, "andvari.db")
        val mBefore = state(mdb)
        val m = adminRestored(envFor(mdir, mdb))
        assertEquals(1, m.code, "${m.out} ${m.err}")
        assertEquals("andvari: " +RestoredStart.leftoverBeside("andvari.db", both), m.err.trim(),"missing database: the line every caller prints")
        assertEquals(mBefore, state(mdb), "missing database: nothing made or changed")

        val edir = Files.createTempDirectory(server.dir.toPath(), "emptyWal").toFile()
        val edb = live.copyTo(File(edir, "andvari.db"))
        File(edir, "andvari.db-wal").writeBytes(ByteArray(0))
        Files.copy(File(live.path + "-shm").toPath(), File(edir, "andvari.db-shm").toPath())
        val eenv = envFor(edir, edb)
        val eBefore = state(edb)
        val e = adminRestored(eenv)
        assertEquals(1, e.code, "${e.out} ${e.err}")
        assertEquals(NEW, e.err.trim(), "empty write-ahead file: the command's own line")
        assertEquals(eBefore, state(edb), "empty write-ahead file: no byte changed")
        assertEquals(0, adminCommand(eenv, "status").code)
        val e2 = adminRestored(eenv)
        assertEquals(0, e2.code, "${e2.out} ${e2.err}")

        val hdir = Files.createTempDirectory(server.dir.toPath(), "halfHeader").toFile()
        val hdb = live.copyTo(File(hdir, "andvari.db"))
        RandomAccessFile(hdb, "rw").use { it.seek(19); it.write(1) }
        for (s in listOf("-wal", "-shm")) Files.copy(File(live.path + s).toPath(), File(hdir, "andvari.db$s").toPath())
        assertFalse(Db.headerSaysWriteAhead(hdb))
        val hBefore = state(hdb)
        val h = adminRestored(envFor(hdir, hdb))
        assertEquals(1, h.code)
        assertEquals("andvari: " + RestoredStart.leftoverBeside("andvari.db", both), h.err.trim(), "half a header: the line every caller prints")
        assertEquals(hBefore, state(hdb))

        val tdir = Files.createTempDirectory(server.dir.toPath(), "target").toFile()
        val tdb = live.copyTo(File(tdir, "andvari.db"))
        for (s in listOf("-wal", "-shm")) Files.copy(File(live.path + s).toPath(), File(tdir, "andvari.db$s").toPath())
        val ldir = Files.createTempDirectory(server.dir.toPath(), "link").toFile()
        val link = File(ldir, "andvari.db")
        Files.createSymbolicLink(link.toPath(), tdb.toPath())
        val tBefore = state(tdb)
        val l = adminRestored(envFor(ldir, link))
        assertEquals(1, l.code)
        assertTrue(l.err.trim().startsWith("andvari: ${link.path} is a link to "), l.err)
        assertTrue(l.err.trim().endsWith(NEW.removePrefix("andvari: ")), l.err)
        assertEquals(tBefore, state(tdb))
    }

    /** A clock far behind and far ahead: the run raises the counter and its line shows that clock. */
    @Test fun clockLineShowsAHostClockFarBehindAndFarAhead() = world {
        operator()
        account(member("alice")).synced()
        val snap = takeSnapshot()
        val base = server.now()
        val cases = listOf("3dBehind" to -3 * Clock.DAY_MS, "5yBehind" to -5 * 365 * Clock.DAY_MS, "45dAhead" to 45 * Clock.DAY_MS, "2yAhead" to 2 * 365 * Clock.DAY_MS)
        for ((label, delta) in cases) {
            val dir = Files.createTempDirectory(server.dir.toPath(), "clock$label").toFile()
            val db = snap.db.copyTo(File(dir, "andvari.db"))
            val env = envFor(dir, db)
            val at = base + delta
            val r = atClock(at) { adminRestored(env) }
            assertEquals(0, r.code, "$label: ${r.out} ${r.err}")
            assertEquals(1, r.out.lines().count { it == "  this host's clock at this run: ${Instant.ofEpochMilli(at)} (UTC)" }, "$label: ${r.out}")
        }
    }
}
