package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Exchange
import io.silencelen.andvari.server.Clock
import io.silencelen.andvari.server.HostCli
import io.silencelen.andvari.server.RestoredStart
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The number `andvari admin restored` moves the change counter to, over the real server, the real host tool and devices
 * of the shared code: the higher of the highest number the database holds or has handed out raised by a fixed step, and
 * a fixed rate for every millisecond of the host's clock since 2026-01-01T00:00:00Z. What the server serves, and what its
 * database and its folder hold; what a device does with the number it is served is the shared engine's.
 *
 * Every number here is worked out from the constants: the step, the rate, the instant and the cap. Every sync answer
 * carries `lastJumpRev`, the number the last run moved the counter to; the tests named "...IsALimit" pin a case in which
 * that number does not lie above the cursor of a device that synced before the run, which the form does not cover.
 */
class RestoredJumpFormTest {
    private val step = RestoredStart.JUMP_STEP
    private val perMs = RestoredStart.JUMP_PER_MS
    private val epoch = RestoredStart.JUMP_EPOCH_MS
    private val cap = RestoredStart.MAX_REV

    /** The clock's term of the number at the host's clock [now]: none before the instant the rate counts from. */
    private fun clockTerm(now: Long): Long = perMs * (maxOf(now, epoch) - epoch)

    /** The number the command moves a database whose highest number is [from] to, at the host's clock [now]. */
    private fun expectedTo(from: Long, now: Long): Long = maxOf(maxOf(from, 0L) + step, clockTerm(now))

    private val email = "alice@example.org"
    private val password get() = Steps.PASSWORD.toCharArray()

    private fun <T> open(path: String, block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$path").use(block)

    private fun Connection.long(sql: String): Long = createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getLong(1) else -1L } }

    private fun Connection.exec(sql: String) = createStatement().use { it.executeUpdate(sql) }

    private val World.dbPath: String get() = HostCli.configFrom(server.envFile).dbPath

    /** The highest number the database at [path] holds or its sequence has handed out: where a jump starts. */
    private fun fromOf(path: String): Long =
        open(path) { c -> maxOf(c.long("SELECT COALESCE(MAX(rev),0) FROM changes"), c.long("SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name='changes'),0)")) }

    /** The rows of the jumps in the database at [path], as `rev|at`, lowest first. */
    private fun counterRows(path: String): List<String> = open(path) { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT rev, at FROM changes WHERE kind='counter' AND entityId='jump' AND vaultId IS NULL ORDER BY rev").use { rs ->
                buildList { while (rs.next()) add("${rs.getLong(1)}|${rs.getLong(2)}") }
            }
        }
    }

    /** The number of the last jump the server's own settings at [path] hold, null where they hold none. */
    private fun lastJumpRow(path: String): Long? = open(path) { c ->
        c.prepareStatement("SELECT value FROM meta WHERE key=?").use { st ->
            st.setString(1, RestoredStart.LAST_JUMP_KEY)
            st.executeQuery().use { rs -> if (rs.next()) rs.getString(1).toLong() else null }
        }
    }

    /** How many rows of the number of a last jump the server's own settings at [path] hold. */
    private fun lastJumpRows(path: String): Long = open(path) { c ->
        c.prepareStatement("SELECT COUNT(*) FROM meta WHERE key=?").use { st ->
            st.setString(1, RestoredStart.LAST_JUMP_KEY)
            st.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
    }

    private fun Connection.rowsOf(table: String): List<String> = createStatement().use { st ->
        st.executeQuery("SELECT * FROM \"$table\"").use { rs ->
            val n = rs.metaData.columnCount
            buildList { while (rs.next()) add((1..n).joinToString("|") { rs.getString(it) ?: "-" }) }.sorted()
        }
    }

    /** Every row of every table: what "changes nothing" compares. */
    private fun Connection.everything(): Map<String, List<String>> =
        createStatement().use { st -> st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } } }
            .associateWith { rowsOf(it) }

    private fun sha(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    /** Every file under [dir] by its path below it: its length and its SHA-256. */
    private fun files(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to "${it.length()} ${sha(it)}" }

    /** A copy of [s] in a new directory of its own, with an environment file naming it; [edit] runs on its database first. */
    private fun World.putBack(s: Snapshot, label: String, edit: (Connection) -> Unit = {}): Pair<File, File> {
        val dir = Files.createTempDirectory(server.dir.toPath(), label).toFile()
        val db = s.db.copyTo(File(dir, "andvari.db"))
        open(db.path, edit)
        val env = File(dir, "andvari.env")
        env.writeText(server.envFile.readText())
        HostCli.editEnvFile(env, mapOf("ANDVARI_DB" to db.path, "ANDVARI_BLOB_DIR" to File(dir, "blobs").apply { mkdirs() }.path))
        return db to env
    }

    /** [block] with the host's clock (the test clock, which the host tool reads) set to [at], and the clock put back after. */
    private fun <T> World.atClock(at: Long, block: () -> T): T {
        val was = server.now()
        server.advance(at - was)
        try {
            return block()
        } finally {
            server.advance(was - server.now())
        }
    }

    /** The command run on [env]'s files: taken; answers the number it moved the counter to. */
    private fun World.restoredTo(env: File): Long {
        val ran = adminRestored(env)
        assertEquals(0, ran.code, "${ran.out} ${ran.err}")
        val path = HostCli.configFrom(env).dbPath
        return counterRows(path).last().substringBefore('|').toLong()
    }

    /** The snapshot put back with the command run on it: answers (the number the database started from, the number it moved to, the host's clock). */
    private fun World.restoreWithTheCommand(s: Snapshot): Triple<Long, Long, Long> {
        var r: Triple<Long, Long, Long>? = null
        restoreFrom(s) { env ->
            val from = fromOf(HostCli.configFrom(env).dbPath)
            val now = server.now()
            r = Triple(from, restoredTo(env), now)
        }
        return r!!
    }

    private suspend fun World.signedIn(name: String): Host = server.switchedDevice(name).also { h ->
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        assertIs<SignIn.SignedIn>(h.onboarding(origin).signIn(email, password))
    }

    private suspend fun World.signInAgain(h: Host): SignIn {
        val first = h.onboarding(origin).signIn(email, password)
        if (first !is SignIn.TrustGateFirst) return first
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        return h.onboarding(origin).signIn(email, password)
    }

    private suspend fun World.cursor(h: Host): Long = assertIs<SyncOutcome.Synced>(h.account(origin)!!.sync(), "${h.deviceName} syncs").rev

    private fun World.pulls(mark: Int): List<Exchange> = proxy.since(mark).filter { it.req.route == WireRoute.SYNC }

    /** [h] finds its session ended, its person signs in again, and it syncs once: its pulls from the sign-in on. */
    private suspend fun World.backAndPull(h: Host): List<Exchange> {
        h.account(origin)!!.sync()
        val ended = h.endedByServer(origin)?.code
        assertTrue(ended == WireErrors.SESSION_REVOKED || ended == WireErrors.INVALID_REFRESH, "${h.deviceName}: its session ended ($ended)")
        val mark = proxy.mark()
        assertIs<SignIn.SignedIn>(signInAgain(h), "${h.deviceName} signs in again")
        h.account(origin)!!.sync()
        return pulls(mark)
    }

    /**
     * [h] stopped its copy at the jump it was served (its saves answer `halted`, its syncs are refused), and its person
     * leaves the stop as the apps let them: a sign-out, a sign-in again, and a sync of everything from cursor 0. The apps'
     * sign-out deletes the copy; the tool's host has no deletion, so the device keeps its next copy in a new folder and
     * the stopped one is left where it is.
     */
    private suspend fun World.leavesTheStop(h: Host) {
        assertTrue(h.account(origin)!!.items.stoppedAtJump, "${h.deviceName} stopped its copy at the jump")
        h.signedOut(origin)
        val dir = Files.createTempDirectory(server.dir.toPath(), "cache-again-").toFile()
        h.itemCache = { s -> sqliteVaultCache(File(dir, ItemCacheNames.fileName(h.crypto, s.origin, s.userId)).path, s.userId) }
        assertIs<SignIn.SignedIn>(signInAgain(h), "${h.deviceName} signs in again after its sign-out")
        assertIs<SyncOutcome.Synced>(h.account(origin)!!.sync(), "${h.deviceName} syncs everything from 0 into its new copy")
    }

    /** The served answer of [x] as (status, `rev`, `full`); `rev` and `full` are null for an answer that is not a sync's. */
    private fun served(x: Exchange): Triple<Int, Long?, Boolean?> {
        val r = assertNotNull(x.served, "$x was served")
        val j = r.json
        return Triple(r.status, j?.get("rev")?.jsonPrimitive?.long, j?.get("full")?.jsonPrimitive?.boolean)
    }

    /** The `lastJumpRev` served in the answer of [x]: null where the answer carries none. */
    private fun lastJumpServed(x: Exchange): Long? = assertNotNull(x.served, "$x was served").json?.get("lastJumpRev")?.jsonPrimitive?.long

    /** The first of [pulls] from [since], which must be a `200`. */
    private fun servedFrom(pulls: List<Exchange>, since: Long): Exchange {
        val x = assertNotNull(pulls.firstOrNull { it.req.queryParam("since") == "$since" }, "a pull from $since: ${pulls.map { it.req }}")
        assertEquals(200, served(x).first, "the pull from $since: $x")
        return x
    }

    /** The `rev` served to the first of [pulls] from [since], which must be a `200`. */
    private fun revServedFrom(pulls: List<Exchange>, since: Long): Long = assertNotNull(served(servedFrom(pulls, since)).second)

    /** The `lastJumpRev` served to the first of [pulls] from [since], which must be a `200`. */
    private fun lastJumpServedFrom(pulls: List<Exchange>, since: Long): Long? = lastJumpServed(servedFrom(pulls, since))

    // 1. A server set up and never used.

    /**
     * A database a real server set up and never used (no account yet, its setup link open, no change), put back after the
     * operator registered through that link. The command is taken: it closes the setup link and records it, as it closes
     * every link in progress, and writes the jump's row, its time 0, at the number worked out from 0.
     * `meta` gains the command's record and the jump's number only. The server started on it refuses a registration
     * through the old setup link.
     */
    @Test fun aServerSetUpAndNeverUsedIsTakenAndItsSetupLinkClosed() = world {
        val snapshot = takeSnapshot()
        val shape = open(snapshot.db.path) { c ->
            listOf(c.long("SELECT COUNT(*) FROM changes"), c.long("SELECT COUNT(*) FROM users"), c.long("SELECT COUNT(*) FROM links WHERE kind='setup' AND state='open'"))
        }
        assertEquals(listOf(0L, 0L, 1L), shape, "the snapshot: no change, no account, the setup link open")
        operator()
        restoreFrom(snapshot) { env ->
            val path = HostCli.configFrom(env).dbPath
            val metaBefore = open(path) { it.long("SELECT COUNT(*) FROM meta") }
            val now = server.now()
            val ran = adminRestored(env)
            assertEquals(0, ran.code, "a database with no change is taken: ${ran.out} ${ran.err}")
            assertTrue("\n  links in progress closed: 1\n" in ran.out, ran.out)
            val to = expectedTo(0, now)
            assertTrue("\n  change counter raised from 0 to $to\n" in ran.out, ran.out)
            open(path) { c ->
                assertEquals(0L, c.long("SELECT COUNT(*) FROM links WHERE kind='setup' AND state='open'"), "the setup link is no longer open")
                assertEquals(1L, c.long("SELECT COUNT(*) FROM links WHERE kind='setup' AND state='revoked'"), "the setup link is closed")
                assertEquals(1L, c.long("SELECT COUNT(*) FROM changes"), "one row of changes: the jump's")
                assertEquals(metaBefore + 2, c.long("SELECT COUNT(*) FROM meta"), "two rows of meta: the command's record and the jump's number")
                val record = c.createStatement().use { st -> st.executeQuery("SELECT value FROM meta WHERE key='${RestoredStart.RECORD_KEY}'").use { rs -> rs.next(); rs.getString(1) } }
                assertTrue(" links=1 " in "$record ", record)
            }
            assertEquals(listOf("$to|0"), counterRows(path), "the jump's row, its time 0")
            assertEquals(to, lastJumpRow(path), "the jump's number in meta")
        }
        assertTrue(runCatching { operator("op2") }.isFailure, "the old setup link registers nobody")
        assertEquals(0L, open(dbPath) { it.long("SELECT COUNT(*) FROM users") }, "no account was made")
    }

    // 2. A deletion as the only change above the jump.

    /**
     * The device at the snapshot (its cursor the number the command starts from) held X. After the command another device
     * deletes X, the only change above the jump; 31 days pass and the sweep removes X's tombstone. The device's delta is
     * answered `410`; the full list it then fetches carries `lastJumpRev`, the jump's number, above its cursor, the same
     * number the other device's deltas carried before it. That number above its cursor stops the device's copy, which
     * keeps what it held (both items); its person leaves the stop by a sign-out and a sign-in again, and the device then
     * holds what the server holds.
     */
    @Test fun aDeletionAsTheOnlyChangeAboveTheJumpAgesOutWithTheCommand() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val saver = signedIn("saver")
        val dh = signedIn("at-the-snapshot")
        val a = saver.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        val x = assertNotNull(a.putItem(v, doc("doomed")).first).itemId
        assertNull(a.putItem(v, doc("kept")).second)
        a.synced()
        val atSnapshot = cursor(dh)
        assertEquals(setOf("doomed", "kept"), itemNames(dh.account(origin)!!.items(v)))
        val snapshot = takeSnapshot()

        val (from, to, now) = restoreWithTheCommand(snapshot)
        assertEquals(atSnapshot, from, "the device is exactly at the number the command started from")
        assertEquals(expectedTo(from, now), to)

        val markDeleter = proxy.mark()
        val d = passwordDevice("deleter", email).account(origin)!!
        d.synced()
        assertNull(d.deleteItem(x).second, "the deletion")
        d.synced()
        val deltas = pulls(markDeleter).filter { it.served?.status == 200 && served(it).third == false }
        assertTrue(deltas.isNotEmpty(), "the other device pulled deltas: ${pulls(markDeleter).map { it.req }}")
        assertEquals(listOf(to), deltas.map { lastJumpServed(it) }.distinct(), "the other device's deltas carry the jump's number")
        server.advance(31 * Clock.DAY_MS)
        server.services.janitor.sweep()

        val pulls = backAndPull(dh)
        val i = pulls.indexOfFirst { it.req.queryParam("since") == "$from" }
        assertTrue(i >= 0, "a pull from $from: ${pulls.map { it.req }}")
        assertEquals(410, served(pulls[i]).first, "the delta from $from is told to pull everything again: ${pulls[i]}")
        val full = assertNotNull(pulls.drop(i + 1).firstOrNull { it.served?.status == 200 }, "the full list after the 410: ${pulls.map { it.req }}")
        val (_, rev, isFull) = served(full)
        assertEquals(true, isFull, "the full list")
        assertTrue(rev != null && rev >= to, "the full list carries $rev, at or above the jump $to")
        assertEquals(to, lastJumpServed(full), "the full list carries the jump's number, as the deltas before it did")
        assertTrue(to > from, "the jump's number lies above the cursor $from: $to")
        assertEquals(setOf("doomed", "kept"), itemNames(dh.account(origin)!!.items(v)), "the stopped copy keeps what it held")
        leavesTheStop(dh)
        val held = itemNames(dh.account(origin)!!.items(v))
        val truth = itemNames(passwordDevice("fresh", email).also { it.account(origin)!!.synced() }.account(origin)!!.items(v))
        assertEquals(setOf("kept"), truth)
        assertEquals(truth, held, "the device holds what the server holds")
    }

    /**
     * The same course without the command: the device is told to pull everything again and holds what the server holds.
     * The database goes back as a file copy with a write-ahead header, the shape the start takes without the command.
     */
    @Test fun theSameCourseWithoutTheCommandIsToldToPullEverything() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val saver = signedIn("saver")
        val dh = signedIn("at-the-snapshot")
        val a = saver.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        val x = assertNotNull(a.putItem(v, doc("doomed")).first).itemId
        assertNull(a.putItem(v, doc("kept")).second)
        a.synced()
        val atSnapshot = cursor(dh)
        val snapshot = takeSnapshot()
        restoreFrom(snapshot) { env -> walPutBack(env) }
        assertEquals(emptyList(), counterRows(dbPath), "no jump without the command")
        val d = passwordDevice("deleter", email).account(origin)!!
        d.synced()
        assertNull(d.deleteItem(x).second, "the deletion")
        d.synced()
        server.advance(31 * Clock.DAY_MS)
        server.services.janitor.sweep()
        val mark = proxy.mark()
        dh.account(origin)!!.sync()
        if (dh.endedByServer(origin) != null) assertIs<SignIn.SignedIn>(signInAgain(dh)).also { dh.account(origin)!!.sync() }
        val told = pulls(mark).filter { it.served?.status == 410 }.mapNotNull { it.req.queryParam("since")?.toLongOrNull() }
        assertTrue(atSnapshot in told, "told to pull everything again from $atSnapshot: $told")
        assertEquals(setOf("kept"), itemNames(dh.account(origin)!!.items(v)))
    }

    // 3. Two different backups.

    /**
     * Two backups a day apart, B1 then B2, and an hour later [first] put back with the command; a device signs in again,
     * is served the jump and stops its copy, and its person leaves the stop by a sign-out and a sign-in again; the device
     * saves and syncs; five minutes later [second] put back with the command. The second number lies above every number
     * the first life handed out, and the device's pull from its cursor is served it as `lastJumpRev`.
     */
    private fun twoBackups(olderFirst: Boolean) = world {
        operator()
        member("alice")
        originListener("kept copies")
        val dv = signedIn("device")
        val a = dv.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("b1")).second)
        a.synced()
        val b1 = takeSnapshot()
        server.advance(Clock.DAY_MS)
        assertNull(a.putItem(v, doc("b2")).second)
        a.synced()
        val b2 = takeSnapshot()
        server.advance(Clock.HOUR_MS)
        val (first, second) = if (olderFirst) b1 to b2 else b2 to b1

        val (f1, t1, n1) = restoreWithTheCommand(first)
        assertEquals(expectedTo(f1, n1), t1)
        backAndPull(dv)
        leavesTheStop(dv)
        assertNull(dv.account(origin)!!.putItem(v, doc("saved in the first life")).second)
        val cursor = cursor(dv)
        val firstLife = fromOf(dbPath)
        assertTrue(firstLife >= cursor)

        server.advance(5 * Clock.MINUTE_MS)
        val (f2, t2, n2) = restoreWithTheCommand(second)
        assertEquals(expectedTo(f2, n2), t2)
        assertTrue(t2 > firstLife, "the second number $t2 lies above every number of the first life ($firstLife)")
        assertEquals(t2, lastJumpServedFrom(backAndPull(dv), cursor), "the pull from the cursor $cursor is served the second number")
    }

    @Test fun theOlderBackupFirstThenTheNewer() = twoBackups(olderFirst = true)

    @Test fun theNewerBackupFirstThenTheOlder() = twoBackups(olderFirst = false)

    // 4. The same backup twice.

    /**
     * The same backup put back with the command twice, [gapMs] apart by the host's clock, a device that signed in, saved
     * and synced between the two runs (after the first run it is served the jump and stops its copy, and its person leaves
     * the stop by a sign-out and a sign-in again). The second number lies the rate times the gap above the first; the
     * device is served it at its next pull, as `rev` and as `lastJumpRev`, and it lies above the device's cursor.
     */
    private suspend fun World.sameBackupTwice(gapMs: Long) {
        operator()
        member("alice")
        originListener("kept copies")
        val dv = signedIn("device")
        val a = dv.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        server.advance(Clock.DAY_MS)
        val (f1, t1, n1) = restoreWithTheCommand(snapshot)
        assertEquals(expectedTo(f1, n1), t1)
        backAndPull(dv)
        leavesTheStop(dv)
        assertNull(dv.account(origin)!!.putItem(v, doc("between")).second)
        val cursor = cursor(dv)
        server.advance(gapMs)
        val (f2, t2, _) = restoreWithTheCommand(snapshot)
        assertEquals(f1, f2)
        assertEquals(t1 + perMs * gapMs, t2, "the second number lies the rate times the gap above the first")
        val pulls = backAndPull(dv)
        val rev = revServedFrom(pulls, cursor)
        assertTrue(rev >= t2, "served $rev, at or above the second number $t2")
        assertEquals(t2, lastJumpServedFrom(pulls, cursor), "served the second number as the last jump")
        assertTrue(t2 > cursor, "${gapMs} ms apart: the second number $t2 lies above the cursor $cursor")
    }

    @Test fun theSameBackupTwiceTenSecondsApartServesTheSecondNumberAboveTheCursor() = world { sameBackupTwice(10_000) }

    @Test fun theSameBackupTwiceThirtySecondsApartServesTheSecondNumberAboveTheCursor() = world { sameBackupTwice(30_000) }

    // 5. A backup made after a run.

    /**
     * A backup made after a run of the command, put back with the command within the time in which the clock's term grows
     * by one step: the first term decides (the backup's highest number raised by the step). Put back again at once, it
     * gets the same number again, a limit and not a wish: a device that synced after the first of those runs is served
     * `lastJumpRev` the same number, which does not lie above its cursor. After each of the first two runs the device is
     * served a jump above its cursor and stops its copy, and its person leaves the stop by a sign-out and a sign-in again.
     */
    @Test fun aBackupMadeAfterARunPutBackSoonTakesTheFirstTermAndAgainAtOnceTheSameNumberIsALimit() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val dv = signedIn("device")
        val a = dv.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        server.advance(Clock.DAY_MS)
        val (f0, t0, n0) = restoreWithTheCommand(takeSnapshot())
        assertEquals(expectedTo(f0, n0), t0)
        backAndPull(dv)
        leavesTheStop(dv)
        assertNull(dv.account(origin)!!.putItem(v, doc("after the run")).second)
        dv.account(origin)!!.synced()
        val b = takeSnapshot()
        val fromB = fromOf(b.db.path)
        server.advance(step / perMs - 50_000)

        val (f1, t1, n1) = restoreWithTheCommand(b)
        assertEquals(fromB, f1)
        assertTrue(clockTerm(n1) < fromB + step, "the clock's term is below the first term")
        assertEquals(fromB + step, t1, "the first term decides")
        val before = backAndPull(dv)
        leavesTheStop(dv)
        val cursor = cursor(dv)
        assertTrue(cursor >= t1)
        assertEquals(listOf(t1), before.filter { it.served?.status == 200 }.map { lastJumpServed(it) }.distinct(), "after the first of the two runs: its number")
        assertTrue(t1 > fromB, "the first of the two runs is served above every cursor of the backup's life: $t1 > $fromB")

        val (f2, t2, _) = restoreWithTheCommand(b)
        assertEquals(f1, f2)
        assertEquals(t1, t2, "a limit, not a wish: put back again at once, the same number")
        val last = lastJumpServedFrom(backAndPull(dv), cursor)
        assertEquals(t2, last, "served the second run's number")
        assertTrue(t2 <= cursor, "a limit, not a wish: the served number $t2 is not above the cursor $cursor")
    }

    /**
     * A backup made after a run carries the run's number back: put back without the command, the server serves that
     * earlier number (a new sign-in's full list carries it), which does not lie above the cursor of the device that synced
     * after the backup, a limit and not a wish; the command then run on the same backup serves its own new number, above
     * that device's cursor. After the first run the device is served a jump above its cursor and stops its copy, and its
     * person leaves the stop by a sign-out and a sign-in again. Put back without the command, the database goes back as
     * a file copy with a write-ahead header, the shape the start takes without the command.
     */
    @Test fun aBackupMadeAfterARunPutBackWithoutTheCommandServesThatRunsNumberAndWithTheCommandTheNew() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val dv = signedIn("device")
        val a = dv.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        val c0 = cursor(dv)
        server.advance(Clock.DAY_MS)
        val (_, t0, _) = restoreWithTheCommand(takeSnapshot())
        assertEquals(t0, lastJumpServedFrom(backAndPull(dv), c0), "after the run: its number")
        leavesTheStop(dv)
        dv.account(origin)!!.synced()
        val b = takeSnapshot()
        assertEquals(t0, lastJumpRow(b.db.path), "the backup holds the run's number")
        assertNull(dv.account(origin)!!.putItem(v, doc("after the backup")).second)
        val cursor = cursor(dv)
        assertTrue(cursor > fromOf(b.db.path), "the device synced after the backup: $cursor")

        server.advance(10 * Clock.MINUTE_MS)
        restoreFrom(b) { env -> walPutBack(env) }
        val mark = proxy.mark()
        passwordDevice("fresh", email).account(origin)!!.synced()
        val without = pulls(mark).filter { it.served?.status == 200 }
        assertTrue(without.isNotEmpty(), "the new sign-in pulled")
        assertEquals(listOf(t0), without.map { lastJumpServed(it) }.distinct(), "put back without the command: the earlier run's number")
        assertTrue(t0 <= cursor, "a limit, not a wish: the earlier run's number $t0 is not above the cursor $cursor")

        val (f2, t2, n2) = restoreWithTheCommand(b)
        assertEquals(expectedTo(f2, n2), t2)
        assertEquals(t2, lastJumpServedFrom(backAndPull(dv), cursor), "with the command: its own number")
        assertTrue(t2 > cursor, "the new number $t2 lies above the cursor $cursor")
    }

    // 6. The clock.

    /** A host clock before 2026-01-01T00:00:00Z counts as that instant: the number is the first term, and nothing is refused. */
    @Test fun aClockBeforeTheInstantCountsAsTheInstant() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        for (at in listOf(epoch - Clock.DAY_MS, epoch - 1, epoch)) {
            val (db, env) = putBack(snapshot, "before")
            val from = fromOf(db.path)
            val to = atClock(at) { restoredTo(env) }
            assertEquals(from + step, to, "the clock at ${Instant.ofEpochMilli(at)}")
            assertEquals(listOf("$to|0"), counterRows(db.path), "the row's time is 0")
        }
    }

    /**
     * A host clock set back by a day between two runs on the same backup: the second number lies below the first, a limit
     * and not a wish. The number of the last jump the second database keeps for its sync answers is that lower number,
     * which is not above the cursor of a device that synced after the first run (at or above the first number); the
     * served number at the wire is held in [RestoredJumpTest.aClockSetBackGivesAJumpBelowACursorIsALimit].
     */
    @Test fun aClockSetBackBetweenTwoRunsGivesALowerNumberIsALimit() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val now = server.now()
        val (db1, env1) = putBack(snapshot, "first")
        val to1 = restoredTo(env1)
        assertEquals(expectedTo(fromOf(snapshot.db.path), now), to1)
        assertEquals(to1, lastJumpRow(db1.path), "the first database keeps the first number")
        val (db2, env2) = putBack(snapshot, "second")
        val to2 = atClock(now - Clock.DAY_MS) { restoredTo(env2) }
        assertEquals(expectedTo(fromOf(snapshot.db.path), now - Clock.DAY_MS), to2)
        assertTrue(to2 < to1, "a limit, not a wish: the clock set back gives $to2 below the first $to1")
        assertEquals(to2, lastJumpRow(db2.path), "a limit, not a wish: the second database keeps the lower number, not above a cursor at the first")
    }

    /** What a refused run must leave: every table, and every file of the folder by name, length and SHA-256; nothing on stdout. */
    private fun World.assertRefusedAndUnchanged(db: File, env: File, label: String): String {
        val dir = db.parentFile
        val tables = open(db.path) { it.everything() }
        val folder = files(dir)
        val names = dir.list()!!.toSortedSet()
        val r = adminRestored(env)
        assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
        assertTrue(r.err.trim().endsWith("nothing was changed"), "$label: ${r.err}")
        assertEquals("", r.out, "$label: nothing printed")
        assertEquals(names, dir.list()!!.toSortedSet(), "$label: no file left beside the database")
        assertEquals(folder, files(dir), "$label: every file of the folder byte for byte as it was")
        assertEquals(tables, open(db.path) { it.everything() }, "$label: every table as it was")
        return r.err
    }

    /** The first clock at which the clock's term passes the cap. */
    private val clockPastCap get() = epoch + cap / perMs + 1

    /**
     * The clock's term up to the cap is taken; a clock so far ahead that it passes the cap is refused, with nothing
     * changed, by a line that names the host's clock and not the database's counter.
     */
    @Test fun aClockSoFarAheadThatItsTermPassesTheCapIsRefusedAndNamed() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val (taken, takenEnv) = putBack(snapshot, "clockAtCap")
        assertEquals(perMs * (cap / perMs), atClock(clockPastCap - 1) { restoredTo(takenEnv) }, "the clock's term just below the cap is taken")
        assertTrue(open(taken.path) { it.long("SELECT MAX(rev) FROM changes") } <= cap)

        val (db, env) = putBack(snapshot, "clockPastCap")
        val from = fromOf(db.path)
        val err = atClock(clockPastCap) { assertRefusedAndUnchanged(db, env, "clockPastCap") }
        assertTrue("(${Instant.ofEpochMilli(clockPastCap)})" in err, "the line names the host's clock: $err")
        assertTrue("($from)" !in err, "and not the database's counter: $err")
    }

    // 7. The database's own counter.

    /**
     * A database whose own counter lies exactly one step below the cap is taken, to the cap; one less than a step below it
     * is refused, with nothing changed, by a line that names the database's counter and not the host's clock.
     */
    @Test fun aCounterLessThanAStepBelowTheCapIsRefusedAndNamed() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val now = server.now()
        val (atCap, atCapEnv) = putBack(snapshot, "counterAtCap") { it.exec("INSERT INTO changes(rev,kind,entityId,vaultId,at) VALUES(${cap - step},'item','x',NULL,$now)") }
        assertEquals(cap, restoredTo(atCapEnv), "exactly the cap is taken")
        assertEquals(cap, open(atCap.path) { it.long("SELECT MAX(rev) FROM changes") })

        val high = cap - step + 1
        val (db, env) = putBack(snapshot, "counterPastCap") { it.exec("INSERT INTO changes(rev,kind,entityId,vaultId,at) VALUES($high,'item','x',NULL,$now)") }
        val err = assertRefusedAndUnchanged(db, env, "counterPastCap")
        assertTrue("($high)" in err, "the line names the database's counter: $err")
        assertTrue("(${Instant.ofEpochMilli(now)})" !in err, "and not the host's clock: $err")
    }

    /**
     * A put-back database whose sequence for `changes` lies above its highest row (the newest rows gone, the numbers they
     * took still handed out), at a host clock before 2026-01-01T00:00:00Z so that the first term decides: the number is
     * the sequence raised by the step, not the highest row raised by the step.
     */
    @Test fun aSequenceAboveTheHighestRowIsWhereTheNumberStarts() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val (db, env) = putBack(snapshot, "sequence") { it.exec("UPDATE sqlite_sequence SET seq=(SELECT MAX(rev) FROM changes)+777 WHERE name='changes'") }
        val (highest, sequence) = open(db.path) { c -> c.long("SELECT MAX(rev) FROM changes") to c.long("SELECT seq FROM sqlite_sequence WHERE name='changes'") }
        assertEquals(highest + 777, sequence, "the sequence lies above the highest row")
        val to = atClock(epoch - Clock.DAY_MS) { restoredTo(env) }
        assertEquals(sequence + step, to, "the number starts from the sequence ($sequence), not from the highest row ($highest)")
    }

    // 8. A refusal leaves everything as it was.

    /**
     * Each refusal (the counter, the clock, both) over a database with live sessions and the number of an earlier run's
     * jump leaves every table and every file as it was, that number included.
     */
    @Test fun eachRefusalLeavesEveryTableAndEveryFileOfTheFolderAsTheyWere() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val now = server.now()
        assertTrue(open(snapshot.db.path) { it.long("SELECT COUNT(*) FROM sessions WHERE revokedAt IS NULL") } > 0, "live sessions for the rollback to keep")
        val high = cap - step + 1
        // The number an earlier run's jump left in `meta`.
        val earlier = 7 * step
        val keep: (Connection) -> Unit = { it.exec("INSERT INTO meta(key,value) VALUES('${RestoredStart.LAST_JUMP_KEY}','$earlier')") }
        val raise: (Connection) -> Unit = { it.exec("INSERT INTO changes(rev,kind,entityId,vaultId,at) VALUES($high,'item','x',NULL,$now)") }
        val keepAndRaise: (Connection) -> Unit = { keep(it); raise(it) }
        val cases = listOf(
            Triple("counter", now, keepAndRaise),
            Triple("clock", clockPastCap, keep),
            Triple("both", clockPastCap, keepAndRaise),
        )
        for ((label, at, edit) in cases) {
            val (db, env) = putBack(snapshot, label, edit)
            assertEquals(earlier, lastJumpRow(db.path), "$label: the earlier run's number is in place")
            val from = fromOf(db.path)
            val err = atClock(at) { assertRefusedAndUnchanged(db, env, label) }
            assertEquals(earlier, lastJumpRow(db.path), "$label: the earlier run's number is as it was")
            val namesCounter = "($from)" in err
            val namesClock = "(${Instant.ofEpochMilli(at)})" in err
            assertEquals(label != "clock", namesCounter, "$label: the line names the database's counter only when it is too high: $err")
            assertEquals(label != "counter", namesClock, "$label: the line names the host's clock only when it is too far ahead: $err")
        }
    }

    // 9. One step.

    /**
     * The jump's row, the jump's number in `meta` (over the number an earlier run left there) and the record, each made to
     * fail by a trigger: the command fails and every table is as it was, the earlier number included.
     */
    @Test fun aFailureOfTheJumpsWritesLeavesEveryTableAsItWas() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val a = signedIn("saver").account(origin)!!
        assertNull(a.putItem(assertNotNull(a.personalVaultId), doc("one")).second)
        a.synced()
        val snapshot = takeSnapshot()
        val triggers = listOf(
            "counterRow" to "CREATE TRIGGER t BEFORE INSERT ON changes WHEN NEW.kind='counter' BEGIN SELECT RAISE(ABORT,'test: counter row'); END",
            "record" to "CREATE TRIGGER t BEFORE INSERT ON meta WHEN NEW.key='${RestoredStart.RECORD_KEY}' BEGIN SELECT RAISE(ABORT,'test: record'); END",
            "lastJump" to "CREATE TRIGGER t BEFORE UPDATE ON meta WHEN NEW.key='${RestoredStart.LAST_JUMP_KEY}' BEGIN SELECT RAISE(ABORT,'test: last jump'); END",
        )
        val earlier = 7 * step
        for ((label, trigger) in triggers) {
            val (db, env) = putBack(snapshot, label) {
                it.exec("INSERT INTO meta(key,value) VALUES('${RestoredStart.LAST_JUMP_KEY}','$earlier')")
                it.exec(trigger)
            }
            assertTrue(open(db.path) { it.long("SELECT COUNT(*) FROM sessions WHERE revokedAt IS NULL") } > 0, "$label: live sessions to end")
            val before = open(db.path) { it.everything() }
            val r = adminRestored(env)
            assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
            assertTrue("test: " in r.err && r.err.trim().endsWith("nothing was changed"), "$label: ${r.err}")
            assertEquals(before, open(db.path) { it.everything() }, "$label: nothing changed in any table")
            assertEquals(earlier, lastJumpRow(db.path), "$label: the earlier run's number is as it was")
        }
    }

    /**
     * Put back without the command, the server runs and numbers a save again, it stops (a clean copy of its files), and the
     * command is run late on those files: the number is worked out from the put-back life's highest number, and a device
     * that synced in the old life and one that synced in the put-back life are both served it as `lastJumpRev`, above
     * each one's cursor. The database goes back as a file copy with a write-ahead header, the shape the start takes
     * without the command.
     */
    @Test fun theCommandRunLateAfterThePutBackServerHasRun() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val old = signedIn("old-life")
        val mid = signedIn("put-back-life")
        val a = old.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        mid.account(origin)!!.synced()
        val snapshot = takeSnapshot()
        for (i in 1..3) assertNull(a.putItem(v, doc("after $i")).second)
        val oldCursor = cursor(old)
        restoreFrom(snapshot) { env -> walPutBack(env) }
        assertNull(mid.account(origin)!!.putItem(v, doc("renumbered")).second)
        val midCursor = cursor(mid)
        val (from, to, now) = restoreWithTheCommand(takeSnapshot())
        assertEquals(midCursor, from, "the number starts from the put-back life's highest")
        assertEquals(expectedTo(from, now), to)
        for ((h, c) in listOf(old to oldCursor, mid to midCursor)) {
            assertEquals(to, lastJumpServedFrom(backAndPull(h), c), "${h.deviceName}: served the run's number")
            assertTrue(to > c, "${h.deviceName}: the run's number $to lies above the cursor $c")
        }
    }

    // 10. A second run right after the first.

    /**
     * A second run on the same files jumps again, by at least the step; `changes` gains one row and `meta` none; the one
     * row of the jump's number holds the first run's number, then the second's.
     */
    @Test fun aSecondRunRightAfterTheFirst() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val now = server.now()
        val (db, env) = putBack(snapshot, "twice")
        val counts = { open(db.path) { c -> c.long("SELECT COUNT(*) FROM changes") to c.long("SELECT COUNT(*) FROM meta") } }
        val (changes0, meta0) = counts()
        assertEquals(0L, lastJumpRows(db.path), "no number of a jump before the first run")
        val to1 = restoredTo(env)
        assertEquals(expectedTo(fromOf(snapshot.db.path), now), to1)
        assertEquals(changes0 + 1 to meta0 + 2, counts(), "the first run: one row of changes (the jump's), two of meta (the record, the jump's number)")
        assertEquals(1L to to1, lastJumpRows(db.path) to lastJumpRow(db.path), "the first run's number")
        val to2 = restoredTo(env)
        assertTrue(to2 - to1 >= step, "the second run jumps again by at least the step: $to1, then $to2")
        assertEquals(expectedTo(to1, now), to2)
        assertEquals(changes0 + 2 to meta0 + 2, counts(), "the second run: one more row of changes, and meta as many rows as after the first")
        assertEquals(1L to to2, lastJumpRows(db.path) to lastJumpRow(db.path), "one row of the jump's number, the second run's")
        assertEquals(listOf("$to1|0", "$to2|0"), counterRows(db.path))
    }

    // 11. A host clock ahead at the command, put right afterwards.

    /**
     * The snapshot put back with the command while the host's clock is [aheadMs] ahead of the server's, the clock put
     * right before the server starts. A device signs in after the restore (its cursor at the jump), another deletes X,
     * 31 days pass and the sweep runs. The device's next pull tells it of the deletion (a delta that carries it, or `410`
     * and the full list): the device then holds what the server holds, whatever the host's clock said at the command.
     */
    private fun aDeviceAtTheJumpAfterADeletionAgesOut(aheadMs: Long) = world {
        operator()
        member("alice")
        originListener("kept copies")
        val a = signedIn("saver").account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        val x = assertNotNull(a.putItem(v, doc("doomed")).first).itemId
        assertNull(a.putItem(v, doc("kept")).second)
        a.synced()
        val snapshot = takeSnapshot()
        restoreFrom(snapshot) { env -> atClock(server.now() + aheadMs) { restoredTo(env) } }

        val atJump = signedIn("at-the-jump")
        val c = cursor(atJump)
        val d = passwordDevice("deleter", email).account(origin)!!
        d.synced()
        assertNull(d.deleteItem(x).second, "the deletion")
        d.synced()
        server.advance(31 * Clock.DAY_MS)
        server.services.janitor.sweep()

        var mark = proxy.mark()
        atJump.account(origin)!!.sync()
        if (atJump.endedByServer(origin) != null) {
            mark = proxy.mark()
            assertIs<SignIn.SignedIn>(signInAgain(atJump), "${atJump.deviceName} signs in again")
            atJump.account(origin)!!.sync()
        }
        val pulls = pulls(mark)
        val first = pulls.firstOrNull { it.req.queryParam("since") == "$c" }?.let { served(it) }
        val held = itemNames(atJump.account(origin)!!.items(v))
        val truth = itemNames(passwordDevice("fresh", email).also { it.account(origin)!!.synced() }.account(origin)!!.items(v))
        assertEquals(setOf("kept"), truth, "the server holds")
        assertEquals(truth, held, "the device at the jump (cursor $c, first pull ${first ?: "none"}) holds what the server holds")
    }

    @Test fun aHostClockTwoDaysAheadAtTheCommandLetsNoDeletionAgeOutUnseen() = aDeviceAtTheJumpAfterADeletionAgesOut(2 * Clock.DAY_MS)

    @Test fun theSameCourseWithTheHostClockRightAtTheCommand() = aDeviceAtTheJumpAfterADeletionAgesOut(0)

    // 12. The host's clock, printed.

    /** The words before the time on the line with the host's clock of a run. */
    private val clockHead = "  this host's clock at this run: "

    /** That line for the host's clock [at]: the instant in ISO-8601, UTC. */
    private fun clockLine(at: Long) = "$clockHead${Instant.ofEpochMilli(at)} (UTC)"

    /** A put-back copy of the server's database, the command run on it at the host's clock [at]: taken; its lines and the database. */
    private fun World.linesOfARunAt(at: Long): Pair<List<String>, File> {
        val (db, env) = putBack(takeSnapshot(), "clockLine")
        val ran = atClock(at) { adminRestored(env) }
        assertEquals(0, ran.code, "${ran.out} ${ran.err}")
        return ran.out.lines() to db
    }

    /**
     * A run prints the host's clock it read, once, on the line directly after the change counter's and before the line
     * that says where its record is kept.
     */
    @Test fun aRunPrintsTheHostsClockOnceDirectlyAfterTheCounterLine() = world {
        operator()
        account(member("alice")).synced()
        val at = server.now() + Clock.HOUR_MS + 123
        val (lines, _) = linesOfARunAt(at)
        val shown = lines.joinToString("\n")
        val counter = lines.indexOfFirst { it.startsWith("  change counter raised from ") }
        assertTrue(counter >= 0, "the counter's line: $shown")
        assertEquals(1, lines.count { it.startsWith(clockHead) }, "the clock's line, once: $shown")
        assertEquals(clockLine(at), lines.getOrNull(counter + 1), "directly after the counter's line: $shown")
        assertTrue(lines.getOrNull(counter + 2)?.startsWith("Recorded in the server's own settings") == true, "and before the record's: $shown")
    }

    /**
     * The time on that line is the test clock's instant at the run, and the same instant as the one at the head of the
     * record line the command prints (and keeps in the server's own settings).
     */
    @Test fun theClockLinesTimeIsTheRunsClockAndTheRecordLinesTime() = world {
        operator()
        account(member("alice")).synced()
        val at = server.now() + 2 * Clock.DAY_MS + 4_567
        val (lines, db) = linesOfARunAt(at)
        val shown = lines.joinToString("\n")
        val time = assertNotNull(lines.singleOrNull { it.startsWith(clockHead) }, "the clock's line: $shown").removePrefix(clockHead).removeSuffix(" (UTC)")
        assertEquals(Instant.ofEpochMilli(at).toString(), time, "the test clock's instant: $shown")
        val recordAt = lines.indexOfFirst { it.startsWith("Recorded in the server's own settings") }
        val record = assertNotNull(lines.getOrNull(recordAt + 1), "the record line: $shown")
        assertEquals(record.substringBefore(' '), time, "the same instant as the record line's: $shown")
        val kept = open(db.path) { c -> c.prepareStatement("SELECT value FROM meta WHERE key=?").use { st -> st.setString(1, RestoredStart.RECORD_KEY); st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null } } }
        assertEquals(record, kept, "the record kept in the server's own settings is the one printed")
    }

    /**
     * A run refused after it read the host's clock and changed nothing (the database's counter above the cap, the clock's
     * term above it, both; each of the jump's writes failing; a database of another baseline) prints no clock line: it
     * prints nothing, and the line is not among what it says on stderr either. (Every refusal of the command any case
     * reaches is held to the same by [adminRestored].)
     */
    @Test fun aRefusedRunPrintsNoClockLine() = world {
        operator()
        account(member("alice")).synced()
        val snapshot = takeSnapshot()
        val now = server.now()
        val raise: (Connection) -> Unit = { it.exec("INSERT INTO changes(rev,kind,entityId,vaultId,at) VALUES(${cap - step + 1},'item','x',NULL,$now)") }
        val earlier: (Connection) -> Unit = { it.exec("INSERT INTO meta(key,value) VALUES('${RestoredStart.LAST_JUMP_KEY}','${7 * step}')") }
        fun trigger(sql: String): (Connection) -> Unit = { earlier(it); it.exec(sql) }
        val nothing: (Connection) -> Unit = {}
        val runs: List<Triple<String, Long, (Connection) -> Unit>> = listOf(
            Triple("counter", now, raise),
            Triple("clock", clockPastCap, nothing),
            Triple("both", clockPastCap, raise),
            Triple("counterRow", now, trigger("CREATE TRIGGER t BEFORE INSERT ON changes WHEN NEW.kind='counter' BEGIN SELECT RAISE(ABORT,'test: counter row'); END")),
            Triple("record", now, trigger("CREATE TRIGGER t BEFORE INSERT ON meta WHEN NEW.key='${RestoredStart.RECORD_KEY}' BEGIN SELECT RAISE(ABORT,'test: record'); END")),
            Triple("lastJump", now, trigger("CREATE TRIGGER t BEFORE UPDATE ON meta WHEN NEW.key='${RestoredStart.LAST_JUMP_KEY}' BEGIN SELECT RAISE(ABORT,'test: last jump'); END")),
            Triple("baseline", now, { c: Connection -> c.exec("UPDATE meta SET value='another' WHERE key='baseline'") }),
        )
        for ((label, at, edit) in runs) {
            val (db, env) = putBack(snapshot, label, edit)
            val before = open(db.path) { it.everything() }
            val r = atClock(at) { adminRestored(env) }
            assertEquals(1, r.code, "$label: refused: ${r.out} ${r.err}")
            assertEquals(before, open(db.path) { it.everything() }, "$label: nothing changed in any table")
            assertEquals("", r.out, "$label: nothing printed")
            assertFalse(clockHead.trim() in r.err, "$label: no clock line on stderr either: ${r.err}")
        }
    }
}
