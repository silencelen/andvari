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
 * An accept given on another device of the account is taken only from a read of the vault's history that began after this
 * device first saw the accept in the account's record: a read completed before, or still on its way then, says nothing of
 * what happened before the accept. The moment belongs to the add it accepts: one kept for an earlier add of the vault, or
 * a key held for it, counts for nothing for a later add. An add this device adopted by its own record of it never waits.
 */
class AcceptSeenElsewhereWaitsForItsReadTest : SentPlaceBed() {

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

    private fun notKnown(v: String) = Adoption.AcceptWaits(v).toString()

    private fun name(a: Adoption) = a::class.simpleName.toString()

    /** The account's record of an accept of the add at [add] of [v], as another device of Bob's writes it there. */
    private fun acceptElsewhere(state: SharedState, v: String, add: Long) {
        state.doc = state.doc.copy(accepted = state.doc.accepted + (v to AcceptedRecord(v, alice.userId, add, now, AcceptedRecord.ACCEPT)))
    }

    private inner class Invited(val server: Server, val v: String, val genesis: String, val a: StoredVaultLogs, val state: SharedState,
        val device: MemoryDeviceState, val two: StoredVaultLogs)

    /**
     * Alice adds Bob to her vault (a reader, the add at seq 1); a device of Bob's, over the account's record [Invited.state]
     * and records of its own, reads the add to completion and is asked.
     */
    private suspend fun invited(): Invited {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val state = SharedState()
        val device = MemoryDeviceState()
        val two = engine(server, bob, state, fromAlice, device)
        val genesis = assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true)).state.genesisHash
        assertIs<Adoption.AskAccept>(two.adoption(v))
        return Invited(server, v, genesis, a, state, device, two)
    }

    /** A lock and an unlock: a new engine over the same records. */
    private fun unlocked(i: Invited) = engine(i.server, bob, i.state, fromAlice, i.device)

    /** A restart: a new engine over a copy of the records as they were stored, the earlier engine never used again. */
    private fun restarted(i: Invited, account: SharedState = SharedState()): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in i.device.keys()) copy.set(key, i.device.get(key))
        account.doc = i.state.doc
        return engine(i.server, bob, account, fromAlice, copy)
    }

    /**
     * The device has read the add to completion; then the person accepts on another device, which adopts. The device's
     * looks at it (the adoption rules, an unlock's reopening) do not take the vault on the earlier read and read nothing;
     * the next sync reads once and takes it.
     */
    @Test fun anAcceptGivenElsewhereAfterTheLastReadWaitsForAReadBegunAfterItWasSeen() = bounded {
        val i = invited()
        val one = engine(i.server, bob, i.state, fromAlice)
        assertIs<VaultLogStatus.Verified>(one.refresh(i.v, null, null, force = true))
        assertIs<Adoption.Adopted>(one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(i.v)), accept = true))
        val fetches = i.server.fetches
        val seen = i.two.adoption(i.v)
        val reopened = i.two.reopenAdopted(i.v)
        val key = i.two.adoptionSettled(i.v)
        val looksRead = i.server.fetches - fetches
        val after = sync(i.server, i.two, i.v)
        assertEquals(
            listOf("first look" to notKnown(i.v), "reopened" to notKnown(i.v), "key" to false, "looks read" to 0, "next sync" to "Adopted",
                "reads" to 1).toString(),
            listOf("first look" to seen.toString(), "reopened" to reopened.toString(), "key" to key, "looks read" to looksRead, "next sync" to name(after),
                "reads" to (i.server.fetches - fetches)).toString(),
            "next sync: $after",
        )
    }

    /**
     * Where this device's leave of its own decline may be stored: it declined, the decline's record and the leave's
     * request got no answer, and a read after that request ended completed. Then the accept of the add is recorded from
     * another device. That earlier read does not take the vault; a read begun after the first sight while the leave is
     * sent again does not either; the next read, which settles the leave, takes it.
     */
    @Test fun whereALeaveMayBeStoredAnAcceptSeenElsewhereWaitsForAReadThatAlsoSettlesTheLeave() = bounded {
        val i = invited()
        val ask = assertIs<Adoption.AskAccept>(i.two.adoption(i.v))
        i.state.loseNext = true
        i.server.dropAppends = 1
        now += 1000
        i.two.answerIncoming(ask, accept = false)
        assertEquals(HeldKind.LEAVE, i.two.heldChange(i.v)?.kind, "the decline's leave is held")
        i.server.dropAppends = 1
        i.two.resendHeld()
        assertIs<VaultLogStatus.Verified>(i.two.refresh(i.v, null, null, force = true))
        assertEquals(2, i.server.logs.getValue(i.v).size, "the leave is not stored")
        acceptElsewhere(i.state, i.v, 1)
        val seen = i.two.adoption(i.v)
        i.server.dropAppends = 1
        var whileOut: VaultLogStatus? = null
        i.server.onAppend = { whileOut = i.two.refresh(i.v, null, null, force = true) }
        i.two.resendHeld()
        val afterWhileOut = i.two.adoption(i.v)
        val settled = i.two.refresh(i.v, null, null, force = true)
        val taken = i.two.adoption(i.v)
        assertEquals(
            listOf("first look" to notKnown(i.v), "read while the leave is out" to "Verified", "then" to notKnown(i.v), "read after" to "Verified",
                "then taken" to "Adopted", "leave stored" to false).toString(),
            listOf("first look" to seen.toString(), "read while the leave is out" to whileOut?.let { it::class.simpleName }, "then" to afterWhileOut.toString(),
                "read after" to settled::class.simpleName, "then taken" to name(taken), "leave stored" to (i.server.logs.getValue(i.v).size > 2)).toString(),
            "then taken: $taken",
        )
    }

    /**
     * A read of the device is on its way when the accept given elsewhere is recorded and the device first looks at it; the
     * read completes afterwards. It does not count: the vault waits, and the next read takes it.
     */
    @Test fun aReadOnItsWayWhenTheAcceptIsFirstSeenDoesNotCount() = bounded {
        val i = invited()
        var seen: Adoption? = null
        i.server.onFetch = {
            acceptElsewhere(i.state, i.v, 1)
            seen = i.two.adoption(i.v)
        }
        val onItsWay = i.two.refresh(i.v, null, null, force = true)
        val afterIt = i.two.adoption(i.v)
        val fetches = i.server.fetches
        val next = sync(i.server, i.two, i.v)
        assertEquals(
            listOf("look while the read is out" to notKnown(i.v), "the read" to "Verified", "after it" to notKnown(i.v), "next sync" to "Adopted",
                "reads" to 1).toString(),
            listOf("look while the read is out" to seen.toString(), "the read" to onItsWay::class.simpleName, "after it" to afterIt.toString(),
                "next sync" to name(next), "reads" to (i.server.fetches - fetches)).toString(),
            "after it: $afterIt",
        )
    }

    /**
     * A start with the accept already in the account's record and nothing adopted here: exactly one completed read takes
     * the vault, whether the first read is a sync's look or a forced read before any adoption rule ran; a second sync
     * reads nothing.
     */
    @Test fun atAStartWithTheAcceptRecordedOneReadTakesTheVault() = bounded {
        for (forced in listOf(false, true)) {
            val i = invited()
            acceptElsewhere(i.state, i.v, 1)
            val b = restarted(i)
            val fetches = i.server.fetches
            val taken = if (forced) {
                b.refresh(i.v, null, null, force = true)
                b.adoption(i.v)
            } else {
                sync(i.server, b, i.v)
            }
            val reads = i.server.fetches - fetches
            val before = i.server.fetches
            val again = sync(i.server, b, i.v)
            assertEquals(
                listOf("forced" to forced, "taken" to "Adopted", "reads" to 1, "again" to "Adopted", "second sync reads" to 0).toString(),
                listOf("forced" to forced, "taken" to name(taken), "reads" to reads, "again" to name(again), "second sync reads" to (i.server.fetches - before)).toString(),
                "taken: $taken",
            )
        }
    }

    /** The same start with no connection: nothing is taken, every look gives the waiting answer, and no key is held. */
    @Test fun atAStartWithNoConnectionTheRecordedAcceptWaits() = bounded {
        val i = invited()
        acceptElsewhere(i.state, i.v, 1)
        val b = restarted(i)
        i.server.down = true
        val looked = sync(i.server, b, i.v)
        val again = b.adoption(i.v)
        val reopened = b.reopenAdopted(i.v)
        assertEquals(
            listOf("sync" to notKnown(i.v), "again" to notKnown(i.v), "reopened" to notKnown(i.v), "key" to false).toString(),
            listOf("sync" to looked.toString(), "again" to again.toString(), "reopened" to reopened.toString(), "key" to b.adoptionSettled(i.v)).toString(),
        )
    }

    /**
     * An add this device adopted after seeing its accept given elsewhere: at a start its own record names that very add,
     * so nothing waits and nothing is read, also with no connection.
     */
    @Test fun anAddThisDeviceAdoptedNeverWaitsAtAStart() = bounded {
        val i = invited()
        acceptElsewhere(i.state, i.v, 1)
        assertIs<Adoption.Adopted>(sync(i.server, i.two, i.v))
        val b = restarted(i)
        val fetches = i.server.fetches
        val looked = b.adoption(i.v)
        val reads = i.server.fetches - fetches
        i.server.down = true
        val c = restarted(i)
        val reopened = c.reopenAdopted(i.v)
        val offline = sync(i.server, c, i.v)
        assertEquals(
            listOf("look" to "Adopted", "reads" to 0, "reopened offline" to "Adopted", "sync offline" to "Adopted").toString(),
            listOf("look" to name(looked), "reads" to reads, "reopened offline" to name(reopened), "sync offline" to name(offline)).toString(),
            "look: $looked; reopened: $reopened; sync: $offline",
        )
    }

    /**
     * This device took the earlier add (its own accept, or one seen from elsewhere), then Alice removes Bob, the device reads
     * that, and Alice adds him again; the device reads the new add to completion before the account's record shows the
     * accept of it, given elsewhere. That read does not take the later add: the vault waits, and the next read takes it.
     */
    private suspend fun laterAddAfterRemoval(earlierHere: Boolean) {
        val i = invited()
        if (earlierHere) {
            assertIs<Adoption.Adopted>(i.two.answerIncoming(assertIs<Adoption.AskAccept>(i.two.adoption(i.v)), accept = true))
        } else {
            acceptElsewhere(i.state, i.v, 1)
            assertIs<Adoption.Adopted>(sync(i.server, i.two, i.v))
        }
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Remove(bob.userId)))
        assertIs<VaultLogStatus.Removed>(i.two.refresh(i.v, null, null, force = true))
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Add(bob.userId, "reader")))
        val read = assertIs<VaultLogStatus.Verified>(i.two.refresh(i.v, null, null, force = true))
        val later = read.state.members.getValue(bob.userId).addSeq!!
        now += 1000
        acceptElsewhere(i.state, i.v, later)
        val seen = i.two.adoption(i.v)
        val fetches = i.server.fetches
        val next = sync(i.server, i.two, i.v)
        assertEquals(
            listOf("earlier here" to earlierHere, "later add" to 3L, "first look" to notKnown(i.v), "next sync" to "Adopted", "reads" to 1).toString(),
            listOf("earlier here" to earlierHere, "later add" to later, "first look" to seen.toString(), "next sync" to name(next),
                "reads" to (i.server.fetches - fetches)).toString(),
            "first look: $seen; next: $next",
        )
    }

    @Test fun aLaterAddsAcceptIsNotTakenOnAReadBeforeItWasSeenAfterAnEarlierAcceptGivenHere() = bounded { laterAddAfterRemoval(earlierHere = true) }

    @Test fun aLaterAddsAcceptIsNotTakenOnAReadBeforeItWasSeenAfterAnEarlierAcceptSeenElsewhere() = bounded { laterAddAfterRemoval(earlierHere = false) }

    /**
     * The device took the earlier add (by its own accept in this run, or at a start from its own record of it), and reads
     * Bob's removal and the new add in one read. That read shows Bob as a member again, under another add than the one
     * the held key belongs to, so the key leaves and the vault is no longer settled. The earlier key ends no wait of the
     * later add's accept: the vault waits, and the next read takes it.
     */
    private suspend fun laterAddWithEarlierKeyHeld(afterStart: Boolean) {
        val i = invited()
        assertIs<Adoption.Adopted>(i.two.answerIncoming(assertIs<Adoption.AskAccept>(i.two.adoption(i.v)), accept = true))
        val account = if (afterStart) SharedState() else i.state
        val b = if (afterStart) restarted(i, account).also { assertIs<Adoption.Adopted>(it.adoption(i.v)) } else i.two
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Remove(bob.userId)))
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Add(bob.userId, "reader")))
        val read = assertIs<VaultLogStatus.Verified>(b.refresh(i.v, null, null, force = true))
        val later = read.state.members.getValue(bob.userId).addSeq!!
        val keyHeld = b.adoptionSettled(i.v)
        now += 1000
        acceptElsewhere(account, i.v, later)
        val seen = b.adoption(i.v)
        val fetches = i.server.fetches
        val next = sync(i.server, b, i.v)
        assertEquals(
            listOf("after a start" to afterStart, "later add" to 3L, "key held" to false, "first look" to notKnown(i.v), "next sync" to "Adopted",
                "reads" to 1).toString(),
            listOf("after a start" to afterStart, "later add" to later, "key held" to keyHeld, "first look" to seen.toString(), "next sync" to name(next),
                "reads" to (i.server.fetches - fetches)).toString(),
            "first look: $seen; next: $next",
        )
    }

    @Test fun aKeyHeldForAnEarlierAddEndsNoWaitOfALaterAddsAccept() = bounded { laterAddWithEarlierKeyHeld(afterStart = false) }

    @Test fun aKeyTakenAtAStartForAnEarlierAddEndsNoWaitOfALaterAddsAccept() = bounded { laterAddWithEarlierKeyHeld(afterStart = true) }

    /**
     * A read answered below the account's record of the vault (withheld) never completes. Begun before the first sight of
     * an accept given elsewhere it does not count; one begun after it takes the vault, read-only by its state, where no
     * leave of this device may be stored.
     */
    @Test fun aShortReadCountsOnlyWhereItBeganAfterTheAcceptWasSeen() = bounded {
        val i = invited()
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Role(bob.userId, "writer")))
        now += 1000
        assertIs<AppendOutcome.Appended>(i.a.append(i.v, LogAction.Role(bob.userId, "reader")))
        val full = i.server.logs.getValue(i.v).toList()
        i.state.doc = i.state.doc.copy(vaults = i.state.doc.vaults + (i.v to VaultRecord(i.v, i.genesis, 3, hashOf(full[3]))))
        i.server.logs[i.v] = full.take(2).toMutableList()
        val before = i.two.refresh(i.v, null, null, force = true)
        acceptElsewhere(i.state, i.v, 1)
        val seen = i.two.adoption(i.v)
        val after = i.two.refresh(i.v, null, null, force = true)
        val taken = i.two.adoption(i.v)
        assertEquals(
            listOf("read before" to "Withheld", "first look" to notKnown(i.v), "read after" to "Withheld", "then" to "Adopted", "writes" to false).toString(),
            listOf("read before" to before::class.simpleName, "first look" to seen.toString(), "read after" to after::class.simpleName, "then" to name(taken),
                "writes" to i.two.writeAllowed(i.v)).toString(),
            "then: $taken",
        )
    }

    /**
     * The accept given elsewhere is first seen, then a lock and an unlock (a new engine over the same records): with no
     * connection the vault still waits, and one read after the unlock takes it.
     */
    @Test fun anAcceptSeenElsewhereStillWaitsAfterALockAndOneReadTakesIt() = bounded {
        val i = invited()
        acceptElsewhere(i.state, i.v, 1)
        val seen = i.two.adoption(i.v)
        val b = unlocked(i)
        i.server.down = true
        val offline = sync(i.server, b, i.v)
        val reopened = b.reopenAdopted(i.v)
        i.server.down = false
        val fetches = i.server.fetches
        val up = sync(i.server, b, i.v)
        assertEquals(
            listOf("first look" to notKnown(i.v), "after the unlock, offline" to notKnown(i.v), "reopened" to notKnown(i.v), "once it answers" to "Adopted",
                "reads" to 1).toString(),
            listOf("first look" to seen.toString(), "after the unlock, offline" to offline.toString(), "reopened" to reopened.toString(),
                "once it answers" to name(up), "reads" to (i.server.fetches - fetches)).toString(),
            "once it answers: $up",
        )
    }
}
