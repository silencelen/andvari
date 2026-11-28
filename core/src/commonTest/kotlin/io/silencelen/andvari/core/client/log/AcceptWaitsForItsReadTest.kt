package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.LogHead
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * An accept is never shown as done over a leave of this device's own decline that can still land in the vault's history.
 * Where the leave may be stored, the accept is taken only from a read that completed after it, began after the leave's
 * last request ended (none being out), and reached every head a `409` named for the leave. Every accept reads the vault's
 * log once before it is taken (the leave may be another device's); where that read does not complete, its outcome is not
 * known until a later read completes.
 */
class AcceptWaitsForItsReadTest : SentPlaceBed() {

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

    private inner class Declined(val server: Server, val v: String, val b: StoredVaultLogs)

    /**
     * Alice adds Bob to her vault (a reader, the add at seq 1); Bob's device reads it and he declines. The decline's account
     * write gets no answer (nothing recorded), and the leave's first send gets none either: the leave is held, not stored.
     */
    private suspend fun declinedLeaveHeld(): Declined {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val bobState = SharedState()
        val b = engine(server, bob, bobState, mapOf(alice.userId to alice.pub))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        bobState.loseNext = true
        server.dropAppends = 1
        now += 1000
        b.answerIncoming(ask, accept = false)
        assertEquals(HeldKind.LEAVE, b.heldChange(v)?.kind, "the decline's leave is held")
        assertEquals(2, server.logs.getValue(v).size, "the leave is not stored")
        return Declined(server, v, b)
    }

    /** The person accepts, where the device asks again; null where it does not. */
    private suspend fun accept(c: Declined): Adoption? = (c.b.adoption(c.v) as? Adoption.AskAccept)?.let { c.b.answerIncoming(it, accept = true) }

    /**
     * The general re-send sends the held leave again, and while that request is out the person accepts (reads work). The
     * read made for the accept completes without the leave, which the server stores only then: the accept is not taken.
     * The answer's own read then shows the leave.
     */
    @Test fun anAcceptWhileTheDeclinesLeaveIsStillOnItsWayIsNotTaken() = runBlocking<Unit> {
        val c = declinedLeaveHeld()
        var accepted: Adoption? = null
        c.server.onAppend = { accepted = accept(c) }
        c.b.resendHeld()
        val after = c.b.refresh(c.v, null, null, force = true)
        assertEquals(
            listOf("the accept" to Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false).toString(), "after" to "Removed",
                "adopted then" to false, "leaves signed" to 1).toString(),
            listOf("the accept" to accepted.toString(), "after" to after::class.simpleName, "adopted then" to (c.b.adoption(c.v) is Adoption.Adopted),
                "leaves signed" to signedAt(c.server, c.v, 2)).toString(),
        )
    }

    /**
     * As above, and the server stores the leave and its answer to the re-send is lost, so no read follows it. The read made
     * for the accept began while the request was out: it does not count, also once the request has ended, so the adoption
     * rules run before any later read do not take the accept. That later read shows the leave.
     */
    @Test fun aReadBegunWhileTheLeavesRequestWasOutDoesNotCountOnceItEnded() = runBlocking<Unit> {
        val c = declinedLeaveHeld()
        c.server.loseAppendAnswers = 1
        var accepted: Adoption? = null
        c.server.onAppend = { accepted = accept(c) }
        c.b.resendHeld()
        val stored = c.server.logs.getValue(c.v).size == 3
        val before = c.b.adoption(c.v)
        val after = c.b.refresh(c.v, null, null, force = true)
        assertEquals(
            listOf("the accept" to Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false).toString(), "stored" to true,
                "adopted before a read" to false, "after" to "Removed", "adopted then" to false, "leaves signed" to 1).toString(),
            listOf("the accept" to accepted.toString(), "stored" to stored, "adopted before a read" to (before is Adoption.Adopted),
                "after" to after::class.simpleName, "adopted then" to (c.b.adoption(c.v) is Adoption.Adopted), "leaves signed" to signedAt(c.server, c.v, 2)).toString(),
            "before a read: $before",
        )
    }

    /**
     * The re-send of the held leave is answered `409` naming head 2, which the server does not serve yet. The person
     * accepts: the read completes at head 1, short of the named head, so the accept is not taken. The server then serves
     * the leave at 2, and the next read shows it.
     */
    @Test fun anAcceptWhoseReadStopsShortOfAHeadNamedForTheLeaveIsNotTaken() = runBlocking<Unit> {
        val c = declinedLeaveHeld()
        c.server.headMoved = LogHead(2, "ab".repeat(32), 0)
        c.b.resendHeld()
        assertEquals(HeldKind.LEAVE, c.b.heldChange(c.v)?.kind, "the leave is still held")
        val accepted = accept(c)
        c.server.logs.getValue(c.v).add(c.server.posted.last())
        val after = c.b.refresh(c.v, null, null, force = true)
        assertEquals(
            listOf("the accept" to Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false).toString(), "after" to "Removed",
                "adopted then" to false, "leaves signed" to 1).toString(),
            listOf("the accept" to accepted.toString(), "after" to after::class.simpleName, "adopted then" to (c.b.adoption(c.v) is Adoption.Adopted),
                "leaves signed" to signedAt(c.server, c.v, 2)).toString(),
        )
    }

    /**
     * The control: the re-send of the held leave gets no answer and the server keeps nothing. The person accepts after that
     * request ended, with reads working: the read made for the accept began after it, so it counts, and the accept is taken
     * at once with one read and nothing sent.
     */
    @Test fun aReadBegunAfterTheLeavesLastRequestEndedTakesTheAcceptAtOnce() = runBlocking<Unit> {
        val c = declinedLeaveHeld()
        c.server.dropAppends = 1
        c.b.resendHeld()
        assertEquals(2, c.server.logs.getValue(c.v).size, "the leave is not stored")
        val fetches = c.server.fetches
        val appends = c.server.appends
        val accepted = accept(c)
        assertEquals(
            listOf("the accept" to Adoption.Adopted(c.v, KeySource.GRANT).toString(), "reads" to 1, "sent" to 0).toString(),
            listOf("the accept" to accepted.toString(), "reads" to (c.server.fetches - fetches), "sent" to (c.server.appends - appends)).toString(),
        )
    }

    /** Alice's vault with Bob added (a reader, the add at seq 1), read by a device of Bob's over [state]. */
    private suspend fun invited(server: Server, state: SharedState = SharedState()): Pair<String, StoredVaultLogs> {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val b = engine(server, bob, state, mapOf(alice.userId to alice.pub))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return v to b
    }

    /**
     * The answer on a second device: Bob's first device declines and its leave is stored, but neither of its writes to the
     * account's record is kept. The second device read the vault before the leave and still asks; the person accepts
     * there, reads working. The read made for the accept shows the leave: the accept is not taken.
     */
    @Test fun anAcceptOnASecondDeviceThatReadBeforeTheFirstDevicesLeaveIsNotTaken() = runBlocking<Unit> {
        val server = Server()
        val (v, one) = invited(server)
        val two = engine(server, bob, SharedState(), mapOf(alice.userId to alice.pub))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        assertIs<Adoption.AskAccept>(two.adoption(v))
        now += 1000
        one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = false)
        val stored = server.logs.getValue(v).size == 3
        val ask = assertIs<Adoption.AskAccept>(two.adoption(v), "the second device still asks")
        val fetches = server.fetches
        val accepted = two.answerIncoming(ask, accept = true)
        val read = server.fetches > fetches
        val after = two.refresh(v, null, null, force = true)
        assertEquals(
            listOf("leave stored" to true, "read first" to true, "the accept adopted" to false, "after" to "Removed", "adopted then" to false).toString(),
            listOf("leave stored" to stored, "read first" to read, "the accept adopted" to (accepted is Adoption.Adopted), "after" to after::class.simpleName,
                "adopted then" to (two.adoption(v) is Adoption.Adopted)).toString(),
            "the accept: $accepted",
        )
    }

    /** A plain accept, reads working: taken at once, after exactly one more request (a read of the vault's log); nothing signed. */
    @Test fun aPlainAcceptIsTakenAtOnceAfterOneReadOfItsOwn() = runBlocking<Unit> {
        val server = Server()
        val (v, b) = invited(server)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        val fetches = server.fetches
        val appends = server.appends
        val accepted = b.answerIncoming(ask, accept = true)
        assertEquals(
            listOf("the accept" to Adoption.Adopted(v, KeySource.GRANT).toString(), "reads" to 1, "sent" to 0, "self-wraps" to 1).toString(),
            listOf("the accept" to accepted.toString(), "reads" to (server.fetches - fetches), "sent" to (server.appends - appends), "self-wraps" to server.selfWraps).toString(),
        )
    }

    /**
     * A plain accept while reads of the vault's log get no answer (the account's write works): its outcome is not known,
     * and the vault is not opened, nor at a sync while reads still fail. At the next sync once reads work (the served head
     * unchanged), the read completes and the accept is taken with no new answer; nothing is signed, the account's answer
     * is written once, and the self-wrap is posted once.
     */
    @Test fun aPlainAcceptWhileReadsFailIsNotKnownThenTakenAtTheNextCompletedRead() = runBlocking<Unit> {
        val server = Server()
        val state = SharedState()
        val (v, b) = invited(server, state)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        val appends = server.appends
        server.logReadsDown = true
        val accepted = b.answerIncoming(ask, accept = true)
        val record = state.doc.accepted[v]
        val down = sync(server, b, v)
        server.logReadsDown = false
        val fetches = server.fetches
        val up = sync(server, b, v)
        assertEquals(
            listOf("the accept" to Adoption.AnswerNotKnown(v, accepted = true, adopted = false).toString(), "the record" to AcceptedRecord.ACCEPT,
                "sync while reads fail" to Adoption.AnswerNotKnown(v, accepted = true, adopted = false).toString(), "sync once they work" to Adoption.Adopted(v, KeySource.GRANT).toString(),
                "it read" to true, "record written once" to true, "sent" to 0, "self-wraps" to 1).toString(),
            listOf("the accept" to accepted.toString(), "the record" to record?.decision, "sync while reads fail" to down.toString(), "sync once they work" to up.toString(),
                "it read" to (server.fetches > fetches), "record written once" to (state.doc.accepted[v] == record), "sent" to (server.appends - appends),
                "self-wraps" to server.selfWraps).toString(),
        )
    }
}
