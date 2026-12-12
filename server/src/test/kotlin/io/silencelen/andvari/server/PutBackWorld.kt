package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.BackupFixture.Server
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The support of the tests of a put-back database (`PutBack*Test.kt`). Real in every test: the server folder and its
 * database, made by the product's own `andvari setup --test --stop-at-setup` ([BackupFixture.server]); the nightly
 * snapshot, made by the product's own `andvari admin backup` ([BackupFixture.backup]); the put-back as the self-hosting
 * guide tells the operator to do it (the replaced database's `-wal`, `-shm` and `-journal` moved out and kept, the
 * snapshot copied into place, never moved); the host's command line run in this process ([tool]); and the server's real
 * start in a process of its own ([start]). Everything the change may name differently is in [PutBackSeam]. Nothing here
 * removes a file.
 */
internal object PutBackWorld {
    /** The command a refusal of a put-back snapshot must name. */
    const val RESTORED = "andvari admin restored"

    /** What one run of the host's command line answered: its exit status, what it printed, what it said on standard error. */
    class Ran(val code: Int, val out: String, val err: String)

    /** `andvari [argv]` as the host's command line runs it, in this process, with nothing from this process's environment. */
    fun tool(vararg argv: String): Ran {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val before = System.err
        val code = synchronized(System::class.java) {
            System.setErr(PrintStream(err, true))
            try {
                HostCli.run(argv.toList(), PrintStream(out, true)) { null }
            } finally {
                System.setErr(before)
            }
        }
        return Ran(code, out.toString(), err.toString())
    }

    /** `andvari admin restored` on the server folder [s]. */
    fun restored(s: Server): Ran = tool("admin", "restored", "--env-file", s.env.path)

    /** The server folder's settings, as every command reads them. */
    fun config(s: Server): Config = HostCli.configFrom(s.env)

    /**
     * The server's own services over the server folder [s], as the host's command line opens them (the server's own
     * `Db` with its defaults): the caller closes them. No background job runs.
     */
    fun services(s: Server): Services {
        val config = config(s)
        return Services(config, clockFor(config), Db(config.dbPath), CoreTrust()).also { it.backgroundWorkers = false }
    }

    /**
     * Card 0 for the server folder [s], stored as the server stores a verified card: an operator account and a card that
     * names this folder's origin, kind and recovery setting, signed by that account's key. The server is stopped
     * before and after (the services are closed). Returns the operator account.
     */
    fun withCard0(s: Server): TestKit.Account {
        val svc = services(s)
        try {
            val op = TestKit.seedAccount(svc, "operator@example.com", role = "operator")
            svc.db.tx { c ->
                val setup = svc.instance.setupOn(c) ?: error("the instance setup row is missing")
                val fp = svc.config.recoveryFpOrNone
                val frame = op.identity.frame(
                    4,
                    TestKit.cardStatement(
                        setup.instanceId, 0, TestKit.ZERO64, svc.config.canonicalOrigin, setup.name, svc.config.instanceKind,
                        op.userId, op.identity.edPub, fp, 1,
                    ),
                )
                c.exec(
                    "INSERT INTO instance_cards(seq,hash,frame,operatorId,name,recoveryFp,storedAt) VALUES(0,?,?,?,?,?,1)",
                    sha256Hex(frame), Bytes.toB64(frame), op.userId, setup.name, fp,
                )
            }
            return op
        } finally {
            svc.close()
        }
    }

    /**
     * Tonight's snapshot of the running server of [s] (the real `andvari admin backup`, while the server holds the
     * database), then [afterIt] (what the server does after the snapshot), then the server stops: the fixture's
     * connection, which stands for the running server's own, is let go, the last one on the database. Returns the
     * nightly snapshot.
     */
    fun nightly(s: Server, afterIt: () -> Unit = {}): File {
        assertNull(BackupFixture.backup(s), "the nightly snapshot is taken")
        afterIt()
        BackupFixture.letGo(s)
        return s.nightly
    }

    /** Moves the files SQLite leaves beside the database of [s] out of the data folder, into a new folder where they are kept. */
    private fun moveBesideOut(s: Server) {
        val kept = BackupFixture.newFolder("replaced")
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val f = File(s.db.path + suffix)
            if (BackupFixture.exists(f)) Files.move(f.toPath(), File(kept, f.name).toPath())
        }
    }

    /**
     * The guide's put-back of the snapshot [from] into the stopped server folder [s]: the files beside the replaced
     * database are moved out and kept, and [from] is copied (never moved) into place. A put-back nightly snapshot is in
     * rollback mode, which is checked here as a precondition of every test.
     */
    fun putBack(s: Server, from: File = s.nightly) {
        moveBesideOut(s)
        Files.copy(from.toPath(), s.db.toPath(), StandardCopyOption.REPLACE_EXISTING)
        assertEquals("header 1/1", BackupFixture.header(s.db), "precondition: a put-back nightly snapshot is in rollback mode")
    }

    /**
     * The database file [from] of a server that stopped cleanly (write-ahead mode, nothing beside it), copied into place
     * in the stopped server folder [s]: what a server finds that another server left.
     */
    fun placeStopped(s: Server, from: File) {
        moveBesideOut(s)
        Files.copy(from.toPath(), s.db.toPath(), StandardCopyOption.REPLACE_EXISTING)
        assertEquals("header 2/2", BackupFixture.header(s.db), "precondition: a database a server stopped cleanly is in write-ahead mode")
    }

    /**
     * Every name in the data folder of [s] with its bytes, and the bytes of its settings file: what "nothing was
     * changed" compares, byte for byte.
     */
    fun state(s: Server): Map<String, String> =
        BackupFixture.tree(s.data) + ("settings file" to s.env.readBytes().toList().hashCode().toString())

    /** What one real start of the server did: whether it got as far as its listen, its exit status, and every line it printed. */
    class Start(val listened: Boolean, val code: Int, val lines: List<String>) {
        /** The start's refusal line, empty where it printed none. */
        val refusal: String get() = lines.firstOrNull { "refusing to start" in it } ?: ""

        override fun toString(): String = lines.joinToString("\n")
    }

    /**
     * The server's real start on the server folder [s] ([BackupFixture.startServer]: the program the image runs, in a
     * process of its own). A start that reaches its listen is then stopped as `docker compose stop` stops it.
     */
    fun start(s: Server): Start {
        val started = BackupFixture.startServer(s)
        val listened = started.lines().any { BackupFixture.LISTENING in it }
        val code = if (listened) started.term() else started.ended()
        return Start(listened, code, started.lines())
    }

    /** The values of the two random secrets in the settings file of [s]: a refusal never carries one. */
    fun secrets(s: Server): List<String> =
        HostCli.readEnvFile(s.env).filterKeys { it == "ANDVARI_ENUM_SECRET" || it == "ANDVARI_SIGNUP_SECRET" }.values.toList()
}
