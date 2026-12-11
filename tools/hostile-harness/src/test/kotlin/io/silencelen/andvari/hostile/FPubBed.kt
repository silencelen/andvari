package io.silencelen.andvari.hostile

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.Rule
import io.silencelen.andvari.hostile.proxy.edit
import io.silencelen.andvari.hostile.proxy.editAnswer
import io.silencelen.andvari.hostile.proxy.set
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/*
 * The bed these tests share (the server's end of a session, learned on the engine's work thread,
 * changed the phase and set a snapshot off the main thread, racing main's own publish).
 */

internal const val MIB = 1024L * 1024

/** Every broken expectation of a case, so that one red run lists all of them at once. Nothing is skipped or softened. */
class Faults(private val what: String) {
    private val found = ArrayList<String>()

    fun expect(ok: Boolean, why: () -> String) {
        if (!ok) found += why()
    }

    fun addAll(lines: List<String>) {
        found += lines
    }

    fun assertNone() = assertTrue(found.isEmpty(), "$what:\n - " + found.joinToString("\n - "))
}

/** The policy as the proxy serves it to [tag]: the real one with its KDF cost replaced (the quiet re-key then sends a password change). */
fun World.fpubPolicyAsks(flight: InFlight, tag: String, ops: Long, memBytes: Long): Rule =
    proxy.on(WireRoute.CLIENT_POLICY, tag, name = "policy $ops/$memBytes@$tag", handler = flight.counted(editAnswer { it.edit("kdfParams") { p -> p.set("ops", ops).set("memBytes", memBytes) } }))

/** The policy as the proxy serves it to [tag]: no copy may be kept on the device (the account's keys are then kept at the server only). */
fun World.fpubPolicyForbidsACopy(flight: InFlight, tag: String): Rule =
    proxy.on(WireRoute.CLIENT_POLICY, tag, name = "policy forbids a copy@$tag", handler = flight.counted(editAnswer { it.set("offlineCacheAllowed", JsonPrimitive(false)) }))

/** The server's end as the product shows it: the lock screen that says the server signed the account out. */
fun AppSnapshot.showsServersEnd(): Boolean = phase == AppPhase.LOCKED && account == null && locked?.signedOutByServer == true

/**
 * After the server's end was on show, nothing may undo it: never the open vault, never an account, never a lock screen
 * that has forgotten the end (the first screen that keeps the signed-out account, [AppSnapshot.keptSignedOut], is the
 * person's own next step and is allowed).
 */
fun AppSnapshot.keepsTheServersEnd(): Boolean =
    phase != AppPhase.UNLOCKED && account == null && (phase != AppPhase.LOCKED || locked?.signedOutByServer == true)

/** The engine as a whole, read on desk-main, shows the server's end and holds nothing of the open account. */
fun Faults.serversEndOnShow(app: EngineAppApi, at: String) {
    val s = app.snapshot
    expect(s.phase == AppPhase.LOCKED) { "$at: the phase on show is ${s.phase}, not LOCKED (${SnapshotRecord.line(s)})" }
    expect(s.account == null) { "$at: the open vault's account is on show after the server ended the session (${s.account?.email})" }
    expect(s.locked?.signedOutByServer == true) { "$at: the lock screen does not say that the server ended the session (${SnapshotRecord.line(s)})" }
    expect(app.keeper.session?.endedByServer == true) { "$at: the kept session is not marked as ended by its server" }
    expect(app.keeper.established == null) { "$at: the keeper still holds the account open" }
    expect(app.vault == null) { "$at: the engine still holds a vault" }
    expect(app.content == null) { "$at: content is still handed out" }
}

/** What the conductor read at the hold: the phase, an open account, the server's end, as they stood while the build waited. */
class AtTheHold(val phase: AppPhase, val open: Boolean, val endedByServer: Boolean?)

/**
 * The race of the server's end, made to happen every time, on the road [act] drives (an unlock, a sign-in), whose work-thread step
 * meets a 401 and a refresh that the proxy holds at [refreshGate] and then refuses (rules the caller made):
 *
 *  1. [act] runs on desk-main until the refresh waits at the gate; the device's other requests get their answers
 *     ([InFlight.awaitNone]) and desk-main runs everything they queued ([DeskMain.settle]).
 *  2. Desk-main publishes ([EngineAppApi.publish], the step every main-thread action ends with) and is held inside the
 *     build ([StallingState]): the snapshot holds the phase and the account as they stand before the end.
 *  3. Meanwhile, off desk-main, the conductor releases the refresh: the server refuses it and the session ends on the
 *     thread that asked for it; the conductor waits until the keeper's end came back from the engine ([EndWatch]).
 *  4. Only then is desk-main let go: its snapshot is set after whatever the end did.
 *  5. Desk-main runs what is queued, [act]'s answer is joined, desk-main runs what is queued again.
 *
 * Today the end sets LOCKED off desk-main in step 3 and desk-main's older snapshot replaces it in step 4. With the end
 * posted to desk-main, step 3 only queues it, step 4 sets a snapshot that is still true, and the queued end runs in step 5.
 *
 * [heldBuildIsOfTheOpenVault]: the road opens the vault before the end (the quiet re-key, roads B and C), so the build held
 * is of the open vault; otherwise (the unlock that asks the server, road A) it is of the lock screen.
 * Every snapshot handed out is recorded ([SnapshotRecord]); the case's faults are added to [faults]. Answers [act]'s outcome.
 */
suspend fun World.raceTheServersEnd(
    desk: DeskMain,
    app: EngineDesktopAppApi,
    stall: StallingState,
    refreshGate: Gate,
    flight: InFlight,
    tag: String,
    road: String,
    heldBuildIsOfTheOpenVault: Boolean,
    faults: Faults,
    act: suspend () -> Any?,
): Result<Any?> = coroutineScope {
    val rec = SnapshotRecord(app, desk)
    rec.start(this)
    try {
        val end = EndWatch(app)
        val mark = proxy.mark()
        val going = async { runCatching { act() } }
        withContext(Dispatchers.IO) { refreshGate.awaitArrival() }
        assertEquals(1, proxy.requests(WireRoute.REFRESH, tag, mark).size, "the bed ($road): the 401 asked one refresh: ${proxy.tail()}")
        withContext(Dispatchers.IO) { flight.awaitNone() }
        // The refresh waits at the gate on purpose: the one exchange of the desk this settle does not wait for.
        desk.settle(held = 1)
        assertEquals(0, end.calledOn.size, "the bed ($road): nothing has ended the session before the refresh is answered")

        val hold = stall.hold { it === desk.thread }
        val atHold = AtomicReference<AtTheHold>()
        val conductor = launch(Dispatchers.IO) {
            try {
                hold.awaitHeld()
                // Read while desk-main waits inside its build and before the refresh is answered: nothing writes these now.
                atHold.set(AtTheHold(app.phase, app.keeper.established != null, app.keeper.session?.endedByServer))
                refreshGate.release()
                end.awaitReturned()
            } finally {
                refreshGate.release()
                hold.release()
            }
        }
        // Desk-main: the build starts now and waits at the hold until the conductor lets it go.
        app.publish()
        conductor.join()
        desk.settle()
        val answer = going.await()
        desk.settle()
        println("server's end, $road: the road answered $answer; the keeper told its end on ${end.calledOn}; the build was held on ${hold.heldOn}")

        val held = assertNotNullAtHold(atHold.get(), road)
        if (heldBuildIsOfTheOpenVault) {
            assertEquals(AppPhase.UNLOCKED, held.phase, "the bed ($road): the build held was of the open vault")
            assertTrue(held.open, "the bed ($road): the account was open in the keeper while the build was held")
        } else {
            assertEquals(AppPhase.LOCKED, held.phase, "the bed ($road): the build held was of the lock screen")
        }
        assertEquals(false, held.endedByServer, "the bed ($road): the build held was made before the server's end")
        assertEquals(1, end.calledOn.size, "the bed ($road): the keeper ended the session once: ${end.calledOn}")

        faults.serversEndOnShow(app, "$road, settled")
        // A later main-thread step that publishes: what is on show must still be the server's end.
        app.publish()
        desk.settle()
        faults.serversEndOnShow(app, "$road, after a later publish on desk-main")
        faults.addAll(rec.afterFirst(road, "the server's end", { it.showsServersEnd() }, { it.keepsTheServersEnd() }))
        faults.addAll(rec.offDeskMain(road))
        answer
    } finally {
        rec.stop()
    }
}

private fun assertNotNullAtHold(h: AtTheHold?, road: String): AtTheHold = h ?: throw AssertionError("the bed ($road): the conductor read nothing at the hold")
