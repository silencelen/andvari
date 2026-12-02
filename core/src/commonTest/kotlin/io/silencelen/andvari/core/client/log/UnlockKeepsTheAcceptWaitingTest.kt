package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * An unlock reopens only what this device may already use. Every unlock runs [StoredVaultLogs.reopenAdopted] for each
 * shared vault before the first sync (as `SessionVaultKeys.reopen` does), with no connection: a vault whose accept still
 * waits for a read of its history is not opened there, whatever wrapped key the server's grant row holds; a vault this
 * device adopted, and one with no accept recorded, reopens as before. Each case runs the app's order: a new engine, its
 * reopen, then the sync.
 */
class UnlockKeepsTheAcceptWaitingTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 20_000L
    }

    /** A case that runs at most [BOUND_MS]. */
    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val adoptedKey get() = "ovh.log|${bob.userId}|adopted"

    private fun adoptedRecord(device: DeviceState): String? = device.get(adoptedKey)

    private fun served(server: Server, v: String): Pair<Long, String> {
        val log = server.logs.getValue(v)
        return (log.size - 1L) to Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))
    }

    /** What the app's sync does for this vault: a look against the served head, then the adoption rules. */
    private suspend fun sync(server: Server, b: StoredVaultLogs, v: String): Adoption {
        val (seq, hash) = served(server, v)
        b.refresh(v, seq, hash, force = false)
        return b.adoption(v)
    }

    private fun notKnown(v: String) = Adoption.AcceptWaits(v).toString()

    private fun unlocked(server: Server, state: SharedState, device: MemoryDeviceState) = engine(server, bob, state, mapOf(alice.userId to alice.pub), device)

    /** A new engine over a copy of the records as they were stored, the earlier engine never used again. */
    private fun restarted(server: Server, state: SharedState, device: MemoryDeviceState, p: Person = bob,
        contacts: Map<String, String> = mapOf(alice.userId to alice.pub)): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in device.keys()) copy.set(key, device.get(key))
        val account = SharedState()
        account.doc = state.doc
        return engine(server, p, account, contacts, copy)
    }

    /** Alice's vault with Bob added (a reader, the add at seq 1). */
    private suspend fun shared(server: Server): Pair<StoredVaultLogs, String> {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        return a to v
    }

    /** Alice's vault with Bob added, read by [b]. */
    private suspend fun invited(server: Server, b: StoredVaultLogs): String {
        val (_, v) = shared(server)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return v
    }

    /**
     * Bob's first device accepts and adopts; the server then holds no wrap. His second device accepts while reads fail: it
     * waits. After a lock (or a restart) the server puts the first device's wrap back into the row. The unlock's reopen
     * takes no key and sends nothing; the sync with reads failing still waits; once a read completes, the vault opens, and
     * a second sync reads nothing more.
     */
    private fun aWrapPutIntoTheRow(again: (Server, SharedState, MemoryDeviceState) -> StoredVaultLogs) = bounded {
        val server = Server()
        val (_, v) = shared(server)
        val one = engine(server, bob, SharedState(), mapOf(alice.userId to alice.pub), MemoryDeviceState())
        val state = SharedState()
        val device = MemoryDeviceState()
        val two = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = true))
        val wrap = server.grants.getValue(v to bob.userId).wrappedVk
        server.grants[v to bob.userId] = server.grants.getValue(v to bob.userId).copy(wrappedVk = "")
        server.logReadsDown = true
        val accepted = two.answerIncoming(assertIs<Adoption.AskAccept>(two.adoption(v)), accept = true)
        server.grants[v to bob.userId] = server.grants.getValue(v to bob.userId).copy(wrappedVk = wrap)
        val b = again(server, state, device)
        val appends = server.appends
        val wraps = server.selfWraps
        val reopen = b.reopenAdopted(v)
        val heldAfterReopen = b.adoptionSettled(v)
        val writeAfterReopen = b.writeAllowed(v)
        val down = sync(server, b, v)
        val sent = (server.appends - appends) + (server.selfWraps - wraps)
        server.logReadsDown = false
        val fetches = server.fetches
        val up = sync(server, b, v)
        val reads = server.fetches - fetches
        val second = server.fetches
        sync(server, b, v)
        assertEquals(
            listOf("a wrap kept" to true, "the accept" to notKnown(v), "the unlock's reopen" to notKnown(v), "a key in memory" to false,
                "writes" to false, "reads failing" to notKnown(v), "sent" to 0, "once a read completes" to true, "reads" to 1,
                "a second sync reads" to 0).toString(),
            listOf("a wrap kept" to wrap.isNotEmpty(), "the accept" to accepted.toString(), "the unlock's reopen" to reopen.toString(),
                "a key in memory" to heldAfterReopen, "writes" to writeAfterReopen, "reads failing" to down.toString(), "sent" to sent,
                "once a read completes" to (up is Adoption.Adopted), "reads" to reads, "a second sync reads" to (server.fetches - second)).toString(),
            "then: $up",
        )
    }

    @Test fun aWrapPutIntoTheRowOpensNothingAtTheUnlockAfterALock() = aWrapPutIntoTheRow(::unlocked)

    @Test fun aWrapPutIntoTheRowOpensNothingAtTheUnlockAfterARestart() = aWrapPutIntoTheRow { s, st, d -> restarted(s, st, d) }

    /**
     * Bob adopts the add at seq 1, leaves, and Alice adds him again (seq 3). His accept of the new add, given while reads
     * fail, waits; the server puts his old wrap into the new row; after a restart the unlock's reopen does not open the new
     * add with the old wrap.
     */
    @Test fun aLeaveAndANewAddOpenNothingAtTheUnlock() = bounded {
        val server = Server()
        val (a, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true))
        val oldWrap = server.grants.getValue(v to bob.userId).wrappedVk
        now += 1000
        assertIs<AppendOutcome.Appended>(b.append(v, LogAction.Leave))
        assertIs<VaultLogStatus.Removed>(b.refresh(v, null, null, force = true))
        now += 1000
        assertIs<VaultLogStatus.Verified>(a.refresh(v, null, null, force = true))
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        server.logReadsDown = true
        val accepted = b.answerIncoming(ask, accept = true)
        server.grants[v to bob.userId] = server.grants.getValue(v to bob.userId).copy(wrappedVk = oldWrap)
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        val held = again.adoptionSettled(v)
        val down = sync(server, again, v)
        assertEquals(
            listOf("the accept" to notKnown(v), "the unlock's reopen" to notKnown(v), "a key in memory" to false, "reads failing" to notKnown(v)).toString(),
            listOf("the accept" to accepted.toString(), "the unlock's reopen" to reopen.toString(), "a key in memory" to held, "reads failing" to down.toString()).toString(),
        )
    }

    /**
     * Bob accepts on this device while reads of the vault's log get no answer; the account's write works, so the accept is
     * recorded. The answer is that the accept waits for its read, never that its outcome is not known: at the answer, at
     * the rules of adoption, and at the reopening at an unlock after a new start. One read begun after the accept was seen
     * completes, and the vault is adopted. By the answers' names, so that the case also runs against an engine that has no
     * such answer.
     */
    @Test fun anAcceptRecordedHereWaitsForItsReadAtTheRulesAndAtAReopenThenOneReadTakesIt() = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        val v = invited(server, b)
        server.logReadsDown = true
        val accepted = b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true)
        val record = state.doc.accepted[v]?.decision
        val rules = b.adoption(v)
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        val held = again.adoptionSettled(v)
        server.logReadsDown = false
        val fetches = server.fetches
        val up = sync(server, again, v)
        assertEquals(
            listOf("the record" to AcceptedRecord.ACCEPT, "the accept" to "AcceptWaits", "the rules" to "AcceptWaits", "the reopen after a new start" to "AcceptWaits",
                "a key in memory" to false, "after one read" to "Adopted", "reads" to 1).toString(),
            listOf("the record" to record, "the accept" to accepted::class.simpleName, "the rules" to rules::class.simpleName,
                "the reopen after a new start" to reopen::class.simpleName, "a key in memory" to held, "after one read" to up::class.simpleName,
                "reads" to (server.fetches - fetches)).toString(),
            "the accept: $accepted, the rules: $rules, the reopen: $reopen, then: $up",
        )
    }

    /** Bob accepts on this device and the key is adopted; after a restart with no connection the unlock reopens it, with no read. */
    @Test fun anAdoptionHereReopensAtAnUnlockWithNoConnection() = bounded {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true))
        server.down = true
        val fetches = server.fetches
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        assertEquals(
            listOf("reopened" to true, "a key in memory" to true, "reads" to 0).toString(),
            listOf("reopened" to (reopen is Adoption.Adopted), "a key in memory" to again.adoptionSettled(v), "reads" to (server.fetches - fetches)).toString(),
            "reopen: $reopen",
        )
    }

    /**
     * The creator of a vault: after a restart with no connection the unlock reopens it, with its accept of the genesis and
     * this device's record of it as this build writes them ([withRecords]), and with neither, as an earlier version left
     * a vault it created.
     */
    private fun theCreator(withRecords: Boolean) = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val a = engine(server, alice, state, mapOf(bob.userId to bob.pub), device)
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        if (!withRecords) {
            state.doc = state.doc.copy(accepted = state.doc.accepted - v)
            device.set("ovh.log|${alice.userId}|adopted", null)
        }
        server.down = true
        val fetches = server.fetches
        val again = restarted(server, state, device, alice, mapOf(bob.userId to bob.pub))
        val reopen = again.reopenAdopted(v)
        assertEquals(
            listOf("an accept recorded" to withRecords, "reopened" to true, "a key in memory" to true, "reads" to 0).toString(),
            listOf("an accept recorded" to (state.doc.accepted[v] != null), "reopened" to (reopen is Adoption.Adopted), "a key in memory" to again.adoptionSettled(v),
                "reads" to (server.fetches - fetches)).toString(),
            "reopen: $reopen",
        )
    }

    @Test fun theCreatorReopensAtAnUnlockWithNoConnection() = theCreator(withRecords = true)

    @Test fun theCreatorWithNoAcceptRecordedReopensAtAnUnlockWithNoConnection() = theCreator(withRecords = false)

    /**
     * A member's wrap in the row with no accept in the account's record and no record of this device's own: nothing waits
     * for a read, and the unlock answers as it did before, with no key (a member's wrap opens only for an accept of its add).
     */
    @Test fun aMembersWrapWithNoAcceptRecordedAnswersAtAnUnlockAsBefore() = bounded {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true))
        state.doc = state.doc.copy(accepted = state.doc.accepted - v)
        device.set(adoptedKey, null)
        server.down = true
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        assertEquals(
            listOf("a wrap in the row" to true, "the unlock's reopen" to Adoption.Refused(v, AdoptionRefusal.NO_KEY).toString(), "a key in memory" to false).toString(),
            listOf("a wrap in the row" to server.grants.getValue(v to bob.userId).wrappedVk.isNotEmpty(), "the unlock's reopen" to reopen.toString(),
                "a key in memory" to again.adoptionSettled(v)).toString(),
        )
    }

    /**
     * Bob's second device, which never adopted the vault, with the account's accept recorded on his first device and his
     * wrap in the row: its first unlock with no connection opens nothing; one read, then it opens; its next unlock with no
     * connection reopens it with no read.
     */
    @Test fun aSecondDeviceOpensAfterOneReadThenReopensWithNoConnection() = bounded {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val one = unlocked(server, state, MemoryDeviceState())
        val device = MemoryDeviceState()
        val two = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = true))
        server.down = true
        val b = unlocked(server, state, device)
        val firstReopen = b.reopenAdopted(v)
        val heldFirst = b.adoptionSettled(v)
        val offline = sync(server, b, v)
        server.down = false
        val fetches = server.fetches
        val online = sync(server, b, v)
        val reads = server.fetches - fetches
        server.down = true
        val next = restarted(server, state, device)
        val before = server.fetches
        val nextReopen = next.reopenAdopted(v)
        assertEquals(
            listOf("first unlock" to notKnown(v), "a key in memory" to false, "sync with no connection" to notKnown(v), "online" to true,
                "reads" to 1, "next unlock" to true, "next unlock reads" to 0).toString(),
            listOf("first unlock" to firstReopen.toString(), "a key in memory" to heldFirst, "sync with no connection" to offline.toString(),
                "online" to (online is Adoption.Adopted), "reads" to reads, "next unlock" to (nextReopen is Adoption.Adopted),
                "next unlock reads" to (server.fetches - before)).toString(),
            "online: $online, next: $nextReopen",
        )
    }

    /**
     * The fetches at a start, in the app's order: an accept that waits reads once, an adoption here and a vault with no
     * accept read nothing, and a second sync reads nothing more.
     */
    @Test fun theFetchesAtAStart() = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val first = unlocked(server, state, device)
        val waiting = invited(server, first)
        val adopted = invited(server, first)
        val asked = invited(server, first)
        server.logReadsDown = true
        assertEquals(notKnown(waiting), first.answerIncoming(assertIs<Adoption.AskAccept>(first.adoption(waiting)), accept = true).toString())
        server.logReadsDown = false
        assertIs<Adoption.Adopted>(first.answerIncoming(assertIs<Adoption.AskAccept>(first.adoption(adopted)), accept = true))
        assertIs<Adoption.AskAccept>(first.adoption(asked))
        val b = restarted(server, state, device)
        val reads = LinkedHashMap<String, Int>()
        val answers = LinkedHashMap<String, String>()
        for ((name, v) in listOf("waits" to waiting, "adopted" to adopted, "no accept" to asked)) {
            val before = server.fetches
            b.reopenAdopted(v)
            answers[name] = sync(server, b, v)::class.simpleName.toString()
            reads[name] = server.fetches - before
        }
        val before = server.fetches
        for (v in listOf(waiting, adopted, asked)) sync(server, b, v)
        assertEquals(
            listOf("reads" to mapOf("waits" to 1, "adopted" to 0, "no accept" to 0),
                "answers" to mapOf("waits" to "Adopted", "adopted" to "Adopted", "no accept" to "AskAccept"), "second" to 0).toString(),
            listOf("reads" to reads, "answers" to answers, "second" to (server.fetches - before)).toString(),
        )
    }

    /**
     * A record that names the very add Bob is asked about; his decline is recorded, but the server refuses its leave, so
     * no leave is ever read: the decline itself takes the record. An accept of that add given later on another device of
     * the account then waits, after a restart, for a read of the history.
     */
    @Test fun aDeclineWhoseLeaveIsNotStoredTakesTheRecord() = bounded {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        device.set(adoptedKey, "{\"$v\":${ask.addSeq}}")
        server.refuse = 400 to "bad_request"
        val logBefore = server.logs.getValue(v).size
        b.answerIncoming(ask, accept = false)
        val stored = server.logs.getValue(v).size - logBefore
        val record = adoptedRecord(device)
        now += 1000
        state.doc = state.doc.copy(accepted = state.doc.accepted + (v to AcceptedRecord(v, ask.owner, ask.addSeq, now, AcceptedRecord.ACCEPT)))
        server.logReadsDown = true
        val again = restarted(server, state, device)
        val reopen = again.reopenAdopted(v)
        val down = sync(server, again, v)
        assertEquals(
            listOf("the leave stored" to 0, "the record" to null, "the unlock's reopen opened" to false, "reads failing" to notKnown(v)).toString(),
            listOf("the leave stored" to stored, "the record" to record, "the unlock's reopen opened" to (reopen is Adoption.Adopted), "reads failing" to down.toString()).toString(),
            "reopen: $reopen",
        )
    }
}
