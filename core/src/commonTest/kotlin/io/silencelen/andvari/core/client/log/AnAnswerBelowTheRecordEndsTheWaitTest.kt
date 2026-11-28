package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.VaultRecord
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A read of a vault's history that the server answers below the account's record of the vault (withheld), or with
 * another entry at a place (frozen), never completes. Where no leave of this device may be stored, such a read whose
 * fetch began after this device took the accept (after a start: any read of the run) ends the accept's wait: the key is
 * taken and the vault is read-only by its state. Where a leave of this device may be stored, or the read began before
 * the accept, the wait goes on.
 */
class AnAnswerBelowTheRecordEndsTheWaitTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 20_000L
    }

    /** A case that runs at most [BOUND_MS]. */
    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val fromAlice get() = mapOf(alice.userId to alice.pub)

    private fun hashOf(frame: String) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(frame)))

    private fun served(server: Server, v: String): Pair<Long, String> {
        val log = server.logs.getValue(v)
        return (log.size - 1L) to hashOf(log.last())
    }

    /** What the app's sync does for this vault: a look against the served head, then the adoption rules. */
    private suspend fun sync(server: Server, b: StoredVaultLogs, v: String): Adoption {
        val (seq, hash) = served(server, v)
        b.refresh(v, seq, hash, force = false)
        return b.adoption(v)
    }

    private fun notKnown(v: String) = Adoption.AnswerNotKnown(v, accepted = true, adopted = false).toString()

    /** A new engine over a copy of the records as they were stored, the earlier engine never used again. */
    private fun restarted(server: Server, state: SharedState, device: MemoryDeviceState): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in device.keys()) copy.set(key, device.get(key))
        val account = SharedState()
        account.doc = state.doc
        return engine(server, bob, account, fromAlice, copy)
    }

    /** The account's record of [v]: the head at [seq], named by [hash]. */
    private fun record(state: SharedState, v: String, genesis: String, seq: Long, hash: String) {
        state.doc = state.doc.copy(vaults = state.doc.vaults + (v to VaultRecord(v, genesis, seq, hash)))
    }

    private fun cut(server: Server, v: String, full: List<String>, size: Int) {
        server.logs[v] = full.take(size).toMutableList()
    }

    private inner class Member(val server: Server, val v: String, val state: SharedState, val genesis: String, val a: StoredVaultLogs, val one: StoredVaultLogs)

    /**
     * Alice adds Bob to her vault as a writer (seq 1); Bob accepts on his first device and adopts; Alice makes him a reader
     * (seq 2), then a writer again (seq 3).
     */
    private suspend fun member(): Member {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "writer")))
        val state = SharedState()
        val one = engine(server, bob, state, fromAlice)
        val genesis = assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true)).state.genesisHash
        assertIs<Adoption.Adopted>(one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = true))
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Role(bob.userId, "reader")))
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Role(bob.userId, "writer")))
        return Member(server, v, state, genesis, a, one)
    }

    /** What a device of Bob's shows of the vault: its log's standing, whether a key is held, and whether it writes. */
    private fun shows(b: StoredVaultLogs, v: String) =
        listOf("log" to b.status(v)::class.simpleName, "key" to b.adoptionSettled(v), "writes" to b.writeAllowed(v)).toString()

    private fun readOnly(standing: String) = listOf("log" to standing, "key" to true, "writes" to false).toString()

    /**
     * A new device of Bob's, served the history only to seq 1 while the account records seq 3 (Bob a writer at seq 1):
     * the vault is taken read-only, withheld, and nothing is sent at a write; the same after a lock and after a new start.
     * Then the whole history is served: the vault verifies and is writable again.
     */
    @Test fun aNewDeviceServedBelowTheRecordTakesTheVaultReadOnlyThenWritesOnceTheWholeHistoryIsServed() = bounded {
        val m = member()
        val full = m.server.logs.getValue(m.v).toList()
        record(m.state, m.v, m.genesis, 3, hashOf(full[3]))
        cut(m.server, m.v, full, 2)
        val device = MemoryDeviceState()
        val two = engine(m.server, bob, m.state, fromAlice, device)
        val first = sync(m.server, two, m.v)
        val firstShows = shows(two, m.v)
        val appends = m.server.appends
        val write = two.append(m.v, LogAction.Offer(alice.userId, 86_400_000L))
        val sent = m.server.appends - appends
        val locked = engine(m.server, bob, m.state, fromAlice, device)
        val reopenAfterLock = locked.reopenAdopted(m.v)
        val afterLock = shows(locked, m.v)
        val again = restarted(m.server, m.state, device)
        val reopenAfterStart = again.reopenAdopted(m.v)
        val afterStart = shows(again, m.v)
        val syncAfterStart = sync(m.server, again, m.v)
        m.server.logs[m.v] = full.toMutableList()
        val whole = sync(m.server, again, m.v)
        assertEquals(
            listOf("taken" to true, "shows" to readOnly("Withheld"), "the write" to "VaultReadOnly", "sent" to 0,
                "reopened after a lock" to true, "after a lock" to readOnly("Withheld"),
                "reopened after a start" to true, "after a start" to readOnly("Withheld"), "a sync after the start" to true,
                "the whole history" to true, "then" to listOf("log" to "Verified", "key" to true, "writes" to true).toString()).toString(),
            listOf("taken" to (first is Adoption.Adopted), "shows" to firstShows, "the write" to write::class.simpleName, "sent" to sent,
                "reopened after a lock" to (reopenAfterLock is Adoption.Adopted), "after a lock" to afterLock,
                "reopened after a start" to (reopenAfterStart is Adoption.Adopted), "after a start" to afterStart,
                "a sync after the start" to (syncAfterStart is Adoption.Adopted),
                "the whole history" to (whole is Adoption.Adopted), "then" to shows(again, m.v)).toString(),
            "first: $first; after a lock: $reopenAfterLock; after a start: $reopenAfterStart",
        )
    }

    /**
     * A new device of Bob's, served another entry at seq 2 than the one the account records there (a fresh device of
     * Alice's made it on the history cut at seq 1): the vault is taken read-only, frozen; the same after a lock and after a
     * new start.
     */
    @Test fun aNewDeviceServedAnotherEntryAtARecordedPlaceTakesTheVaultReadOnlyFrozen() = bounded {
        val m = member()
        val full = m.server.logs.getValue(m.v).toList()
        record(m.state, m.v, m.genesis, 2, hashOf(full[2]))
        cut(m.server, m.v, full, 2)
        val other = reading(m.server, m.v, MemoryDeviceState())
        now += 5000
        assertIs<AppendOutcome.Appended>(other.append(m.v, LogAction.Role(bob.userId, "reader")))
        val forked = m.server.logs.getValue(m.v)
        assertEquals(true, forked.size == 3 && forked[2] != full[2], "another entry is served at seq 2")
        val device = MemoryDeviceState()
        val two = engine(m.server, bob, m.state, fromAlice, device)
        val first = sync(m.server, two, m.v)
        val firstShows = shows(two, m.v)
        val locked = engine(m.server, bob, m.state, fromAlice, device)
        val reopenAfterLock = locked.reopenAdopted(m.v)
        val afterLock = shows(locked, m.v)
        val again = restarted(m.server, m.state, device)
        val reopenAfterStart = again.reopenAdopted(m.v)
        val afterStart = shows(again, m.v)
        val syncAfterStart = sync(m.server, again, m.v)
        assertEquals(
            listOf("taken" to true, "shows" to readOnly("Frozen"), "reopened after a lock" to true, "after a lock" to readOnly("Frozen"),
                "reopened after a start" to true, "after a start" to readOnly("Frozen"), "a sync after the start" to true,
                "then" to readOnly("Frozen")).toString(),
            listOf("taken" to (first is Adoption.Adopted), "shows" to firstShows, "reopened after a lock" to (reopenAfterLock is Adoption.Adopted),
                "after a lock" to afterLock, "reopened after a start" to (reopenAfterStart is Adoption.Adopted), "after a start" to afterStart,
                "a sync after the start" to (syncAfterStart is Adoption.Adopted), "then" to shows(again, m.v)).toString(),
            "first: $first; after a lock: $reopenAfterLock; after a start: $reopenAfterStart",
        )
    }

    /**
     * Alice removes Bob (seq 4) while a new device of his is served the history only to seq 1, and takes the vault
     * read-only. Then the whole history is served: the vault goes.
     */
    @Test fun theWholeHistoryShowingTheAccountTakenOutTakesTheVaultAway() = bounded {
        val m = member()
        now += 1000
        assertIs<AppendOutcome.Appended>(m.a.append(m.v, LogAction.Remove(bob.userId)))
        val full = m.server.logs.getValue(m.v).toList()
        record(m.state, m.v, m.genesis, 3, hashOf(full[3]))
        cut(m.server, m.v, full, 2)
        val two = engine(m.server, bob, m.state, fromAlice, MemoryDeviceState())
        val first = sync(m.server, two, m.v)
        m.server.logs[m.v] = full.toMutableList()
        val whole = sync(m.server, two, m.v)
        // As today: Bob's first device, which adopted the vault writable, reads the same removal.
        val today = sync(m.server, m.one, m.v)
        assertEquals(
            listOf("taken read-only" to true, "log" to "Removed", "adopted" to false, "as the first device" to true).toString(),
            listOf("taken read-only" to (first is Adoption.Adopted), "log" to two.status(m.v)::class.simpleName, "adopted" to (whole is Adoption.Adopted),
                "as the first device" to (shows(two, m.v) == shows(m.one, m.v) && whole.toString() == today.toString())).toString(),
            "first: $first; whole: $whole; the first device: $today, ${shows(m.one, m.v)}; the new device: ${shows(two, m.v)}",
        )
    }

    /**
     * Bob's first device leaves (seq 4, stored) while a new device of his is served the history only to seq 1. Then the
     * whole history is served: the vault goes from the new device.
     */
    @Test fun theWholeHistoryShowingTheAccountsOwnLeaveTakesTheVaultAway() = bounded {
        val m = member()
        assertIs<VaultLogStatus.Verified>(m.one.refresh(m.v, null, null, force = true))
        now += 1000
        assertIs<AppendOutcome.Appended>(m.one.append(m.v, LogAction.Leave))
        val full = m.server.logs.getValue(m.v).toList()
        assertEquals(5, full.size, "the leave is stored at seq 4")
        record(m.state, m.v, m.genesis, 3, hashOf(full[3]))
        cut(m.server, m.v, full, 2)
        val two = engine(m.server, bob, m.state, fromAlice, MemoryDeviceState())
        sync(m.server, two, m.v)
        m.server.logs[m.v] = full.toMutableList()
        val whole = sync(m.server, two, m.v)
        assertEquals(
            listOf("then" to listOf("log" to "Removed", "key" to false, "writes" to false).toString(), "adopted" to false).toString(),
            listOf("then" to shows(two, m.v), "adopted" to (whole is Adoption.Adopted)).toString(),
            "whole: $whole",
        )
    }

    /** Alice's vault with Bob added (a reader, the add at seq 1), read by a device of Bob's over [state]. */
    private suspend fun invited(server: Server, state: SharedState, device: MemoryDeviceState = MemoryDeviceState()): Triple<String, StoredVaultLogs, String> {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val b = engine(server, bob, state, fromAlice, device)
        val genesis = assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true)).state.genesisHash
        return Triple(v, b, genesis)
    }

    private val elsewhere = "ab".repeat(32)

    /**
     * A leave of this device may be stored: Bob declines, the decline's account write gets no answer and the leave's send
     * none either (held). The account records seq 2 above the served head 1, and the person accepts: the read made for the
     * accept is answered below the record. The wait goes on, no key is taken; the same at an unlock with no connection.
     */
    @Test fun whereALeaveOfThisDeviceMayBeStoredAReadBelowTheRecordEndsNoWait() = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val (v, one, genesis) = invited(server, state, device)
        val decline = assertIs<Adoption.AskAccept>(one.adoption(v))
        state.loseNext = true
        server.dropAppends = 1
        now += 1000
        one.answerIncoming(decline, accept = false)
        assertEquals(HeldKind.LEAVE, one.heldChange(v)?.kind, "the decline's leave is held")
        val ask = assertIs<Adoption.AskAccept>(one.adoption(v), "the device asks again")
        // The record moves above the served head once the accept is written (a record ahead asks nothing).
        state.afterWrite = { record(state, v, genesis, 2, elsewhere) }
        val fetches = server.fetches
        val accepted = one.answerIncoming(ask, accept = true)
        val read = server.fetches > fetches
        val standing = one.status(v)::class.simpleName
        val key = one.adoptionSettled(v)
        server.down = true
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        assertEquals(
            listOf("read" to true, "standing" to "Withheld", "the accept" to notKnown(v), "key" to false, "at an unlock" to notKnown(v), "key then" to false).toString(),
            listOf("read" to read, "standing" to standing, "the accept" to accepted.toString(), "key" to key, "at an unlock" to reopen.toString(),
                "key then" to again.adoptionSettled(v)).toString(),
        )
    }

    /**
     * The read that the server answered below the record began before the accept was taken (the accept is given while it
     * is on its way, its own read getting no answer): the wait goes on. The next read, begun after it and answered below
     * the record too, takes the key read-only.
     */
    @Test fun aReadBelowTheRecordBegunBeforeTheAcceptEndsNoWait() = bounded {
        val server = Server()
        val state = SharedState()
        val (v, b, genesis) = invited(server, state)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        record(state, v, genesis, 2, elsewhere)
        val ahead = state.doc.vaults
        var accepted: Adoption? = null
        // While the read is on its way, the person accepts (a record ahead asks nothing, so it is out for that moment) and
        // the accept's own read gets no answer; then the record is back and the read is answered below it.
        server.onFetch = {
            state.doc = state.doc.copy(vaults = state.doc.vaults - v)
            server.logReadsDown = true
            accepted = b.answerIncoming(ask, accept = true)
            server.logReadsDown = false
            state.doc = state.doc.copy(vaults = ahead)
        }
        val outer = b.refresh(v, null, null, force = true)
        val waits = b.adoption(v)
        val key = b.adoptionSettled(v)
        val next = sync(server, b, v)
        assertEquals(
            listOf("the accept" to notKnown(v), "the earlier read" to "Withheld", "after it" to notKnown(v), "key" to false,
                "the next read" to true, "then" to readOnly("Withheld")).toString(),
            listOf("the accept" to accepted.toString(), "the earlier read" to outer::class.simpleName, "after it" to waits.toString(), "key" to key,
                "the next read" to (next is Adoption.Adopted), "then" to shows(b, v)).toString(),
            "next: $next",
        )
    }

    /**
     * A server that answers every read below the account's record. (a) The person accepts on this device: the key is
     * taken, and the vault is read-only, withheld.
     */
    @Test fun everyReadBelowTheRecordAnAcceptGivenHereIsTakenReadOnly() = bounded {
        val server = Server()
        val state = SharedState()
        val (v, b, genesis) = invited(server, state)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        // The record moves above the served head once the accept is written (a record ahead asks nothing).
        state.afterWrite = { record(state, v, genesis, 2, elsewhere) }
        val accepted = b.answerIncoming(ask, accept = true)
        val later = sync(server, b, v)
        assertEquals(
            listOf("the accept" to true, "shows" to readOnly("Withheld"), "a later sync" to true).toString(),
            listOf("the accept" to (accepted is Adoption.Adopted), "shows" to shows(b, v), "a later sync" to (later is Adoption.Adopted)).toString(),
            "the accept: $accepted",
        )
    }

    /**
     * (b) The account's record says Bob declined (his first device's leave stored at seq 2, the record naming it), and a
     * new device of his is served the history only to seq 1: no key.
     */
    @Test fun everyReadBelowTheRecordADeclineInTheRecordGivesNoKey() = bounded {
        val server = Server()
        val state = SharedState()
        val (v, one, genesis) = invited(server, state)
        now += 1000
        one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = false)
        val full = server.logs.getValue(v).toList()
        assertEquals(3, full.size, "the leave is stored")
        assertEquals(AcceptedRecord.DECLINE, state.doc.accepted[v]?.decision, "the record says declined")
        record(state, v, genesis, 2, hashOf(full[2]))
        cut(server, v, full, 2)
        val two = engine(server, bob, state, fromAlice, MemoryDeviceState())
        val first = sync(server, two, v)
        val later = sync(server, two, v)
        assertEquals(
            listOf("standing" to "Withheld", "adopted" to false, "key" to false, "a later sync adopted" to false).toString(),
            listOf("standing" to two.status(v)::class.simpleName, "adopted" to (first is Adoption.Adopted), "key" to two.adoptionSettled(v),
                "a later sync adopted" to (later is Adoption.Adopted)).toString(),
            "first: $first; later: $later",
        )
    }
}
