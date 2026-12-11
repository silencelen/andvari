package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.yield
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The engine's main check as a shipped app has it (a call off the main thread never throws): a change of the app's
 * state that starts off the main thread is made again on the main thread, whole, and none of it is made where it
 * started; the engine's diagnostics name the call and nothing else. A check that is wrong and answers "off main"
 * everywhere still lets each change land once: nothing is posted again and again.
 */
class FPubShippedModeTest {
    private val email = "alice@example.org"

    /** A shipped build's check over desk-main, with the engine's lines kept; [wrong] makes it answer false everywhere. */
    private class Shipped(desk: DeskMain) {
        val wrong = AtomicBoolean(false)
        val check: () -> Boolean = { !wrong.get() && desk.isMain() }
        private val lines = Collections.synchronizedList(ArrayList<String>())
        val log = CoreLog { event, detail -> lines += "$event $detail" }

        /** The lines of calls off the main thread, each as its event and its detail. */
        fun offMain(): List<String> = synchronized(lines) { lines.filter { it.startsWith("engine.off-main ") } }
    }

    /**
     * A desktop app on desk-main with the shipped check, its lines kept in [s], signed in to [email]: the vault is open.
     * Its work and its transport are the desk's own ([DeskMain.work], [deskTransport]), so every settle here waits for
     * the background work the opening starts (the first sync, the bell, the account's reads) as well as for desk-main's
     * queue: a line or a snapshot of that work can never land after a settle, in a window a test reads.
     */
    private suspend fun World.shippedDesk(desk: DeskMain, s: Shipped): EngineDesktopAppApi {
        operator()
        member("alice")
        val state = MemoryDeviceState()
        val engine = AppEngine(
            AppPlatform.LINUX, "Desk", deskTransport(desk, "desk", state), state, MemoryDeviceState(),
            createCryptoProvider(), server::now, baked = null, storeBuild = false, stores = null, main = desk.dispatcher, work = desk.work,
            mainCheck = s.check,
            offMainFails = false,
        )
        val app = deskApp(desk, engine)
        app.diagnostics = s.log
        toPasswordSignIn(app)
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(app.deskAt(), email, Steps.PASSWORD))
        desk.settle()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the vault opens")
        assertEquals(emptyList(), s.offMain(), "the bed: a plain sign-in calls nothing off desk-main")
        return app
    }

    /**
     * Runs [call] on a thread of its own while desk-main waits for it (at most 20 s), so whatever the call changed off
     * desk-main is seen before desk-main runs anything the call posted to it. Answers the thread's name.
     */
    private fun offMainWhileDeskWaits(call: () -> Unit): String {
        val failed = AtomicReference<Throwable>()
        val t = thread(name = "off-main-caller") {
            try {
                call()
            } catch (e: Throwable) {
                failed.set(e)
            }
        }
        t.join(20_000)
        assertFalse(t.isAlive, "the call off desk-main returned within 20 s")
        failed.get()?.let { throw it }
        return t.name
    }

    /** The phases the listeners were handed, in order. */
    private class Phases(app: EngineDesktopAppApi) {
        private val seen = Collections.synchronizedList(ArrayList<AppPhase>())
        val subscription = app.observe { seen += it.phase }

        fun all(): List<AppPhase> = synchronized(seen) { seen.toList() }

        /** How often the handed phase went from open to locked since the [from]th call (the call before it included). */
        fun locks(from: Int): Int = all().drop(maxOf(0, from - 1)).zipWithNext().count { (a, b) -> a == AppPhase.UNLOCKED && b == AppPhase.LOCKED }
    }

    /**
     * An off-main write of the phase in a shipped build is not made on the caller's thread: it lands when desk-main runs
     * what was posted to it, and one line names the call.
     */
    @Test fun anOffMainPhaseWriteInAShippedBuildLandsOnDeskMainAndIsSaidByName() = deskMainWorld { desk ->
        val s = Shipped(desk)
        val app = shippedDesk(desk, s)
        val caller = offMainWhileDeskWaits { app.phase = AppPhase.LOCKED }
        assertEquals(AppPhase.UNLOCKED, app.phase, "the write was not made on $caller")
        desk.settle()
        assertEquals(AppPhase.LOCKED, app.phase, "the write landed on desk-main")
        assertEquals(listOf("engine.off-main phase"), s.offMain(), "one line, the call's name and nothing else")
        // Back to the open vault, on desk-main, and locked as the person locks.
        app.phase = AppPhase.UNLOCKED
        app.lock()
        desk.settle()
        assertEquals(listOf("engine.off-main phase"), s.offMain(), "nothing more off desk-main")
    }

    /**
     * An off-main lock in a shipped build changes nothing on the caller's thread (no phase, no snapshot); desk-main then
     * makes the whole lock, the lock screen is handed out on desk-main only, and one line names the call.
     */
    @Test fun anOffMainLockInAShippedBuildIsMadeWholeOnDeskMain() = deskMainWorld { desk ->
        val s = Shipped(desk)
        val app = shippedDesk(desk, s)
        val handed = SnapshotRecordOnDesk(app, desk)
        try {
            val caller = offMainWhileDeskWaits { app.lock() }
            assertEquals(AppPhase.UNLOCKED, app.phase, "nothing of the lock was made on $caller")
            assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "no snapshot was set on $caller")
            desk.settle()
            assertEquals(AppPhase.LOCKED, app.phase, "the lock was made on desk-main")
            assertNotNull(app.snapshot.locked, "the lock screen is on show")
            assertEquals(listOf("engine.off-main lock"), s.offMain(), "one line, the call's name and nothing else")
            assertEquals(emptyList(), handed.offDeskMain(), "every snapshot was handed out on desk-main")
        } finally {
            handed.stop()
        }
    }

    /** An off-main end of the session (its server forgotten) in a shipped build is made whole on desk-main. */
    @Test fun anOffMainSessionGoneInAShippedBuildIsMadeWholeOnDeskMain() = deskMainWorld { desk ->
        val s = Shipped(desk)
        val app = shippedDesk(desk, s)
        val handed = SnapshotRecordOnDesk(app, desk)
        try {
            val caller = offMainWhileDeskWaits { app.sessionGone() }
            assertEquals(AppPhase.UNLOCKED, app.phase, "nothing of the end was made on $caller")
            assertNotNull(app.snapshot.account, "the account is still on show")
            desk.settle()
            assertEquals(AppPhase.ENTRY, app.phase, "the end was made on desk-main")
            assertEquals(listOf("engine.off-main sessionGone"), s.offMain(), "one line, the call's name and nothing else")
            assertEquals(emptyList(), handed.offDeskMain(), "every snapshot was handed out on desk-main")
        } finally {
            handed.stop()
        }
    }

    /**
     * A shipped check that is wrong and says "off main" on desk-main too: a lock posted to desk-main finds the check still
     * saying so, and is then made there once, with the one line of its first call; desk-main goes quiet (its settle is
     * bounded, so a lock posted again and again fails here instead of hanging).
     */
    @Test fun aCheckThatAlwaysSaysOffMainLetsALockLandOnceWithOneLine() = deskMainWorld { desk ->
        val s = Shipped(desk)
        val app = shippedDesk(desk, s)
        val phases = Phases(app)
        try {
            val from = phases.all().size
            s.wrong.set(true)
            app.lock()
            // One turn of desk-main: the lock that was posted runs, under the wrong check.
            yield()
            val linesInTheTurn = s.offMain()
            val locksInTheTurn = phases.locks(from)
            desk.settle()
            s.wrong.set(false)
            desk.settle()
            assertEquals(listOf("engine.off-main lock"), linesInTheTurn, "the posted lock said nothing more")
            assertEquals(1, locksInTheTurn, "the lock was handed out once, in that turn: ${phases.all().drop(from)}")
            assertEquals(AppPhase.LOCKED, app.phase, "the lock landed")
            assertNotNull(app.snapshot.locked, "the lock screen is on show")
            assertEquals(1, phases.locks(from), "and once only: ${phases.all().drop(from)}")
            assertTrue(s.offMain().size <= 8, "a bounded number of lines: ${s.offMain()}")
        } finally {
            phases.subscription.close()
        }
    }

    /** The thread of every listener call, as a short record: the calls that did not run on desk-main. */
    private class SnapshotRecordOnDesk(app: EngineDesktopAppApi, private val desk: DeskMain) {
        private val off = Collections.synchronizedList(ArrayList<String>())
        private val subscription = app.observe { snap -> if (!desk.isMain()) off += "${snap.phase} on ${Thread.currentThread().name}" }

        fun offDeskMain(): List<String> = synchronized(off) { off.toList() }

        fun stop() = subscription.close()
    }
}
