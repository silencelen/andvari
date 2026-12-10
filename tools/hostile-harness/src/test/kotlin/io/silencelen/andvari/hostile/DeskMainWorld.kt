package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.hostile.proxy.Handler
import io.silencelen.andvari.hostile.proxy.pass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/*
 * The desk-main world: a scenario whose every step, and the app engine's own main, run on ONE thread named
 * "desk-main", as the shipped desktop app runs its engine (SwingMain; Android and the iPhone have one main thread the
 * same way). Lifted from AppQuietReKeyLiesTest's private deskWorld (as mended for the relock race) so that later tests reuse
 * it, with what the tests of the server's end need beside it: a way to run every task queued on desk-main, a record of the thread of
 * every snapshot the engine sets, a count of the requests still on their way, and a hold inside the snapshot's build.
 *
 * Nothing here patches the engine. It sits on the engine's own seams: AppEngine's `main`/`work`/`state`, observe(), the
 * snapshots flow, and (as a friend of :core, as the harness already compiles) the keeper's onEnded and publish().
 */

/** The one main thread of a desk-main world. Every step of the scenario runs on [thread]; so does the engine's main. */
class DeskMain private constructor(
    private val executor: ThreadPoolExecutor,
    private val made: AtomicReference<Thread>,
) : AutoCloseable {
    /** The engine's `main` and the scenario's own context. */
    val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()

    /** The desk-main thread itself. */
    val thread: Thread get() = checkNotNull(made.get()) { "desk-main has not started" }

    /** True on desk-main. */
    fun isMain(): Boolean = Thread.currentThread() === made.get()

    /**
     * Runs every task queued on desk-main now, and every task those queue, before it returns: the scenario steps to the
     * back of the queue until nothing is left in front of it. Work that waits on the network is not a queued task; a
     * scenario waits for its answer first ([InFlight.awaitNone], a joined call). Called on desk-main only.
     */
    suspend fun settle() {
        check(isMain()) { "settle() runs on desk-main, not on ${Thread.currentThread().name}" }
        var rounds = 0
        do {
            yield()
            // A hang guard only: a desk-main that never empties is a fault of the scenario or of the engine.
            check(++rounds <= 100_000) { "desk-main never went quiet" }
        } while (executor.queue.isNotEmpty())
    }

    override fun close() = dispatcher.close()

    companion object {
        fun start(): DeskMain {
            val made = AtomicReference<Thread>()
            val executor = ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(),
                ThreadFactory { r -> Thread(r, "desk-main").apply { isDaemon = true; made.set(this) } },
            )
            executor.prestartCoreThread()
            return DeskMain(executor, made)
        }
    }
}

/**
 * A scenario in a world of its own whose every step runs on desk-main ([DeskMain]); `@Test fun x() = deskMainWorld { desk -> … }`.
 * The engines made with [deskApp] close on desk-main when the world closes, before desk-main ends.
 */
fun deskMainWorld(block: suspend World.(DeskMain) -> Unit) = world {
    val w = this
    val desk = DeskMain.start()
    onClose { desk.close() }
    withContext(desk.dispatcher) { w.block(desk) }
}

/**
 * The desktop app's engine for the device tagged [tag], over [state] (its device state, also the dialer's pin store, as
 * the app has it): its main is desk-main, its work the shared worker threads (the app uses Dispatchers.Default; the
 * desk-main tests have used IO, which is the same kind of road: a thread that is not main).
 */
fun World.deskEngine(desk: DeskMain, tag: String, state: DeviceState = MemoryDeviceState()): AppEngine =
    AppEngine(
        AppPlatform.LINUX, "Desk", dialingTransport(state, server.httpFor(proxy.dial(tag)), AppPlatform.LINUX), state, MemoryDeviceState(),
        createCryptoProvider(), server::now, baked = null, storeBuild = false, stores = null, main = desk.dispatcher, work = Dispatchers.IO,
    )

/** The desktop app over [engine], started on desk-main (the caller's thread); closed with the world, on desk-main. */
fun World.deskApp(desk: DeskMain, engine: AppEngine): EngineDesktopAppApi {
    check(desk.isMain()) { "an app is started on desk-main" }
    val app = EngineDesktopAppApi(engine)
    onClose { runBlocking(desk.dispatcher) { app.close() } }
    return app.also { it.start() }
}

inline fun <reified T : EntryScreen> EngineAppApi.deskAt(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

/** The person types the server's address, confirms its Trust Gate and chooses to sign in: the password screen. */
suspend fun World.toPasswordSignIn(app: EngineDesktopAppApi) {
    app.entry.openOwnServer(app.deskAt())
    assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.deskAt(), origin))
    assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(app.deskAt()))
    assertEquals(ServerResult.DONE, app.entry.signInHere(app.deskAt()))
}

/** A desktop app on desk-main signed in to [email] with the password: the vault is open. */
suspend fun World.signedInDesk(desk: DeskMain, tag: String, email: String, state: DeviceState = MemoryDeviceState()): EngineDesktopAppApi {
    val app = deskApp(desk, deskEngine(desk, tag, state))
    toPasswordSignIn(app)
    assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(app.deskAt(), email, Steps.PASSWORD))
    assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the vault opens")
    return app
}

/** Lock, then unlock from the lock screen on show with [password]. */
suspend fun EngineAppApi.deskRelock(password: String = Steps.PASSWORD): VaultUnlockResult {
    lock()
    return unlock(assertNotNull(snapshot.locked), password)
}

/**
 * The thread of every snapshot the engine hands out: every call of a listener ([EngineAppApi.observe], called by
 * publish() right after it sets the flow's value, on the same thread) and every new value of the snapshots flow (a
 * collector in Dispatchers.Unconfined is resumed on the thread that set the value; the flow is conflated, so this half
 * may miss a value set twice before it runs, never the thread of one it sees). The listener calls are exact and in
 * order, and the sequence checks read them.
 */
class SnapshotRecord(private val app: EngineAppApi, private val desk: DeskMain) {
    class Seen(val n: Int, val via: String, val thread: String, val onMain: Boolean, val snap: AppSnapshot) {
        override fun toString(): String = "#$n $via on $thread: ${SnapshotRecord.line(snap)}"
    }

    private val seen = ArrayList<Seen>()
    private val counter = AtomicInteger()
    private var subscription: Subscription? = null
    private var collector: Job? = null

    /** Starts recording; on desk-main. The collector is a child of [scope]; [stop] ends it. */
    fun start(scope: CoroutineScope) {
        check(desk.isMain()) { "a record starts on desk-main" }
        subscription = app.observe { s -> note("listener", s) }
        collector = scope.launch(Dispatchers.Unconfined) { app.snapshots.collect { s -> note("flow", s) } }
    }

    fun stop() {
        subscription?.close()
        subscription = null
        collector?.cancel()
        collector = null
    }

    private fun note(via: String, s: AppSnapshot) {
        synchronized(seen) { seen += Seen(counter.incrementAndGet(), via, Thread.currentThread().name, desk.isMain(), s) }
    }

    fun all(): List<Seen> = synchronized(seen) { seen.toList() }

    fun listenerCalls(): List<Seen> = all().filter { it.via == "listener" }

    /** Every listener call and every new snapshot seen that did NOT run on desk-main, as lines for a failure. */
    fun offDeskMain(what: String): List<String> =
        all().filter { !it.onMain }.map { "$what: a snapshot was handed out off desk-main: $it" }

    /**
     * From the first listener call whose snapshot [marks] on, every later one must be [allowed]; the lines of those
     * that are not (and one line when [marks] never came).
     */
    fun afterFirst(what: String, markName: String, marks: (AppSnapshot) -> Boolean, allowed: (AppSnapshot) -> Boolean): List<String> {
        val calls = listenerCalls()
        val at = calls.indexOfFirst { marks(it.snap) }
        if (at < 0) return listOf("$what: $markName was never handed out; the listener saw:\n" + calls.joinToString("\n") { "      $it" })
        return calls.drop(at + 1).filter { !allowed(it.snap) }.map { "$what: after $markName (${calls[at]}) came $it" }
    }

    companion object {
        fun line(s: AppSnapshot): String =
            "phase=${s.phase} account=${s.account?.email} locked=${s.locked?.let { "signedOutByServer=${it.signedOutByServer}" }} " +
                "keptSignedOut=${s.keptSignedOut != null}"
    }
}

/**
 * How many requests of one device are on their way at the proxy: a rule's handler wrapped in [counted] counts while it
 * runs (the real server asked, the answer not yet handed back). [awaitNone] waits until none is: the device's own
 * background reads have their answers. A latch, never a sleep; its timeout is a hang guard only.
 */
class InFlight {
    private val lock = ReentrantLock()
    private val none = lock.newCondition()
    private var n = 0

    fun counted(h: Handler): Handler = Handler { x ->
        lock.withLock { n++ }
        try {
            h.handle(x)
        } finally {
            lock.withLock {
                n--
                none.signalAll()
            }
        }
    }

    fun awaitNone(timeoutMs: Long = 20_000) {
        lock.withLock {
            var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (n > 0) {
                check(left > 0) { "the bed: the device's own requests were still on their way after $timeoutMs ms ($n)" }
                left = none.awaitNanos(left)
            }
        }
    }
}

/**
 * Every request of [tag] passes untouched and is counted while the real server answers it. Made BEFORE the scenario's
 * own rules: the newest rule that matches a request handles it, so a rule made later wins for its route (wrap its
 * handler in [InFlight.counted] to count it too).
 */
fun World.countAll(tag: String): InFlight = InFlight().also { f -> proxy.on(null, tag, name = "counted@$tag", handler = f.counted(pass)) }

/**
 * The device state with a hold inside the snapshot's build. publish() builds the snapshot with its arguments in order:
 * `phase`, `entry`, `locked`, `account`, `instance`, then `oldData`, whose first step reads the format marker
 * ([EngineAppApi.FORMAT_KEY]) from this state. A [Hold] armed for a thread stops the next such read on that thread until
 * the test releases it: the snapshot then holds the phase and the account as they were, and is not yet set. Only that one
 * read is held, once; every other read and write passes at once.
 */
class StallingState(private val inner: DeviceState = MemoryDeviceState()) : DeviceState by inner {
    class Hold internal constructor(internal val on: (Thread) -> Boolean) {
        private val held = CountDownLatch(1)
        private val go = CountDownLatch(1)

        /** The thread the build was held on. */
        @Volatile var heldOn: String? = null
            private set

        internal fun stop() {
            heldOn = Thread.currentThread().name
            held.countDown()
            check(go.await(30_000, TimeUnit.MILLISECONDS)) { "a publish held at its build was never released" }
        }

        /** Blocks until a publish is held. */
        fun awaitHeld(timeoutMs: Long = 20_000) =
            check(held.await(timeoutMs, TimeUnit.MILLISECONDS)) { "no publish reached the hold (the build's read of ${EngineAppApi.FORMAT_KEY})" }

        fun release() = go.countDown()
    }

    private val armed = AtomicReference<Hold?>()
    private val made = CopyOnWriteArrayList<Hold>()

    /** Holds the next build on a thread [on] accepts. One hold at a time. */
    fun hold(on: (Thread) -> Boolean): Hold {
        val h = Hold(on)
        check(armed.compareAndSet(null, h)) { "a hold is already armed" }
        made += h
        return h
    }

    /** Releases every hold (a world's close, so that no thread stays held after a failure). */
    fun releaseAll() = made.forEach { it.release() }

    override fun get(key: String): String? {
        if (key == EngineAppApi.FORMAT_KEY) {
            val h = armed.get()
            if (h != null && h.on(Thread.currentThread()) && armed.compareAndSet(h, null)) h.stop()
        }
        return inner.get(key)
    }
}

/**
 * The keeper's end, watched: [EngineAppApi.keeper]'s onEnded is wrapped (after start(), which sets it) so a test knows
 * when the end came back to the keeper, on whichever thread it ran, and which thread that was.
 */
class EndWatch(app: EngineAppApi) {
    private val returned = CountDownLatch(1)

    /** The threads the keeper told its end on. */
    val calledOn = CopyOnWriteArrayList<String>()

    init {
        val inner = app.keeper.onEnded
        app.keeper.onEnded = { r ->
            calledOn += Thread.currentThread().name
            try {
                inner(r)
            } finally {
                returned.countDown()
            }
        }
    }

    fun awaitReturned(timeoutMs: Long = 30_000) =
        check(returned.await(timeoutMs, TimeUnit.MILLISECONDS)) { "the keeper's end never came back from the engine" }
}
