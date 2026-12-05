package io.silencelen.andvari.server

import kotlinx.coroutines.delay
import java.time.ZoneId

/**
 * When the janitor runs (spec 03 §11.1). [BOOT_DELAY_MS] after start, the boot sweep ([Janitor.bootSweep]): only
 * the marking steps. The whole sweep ([Janitor.sweep]), deletions included, is considered when either
 *
 * - the daily wait for 04:30 local time ends; every such wait lasts at least [MIN_DAILY_WAIT_MS], so a clock set
 *   back a few seconds cannot give two whole sweeps back to back; or
 * - this process has run [UPTIME_MS] of real time without a whole sweep, so a server that is never up at 04:30
 *   still sweeps about once a day.
 *
 * Either way it runs only when the wall time of the last whole sweep (`meta` row [Janitor.LAST_WHOLE_KEY]) is at
 * least [STALE_MS] old; when the clock reads earlier than that stored time (it was set back), only after
 * [STALE_MS] of real time since this process's last whole sweep, or its start. A daily wait that ends too soon
 * after the last whole sweep runs nothing and waits for the next 04:30; the uptime rule may still take the sweep
 * later that day once it is due.
 *
 * Every wait is measured on [monotonicMs], which a change of the wall clock does not move. A clock that jumped
 * ahead and stays therefore gets one whole sweep (two paced days) from the first process that lives an hour; the
 * stored time then holds every later sweep back for about a real day, the 04:30 one too, and processes that live
 * under an hour never sweep whole. So at most one whole sweep comes in each real day, in every schedule.
 */
class JanitorSchedule(
    private val clock: Clock,
    private val db: Db,
    private val janitor: Janitor,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val warn: (String, Throwable) -> Unit = { m, e -> System.err.println("[andvari] $m: $e") },
) {
    companion object {
        const val BOOT_DELAY_MS = 5 * Clock.MINUTE_MS
        const val MIN_DAILY_WAIT_MS = Clock.HOUR_MS
        const val UPTIME_MS = Clock.HOUR_MS
        const val STALE_MS = 20 * Clock.HOUR_MS

        /** How often a process without a whole sweep looks at the stored time again. */
        const val CHECK_MS = 10 * Clock.MINUTE_MS
    }

    /** Whole sweeps this process has run. */
    @Volatile var wholeSweeps: Int = 0
        private set

    /** Runs until cancelled; [sleep] waits on real time. */
    suspend fun run(sleep: suspend (Long) -> Unit = { delay(it) }) {
        val start = monotonicMs()
        sleep(BOOT_DELAY_MS)
        runCatching { janitor.bootSweep(clock.now()) }.onFailure { warn("janitor sweep after boot failed", it) }
        // This process's start, then its last whole sweep, on the monotonic clock.
        var lastMark = start
        var dailyEnds = monotonicMs() + dailyWait()
        while (true) {
            val m = monotonicMs()
            val up = m - start
            val dailyDue = m >= dailyEnds
            if (dailyDue || (wholeSweeps == 0 && up >= UPTIME_MS)) {
                if (lastWholeIsStale(m - lastMark)) {
                    runCatching { janitor.sweep(clock.now()) }.onFailure { warn("janitor sweep failed", it) }
                    wholeSweeps++
                    lastMark = monotonicMs()
                    dailyEnds = lastMark + dailyWait()
                    continue
                }
                // Too soon after the last whole sweep: wait for the next 04:30.
                if (dailyDue) dailyEnds = m + dailyWait()
            }
            var next = minOf(dailyEnds - m, CHECK_MS)
            if (wholeSweeps == 0 && up < UPTIME_MS) next = minOf(next, UPTIME_MS - up)
            sleep(maxOf(next, 1L))
        }
    }

    private fun dailyWait(): Long = maxOf(msUntilNextDaily(4, 30, clock.now(), zone), MIN_DAILY_WAIT_MS)

    /**
     * Whether a whole sweep may run now by the stored time of the last one; [sinceMs] is the real time since this
     * process's last whole sweep, or its start.
     */
    private fun lastWholeIsStale(sinceMs: Long): Boolean {
        val last = runCatching {
            db.read { c -> c.queryOne("SELECT value FROM meta WHERE key=?", Janitor.LAST_WHOLE_KEY) { it.getString(1).toLongOrNull() } }
        }.getOrElse {
            warn("janitor schedule could not read the last sweep's time", it)
            return false
        }
        val now = clock.now()
        return when {
            last == null -> true
            now >= last -> now - last >= STALE_MS
            else -> sinceMs >= STALE_MS
        }
    }
}
