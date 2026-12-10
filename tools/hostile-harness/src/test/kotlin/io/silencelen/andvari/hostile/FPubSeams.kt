package io.silencelen.andvari.hostile

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/*
 * THE ONE FILE THAT NAMES THE FIX'S NEW API (part (b) of the fix, the main check). Everything here is a PLACEHOLDER until the
 * fix exists: it does not compile on today's code, and neither does FPubMainCheckTest, which uses it. Whoever builds the fix aligns
 * the names and the shape HERE ONLY, to what the fix adds, without changing what is checked: the engine consults the
 * check at every publish() and every write of the phase; with the check on in a test, a call off the engine's main
 * thread fails (throws) and sets nothing; in a shipped build it re-posts to main and logs. Any change beyond names and
 * shape (for example a check that is consulted less often) needs a written security review.
 */

/**
 * The test's main check: answers whether the caller is on desk-main, and records every call, so a test sees each call off
 * desk-main whatever the engine does with the answer (a throw caught on the way up, a re-post). [offMain] lists them with
 * where they came from.
 */
class MainCheckRecord(private val desk: DeskMain) {
    private class Off(val thread: String, val trace: Throwable)

    /** Calls on desk-main: the check is consulted at all. */
    val onMain = AtomicInteger()
    private val off = CopyOnWriteArrayList<Off>()

    fun isMain(): Boolean {
        val ok = desk.isMain()
        if (!ok) {
            val name = Thread.currentThread().name
            off += Off(name, Throwable("the main check was called off desk-main, on $name"))
        } else {
            onMain.incrementAndGet()
        }
        return ok
    }

    /** Every call off desk-main, with its stack (the publish or phase write that made it). */
    fun offMain(): List<String> = off.map { o -> "${o.trace.message}\n" + o.trace.stackTrace.drop(1).take(14).joinToString("\n") { "        at $it" } }

    /** The threads of the calls off desk-main, in order. */
    fun offMainThreads(): List<String> = off.map { it.thread }
}

/**
 * [deskEngine] with the main check ON, as every test's engine will have it: PLACEHOLDER NAMES.
 *
 *  - `mainCheck: (() -> Boolean)?` (default null: no check, as today): the new AppEngine parameter the fix adds
 *    (`mainCheck: (() -> Boolean)? = null`).
 *  - `offMainFails: Boolean` (PLACEHOLDER, name and form open): true in tests (an off-main call throws and sets nothing),
 *    false in shipped builds (it re-posts the whole change to main, rebuilds the snapshot there, and logs the caller's
 *    name only). If the fix carries the mode another way (a MainCheck type, a sealed class, two lambdas), change only
 *    this function.
 */
fun World.checkedDeskEngine(desk: DeskMain, tag: String, check: MainCheckRecord, state: DeviceState = MemoryDeviceState()): AppEngine =
    AppEngine(
        AppPlatform.LINUX, "Desk", dialingTransport(state, server.httpFor(proxy.dial(tag)), AppPlatform.LINUX), state, MemoryDeviceState(),
        createCryptoProvider(), server::now, baked = null, storeBuild = false, stores = null, main = desk.dispatcher, work = Dispatchers.IO,
        mainCheck = check::isMain, // PLACEHOLDER (fix part b)
        offMainFails = true, // PLACEHOLDER (fix part b): the test mode
    )
