package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The wipe of a copy counted earlier, made at a later start once the server's rules answer, takes the records of an
 * unfinished "Move everything" and of the person's own departures that were there at that start, and leaves those that an
 * opening in memory beside the counted copy began while the wipe waited. The other ends take them all, as before.
 */
class EngineCountedWipeKeepsNewRecordsTest {
    private val crypto = createCryptoProvider()

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        assertEquals(1, e.server.items.size)
        return e
    }

    private fun forbidding(e: Env, lastJump: Long?) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )

    private fun Env.ended(count: PolicyWipeMarks.Count) {
        val (o, u) = account()
        KeptPolicies(state).record(o, forbidding(this, cursor()), instance.now)
        PolicyWipeMarks(state).counted(o, u, count)
        app.close()
        server.down = false
        server.offlineCache = false
        server.seen.clear()
    }

    private suspend fun Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    private fun Env.movePrefix(): String = account().let { (o, u) -> "${EngineSharedVaults.MOVE_PREFIX}$o|$u|" }

    private fun Env.move(oldVault: String, planned: String, newVault: String? = null) {
        state.set(movePrefix() + oldVault, kotlinx.serialization.json.Json.encodeToString(MoveRecord.serializer(), MoveRecord(planned, newVaultId = newVault)))
    }

    private fun Env.depart(vault: String) = account().let { (o, u) -> EngineSharedVaults.noteOwnDeparture(state, o, u, vault) }

    private fun Env.moves(): List<String> = state.keys().filter { it.startsWith(movePrefix()) }.map { it.removePrefix(movePrefix()) }.sorted()

    private fun Env.departures(): List<String> = account().let { (o, u) -> EngineSharedVaults.ownDepartures(state, o, u) }

    /** A change of [vault] held by the log engine (unreadable frame): the prune keeps the vault's departure while it stands. */
    private fun Env.holdChange(vault: String, on: Boolean) = account().let { (_, u) ->
        state.set(StoredVaultLogs.recordKey(u, vault, "pending"), if (on) "held-by-test" else null)
    }

    /** A start whose read of the rules waits at [gate], over a copy counted with [count] by [first]; unlocked. */
    private suspend fun waitingStart(first: Env, gate: CompletableDeferred<Unit>, count: PolicyWipeMarks.Count): Env {
        first.ended(count)
        first.server.during[WireRoute.CLIENT_POLICY] = { gate.await() }
        val e = RestoredStopRig.env(crypto, from = first)
        e.unlock()
        return e
    }

    /** Attack 1: a move and a departure begun while the wipe waits stay; the copy goes; the notice has the counted numbers. */
    @Test fun aMoveAndADepartureBegunWhileTheWipeWaitsStay() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            e.move("old-vault-1", "planned-1", "new-vault-1")
            e.depart("left-vault-1")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted, "the counted copy at rest is gone")
            assertEquals(listOf("old-vault-1"), e.moves(), "the move begun meanwhile stays")
            assertEquals(listOf("left-vault-1"), e.departures(), "the departure begun meanwhile stays")
            val n = PolicyWipeMarks(e.state).notices().single()
            assertEquals(1, n.count.notSent)
            assertEquals(0, n.count.moves, "the notice counts the moves that were counted, not the one begun since")
        }
    }

    /** Attack 2: records there before the start go as before, and the notice's number of unfinished moves is the counted one. */
    @Test fun recordsFromBeforeTheStartGo() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.move("old-vault-0", "planned-0", "new-vault-0")
            first.depart("left-vault-0")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false, 0, false, 1))
            assertEquals(listOf("old-vault-0"), e.moves(), "still there while the wipe waits")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted, "wiped")
            assertEquals(emptyList(), e.moves(), "the counted move goes")
            assertEquals(emptyList(), e.departures(), "the counted departure goes")
            assertEquals(1, PolicyWipeMarks(e.state).notices().single().count.moves)
        }
    }

    /**
     * Attack 3: of each kind one old and one new; the old goes and the new stays. A counted run carried on since (same
     * run, more written) goes; a fresh run made since under the same old vault (a new run id) stays.
     */
    @Test fun oneOldAndOneNewOfEachKind() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            first.move("old-vault-0", "planned-0")
            first.move("old-vault-2", "planned-2")
            first.depart("left-vault-0")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false, 0, false, 2))
            e.move("old-vault-0", "planned-0", "new-vault-0")
            e.move("old-vault-1", "planned-1")
            e.move("old-vault-2", "planned-2-fresh")
            e.depart("left-vault-1")
            gate.complete(Unit)
            e.settled()
            assertEquals(listOf("old-vault-1", "old-vault-2"), e.moves())
            assertEquals(listOf("left-vault-1"), e.departures())
            assertEquals(2, PolicyWipeMarks(e.state).notices().single().count.moves)
        }
    }

    /**
     * Attack 4: the bed holds no second vault, so no move runs here; what the engine reads of the record that stayed is
     * one unfinished move, the record as written, also after the next opening.
     */
    @Test fun theMoveThatStayedIsReadAsUnfinished() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            e.move("old-vault-1", "planned-1", "new-vault-1")
            val written = e.state.get(e.movePrefix() + "old-vault-1")
            gate.complete(Unit)
            e.settled()
            val (o, u) = e.account()
            assertEquals(1, EngineSharedVaults.unfinishedMovesCounted(e.state, o, u))
            assertEquals(written, e.state.get(e.movePrefix() + "old-vault-1"))
            e.app.lock()
            e.unlock()
            assertEquals(listOf("old-vault-1"), e.moves(), "the next opening still finds it")
        }
    }

    /** Attack 5: the wipe after the one attempt in the same process takes both kinds. */
    @Test fun theOneAttemptsWipeTakesBoth() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = RestoredStopRig.env(crypto)
            e.signUp()
            e.app.lock()
            e.unlock()
            val (o, u) = e.account()
            e.move("old-vault-1", "planned-1")
            e.depart("left-vault-1")
            val name = e.cacheName()
            KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.server.offlineCache = false
            e.app.policyWipe.startIfOwed()
            e.settled()
            assertTrue(name in e.files.deleted, "the copy is removed")
            assertEquals(emptyList(), e.moves())
            assertEquals(emptyList(), e.departures())
        }
    }

    /** Attack 5: a sign-out while the wipe waits takes both kinds, those from before the start and those begun since. */
    @Test fun aSignOutWhileTheWipeWaitsTakesBoth() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.move("old-vault-0", "planned-0")
            first.depart("left-vault-0")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false, 0, false, 1))
            e.move("old-vault-1", "planned-1")
            e.depart("left-vault-1")
            // The account is read before the sign-out ends its session.
            val (o, u) = e.account()
            val prefix = e.movePrefix()
            val moves = { e.state.keys().filter { it.startsWith(prefix) } }
            val check = assertNotNull(e.app.signOutCheck(), "a sign-out is offered")
            val r = e.app.signOutConfirmed(check)
            assertEquals(emptyList(), moves(), "the sign-out ($r) takes every move")
            assertEquals(emptyList(), EngineSharedVaults.ownDepartures(e.state, o, u), "and every departure")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted, "the copy is gone")
            assertEquals(emptyList(), moves())
            assertEquals(emptyList(), EngineSharedVaults.ownDepartures(e.state, o, u))
        }
    }

    /**
     * A vault left before the start whose leave is answered while the wipe waits, and which is then left again: the new
     * departure stays; the other counted records and the copy go, and the notice has the counted numbers.
     */
    @Test fun aVaultLeftAgainAfterItsAnswerKeepsItsNewDeparture() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.move("old-vault-0", "planned-0", "new-vault-0")
            first.depart("vault-w")
            first.depart("vault-x")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false, 0, false, 1))
            // The opening's first sync answered both leaves (neither change waits, neither vault is open): both are forgotten.
            assertEquals(emptyList(), e.departures(), "both leaves were answered at the opening")
            e.depart("vault-x")
            e.depart("vault-y")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted, "the counted copy at rest is gone")
            assertEquals(emptyList(), e.moves(), "the counted move goes")
            assertEquals(listOf("vault-x", "vault-y"), e.departures(), "both departures begun after the answer stay")
            val n = PolicyWipeMarks(e.state).notices().single()
            assertEquals(1, n.count.notSent)
            assertEquals(1, n.count.moves)
        }
    }

    /**
     * A departure noted anew while the counted record of it still stands (its change still held, no answer between): no new
     * record is written, so the counted one goes with the copy and a departure from another vault stays. This case also holds
     * the filter of the counted departures at the wipe.
     */
    @Test fun notedAnewWhileTheOldRecordStandsGoesAsCounted() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.depart("vault-x")
            first.holdChange("vault-x", true)
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            assertEquals(listOf("vault-x"), e.departures(), "kept at the opening: its change is held")
            e.depart("vault-x")
            e.depart("vault-y")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted)
            assertEquals(listOf("vault-y"), e.departures(), "the counted standing record goes; the new one stays")
        }
    }

    /** A counted departure neither answered nor noted anew goes; the notice has the counted number; nothing is thrown. */
    @Test fun countedStandingDepartureGoes() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.move("old-0", "p0")
            first.depart("vault-x")
            first.holdChange("vault-x", true)
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false, 0, false, 1))
            e.move("old-1", "p1")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted)
            assertEquals(emptyList(), e.departures())
            assertEquals(listOf("old-1"), e.moves(), "old move goes, new stays")
            assertEquals(1, PolicyWipeMarks(e.state).notices().single().count.notSent)
        }
    }

    /** Another server's or another account's forgetting takes nothing out of this note: this account's standing counted record goes. */
    @Test fun anotherServersOrAccountsAnswerLeavesThisNote() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            first.depart("vault-x")
            first.holdChange("vault-x", true)
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            val (o, u) = e.account()
            e.app.policyWipe.departureSinceStart("https://elsewhere.example", u, "vault-x")
            e.app.policyWipe.departureSinceStart(o, "someone-else", "vault-x")
            gate.complete(Unit)
            e.settled()
            assertEquals(emptyList(), e.departures(), "the note still names vault-x: it goes")
        }
    }

    /** A departure answered while the wipe waits and not left again: no record of it stays, and the wipe ends. */
    @Test fun aDepartureAnsweredWithinTheWaitLeavesNothing() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.depart("vault-x")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            assertEquals(emptyList(), e.departures(), "answered at the opening")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted)
            assertEquals(emptyList(), e.departures())
            assertEquals(1, PolicyWipeMarks(e.state).notices().single().count.notSent)
            assertEquals(null, PolicyWipeMarks(e.state).mark(e.account().first, e.account().second)?.count, "the wipe ended")
        }
    }

    /**
     * The same vault left by this account at another server and by another account at this server: the answer to this
     * account's leave touches neither record, and the wipe of this account's copy leaves both.
     */
    @Test fun anotherAccountsOrServersDepartureTouchesNothingHere() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            val (o, u) = first.account()
            val elsewhere = "https://elsewhere.example"
            first.depart("vault-x")
            EngineSharedVaults.noteOwnDeparture(first.state, elsewhere, u, "vault-x")
            EngineSharedVaults.noteOwnDeparture(first.state, o, "someone-else", "vault-x")
            val gate = CompletableDeferred<Unit>()
            val e = waitingStart(first, gate, PolicyWipeMarks.Count(1, 0, false))
            assertEquals(emptyList(), e.departures(), "this account's leave was answered at the opening")
            e.depart("vault-x")
            gate.complete(Unit)
            e.settled()
            assertTrue(name in e.files.deleted)
            assertEquals(listOf("vault-x"), e.departures(), "this account's new departure stays")
            assertEquals(listOf("vault-x"), EngineSharedVaults.ownDepartures(e.state, elsewhere, u), "the other server's stays")
            assertEquals(listOf("vault-x"), EngineSharedVaults.ownDepartures(e.state, o, "someone-else"), "the other account's stays")
        }
    }

    /**
     * A wipe counted in this process after one counted at the start: the start's note goes with that count, so a later
     * opening's wipe takes every record there, the one made since the start too.
     */
    @Test fun aNoteDoesNotOutliveItsMark() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.move("old-0", "p0")
            first.ended(PolicyWipeMarks.Count(1, 0, false, 0, false, 1))
            first.server.offlineCache = true
            val e = RestoredStopRig.env(crypto, from = first)
            e.settled()
            val (o, u) = e.account()
            e.unlock()
            e.move("old-1", "p1")
            KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.server.offlineCache = false
            e.files.markUnreadable += name
            e.app.policyWipe.startIfOwed()
            e.settled()
            val mark = PolicyWipeMarks(e.state).mark(o, u)
            e.files.markUnreadable.clear()
            assertNotNull(mark?.count, "the wipe in this process was counted and refused")
            assertTrue(name !in e.files.deleted)
            assertEquals(listOf("old-0", "old-1"), e.moves())
            e.app.lock()
            e.unlock()
            e.settled()
            assertTrue(name in e.files.deleted)
            assertEquals(emptyList(), e.moves(), "both moves were counted in this process: both go")
        }
    }
}
