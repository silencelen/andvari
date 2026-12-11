package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.boundedProbe
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A vault's close that throws an error that is not an exception ends the app at once, through the one place every close
 * goes through, before anything of the end that asked for the close runs on. Every exception is answered as before.
 * The real end is shown in child processes: it ends with its status, and neither a shutdown hook nor a line after it
 * runs, also when the heap is full at its first use.
 */
class EngineCloseEndsTheAppTest {
    private val crypto = createCryptoProvider()

    /** What the tests put in place of the process's end: it is counted, then this is thrown so that nothing goes on. */
    private class EndAsked : Error("the end of the process was asked")

    private var ends = 0

    /** [body] with the process's end replaced by one that counts and throws [EndAsked]; the real one is put back after. */
    private inline fun <T> endsCounted(body: () -> T): T {
        val real = endProcess
        endProcess = {
            ends++
            throw EndAsked()
        }
        try {
            return body()
        } finally {
            endProcess = real
        }
    }

    private fun env(): Pair<RestoredStopRig.Env, CloseThrowingFiles> = closingEnv(crypto)

    /** The vault's subscription replaced by one that closes the real one and then throws what [fault] makes (an early step). */
    private fun subscriptionThrows(v: EngineVault, fault: () -> Throwable) {
        val field = EngineVault::class.java.getDeclaredField("subscription").also { it.isAccessible = true }
        val real = field.get(v) as Subscription?
        field.set(v, object : Subscription {
            override fun close() {
                real?.close()
                throw fault()
            }
        })
    }

    @Test fun aStepThatRunsOutOfMemoryAfterTheVaultIsClosedEndsTheAppBeforeAnythingOfTheLockRuns() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        val seen = mutableListOf<AppSnapshot>()
        e.app.observe { seen += it }
        var seenAtThrow = -1
        files.fault = {
            seenAtThrow = seen.size
            OutOfMemoryError(MEMORY_FAULT)
        }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertTrue(v.closed, "the throw came after the vault counted as closed")
        assertEquals(seenAtThrow, seen.size, "nothing was published after the throw")
        assertFalse(seen.any { it.phase == AppPhase.LOCKED }, "no locked phase was published")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
        assertSame(open, e.app.keeper.established, "the keeper was not locked")
        assertSame(v, e.app.vault, "the engine neither let the vault go nor composed another")
    }

    @Test fun runningOutOfMemoryAfterAnEarlierStepThrewAnExceptionEndsTheAppBeforeAnythingOfTheLockRuns() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        val seen = mutableListOf<AppSnapshot>()
        e.app.observe { seen += it }
        subscriptionThrows(v) { IllegalStateException(STATE_FAULT) }
        var seenAtThrow = -1
        files.fault = {
            seenAtThrow = seen.size
            OutOfMemoryError(MEMORY_FAULT)
        }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertTrue(v.closed, "both throws came after the vault counted as closed")
        assertEquals(seenAtThrow, seen.size, "nothing was published after the throw")
        assertFalse(seen.any { it.phase == AppPhase.LOCKED }, "no locked phase was published")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
        assertSame(open, e.app.keeper.established, "the keeper was not locked")
        assertSame(v, e.app.vault, "the engine neither let the vault go nor composed another")
    }

    @Test fun runningOutOfMemoryBeforeALaterStepThrowsAnExceptionEndsTheAppOnce() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        subscriptionThrows(v) { OutOfMemoryError(MEMORY_FAULT) }
        files.fault = { IllegalStateException(STATE_FAULT) }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
        assertSame(open, e.app.keeper.established, "the keeper was not locked")
        assertSame(v, e.app.vault, "the engine did not let the vault go")
    }

    @Test fun twoStepsThatThrowExceptionsLockAsBeforeAndPassOnTheFirstOnce() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val early = IllegalStateException(STATE_FAULT)
        subscriptionThrows(v) { early }
        files.fault = { IllegalArgumentException(LATER_FAULT) }
        val thrown = try {
            endsCounted { assertFailsWith<IllegalStateException> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(0, ends, "no end is asked")
        assertSame(early, thrown, "the first exception is passed on")
        assertTrue(thrown.suppressedExceptions.isEmpty(), "the first exception is passed on once, with nothing added to it")
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.app.keeper.established, "the keeper is locked")
        assertEquals(AppPhase.LOCKED, e.app.phase)
    }

    @Test fun runningOutOfMemoryBeforeTheVaultCountsAsClosedEndsTheAppAndTheVaultIsNotLetGo() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        v.beforeClosing = { throw OutOfMemoryError(MEMORY_FAULT) }
        endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        assertEquals(1, ends, "the end is asked once")
        assertFalse(v.closed, "the vault does not count as closed")
        assertSame(v, e.app.vault, "the engine still holds that vault")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
        v.beforeClosing = null
        e.app.close()
        assertTrue(v.closed, "a later end closes it")
    }

    @Test fun aStackOverflowBeforeTheVaultCountsAsClosedEndsTheApp() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        v.beforeClosing = { throw StackOverflowError(STACK_FAULT) }
        endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        assertEquals(1, ends, "the end is asked once")
        assertFalse(v.closed)
        assertSame(v, e.app.vault)
        v.beforeClosing = null
        e.app.close()
    }

    @Test fun aStepThatThrowsAnIllegalStateLocksAsBeforeAndDoesNotEndTheApp() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        files.fault = { IllegalStateException(STATE_FAULT) }
        val thrown = try {
            endsCounted { assertFailsWith<IllegalStateException> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(0, ends, "no end is asked")
        assertEquals(STATE_FAULT, thrown.message)
        assertTrue(thrown.suppressedExceptions.isEmpty(), "the throw is passed on once")
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.app.keeper.established, "the keeper is locked")
        assertTrue(open.account.isWiped, "the account keys are wiped from memory")
        assertEquals(AppPhase.LOCKED, e.app.phase)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the lock was published")
    }

    @Test fun aStepThatThrowsACancellationPassesItOnAsOneAndDoesNotEndTheApp() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val cancel = CancellationException(CANCEL_FAULT)
        files.fault = { cancel }
        val thrown = try {
            endsCounted { assertFailsWith<CancellationException> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(0, ends, "no end is asked")
        assertSame(cancel, thrown, "the cancellation is passed on as it was thrown")
        assertTrue(v.closed)
        assertNull(e.app.vault)
        assertEquals(AppPhase.LOCKED, e.app.phase)
    }

    @Test fun anErrorThatIsNotAboutMemoryEndsTheAppAtALock() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val open = assertNotNull(e.app.keeper.established)
        files.fault = { NotImplementedError(UNBUILT_FAULT) }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.lock() } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
        assertSame(open, e.app.keeper.established, "the keeper was not locked")
    }

    @Test fun anErrorThatIsNotAboutMemoryEndsTheAppAtASignOut() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val name = with(RestoredStopRig) { e.cacheName() }
        files.fault = { NotImplementedError(UNBUILT_FAULT) }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.signOut() } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertNotNull(e.app.keeper.session, "the keeper was not signed out")
        assertNotNull(e.files.caches[name], "the device's copy was not deleted")
        assertFalse(name in e.files.deleted)
    }

    @Test fun anErrorThatIsNotAboutMemoryEndsTheAppAtAHeldMove() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val open = assertNotNull(e.app.keeper.established)
        files.fault = { NotImplementedError(UNBUILT_FAULT) }
        try {
            endsCounted { assertFailsWith<EndAsked> { e.app.moveHeld(open.origin) } }
        } finally {
            files.fault = null
        }
        assertEquals(1, ends, "the end is asked once")
        assertSame(open, e.app.keeper.established, "the keeper was not locked")
        assertEquals(AppPhase.UNLOCKED, e.app.phase, "the phase is not locked")
    }

    @Test fun theRealEndStopsTheProcessWithItsStatusAndRunsNoHookAndNoLineAfter() {
        val (status, out) = runChild(HaltChild::class.java, CHILD_WAIT_SECONDS)
        assertEquals(PROCESS_END_STATUS, status, "the child ended with the end's status: $out")
        assertTrue(HaltChild.FIRST in out, "the line before the end was printed: $out")
        assertFalse(CHILD_HOOK in out, "no shutdown hook ran: $out")
        assertFalse(HaltChild.LAST in out, "no line after the end ran: $out")
    }

    @Test fun theReadiedEndStopsTheProcessAtItsFirstUseInAFullHeap() {
        val (status, out) = runChild(ColdEndChild::class.java, CHILD_WAIT_SECONDS, "-Xmx32m", "-XX:+UseSerialGC")
        assertTrue(CHILD_FILLING in out, "the child came to fill its heap: $out")
        assertFalse(CHILD_ESCAPED in out, "the first call of the end did not return or throw: $out")
        assertFalse(CHILD_HOOK in out, "no shutdown hook ran: $out")
        assertEquals(PROCESS_END_STATUS, status, "the child ended with the end's status at its first call: $out")
    }

    @Test fun anEngineMadeReadyAtItsStartEndsTheProcessWhenItsCloseRunsOutOfAFullHeap() {
        val (status, out) = runChild(EngineFullHeapChild::class.java, ENGINE_CHILD_WAIT_SECONDS, "-Xmx256m", "-XX:+UseSerialGC")
        assertTrue(CHILD_FILLING in out, "the child's engine was opened and came to fill its heap at the close: $out")
        assertFalse(CHILD_ESCAPED in out, "the lock did not come back from the close: $out")
        assertFalse(CHILD_HOOK in out, "no shutdown hook ran: $out")
        assertEquals(PROCESS_END_STATUS, status, "the child ended with the end's status: $out")
    }

    @Test fun noMainSourceOfAnyModuleAssignsTheProcessEnd() {
        val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
        val outsideSources = setOf("build", "node_modules", "out")
        val sources = repo.walkTopDown().onEnter { dir ->
            val parts = dir.relativeTo(repo).invariantSeparatorsPath.split('/').filter { it.isNotEmpty() }
            val src = parts.indexOf("src")
            when {
                src < 0 -> !(dir != repo && (dir.name.startsWith(".") || dir.name in outsideSources))
                // A source set of tests is not a main source.
                src == parts.size - 2 -> !dir.name.contains("test", ignoreCase = true)
                else -> true
            }
        }.filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        val modules = listOf("core/src/commonMain", "core/src/jvmShared", "core/src/iosMain", "server/src", "app-android/src", "app-desktop/src", "web/src/journeys") +
            // A tool whose sources are all tests has no main source.
            repo.resolve("tools").listFiles().orEmpty()
                .filter { tool -> tool.resolve("src").listFiles().orEmpty().any { it.isDirectory && !it.name.contains("test", ignoreCase = true) } }
                .map { "tools/${it.name}/src" }
        assertTrue(modules.any { it.startsWith("tools/") }, "the tools were found under $repo")
        val unread = modules.filter { m -> sources.none { it.relativeTo(repo).invariantSeparatorsPath.startsWith("$m/") } }
        assertEquals(emptyList(), unread, "every module's main sources are among the files read")
        assertTrue(sources.none { "/src/jvmTest/" in it.invariantSeparatorsPath }, "no test source is read")
        assertTrue(sources.any { "var endProcess" in it.readText() }, "the declaration is among the files read")
        val assigning = Regex("""\bendProcess\s*=(?!=)|::endProcess\b|\bsetEndProcess\b""")
        val found = sources.filter { assigning.containsMatchIn(it.readText()) }.map { it.relativeTo(repo).path }
        assertEquals(emptyList(), found, "no main source assigns the process's end or calls its setter")
    }

    private companion object {
        const val MEMORY_FAULT = "no memory left for the close"
        const val STACK_FAULT = "no stack left for the close"
        const val STATE_FAULT = "the cache file cannot be closed now"
        const val LATER_FAULT = "a later step cannot run now"
        const val CANCEL_FAULT = "the close was cancelled"
        const val UNBUILT_FAULT = "a step of the close is not built"
        const val CHILD_WAIT_SECONDS = 60L
        const val ENGINE_CHILD_WAIT_SECONDS = 120L
    }
}

/** The rig's cache files, whose opened caches throw what [fault] makes at their close (a step after the vault is closed). */
internal class CloseThrowingFiles(private val inner: RestoredStopRig.Files) : VaultCacheFiles by inner {
    @Volatile
    var fault: (() -> Throwable)? = null

    override fun open(fileName: String, userId: String): VaultCache {
        val cache = inner.open(fileName, userId)
        return object : VaultCache by cache {
            override fun close() {
                fault?.let { throw it() }
                cache.close()
            }
        }
    }
}

/** An engine over the rig, started, whose cache files are [CloseThrowingFiles]. */
internal fun closingEnv(crypto: CryptoProvider): Pair<RestoredStopRig.Env, CloseThrowingFiles> {
    val instance = FakeInstance(crypto)
    val server = RestoredStopRig.Server(instance)
    val files = RestoredStopRig.Files()
    val closing = CloseThrowingFiles(files)
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val records = RestoredStopRig.Records()
    val queue = InMemorySaveQueue()
    val consent = RestoredStopRig.Consent()
    val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
        { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
        cacheFiles = closing, keepsAtRest = { consent.on },
        contentStores = ContentStores(crypto, records, queue))
    val app = EngineAppApi(engine).also { it.start() }
    return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app) to closing
}

internal const val CHILD_HOOK = "a shutdown hook ran"
/** Said before the heap is filled: a line printed in a full heap could itself run out of memory. */
internal const val CHILD_FILLING = "the heap is being filled"
internal const val CHILD_ESCAPED = "the end came back"

/** The status a child ends with when the end came back to it: not the end's. */
internal const val CHILD_WENT_ON = 3

/**
 * Runs [main] in a child process with [jvm] options and the test's class path, at most [waitSeconds]; answers its status
 * and everything it printed. The output goes to a file, so that a child that prints much cannot block on a full pipe.
 */
internal fun runChild(main: Class<*>, waitSeconds: Long, vararg jvm: String): Pair<Int, String> {
    val java = File(System.getProperty("java.home"), "bin/java")
    val anchors = listOf(main, EngineAppApi::class.java, RestoredStopRig::class.java, Unit::class.java, Dispatchers::class.java)
    val classPath = (listOf(System.getProperty("java.class.path").orEmpty()) +
        anchors.map { File(it.protectionDomain.codeSource.location.toURI()).path })
        .filter { it.isNotEmpty() }
        .joinToString(File.pathSeparator)
    val vectors = listOfNotNull(System.getProperty("andvari.vectors.dir")?.let { "-Dandvari.vectors.dir=$it" })
    val log = File.createTempFile("close-end-child", ".log")
    val child = ProcessBuilder(listOf(java.path, "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir")) + jvm + vectors + listOf("-cp", classPath, main.name))
        .redirectErrorStream(true).redirectOutput(log).start()
    val ended = child.waitFor(waitSeconds, TimeUnit.SECONDS)
    if (!ended) {
        child.destroyForcibly()
        fail("the child ${main.simpleName} did not end within $waitSeconds s: ${log.readText()}")
    }
    return child.exitValue() to log.readText()
}

/** A shutdown hook that would print [CHILD_HOOK]. */
private fun hookThatWouldPrint() {
    Runtime.getRuntime().addShutdownHook(Thread {
        println(CHILD_HOOK)
        System.out.flush()
    })
}

/** A line, flushed. */
private fun say(line: String) {
    println(line)
    System.out.flush()
}

/** Fills the heap of a child process and holds it full, so that the next allocation throws a real [OutOfMemoryError]. */
internal object FullHeap {
    @Volatile
    private var held: Array<Any?>? = null

    /** Fills the heap down to its last few bytes. */
    fun fill() {
        var size = 1 shl 20
        while (size >= 16) {
            try {
                while (true) {
                    val node = arrayOfNulls<Any?>(2)
                    node[0] = ByteArray(size)
                    node[1] = held
                    held = node
                }
            } catch (_: OutOfMemoryError) {
                size = size shr 1
            }
        }
    }

    /** Allocates until the virtual machine throws its own [OutOfMemoryError]; the heap is bounded, so it always does. */
    fun runOut(): Nothing {
        while (true) {
            val node = arrayOfNulls<Any?>(2)
            node[0] = ByteArray(1 shl 20)
            node[1] = held
            held = node
        }
    }

    fun letGo() {
        held = null
    }
}

/** The child process of the real end: a shutdown hook that would print, a line, the end, and a line that would follow. */
internal object HaltChild {
    const val FIRST = "the child runs"
    const val LAST = "the child went on after the end"

    @JvmStatic
    fun main(args: Array<String>) {
        hookThatWouldPrint()
        say(FIRST)
        // The seam's own value, called through a type that may return, so that a line after it is compiled and would
        // run if the end returned.
        val end: () -> Any = endProcess
        end()
        say(LAST)
    }
}

/**
 * The end's first use in a full heap: the child makes the end ready as an engine's start does and reads it in no other
 * way, fills its heap, and calls the end out of the virtual machine's own [OutOfMemoryError].
 */
internal object ColdEndChild {
    @JvmStatic
    fun main(args: Array<String>) {
        hookThatWouldPrint()
        readyProcessEnd()
        say(CHILD_FILLING)
        FullHeap.fill()
        val escaped: Throwable? = try {
            try {
                FullHeap.runOut()
            } catch (_: OutOfMemoryError) {
                endProcess()
            }
        } catch (t: Throwable) {
            t
        }
        FullHeap.letGo()
        say("$CHILD_ESCAPED: ${escaped?.javaClass?.name}: ${escaped?.message}")
        Runtime.getRuntime().halt(CHILD_WENT_ON)
    }
}

/**
 * An engine made as the tests make it, with its vault open; its close fills the heap and then runs out of it before the
 * vault counts as closed. Nothing here reads the end: only the engine's start made it ready.
 */
internal object EngineFullHeapChild {
    @JvmStatic
    fun main(args: Array<String>) {
        hookThatWouldPrint()
        val (e, _) = closingEnv(createCryptoProvider())
        boundedProbe { with(RestoredStopRig) { e.copyAtRest() } }
        val v = e.app.vault ?: run {
            say("no vault is open")
            Runtime.getRuntime().halt(CHILD_WENT_ON + 1)
            return
        }
        v.beforeClosing = {
            say(CHILD_FILLING)
            FullHeap.fill()
            FullHeap.runOut()
        }
        val escaped: Throwable? = try {
            e.app.lock()
            null
        } catch (t: Throwable) {
            t
        }
        FullHeap.letGo()
        say("$CHILD_ESCAPED: ${escaped?.javaClass?.name}: ${escaped?.message}")
        Runtime.getRuntime().halt(CHILD_WENT_ON)
    }
}
