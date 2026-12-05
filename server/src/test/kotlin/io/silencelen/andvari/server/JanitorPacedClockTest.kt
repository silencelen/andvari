package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The janitor's deletions follow a paced clock (spec 03 §11.1): each sweep's purge time is the host's time, but
 * at most two days past the purge time of the sweep before. A host clock that jumps forward therefore cannot
 * purge a vault still in its grace or empty the trash in one sweep; a real gap catches up over later sweeps, and
 * a clock set back sweeps as of its own time.
 */
class JanitorPacedClockTest {
    private val crypto = TestKit.crypto
    private val day = Clock.DAY_MS
    private val gaugeName = "andvari.janitor.clock.ahead.seconds"

    private class World(val s: Services, val clock: MutableClock, val t: Long, val vaultId: String, val purgeAt: Long, val trashId: String)

    /** One account with a vault deleted at `t` (in its grace for 7 days) and one item in the trash since `t`. */
    private suspend fun ApplicationTestBuilder.world(): World {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c: HttpClient = client
        Flow.finishSetup(c, s)
        val a = Flow.member(c, s, "a@example.com")
        val t = clock.now()
        val vaultId = uuid()
        val g = VaultLog.sign(crypto, a.identity.sign, LogEntry.Genesis(vaultId, a.userId, t, a.identity.identityPubB64, "a".repeat(64)))
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/vaults/$vaultId/log", """{"entry":"${Bytes.toB64(g)}","metaBlob":"AAAA","wrappedVk":"AAAA"}""", a.token).status.value)
        val d = VaultLog.sign(crypto, a.identity.sign, LogEntry.Delete(vaultId, 1, sha256Hex(g), a.userId, t, Bytes.toB64(crypto.randomBytes(16))))
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/vaults/$vaultId/log", """{"entry":"${Bytes.toB64(d)}"}""", a.token).status.value)
        val purgeAt = s.db.read { db -> db.queryOne("SELECT purgeAt FROM vaults WHERE vaultId=?", vaultId) { it.getLong(1) } }!!
        assertEquals(t + 7 * day, purgeAt)
        val trashId = uuid()
        s.db.tx { db ->
            db.exec("INSERT INTO items(itemId,vaultId,rev,createdAt,updatedAt,deleted,formatVersion,blob) VALUES(?,?,?,?,?,1,1,NULL)", trashId, a.personalVaultId, 1L, t, t)
        }
        return World(s, clock, t, vaultId, purgeAt, trashId)
    }

    private fun World.sweep() = s.janitor.sweep(clock.now())
    private fun World.purgedAt(): Long? = s.db.read { db -> db.queryOne("SELECT purgedAt FROM vaults WHERE vaultId=?", vaultId) { it.longOrNull("purgedAt") } }
    private fun World.trashKept(): Boolean = s.db.read { db -> db.count("SELECT COUNT(*) FROM items WHERE itemId=?", trashId) } == 1L
    private fun World.auditUpTo(at: Long): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM audit WHERE at<=?", at) }
    private fun World.fence(): String? = s.db.read { db -> db.queryOne("SELECT value FROM meta WHERE key='oldestRetainedRev'") { it.getString(1) } }
    private fun World.gauge(): Double? = s.metrics.find(gaugeName).gauge()?.value()

    private fun errOf(block: () -> Unit): String {
        val before = System.err
        val out = ByteArrayOutputStream()
        System.setErr(PrintStream(out, true))
        try { block() } finally { System.setErr(before) }
        return out.toString()
    }

    @Test
    fun aClockJumpOf400Days_purgesNeitherTheVaultInGraceNorTheTrash_andDailySweepsPurgeEachOnlyOnceThePacedClockPassesIt() = testApplication {
        val w = world()
        w.sweep() // the day's ordinary sweep
        val auditBefore = w.auditUpTo(w.t)
        val fenceBefore = w.fence()

        w.clock.advance(400 * day) // no request in between: the host's clock jumped
        w.sweep()
        assertNull(w.purgedAt(), "the vault in its grace is not purged by a jumped clock")
        assertTrue(w.trashKept(), "the trash is not emptied by a jumped clock")
        assertEquals(auditBefore, w.auditUpTo(w.t), "audit rows stay")
        assertEquals(fenceBefore, w.fence(), "the changes fence stays")

        // The paced clock gains two days per sweep; each row goes at the first sweep whose purge time passes it.
        var paced = w.t + 2 * day
        var vaultSweep = 0
        var trashSweep = 0
        for (k in 1..40) {
            w.clock.advance(day)
            w.sweep()
            paced += 2 * day
            val purged = w.purgedAt()
            assertEquals(paced >= w.purgeAt, purged != null, "sweep $k: the vault is purged only once the paced clock passes its grace end")
            assertEquals(paced - Janitor.ITEM_TOMBSTONE_RETENTION_MS > w.t, !w.trashKept(), "sweep $k: the trash item goes only after 30 paced days")
            if (purged != null && vaultSweep == 0) { vaultSweep = k; assertEquals(paced, purged, "the purge is stamped with the paced time") }
            if (!w.trashKept() && trashSweep == 0) trashSweep = k
        }
        assertEquals(3, vaultSweep)
        assertEquals(15, trashSweep)
    }

    @Test
    fun aRealGapOf31Days_catchesUpInAboutAMonthOfDailySweeps_andNeverPurgesEarly() = testApplication {
        val w = world()
        w.sweep()
        w.clock.advance(31 * day) // the server was down for a month

        var paced = w.t
        var caughtUp = 0
        for (k in 1..40) {
            w.sweep()
            paced = minOf(w.clock.now(), paced + 2 * day)
            assertTrue(paced <= w.clock.now())
            val purged = w.purgedAt()
            assertEquals(paced >= w.purgeAt, purged != null, "sweep $k: the vault is purged only once the paced clock passes its grace end")
            if (purged != null) assertTrue(purged in w.purgeAt..w.clock.now(), "sweep $k: never before the grace end")
            assertEquals(paced - Janitor.ITEM_TOMBSTONE_RETENTION_MS > w.t, !w.trashKept(), "sweep $k: the trash item goes only after 30 paced days")
            if (caughtUp == 0 && paced == w.clock.now()) {
                caughtUp = k
                assertEquals(0.0, w.gauge(), "caught up: the clock is no longer ahead")
            }
            w.clock.advance(day)
        }
        assertEquals(30, caughtUp, "a gap of 31 days is caught up in about a month of daily sweeps")
        assertFalse(w.trashKept())
    }

    @Test
    fun aClockSetBack_sweepsAsOfTheRealNow_andPurgesNothingNew() = testApplication {
        val w = world()
        for (k in 0..5) {
            w.sweep()
            w.clock.advance(day)
        }
        assertNull(w.purgedAt())
        w.clock.advance(-30 * day) // the clock goes back a month
        val err = errOf { w.sweep() }
        assertFalse(err.contains("ahead"), err)
        assertEquals(0.0, w.gauge())
        assertNull(w.purgedAt(), "nothing new is purged")
        assertTrue(w.trashKept())

        // From there, each daily sweep runs as of its own time: the vault goes at the first sweep on or after its grace end.
        for (k in 1..60) {
            w.clock.advance(day)
            w.sweep()
            assertEquals(w.clock.now() >= w.purgeAt, w.purgedAt() != null, "sweep $k at ${w.clock.now() - w.t} ms past the delete")
            assertEquals(w.clock.now() - Janitor.ITEM_TOMBSTONE_RETENTION_MS > w.t, !w.trashKept(), "sweep $k")
        }
        assertEquals(w.purgeAt, w.purgedAt())
    }

    @Test
    fun aClockAheadOfThePacedClockByMoreThanTwoDays_isLoggedWithBothTimes_andShownByTheGauge() = testApplication {
        val w = world()
        // The first sweep a database ever runs takes the host's time: not ahead.
        w.clock.advance(3 * day)
        assertFalse(errOf { w.sweep() }.contains("ahead"))
        assertEquals(0.0, w.gauge())
        // Two days between sweeps is not ahead either.
        w.clock.advance(2 * day)
        assertFalse(errOf { w.sweep() }.contains("ahead"))
        assertEquals(0.0, w.gauge())

        val last = w.clock.now()
        w.clock.advance(400 * day)
        val err = errOf { w.sweep() }
        assertTrue(err.contains(Instant.ofEpochMilli(w.clock.now()).toString()), err)
        assertTrue(err.contains(Instant.ofEpochMilli(last + 2 * day).toString()), err)
        assertTrue(err.contains("ahead"), err)
        assertEquals((398 * day) / 1000.0, w.gauge())
    }

    /** What the server runs once, a few minutes after each start. */
    private fun World.boot() = s.janitor.bootSweep(clock.now())
    private fun World.pacedClock(): Long? =
        s.db.read { db -> db.queryOne("SELECT value FROM meta WHERE key=?", Janitor.PURGE_CLOCK_KEY) { it.getString(1).toLong() } }

    @Test
    fun tenRestartsUnderAClockJumpedBy400Days_purgeNothingAndLeaveThePacedClock_thenTheDailySweepMovesItTwoDays() = testApplication {
        val w = world()
        w.sweep() // the day's ordinary sweep
        assertEquals(w.t, w.pacedClock())
        val auditBefore = w.auditUpTo(w.t)
        val fenceBefore = w.fence()

        w.clock.advance(400 * day)
        for (k in 1..10) {
            w.boot() // the server restarted and ran its sweep after boot
            assertEquals(w.t, w.pacedClock(), "boot $k leaves the paced clock where it was")
            assertNull(w.purgedAt(), "boot $k: the vault in its grace is not purged")
            assertTrue(w.trashKept(), "boot $k: the trash is not emptied")
            assertEquals(auditBefore, w.auditUpTo(w.t), "boot $k: audit rows stay")
            assertEquals(fenceBefore, w.fence(), "boot $k: the changes fence stays")
            w.clock.advance(6 * 60 * 60 * 1000L)
        }
        assertTrue(w.gauge()!! > 2 * day / 1000.0, "the gauge shows the clock ahead without a daily sweep")

        w.sweep() // the first daily sweep after a real day in one process
        assertEquals(w.t + 2 * day, w.pacedClock(), "the daily sweep moves the paced clock by two days")
        assertNull(w.purgedAt(), "two paced days are still inside the grace")
        assertTrue(w.trashKept())
    }

    @Test
    fun theSweepAfterBoot_stillExpiresLinksAndCodesOnTheHostsTime_andStoresNoPacedClock() = testApplication {
        val w = world()
        w.sweep()
        val soon = w.t + 60 * 60 * 1000L
        w.s.db.tx { db ->
            db.exec("INSERT INTO links(linkId,kind,createdAt,expiresAt,offer,state) VALUES(?,?,?,?,?,'open')", "link-boot", "connect", w.t, soon, "{}")
            db.exec("INSERT INTO signup_codes(emailHash,codeMac,expiresAt) VALUES(?,?,?)", "hash-boot", "mac-boot", soon)
        }
        w.clock.advance(400 * day)
        w.boot()
        val state = w.s.db.read { db -> db.queryOne("SELECT state FROM links WHERE linkId=?", "link-boot") { it.getString(1) } }
        assertEquals("expired", state, "an open link past expiry is marked at boot")
        assertEquals(0L, w.s.db.read { db -> db.count("SELECT COUNT(*) FROM signup_codes WHERE emailHash=?", "hash-boot") }, "an expired code goes at boot")
        assertEquals(w.t, w.pacedClock(), "the sweep after boot stores no paced clock")
    }

    // When the server sweeps: one process at a time, on a fake real-time source, the host's clock moving with it.

    private class ProcessEnded : RuntimeException()

    private val hour = Clock.HOUR_MS
    private val minute = Clock.MINUTE_MS

    /** The host's clock moves to the next [h]:00 UTC (it stays when it reads exactly that). */
    private fun World.toHour(h: Int) {
        val now = clock.now()
        var at = Clock.utcDayStart(now) + h * hour
        if (at < now) at += day
        clock.ms = at
    }

    /**
     * One server process that lives [lifeMs] of real time; the host's clock moves with it. [onSleep] sees the real
     * time since the start at each wait. Returns the real times, since the start, of its whole sweeps.
     */
    private suspend fun World.process(lifeMs: Long, onSleep: (Long) -> Unit = {}): List<Long> {
        val origin = 987_654_321L
        var mono = origin
        val schedule = JanitorSchedule(s.clock, s.db, s.janitor, monotonicMs = { mono }, zone = ZoneOffset.UTC)
        val sweptAt = mutableListOf<Long>()
        var waits = 0
        try {
            schedule.run { ms ->
                while (sweptAt.size < schedule.wholeSweeps) sweptAt += mono - origin
                onSleep(mono - origin)
                assertTrue(++waits < 20_000, "the schedule waits a bounded number of times")
                assertTrue(ms > 0, "every wait is positive")
                val step = minOf(ms, origin + lifeMs - mono)
                mono += step
                clock.advance(step)
                if (mono - origin >= lifeMs) throw ProcessEnded()
            }
        } catch (_: ProcessEnded) {
        }
        return sweptAt
    }

    private fun World.lastWholeAt(): Long? =
        s.db.read { db -> db.queryOne("SELECT value FROM meta WHERE key=?", "janitorLastWholeAt") { it.getString(1).toLong() } }

    @Test
    fun aServerUpFrom8To22EveryDay_neverAt0430_sweepsWholeOnceADay_andPurgesTheVaultWhoseGraceEnded() = testApplication {
        val w = world()
        for (d in 0 until 10) {
            w.toHour(8)
            val swept = w.process(14 * hour)
            assertEquals(listOf(hour), swept, "day $d: one whole sweep, after an hour of real time")
            val sweptAtWall = w.clock.now() - 13 * hour
            assertEquals(sweptAtWall, w.lastWholeAt(), "day $d: the sweep's wall time is stored")
            assertEquals(sweptAtWall >= w.purgeAt, w.purgedAt() != null, "day $d: purged once its grace ended, never before")
        }
        assertTrue(w.purgedAt()!! in w.purgeAt..w.purgeAt + day)
        assertTrue(w.trashKept(), "the trash keeps its 30 days")
    }

    @Test
    fun underAClockJumpedBy400Days_restartsEvery10MinutesSweepNothing_a2HourProcessSweepsOnce_theNextNone() = testApplication {
        val w = world()
        w.sweep()
        assertEquals(w.t, w.pacedClock())
        w.clock.advance(400 * day)
        for (k in 1..144) assertEquals(emptyList(), w.process(10 * minute), "restart $k")
        assertEquals(w.t, w.pacedClock(), "a day of restarts leaves the paced clock where it was")
        assertNull(w.purgedAt())
        assertTrue(w.trashKept())

        assertEquals(listOf(hour), w.process(2 * hour), "a process that lives two hours sweeps once")
        assertEquals(w.t + 2 * day, w.pacedClock(), "two paced days")
        assertNull(w.purgedAt(), "two paced days are still inside the grace")

        assertEquals(emptyList(), w.process(12 * hour), "the next process that day sweeps nothing whole")
        assertEquals(w.t + 2 * day, w.pacedClock())
        assertTrue(w.trashKept())
    }

    @Test
    fun aClockSetBack3Days_sweepsNothingWholeUntil20HoursOfRealTimeInOneProcess() = testApplication {
        val w = world()
        w.toHour(8)
        w.sweep()
        assertEquals(w.clock.now(), w.lastWholeAt())
        w.clock.advance(-3 * day) // 08:00 three days earlier: 04:30 is then 20.5 hours away
        val start = w.clock.now()
        val swept = w.process(20 * hour + 20 * minute)
        assertEquals(1, swept.size, "$swept")
        assertTrue(swept[0] in 20 * hour..20 * hour + 10 * minute, "not before 20 hours: ${swept[0]}")
        assertEquals(start + swept[0], w.lastWholeAt(), "the stored time is rewritten to the clock's")
    }

    @Test
    fun aClockSetBackBySecondsBefore0430_neverGivesTwoWholeSweepsWithin20Hours_andTheNextComesOnceTheLastIs20HoursOld() = testApplication {
        val w = world()
        w.toHour(12)
        w.sweep()
        val last = w.clock.now() // 16.5 hours before the next 04:30
        w.toHour(3)
        val start = w.clock.now()
        var setBack = false
        val swept = w.process(26 * hour) { up ->
            if (!setBack && up > 0) {
                w.clock.advance(-20_000L) // during the wait for 04:30
                setBack = true
            }
        }
        assertTrue(setBack)
        // The set-back came before any whole sweep, so each one's wall time is the start's plus its real time, less 20 s.
        val wallTimes = listOf(last) + swept.map { start + it - 20_000L }
        val at0430 = 90 * minute
        assertTrue(swept.none { it in at0430..at0430 + hour }, "no whole sweep in the hour after 04:30: $swept")
        for (i in 1 until wallTimes.size) {
            assertTrue(wallTimes[i] - wallTimes[i - 1] >= 20 * hour, "whole sweeps $i and ${i - 1} are 20 hours apart: $wallTimes")
        }
        assertTrue(swept.isNotEmpty(), "a whole sweep comes once the last one is 20 hours old")
        assertTrue(wallTimes[1] in last + 20 * hour..last + 20 * hour + 10 * minute, "the next whole sweep: ${wallTimes[1] - last} ms after the last")
        assertEquals(2, swept.size, "and the next 04:30 sweeps again, over 20 hours later: $swept")
    }

    @Test
    fun underAClockJumpedBy400Days_aProcessStartedAboutAnHourBefore0430EachDay_sweepsWholeOncePerDay_notTwice() = testApplication {
        val w = world()
        w.sweep()
        assertEquals(w.t, w.pacedClock())
        w.clock.advance(400 * day)
        for (d in 0 until 10) {
            // 03:25: the hour of uptime ends just before 04:30, so the 04:30 wait ends later in the same process.
            w.toHour(3)
            w.clock.advance(25 * minute)
            val swept = w.process(3 * hour)
            assertEquals(listOf(hour), swept, "day $d: one whole sweep, after an hour of real time")
            assertEquals(w.t + 2 * (d + 1) * day, w.pacedClock(), "day $d: the paced clock gains two days a day")
            assertEquals(w.pacedClock()!! >= w.purgeAt, w.purgedAt() != null, "day $d: purged only once the paced clock passes its grace end")
        }
        assertTrue(w.trashKept(), "twenty paced days keep the trash")
    }

    @Test
    fun theScheduleRunsTheBootSweepFirst_andTheWholeSweepOnlyAfterItsWait() = testApplication {
        val w = world()
        w.sweep()
        w.s.db.tx { db ->
            db.exec("INSERT INTO links(linkId,kind,createdAt,expiresAt,offer,state) VALUES(?,?,?,?,?,'open')", "link-order", "connect", w.t, w.t + hour, "{}")
        }
        w.clock.advance(400 * day)
        val linkState = { w.s.db.read { db -> db.queryOne("SELECT state FROM links WHERE linkId=?", "link-order") { it.getString(1) } } }
        val seen = mutableListOf<Pair<String?, Long?>>()
        val swept = w.process(2 * hour) { seen += linkState() to w.pacedClock() }
        assertEquals("open" to w.t, seen[0], "nothing runs before the wait after start")
        assertEquals("expired" to w.t, seen[1], "the boot sweep runs first and moves no paced clock")
        assertEquals(listOf(hour), swept)
        assertEquals(w.t + 2 * day, w.pacedClock())
    }

    @Test
    fun theServerCallsItsSweepsOnlyThroughTheSchedule() {
        val dir = listOf(File("src/main/kotlin"), File("server/src/main/kotlin")).first { it.isDirectory }
        val callers = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.name != "JanitorSchedule.kt" }
            .filter { Regex("""janitor\.(bootSweep|sweep)\(""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList(), callers, "only the schedule calls the janitor's sweeps")
        val app = File(dir, "io/silencelen/andvari/server/App.kt").readText()
        assertTrue(app.contains("JanitorSchedule("), "App.kt starts the schedule")
    }
}
