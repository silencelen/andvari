package io.silencelen.andvari.hostile

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.java.JavaHttpConfig
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.silencelen.andvari.cli.e2e.FailedSends
import io.silencelen.andvari.cli.e2e.Redirect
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
import io.silencelen.andvari.core.client.session.WireTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.hostile.proxy.Handler
import io.silencelen.andvari.hostile.proxy.pass
import kotlinx.coroutines.CoroutineDispatcher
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
import kotlin.coroutines.CoroutineContext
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
 * Nothing here patches the engine. It sits on the engine's own seams: AppEngine's `main`/`work`/`transport`/`state`, observe(), the
 * snapshots flow, and (as a friend of :core, as the harness already compiles) the keeper's onEnded and publish().
 */

/** The one main thread of a desk-main world. Every step of the scenario runs on [thread]; so does the engine's main. */
class DeskMain private constructor(
    private val executor: ThreadPoolExecutor,
    private val made: AtomicReference<Thread>,
    private val running: Running,
) : AutoCloseable {
    /** The engine's `main` and the scenario's own context. */
    val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()

    /** The desk-main thread itself. */
    val thread: Thread get() = checkNotNull(made.get()) { "desk-main has not started" }

    /** True on desk-main. */
    fun isMain(): Boolean = Thread.currentThread() === made.get()

    /**
     * The engine's `work` in a desk-main world: the shared worker threads (Dispatchers.IO), each task counted from the
     * moment it is handed to them until it ends. A task that queues something on desk-main does so before it ends, so
     * while none runs, none is about to. The engine of [deskEngine] works here, and so does its HTTP client's engine
     * ([http]).
     */
    val work: CoroutineDispatcher = running.Counted(Dispatchers.IO)

    /**
     * The HTTP client of this desk's engine: every request to [origin] goes to [dial] ([Redirect]), on an engine of its
     * own whose threads are [work]'s (the JDK client's executor and ktor's own coroutines there), and every exchange is
     * counted from its send until its call is over (its job completes: the caller has read the answer and let it go).
     * Between the two, nothing that answers a request of this desk can come back to desk-main uncounted. Closed with the
     * world that made it ([deskTransport]).
     */
    fun http(origin: String, dial: String): HttpClient = Redirect.client(origin, dial) {
        // The extra block runs inside Redirect's HttpClient(Java) { … }: its configuration is the Java engine's.
        @Suppress("UNCHECKED_CAST")
        (this as HttpClientConfig<JavaHttpConfig>).engine { dispatcher = work }
        install(FailedSends.plugin)
        install(running.countExchanges)
    }

    /**
     * Runs every task queued on desk-main, and every task those queue, and returns only when this desk's own work has
     * finished too: no task queued on desk-main, no task of [work] running, and no exchange of [http]'s client on its
     * way but the [held] ones (requests the scenario itself holds at the proxy, at a [io.silencelen.andvari.hostile.proxy.Gate],
     * which no settle may wait for). An answer that comes back, or a worker that ends, while desk-main waits here wakes
     * it, and it runs what they queued. Timed work (a delay, the bell's ladder) is not waited for: it is the scenario's
     * clock, not its work. Called on desk-main only; desk-main waits at most 20 s at a time for the desk's work, then fails
     * with what was still running.
     */
    suspend fun settle(held: Int = 0) {
        check(isMain()) { "settle() runs on desk-main, not on ${Thread.currentThread().name}" }
        var rounds = 0
        while (true) {
            do {
                yield()
                // A hang guard only: a desk-main that never empties is a fault of the scenario or of the engine.
                check(++rounds <= 100_000) { "desk-main never went quiet" }
            } while (executor.queue.isNotEmpty())
            if (running.quietOrPosted(executor, held)) return
        }
    }

    override fun close() = dispatcher.close()

    /**
     * What of this desk's work is running: the tasks of [work] and the exchanges of [http]'s client, read and changed
     * under [lock]; [changed] wakes a settle that waits, at every change and at every task queued on desk-main.
     */
    private class Running {
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private var tasks = 0
        private var exchanges = 0

        private fun change(tasks: Int = 0, exchanges: Int = 0) = lock.withLock {
            this.tasks += tasks
            this.exchanges += exchanges
            changed.signalAll()
        }

        /** A task was queued on desk-main. */
        fun posted() = lock.withLock { changed.signalAll() }

        /**
         * Blocks desk-main until a task is queued on it (false: settle runs it), or until nothing of this desk's work runs
         * and nothing is queued (true). Both are read under [lock], and every change signals under it, so no wake-up is lost.
         */
        fun quietOrPosted(executor: ThreadPoolExecutor, held: Int): Boolean = lock.withLock {
            var left = TimeUnit.SECONDS.toNanos(20)
            while (executor.queue.isEmpty()) {
                if (tasks == 0 && exchanges <= held) return@withLock true
                check(left > 0) {
                    "desk-main: the desk's own work was still running after 20 s: $exchanges exchange(s) on their way ($held held by the scenario), $tasks worker task(s)"
                }
                left = changed.awaitNanos(left)
            }
            false
        }

        /** [inner], each task counted from its dispatch to its end. */
        inner class Counted(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                change(tasks = 1)
                try {
                    inner.dispatch(context, Runnable {
                        try {
                            block.run()
                        } finally {
                            change(tasks = -1)
                        }
                    })
                } catch (t: Throwable) {
                    change(tasks = -1)
                    throw t
                }
            }
        }

        /** Counts each exchange from its send until its call's job completes (or the send fails). */
        val countExchanges = createClientPlugin("desk-exchanges") {
            on(Send) { request ->
                change(exchanges = 1)
                val call = try {
                    proceed(request)
                } catch (t: Throwable) {
                    change(exchanges = -1)
                    throw t
                }
                val job = call.coroutineContext[Job]
                if (job == null) change(exchanges = -1) else job.invokeOnCompletion { change(exchanges = -1) }
                call
            }
        }
    }

    /** Desk-main's one thread; every task queued on it wakes a settle that waits ([Running.posted]). */
    private class DeskExecutor(factory: ThreadFactory, private val running: Running) :
        ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), factory) {
        override fun execute(command: Runnable) {
            super.execute(command)
            running.posted()
        }
    }

    companion object {
        fun start(): DeskMain {
            val made = AtomicReference<Thread>()
            val running = Running()
            val executor = DeskExecutor(ThreadFactory { r -> Thread(r, "desk-main").apply { isDaemon = true; made.set(this) } }, running)
            executor.prestartCoreThread()
            return DeskMain(executor, made, running)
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
 * The transport of the desk's engine for the device tagged [tag] over [state]: the app's dialer over [DeskMain.http]'s
 * client to that device's listener of the proxy, so [DeskMain.settle] counts every exchange of it. The client closes with
 * the world, after the app (an app made later closes first).
 */
fun World.deskTransport(desk: DeskMain, tag: String, state: DeviceState): WireTransport {
    val http = desk.http(origin, proxy.dial(tag))
    onClose { http.close() }
    return dialingTransport(state, http, AppPlatform.LINUX)
}

/**
 * The desktop app's engine for the device tagged [tag], over [state] (its device state, also the dialer's pin store, as
 * the app has it): its main is desk-main, its work the shared worker threads (the app uses Dispatchers.Default; the
 * desk-main tests use IO, which is the same kind of road: a thread that is not main), counted ([DeskMain.work]), and its
 * transport [deskTransport].
 */
fun World.deskEngine(desk: DeskMain, tag: String, state: DeviceState = MemoryDeviceState()): AppEngine =
    AppEngine(
        AppPlatform.LINUX, "Desk", deskTransport(desk, tag, state), state, MemoryDeviceState(),
        createCryptoProvider(), server::now, baked = null, storeBuild = false, stores = null, main = desk.dispatcher, work = desk.work,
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
