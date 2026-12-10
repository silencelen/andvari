package io.silencelen.andvari.hostile

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The server's end of a session reaching the lock screen, case 4 (written before the fix; red first): the lock-generation stamp.
 */
class FPubLockStampTest {
    /**
     * CASE 4: a snapshot built before a lock and set after it is dropped.
     *
     * A publish runs on a thread that is not desk-main (a road the main check and the bridge are meant to close, kept here
     * as the stamp's own test: the stamp must hold even where a publish got off main) and is held inside its build
     * ([StallingState]) with the vault open; desk-main locks (its lock screen is set); then the held build is let go.
     * Desk-main is blocked on purpose until that publish has returned, so nothing else can publish in between, and the
     * snapshot is read at once.
     *
     * PROVES: the lock screen stays: phase LOCKED, no account, at once and after a later publish on desk-main; no snapshot
     * handed out after the lock's shows the open vault or an account.
     *
     * RED TODAY: publish() sets whatever it built: the open vault's snapshot, built before the lock, replaces the lock
     * screen (deterministic: the build is held until the lock is on show, and desk-main waits for that publish).
     *
     * GREEN WITH: (b), the lock-generation stamp (bumped wherever the phase leaves UNLOCKED; publish reads it before its
     * build and sets the snapshot only when it is unchanged). If the fix also makes an off-main publish fail or re-post
     * when the engine has no main check (mainCheck absent, as here), that is green too: the lock screen must stay either way.
     * No new API: the build is held through the device state's read of the format marker.
     */
    @Test fun aSnapshotBuiltBeforeALockAndSetAfterItIsDropped() = deskMainWorld { desk ->
        operator()
        member("alice")
        val flight = countAll("desk")
        val stall = StallingState()
        val app = signedInDesk(desk, "desk", "alice@example.org", stall)
        withContext(Dispatchers.IO) { flight.awaitNone() }
        desk.settle()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the vault is open")
        assertNotNull(app.keeper.established, "the bed: the account is open in the keeper")
        val builder = Executors.newSingleThreadExecutor { r -> Thread(r, "f-pub-builder").apply { isDaemon = true } }
        onClose {
            stall.releaseAll()
            builder.shutdownNow()
        }
        val faults = Faults("server's end, case 4 (lock-generation stamp)")
        coroutineScope {
            val rec = SnapshotRecord(app, desk)
            rec.start(this)
            try {
                val hold = stall.hold { it.name == "f-pub-builder" }
                val late = builder.submit(Callable { runCatching { app.publish() } })
                withContext(Dispatchers.IO) { hold.awaitHeld() }
                // Desk-main: the lock. Its own lock screen is set at once.
                app.lock()
                val lockScreen: AppSnapshot = app.snapshot
                assertEquals(AppPhase.LOCKED, lockScreen.phase, "the bed: the lock's own snapshot is the lock screen")
                hold.release()
                // Blocks desk-main on purpose: no main-thread publish can come between the late set and the read below.
                val outcome = late.get(30, TimeUnit.SECONDS)
                val now = app.snapshot
                println("server's end, case 4: the late publish ended with $outcome; on show: ${SnapshotRecord.line(now)}")
                faults.expect(now.phase == AppPhase.LOCKED) { "at once: the phase on show is ${now.phase}, not LOCKED (${SnapshotRecord.line(now)})" }
                faults.expect(now.account == null) { "at once: the open vault's account is on show after the lock (${now.account?.email})" }
                desk.settle()
                app.publish()
                desk.settle()
                val later = app.snapshot
                faults.expect(later.phase == AppPhase.LOCKED && later.account == null) { "after a later publish on desk-main: ${SnapshotRecord.line(later)}" }
                faults.addAll(
                    rec.afterFirst(
                        "case 4", "the lock screen",
                        marks = { it.phase == AppPhase.LOCKED },
                        allowed = { it.phase != AppPhase.UNLOCKED && it.account == null },
                    ),
                )
            } finally {
                rec.stop()
            }
        }
        faults.assertNone()
    }
}
