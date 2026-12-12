package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireResult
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
import io.silencelen.andvari.server.RestoredStart.Target
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The change counter's jump in `andvari admin restored`, over the real server, the real
 * host tool and devices of the shared code that keep their copy at rest, as an app does; the proxy only records. A
 * device "ahead" synced after the snapshot: its cursor lies between the highest number the backup holds or has handed
 * out (`from`) and the jump (`to`). "Told to pull everything again" is the server's `410 resync_required` to a device's
 * sync. The housekeeping's retention fence is the one it keeps without a jump: a jump has no fence of its own.
 *
 * These tests hold what the server serves and what its database holds. What a device does with a jump it is served is
 * the shared engine's, and is held by the engine's own tests.
 */
class RestoredJumpTest {
    private val email = "alice@example.org"
    private val password get() = Steps.PASSWORD.toCharArray()

    private fun <T> open(path: String, block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$path").use(block)

    private fun Connection.long(sql: String): Long = createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getLong(1) else -1L } }

    private val World.dbPath: String get() = HostCli.configFrom(server.envFile).dbPath

    /** The highest number the database at [path] holds or its sequence has handed out: where a jump starts. */
    private fun fromOf(path: String): Long =
        open(path) { c -> maxOf(c.long("SELECT COALESCE(MAX(rev),0) FROM changes"), c.long("SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name='changes'),0)")) }

    /** The numbers of the jumps' own rows in `changes`, lowest first. */
    private fun World.counterRows(): List<Long> = open(dbPath) { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT rev FROM changes WHERE kind='counter' AND entityId='jump' AND vaultId IS NULL ORDER BY rev").use { rs ->
                buildList { while (rs.next()) add(rs.getLong(1)) }
            }
        }
    }

    /** The keys of the server's own settings. */
    private fun World.metaKeys(): Set<String> = open(dbPath) { c ->
        c.createStatement().use { st -> st.executeQuery("SELECT key FROM meta").use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } } }
    }

    /** The number of the last jump the server's own settings hold, null where they hold none. */
    private fun World.lastJumpRow(): Long? = open(dbPath) { c ->
        c.prepareStatement("SELECT value FROM meta WHERE key=?").use { st ->
            st.setString(1, RestoredStart.LAST_JUMP_KEY)
            st.executeQuery().use { rs -> if (rs.next()) rs.getString(1).toLong() else null }
        }
    }

    /** The `lastJumpRev` of every `200` answer to a pull since [mark]; there must be at least one. */
    private fun World.lastJumpsServedSince(mark: Int): List<Long?> {
        val answers = pulls(mark).filter { it.served?.status == 200 }
        assertTrue(answers.isNotEmpty(), "a pull answered 200 since the mark: ${pulls(mark).map { it.req }}")
        return answers.map { lastJumpServed(it) }
    }

    /** The pulls (`GET /sync`) since [mark], each as the cursor it sent and the answer it was served. */
    private fun World.pulls(mark: Int, tag: String? = null): List<Exchange> = proxy.since(mark)
        .filter { it.req.route == WireRoute.SYNC && (tag == null || it.req.tag == tag) }

    /** The cursors the server told to pull everything again since [mark]. */
    private fun World.toldToPullEverything(mark: Int): List<Long> = pulls(mark)
        .filter { it.served?.status == 410 }
        .mapNotNull { it.req.queryParam("since")?.toLongOrNull() }

    /** The email each device signs in with. */
    private val emailOf = HashMap<Host, String>()

    /** A device that keeps its copy at rest (as an app does), its person through the Trust Gate and signed in as [mail]. */
    private suspend fun World.signedIn(name: String, mail: String = email): Host = server.switchedDevice(name).also { h ->
        emailOf[h] = mail
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        assertIs<SignIn.SignedIn>(h.onboarding(origin).signIn(mail, password))
    }

    /** A sign-in again on [h]: through the Trust Gate when the device asks for it first, the password typed again at each try. */
    private suspend fun World.signInAgain(h: Host): SignIn {
        val mail = emailOf[h] ?: email
        val first = h.onboarding(origin).signIn(mail, password)
        if (first !is SignIn.TrustGateFirst) return first
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        return h.onboarding(origin).signIn(mail, password)
    }

    /**
     * After the command, [h]'s next request finds its session ended (ended by the command, or, for a session made after
     * the backup, unknown to the put-back database); its person signs in again. Answers the proxy's mark taken after the
     * refused request and before the sign-in, from which the device's pulls after the restore are read.
     */
    private suspend fun World.signedInAgain(h: Host): Int {
        h.account(origin)!!.sync()
        val ended = h.endedByServer(origin)?.code
        assertTrue(ended == WireErrors.SESSION_REVOKED || ended == WireErrors.INVALID_REFRESH, "${h.deviceName}: its session ended ($ended)")
        val mark = proxy.mark()
        assertIs<SignIn.SignedIn>(signInAgain(h), "${h.deviceName} signs in again")
        return mark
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

    private suspend fun World.cursor(h: Host): Long = assertIs<SyncOutcome.Synced>(h.account(origin)!!.sync(), "${h.deviceName} syncs").rev

    /** The served answer of [x] as (status, `rev`, `full`); `rev` and `full` are null for an answer that is not a sync's. */
    private fun served(x: Exchange): Triple<Int, Long?, Boolean?> {
        val r = assertNotNull(x.served, "$x was served")
        val j = r.json
        return Triple(r.status, j?.get("rev")?.jsonPrimitive?.long, j?.get("full")?.jsonPrimitive?.boolean)
    }

    /** The `lastJumpRev` served in the answer of [x]: null where the answer carries none. */
    private fun lastJumpServed(x: Exchange): Long? = assertNotNull(x.served, "$x was served").json?.get("lastJumpRev")?.jsonPrimitive?.long

    /**
     * The first pull after the restore, at the wire. alice's device saves, syncs, the snapshot is taken, three more saves
     * and a sync give it a cursor above everything the backup holds. The snapshot is put back, the host tool's command
     * runs on it, the server starts, the device's person signs in again and it syncs once. Its first pull, from its kept
     * cursor, is served `200` with `full = false` and a number at least [RestoredStart.JUMP_STEP] above the highest the
     * backup holds or had handed out, and no pull is told to pull everything again; the database holds the jump's own row
     * of `changes` at that number, `meta` no keys but the command's record and the jump's number more; the command printed
     * the counter's line. The first pull carries `lastJumpRev`, the jump's own number, above the device's cursor. The
     * device then fetches the rules (`GET /client-policy`): there is at least one such answer since the sign-in, and
     * every one carries the same number; no other answer since the sign-in carries it (a `410`, a push, the card chain).
     */
    @Test fun theFirstPullAfterTheRestoreIsServedTheJump() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("ahead")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        for (i in 1..3) assertNull(a.putItem(v, doc("after $i")).second)
        val s = cursor(ah)

        var from = -1L
        var printed = ""
        var keysBefore = emptySet<String>()
        restoreFrom(snapshot) { env ->
            val path = HostCli.configFrom(env).dbPath
            from = fromOf(path)
            keysBefore = open(path) { c -> c.createStatement().use { st -> st.executeQuery("SELECT key FROM meta").use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } } } }
            val ran = adminRestored(env)
            assertEquals(0, ran.code, "${ran.out} ${ran.err}")
            printed = ran.out
        }
        assertTrue(s > from, "the device synced after the snapshot: $s > $from")

        val mark = signedInAgain(ah)
        ah.account(origin)!!.sync()
        // The device fetches the rules once more, as an app does at its next start: with its new session's token.
        assertIs<WireResult.Ok<String>>(ah.client(origin).call(WireRoute.CLIENT_POLICY, decode = { it }), "the rules' answer after the sign-in again")
        val pulls = pulls(mark)
        val first = pulls.firstOrNull { it.req.queryParam("since") == "$s" }
        assertNotNull(first, "the device pulled from its kept cursor $s: ${pulls.map { it.req }}")
        val (status, rev, full) = served(first)
        assertEquals(200, status, "the first pull from $s: $first")
        assertTrue(rev != null && rev >= from + RestoredStart.JUMP_STEP, "the first pull from $s is served a number at least a step above $from: $rev")
        assertEquals(false, full, "a delta, not the full list")
        assertEquals(emptyList(), pulls.filter { it.served?.status == 410 }.map { it.req }, "no pull is told to pull everything again")

        val to = counterRows().singleOrNull()
        assertNotNull(to, "one row of changes is the jump's: ${counterRows()}")
        assertTrue(rev >= to, "served at or above the jump: $rev, $to")
        assertEquals(to, lastJumpServed(first), "the first pull from $s carries the jump's own number")
        assertTrue(to > s, "the served number lies above the device's cursor: $to > $s")
        // The rules' answer carries it too, the same number.
        val policies = proxy.since(mark).filter { it.req.route == WireRoute.CLIENT_POLICY && it.served?.status == 200 }
        assertTrue(policies.isNotEmpty(), "the rules were answered since the sign-in: ${proxy.since(mark).map { it.req }}")
        assertEquals(policies.map { to }, policies.map { lastJumpServed(it) }, "every rules' answer since the sign-in carries the jump's own number")
        val others = proxy.since(mark).filterNot { (it.req.route == WireRoute.SYNC || it.req.route == WireRoute.CLIENT_POLICY) && it.served?.status == 200 }
        assertTrue(others.isNotEmpty(), "other answers were served since the sign-in")
        assertEquals(emptyList(), others.filter { x -> listOfNotNull(x.upstream, x.served).any { "lastJumpRev" in it.text } }.map { it.req }, "no other answer carries it")
        assertEquals(to, lastJumpRow(), "the server's own settings hold the jump's number")
        assertEquals(keysBefore + RestoredStart.RECORD_KEY + RestoredStart.LAST_JUMP_KEY, metaKeys(), "meta gains the command's record and the jump's number, and nothing else")
        assertTrue("\n  change counter raised from $from to $to\n" in printed, printed)
    }

    /**
     * Over the whole of a device's life across a restore, from its first request on: the device fetches the rules,
     * saves, syncs, the snapshot is taken, it saves and syncs again, the snapshot is put back and the command runs, its
     * person signs in again, it syncs (served the jump above its cursor, it stops its copy), fetches the rules, its person
     * leaves the stop by a sign-out and a sign-in again, and it saves and syncs. Of every answer in that log, as the server
     * sent it and as the device was served it, only a sync's answer and the rules' answer carry `lastJumpRev`; both do,
     * and the log holds answers of other routes too.
     */
    @Test fun onlyTheSyncAndTheRulesCarryTheNumber_overTheWholeLog() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val h = signedIn("phone")
        val a = h.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertIs<WireResult.Ok<String>>(h.client(origin).call(WireRoute.CLIENT_POLICY, decode = { it }), "the rules before the restore")
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        for (i in 1..3) assertNull(a.putItem(v, doc("after $i")).second)
        a.synced()
        restoreWithTheCommand(snapshot)
        signedInAgain(h)
        h.account(origin)!!.sync()
        assertIs<WireResult.Ok<String>>(h.client(origin).call(WireRoute.CLIENT_POLICY, decode = { it }), "the rules after the restore")
        leavesTheStop(h)
        val b = h.account(origin)!!
        assertNull(b.putItem(assertNotNull(b.personalVaultId), doc("after the restore")).second)
        b.synced()

        val log = proxy.since(0)
        val carriers = log.filter { x -> listOfNotNull(x.upstream, x.served).any { "lastJumpRev" in it.text } }.map { it.req.route }.toSet()
        assertEquals(setOf(WireRoute.SYNC, WireRoute.CLIENT_POLICY), carriers, "the routes whose answers carry lastJumpRev")
        val routes = log.map { it.req.route }.toSet()
        assertTrue((routes - carriers).isNotEmpty(), "the log holds answers of other routes: $routes")
    }

    private fun World.fence(): Long = open(dbPath) { it.long("SELECT CAST(value AS INTEGER) FROM meta WHERE key='oldestRetainedRev'") }

    private fun World.currentRev(): Long = open(dbPath) { it.long("SELECT COALESCE(MAX(rev),0) FROM changes") }

    private fun World.restoreWithTheCommand(snapshot: Snapshot, runs: Int = 1) = restoreFrom(snapshot) { env ->
        repeat(runs) { adminRestored(env).also { assertEquals(0, it.code, "${it.out} ${it.err}") } }
    }

    /** [h] finds its session ended, its person signs in again, and it syncs once: its pulls from the sign-in on. */
    private suspend fun World.backAndPull(h: Host): List<Exchange> {
        val mark = signedInAgain(h)
        h.account(origin)!!.sync()
        return pulls(mark)
    }

    /** The answer served to the first of [pulls] from [since], as (status, `rev`, `full`). */
    private fun firstFrom(pulls: List<Exchange>, since: Long): Triple<Int, Long?, Boolean?> {
        val x = pulls.firstOrNull { it.req.queryParam("since") == "$since" }
        return served(assertNotNull(x, "a pull from $since: ${pulls.map { it.req }}"))
    }

    /** The first of [pulls] from [since] is served `200`, a delta, at or above [atLeast]; answers the served number. */
    private fun assertDeltaFrom(pulls: List<Exchange>, since: Long, atLeast: Long, what: String): Long {
        val (status, rev, full) = firstFrom(pulls, since)
        assertEquals(200, status, "$what: the pull from $since")
        assertEquals(false, full, "$what: a delta, not the full list")
        assertTrue(rev != null && rev >= atLeast, "$what: served $rev, at least $atLeast")
        return rev
    }

    /** The `lastJumpRev` served to the first of [pulls] from [since]. */
    private fun lastJumpFrom(pulls: List<Exchange>, since: Long): Long? =
        lastJumpServed(assertNotNull(pulls.firstOrNull { it.req.queryParam("since") == "$since" }, "a pull from $since: ${pulls.map { it.req }}"))

    /**
     * The first of [pulls] from [since] is told to pull everything again and carries no `lastJumpRev`, and the full list
     * fetched after it carries a number at or above [atLeast] and `lastJumpRev` equal to [lastJump], the last run's
     * number, which lies above [since]; answers the full list's number.
     */
    private fun assertToldToPullEverythingFrom(pulls: List<Exchange>, since: Long, atLeast: Long, lastJump: Long, what: String): Long {
        val i = pulls.indexOfFirst { it.req.queryParam("since") == "$since" }
        assertTrue(i >= 0, "$what: a pull from $since: ${pulls.map { it.req }}")
        assertEquals(410, served(pulls[i]).first, "$what: the pull from $since is told to pull everything again")
        assertNull(lastJumpServed(pulls[i]), "$what: the 410 carries no lastJumpRev")
        val full = assertNotNull(pulls.drop(i + 1).firstOrNull { it.served?.status == 200 }, "$what: the full list after the 410")
        val (_, rev, isFull) = served(full)
        assertEquals(true, isFull, "$what: the full list")
        assertTrue(rev != null && rev >= atLeast, "$what: the full list carries $rev, at least $atLeast")
        assertEquals(lastJump, lastJumpServed(full), "$what: the full list carries the last run's number")
        assertTrue(lastJump > since, "$what: the last run's number $lastJump lies above the cursor $since")
        return rev
    }

    /**
     * Devices exactly at the number before the jump (it synced at the snapshot) and inside the range, with the backup's
     * newest change 31 days old when the command runs and the housekeeping's sweep after it. The jump's row is the only
     * change younger than the retention time, so the fence is the jump's own number and every older row goes; each device
     * is told to pull everything again, and the full list it then fetches carries the jump.
     */
    @Test fun devicesBelowTheJumpAndAnOldBackupWithTheSweepAreToldToPullEverything() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("ahead-saver")
        val bh = signedIn("ahead")
        val dh = signedIn("at-the-snapshot")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        for (h in listOf(ah, bh)) h.account(origin)!!.synced()
        val atSnapshot = cursor(dh)
        val snapshot = takeSnapshot()
        val from = fromOf(snapshot.db.path)
        for (i in 1..3) assertNull(a.putItem(v, doc("after $i")).second)
        val aheadSaver = cursor(ah)
        val ahead = cursor(bh)
        server.advance(31 * Clock.DAY_MS)

        restoreWithTheCommand(snapshot)
        val to = counterRows().single()
        assertEquals(from, atSnapshot, "the device at the snapshot is exactly at the number before the jump")
        assertTrue(ahead in (from + 1) until to && aheadSaver in (from + 1) until to, "inside the range: $from < $ahead, $aheadSaver < $to")
        server.services.janitor.sweep()
        assertEquals(to, fence(), "the fence is the jump's own number")
        assertEquals(listOf(to), counterRows(), "the jump's row is the newest and stays")

        assertToldToPullEverythingFrom(backAndPull(dh), from, to, to, "at the snapshot")
        assertToldToPullEverythingFrom(backAndPull(bh), ahead, to, to, "ahead")
        assertToldToPullEverythingFrom(backAndPull(ah), aheadSaver, to, to, "ahead, the one that saved")
    }

    /**
     * A backup one day old, the command, then a month of daily saves by other devices with the sweep every day, while the
     * device that saved after the snapshot stays away (a phone in a drawer). On the 32nd day the jump's own row has aged
     * out and been deleted, and the fence lies above the jump; the device away comes back: it is told to pull everything
     * again, and the full list carries a number above the jump. The jump's number stays in the server's own settings and
     * the full list carries it as `lastJumpRev`.
     */
    @Test fun aRecentBackupAndADeviceAwayForAMonthWithTheSweep() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("ahead-saver")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        val from = fromOf(snapshot.db.path)
        for (i in 1..3) assertNull(a.putItem(v, doc("after $i")).second)
        val away = cursor(ah)
        server.advance(Clock.DAY_MS)
        restoreWithTheCommand(snapshot)
        val to = counterRows().single()
        assertTrue(away in (from + 1) until to)
        server.services.janitor.sweep()
        for (n in 1..31) {
            server.advance(Clock.DAY_MS)
            assertNull(passwordDevice("busy-$n", email).account(origin)!!.putItem(v, doc("busy $n")).second)
            server.services.janitor.sweep()
        }
        assertEquals(emptyList(), counterRows(), "the jump's own row has aged out")
        assertTrue(fence() > to, "the fence lies above the jump: ${fence()} > $to")

        assertEquals(to, lastJumpRow(), "the jump's number stays in the server's own settings after its row aged out")
        assertToldToPullEverythingFrom(backAndPull(ah), away, to + 1, to, "the device away")
    }

    // The attacks on the jump that a test over the server can hold.

    /**
     * A server that jumps when nothing was restored: the server's own starts write no row of the counter's jumps (two
     * restarts on the same files: no `counter` row, the counter where it was), no number of a last jump (its sync answers
     * serve `lastJumpRev` 0, as before them), and one run of the command after them gives exactly one row and the number
     * served from then on (the device, served it above its cursor, stops its copy, and its person leaves the stop by a
     * sign-out and a sign-in again). Two more restarts and a busy server with no run (forty saves) serve the same number
     * as before them, and write no other.
     */
    @Test fun aPlainRestartWritesNoJumpAndOneCommandAfterTwoRestartsGivesOneRow() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val sh = signedIn("saver")
        val a = sh.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("one")).second)
        var mark = proxy.mark()
        a.synced()
        assertEquals(listOf(0L), lastJumpsServedSince(mark).distinct(), "before any restart: 0")
        val rev = currentRev()
        repeat(2) { server.restart(emptyMap()) }
        assertEquals(emptyList(), counterRows(), "a plain start writes no row of a jump")
        assertEquals(rev, currentRev(), "the counter is where it was")
        assertNull(lastJumpRow(), "a plain start writes no number of a last jump")
        mark = proxy.mark()
        a.synced()
        assertEquals(listOf(0L), lastJumpsServedSince(mark).distinct(), "after two restarts: still 0")

        restoreWithTheCommand(takeSnapshot())
        assertEquals(1, counterRows().size, "one command: one row")
        val to = counterRows().single()
        assertEquals(to, lastJumpRow(), "the command writes its number")
        assertEquals(listOf(to), backAndPull(sh).filter { it.served?.status == 200 }.map { lastJumpServed(it) }.distinct(), "and it is served")
        leavesTheStop(sh)

        repeat(2) { server.restart(emptyMap()) }
        val b = sh.account(origin)!!
        for (i in 1..40) assertNull(b.putItem(v, doc("busy $i")).second)
        mark = proxy.mark()
        b.synced()
        assertTrue(currentRev() > to + 40 - 1, "the counter moved on: ${currentRev()}")
        assertEquals(listOf(to), lastJumpsServedSince(mark).distinct(), "after two more restarts and forty saves: the same number")
        assertEquals(to, lastJumpRow(), "and the same row")
        assertEquals(listOf(to), counterRows(), "and no other jump")
    }

    /**
     * A jump for one device and not another: the counter is one for the whole server. Two devices of two accounts, one
     * synced before the snapshot and one after it; after the command both sign in again and their first pulls are served
     * the same number, each as a delta, and the same `lastJumpRev`, the jump's own number, above both cursors.
     */
    @Test fun twoDevicesOfTwoAccountsAreServedTheSameNumber() = world {
        operator()
        member("alice")
        member("bob")
        originListener("kept copies")
        val ah = signedIn("alice-after", email)
        val bh = signedIn("bob-before", "bob@example.org")
        val a = ah.account(origin)!!
        assertNull(a.putItem(assertNotNull(a.personalVaultId), doc("before")).second)
        val before = cursor(bh)
        a.synced()
        val snapshot = takeSnapshot()
        val from = fromOf(snapshot.db.path)
        assertNull(a.putItem(a.personalVaultId!!, doc("after")).second)
        val after = cursor(ah)
        val mark = proxy.mark()
        restoreWithTheCommand(snapshot)
        val to = counterRows().single()
        assertTrue(before <= from && after > from, "one before the snapshot ($before), one after it ($after), from $from")
        val pullsA = backAndPull(ah)
        val pullsB = backAndPull(bh)
        val revA = assertDeltaFrom(pullsA, after, to, "alice's device")
        val revB = assertDeltaFrom(pullsB, before, to, "bob's device")
        assertEquals(revA, revB, "the same number for both")
        assertEquals(to, lastJumpFrom(pullsA, after), "alice's device is served the jump's number")
        assertEquals(to, lastJumpFrom(pullsB, before), "bob's device is served the same")
        assertTrue(to > after && to > before, "above both cursors: $to, $after, $before")
        assertEquals(emptyList(), toldToPullEverything(mark))
    }

    /**
     * A jump served and then taken back: after the command a save, a month and the sweep delete the jump's own row, and
     * the counter the server serves never falls below the jump, through two more sweeps; the device below the fence is
     * told to pull everything again and the full list carries the save above the jump.
     */
    @Test fun theCounterNeverFallsBelowTheJumpAfterItsRowAgesOut() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("ahead")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        val ahead = cursor(ah)
        restoreWithTheCommand(snapshot)
        val to = counterRows().single()
        assertTrue(ahead < to)
        assertNull(passwordDevice("saver", email).account(origin)!!.putItem(v, doc("x")).second)
        server.advance(31 * Clock.DAY_MS)
        repeat(3) { n ->
            server.services.janitor.sweep()
            assertEquals(emptyList(), counterRows(), "sweep ${n + 1}: the jump's own row has aged out")
            assertTrue(currentRev() > to, "sweep ${n + 1}: the counter stays above the jump: ${currentRev()} > $to")
        }
        assertToldToPullEverythingFrom(backAndPull(ah), ahead, to + 1, to, "served above the jump")
    }

    /**
     * A server put back without the command is not jumped: the server starts on the put-back files as they are (the
     * counter as the backup left it, no row of a jump). The command, run later while that server runs and its write-ahead
     * file lies beside the database, is refused, as it is today, and changes nothing: still no jump. The database goes
     * back as a file copy with a write-ahead header, the shape the start takes without the command.
     */
    @Test fun withoutTheCommandNoJumpAndTheCommandIsRefusedLaterWhileTheWriteAheadFileLiesBeside() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val a = signedIn("saver").account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        val backup = fromOf(snapshot.db.path)
        assertNull(a.putItem(v, doc("after")).second)
        a.synced()
        restoreFrom(snapshot) { env -> walPutBack(env) }
        assertEquals(backup, currentRev(), "put back without the command: the counter as the backup left it")
        assertEquals(emptyList(), counterRows())
        assertTrue(File("$dbPath-wal").exists(), "the running server's write-ahead file lies beside the database")
        val later = adminRestored(server.envFile)
        assertEquals(1, later.code, "${later.out} ${later.err}")
        assertTrue("andvari.db-wal" in later.err && "stop the server" in later.err && "Nothing was changed." in later.err, later.err)
        assertEquals(backup, currentRev(), "still no jump")
        assertEquals(emptyList(), counterRows())
    }

    /**
     * The next sign-in of the stopped devices is not treated differently: the command ends every session alike. Two
     * devices of one account, both synced after the snapshot at the same cursor; one signs in again at once, the other
     * after a save by a third device. Each pull is served `200`, a delta, the first at the jump and the second one above
     * it; neither is told to pull everything again.
     */
    @Test fun twoDevicesThatSignInAgainGetTheSameShapeOfAnswer() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("one")
        val bh = signedIn("two")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        assertNull(a.putItem(v, doc("after")).second)
        val one = cursor(ah)
        val two = cursor(bh)
        assertEquals(one, two, "both at the same cursor")
        val mark = proxy.mark()
        restoreWithTheCommand(snapshot)
        val to = counterRows().single()
        assertEquals(to, assertDeltaFrom(backAndPull(ah), one, to, "the one at once"), "served the jump itself")
        assertNull(passwordDevice("saver", email).account(origin)!!.putItem(v, doc("later")).second)
        assertEquals(to + 1, assertDeltaFrom(backAndPull(bh), two, to + 1, "the one after a save"), "served the save after the jump")
        assertEquals(emptyList(), toldToPullEverything(mark))
    }

    /**
     * A host clock set back by a day less a minute between two runs on the same backup, a limit and not a wish: the
     * second jump is smaller than the first. After the first jump the device stops its copy, and its person leaves the
     * stop by a sign-out and a sign-in again. A device that synced after the first, larger jump holds a cursor above the
     * new one: its pull is served a number below its cursor (a counter that went back, which a device takes as a
     * rollback, not as a jump), and `lastJumpRev` the second run's number, which lies below its cursor too.
     */
    @Test fun aClockSetBackGivesAJumpBelowACursorIsALimit() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val ah = signedIn("ahead")
        val a = ah.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()
        val snapshot = takeSnapshot()
        server.advance(Clock.DAY_MS)
        restoreWithTheCommand(snapshot)
        val to1 = counterRows().single()
        backAndPull(ah)
        leavesTheStop(ah)
        assertNull(ah.account(origin)!!.putItem(v, doc("after the first")).second)
        val cursor = cursor(ah)
        assertTrue(cursor > to1)

        server.advance(-Clock.DAY_MS + Clock.MINUTE_MS)
        restoreWithTheCommand(snapshot)
        val to2 = counterRows().single()
        assertTrue(to2 < cursor, "a limit, not a wish: the jump on the clock set back lies below the device's cursor: $to2 < $cursor")
        val pulls = backAndPull(ah)
        val (status, rev, _) = firstFrom(pulls, cursor)
        assertEquals(200, status)
        assertTrue(rev != null && rev < cursor, "a limit, not a wish: served a number below the cursor: $rev < $cursor")
        assertEquals(to2, lastJumpFrom(pulls, cursor), "served the second run's number")
        assertTrue(to2 <= cursor, "a limit, not a wish: the served number is not above the cursor: $to2 <= $cursor")
    }

    // The number itself.

    /** The constants the number is made of, literally: the step, the rate, the instant (2026-01-01T00:00:00Z) and the cap (2^52). */
    @Test fun theConstantsOfTheNumber() {
        assertEquals(1_000_000_000L, RestoredStart.JUMP_STEP, "the step")
        assertEquals(4_000L, RestoredStart.JUMP_PER_MS, "the rate, a millisecond")
        assertEquals(1_767_225_600_000L, RestoredStart.JUMP_EPOCH_MS, "the instant")
        assertEquals(Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(), RestoredStart.JUMP_EPOCH_MS, "the instant is 2026-01-01T00:00:00Z")
        assertEquals(4_503_599_627_370_496L, RestoredStart.MAX_REV, "the cap")
    }

    /**
     * The number at its edges, by the function the command uses: `from` counted as 0 where it is negative; a clock before
     * the instant counted as the instant, as far back as a clock can be; the higher term taken; the same backup twice,
     * a gap apart, gives two numbers exactly the rate times the gap apart, and one millisecond less gives the rate less;
     * exactly the cap taken on either side and above it refused, also where the arithmetic would overflow, with the cause
     * named.
     */
    @Test fun theNumberAtItsEdges() {
        val step = RestoredStart.JUMP_STEP
        val perMs = RestoredStart.JUMP_PER_MS
        val epoch = RestoredStart.JUMP_EPOCH_MS
        val cap = RestoredStart.MAX_REV
        fun to(from: Long, now: Long): Long = assertIs<Target.To>(RestoredStart.target(from, now), "from $from at $now").rev

        assertEquals(step, to(0, epoch), "nothing held, at the instant: the step")
        assertEquals(step, to(-5, epoch), "a negative number counts as 0")
        assertEquals(10 + step, to(10, epoch - Clock.DAY_MS), "a clock a day before the instant counts as the instant")
        assertEquals(10 + step, to(10, Long.MIN_VALUE), "a clock as far back as a clock can be counts as the instant")
        assertEquals(step, to(0, epoch + step / perMs), "the two terms equal")
        assertEquals(10 + step, to(10, epoch + step / perMs), "the counter's term the higher")
        assertEquals(step + perMs, to(0, epoch + step / perMs + 1), "one millisecond later the clock's term is the higher")
        val now = epoch + 300 * Clock.DAY_MS
        assertEquals(perMs * (now - epoch), to(10, now), "the clock's term")
        assertEquals(perMs * (now - epoch) + step, to(perMs * (now - epoch), now), "a counter as high as the clock's term: the first term")

        val gap = 125_000L
        assertEquals(perMs * gap, to(10, now + gap) - to(10, now), "$gap ms apart: exactly the rate times the gap")
        assertEquals(perMs * gap - perMs, to(10, now + gap - 1) - to(10, now), "one millisecond less: the rate less")

        assertEquals(cap, to(cap - step, epoch), "the counter's term exactly at the cap is taken")
        assertEquals(Target.AboveTheCap(counter = true, clock = false), RestoredStart.target(cap - step + 1, epoch), "the counter's term above the cap")
        assertEquals(Target.AboveTheCap(counter = true, clock = false), RestoredStart.target(Long.MAX_VALUE, epoch), "the counter's term overflows")
        val lastClock = epoch + cap / perMs
        assertEquals(perMs * (cap / perMs), to(0, lastClock), "the clock's term at the last millisecond within the cap is taken")
        assertEquals(Target.AboveTheCap(counter = false, clock = true), RestoredStart.target(0, lastClock + 1), "the clock's term above the cap")
        assertEquals(Target.AboveTheCap(counter = false, clock = true), RestoredStart.target(0, Long.MAX_VALUE), "the clock's term overflows")
        assertEquals(Target.AboveTheCap(counter = true, clock = true), RestoredStart.target(cap, lastClock + 1), "both")
    }
}
