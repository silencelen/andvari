package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The first entry of a vault whose id the caller chose (a restore's, a move's) is never signed twice for that id. Once it
 * has left the device and been let go of (refused after the server looked, given up), a new ask for the id reads first: a
 * verified history that begins with that very entry answers "made"; anything else answers "place open", and nothing is
 * signed. A read that shows nothing does not free the place: a device cannot verify that a vault does not exist, so the
 * id is spent, also after a lock and an unlock and after a start.
 */
class FirstEntryPlaceTest : SentPlaceBed() {
    /** An id a restore or a move chose. */
    private val planned = "3f2b6c1e-8a4d-4c2e-9b1a-0d5e6f7a8b9c"

    private val open = AppendOutcome.NotAllowed(StoredVaultLogs.PLACE_OPEN).toString()

    /**
     * The first entry is stored and its first send answered with a refusal after the look (a hostile server keeps it).
     * Asked again for the same id: the read finds a history that begins with that very entry, so the answer is "made"
     * and nothing is signed or sent.
     */
    @Test fun aFirstEntryRefusedAfterTheLookAndStoredIsMadeWhenAskedAgainAndNothingIsSigned() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), emptyMap())
        server.storeThenRefuse = 403 to "quota_exceeded"
        val first = a.append(null, LogAction.Create("Restored", planned))
        now += 1000
        val posts = server.appends
        val again = a.append(null, LogAction.Create("Restored", planned))
        assertEquals(
            listOf("first refused" to true, "again made" to planned, "posted" to 0, "first entries signed for the id" to 1).toString(),
            listOf("first refused" to (first is AppendOutcome.Refused), "again made" to (again as? AppendOutcome.Appended)?.state?.vaultId,
                "posted" to server.appends - posts, "first entries signed for the id" to signedAt(server, planned, 0)).toString(),
            "second ask: $again",
        )
    }

    /** The first send gets no answer, its re-send is stored and refused, so it is given up; asked again: made, nothing signed. */
    @Test fun aFirstEntryGivenUpOnARefusedReSendIsMadeWhenAskedAgainAndNothingIsSigned() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), emptyMap())
        server.dropAppends = 1
        val first = a.append(null, LogAction.Create("Restored", planned))
        server.storeThenRefuse = 403 to "no_grant"
        val resent = a.resendHeld()
        now += 1000
        val posts = server.appends
        val again = a.append(null, LogAction.Create("Restored", planned))
        assertEquals(
            listOf("first" to "Pending", "re-send" to listOf("GivenUp"), "again made" to planned, "posted" to 0, "first entries signed for the id" to 1).toString(),
            listOf("first" to first.toString(), "re-send" to resent.map { it::class.simpleName }, "again made" to (again as? AppendOutcome.Appended)?.state?.vaultId,
                "posted" to server.appends - posts, "first entries signed for the id" to signedAt(server, planned, 0)).toString(),
            "second ask: $again",
        )
    }

    /**
     * The first entry is refused after the look and not stored; another device of the account then makes a vault under
     * the same id. Asked again here: the history begins with another entry, so the answer is "place open", nothing signed.
     */
    @Test fun aFirstEntryWhosePlaceAnotherEntryTookAnswersPlaceOpenAndSignsNothing() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), emptyMap())
        server.refuse = 403 to "quota_exceeded"
        assertIs<AppendOutcome.Refused>(a.append(null, LogAction.Create("Restored", planned)))
        val other = engine(server, alice, SharedState(), emptyMap())
        assertIs<AppendOutcome.Appended>(other.append(null, LogAction.Create("Restored", planned)))
        now += 1000
        val posts = server.appends
        val again = a.append(null, LogAction.Create("Restored", planned))
        assertEquals(
            listOf("again" to open, "posted" to 0).toString(),
            listOf("again" to again.toString(), "posted" to server.appends - posts).toString(),
        )
    }

    /** Refused after the look and not stored: the read shows an empty history, which frees nothing; asked twice, nothing signed. */
    @Test fun anEmptyHistoryLeavesTheFirstEntrysPlaceOpenAndTheIdSpent() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), emptyMap())
        server.refuse = 403 to "quota_exceeded"
        assertIs<AppendOutcome.Refused>(a.append(null, LogAction.Create("Restored", planned)))
        now += 1000
        val fetches = server.fetches
        val again = a.append(null, LogAction.Create("Restored", planned))
        now += 1000
        val third = a.append(null, LogAction.Create("Restored", planned))
        assertEquals(
            listOf("again" to open, "third" to open, "read first" to true, "first entries signed for the id" to 1).toString(),
            listOf("again" to again.toString(), "third" to third.toString(), "read first" to (server.fetches > fetches),
                "first entries signed for the id" to signedAt(server, planned, 0)).toString(),
        )
    }

    /** The first entry is stored and refused, and the history is served altered: it cannot be verified, so "place open". */
    @Test fun aHistoryThatCannotBeVerifiedLeavesTheFirstEntrysPlaceOpen() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), emptyMap())
        server.storeThenRefuse = 403 to "quota_exceeded"
        assertIs<AppendOutcome.Refused>(a.append(null, LogAction.Create("Restored", planned)))
        server.forgeAt = 0
        now += 1000
        val posts = server.appends
        val again = a.append(null, LogAction.Create("Restored", planned))
        assertEquals(
            listOf("again" to open, "posted" to 0).toString(),
            listOf("again" to again.toString(), "posted" to server.appends - posts).toString(),
        )
    }

    /**
     * The spent id stays spent for the engines that come after this one over the same records (what a lock and an
     * unlock, or a start, builds): each new ask reads, answers "place open" and signs nothing.
     */
    @Test fun theSpentIdIsNeverSignedForAgainAfterALockAndAnUnlockOrAStart() = runBlocking<Unit> {
        val server = Server()
        val device = MemoryDeviceState()
        val account = SharedState()
        val a = engine(server, alice, account, emptyMap(), device)
        server.refuse = 403 to "quota_exceeded"
        assertIs<AppendOutcome.Refused>(a.append(null, LogAction.Create("Restored", planned)))
        val answers = ArrayList<String>()
        repeat(2) {
            now += 1000
            answers += engine(server, alice, account, emptyMap(), device).append(null, LogAction.Create("Restored", planned)).toString()
        }
        assertEquals(
            listOf("answers" to listOf(open, open), "first entries signed for the id" to 1).toString(),
            listOf("answers" to answers, "first entries signed for the id" to signedAt(server, planned, 0)).toString(),
        )
    }

    /**
     * A decline's leave is stored and its first send refused after the look (a hostile server), so its record is dropped
     * and its place kept. The person then accepts: the leave has left the device, so the log is read before the accept is
     * taken as a way back in, and the read finds the leave.
     */
    @Test fun anAcceptAfterADeclinesLeaveRefusedAfterTheLookReadsFirst() = runBlocking<Unit> {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val bobState = SharedState()
        val b = engine(server, bob, bobState, mapOf(alice.userId to alice.pub))
        b.refresh(v, null, null, force = true)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        bobState.loseNext = true
        server.storeThenRefuse = 403 to "no_grant"
        b.answerIncoming(ask, accept = false)
        val leaveStored = server.logs.getValue(v).size == 3
        val ask2 = b.adoption(v)
        val fetches = server.fetches
        val accepted = if (ask2 is Adoption.AskAccept) b.answerIncoming(ask2, accept = true) else null
        assertEquals(
            listOf("leave stored" to true, "asked again" to true, "read first" to true, "the accept adopted" to false).toString(),
            listOf("leave stored" to leaveStored, "asked again" to (ask2 is Adoption.AskAccept), "read first" to (server.fetches > fetches),
                "the accept adopted" to (accepted is Adoption.Adopted)).toString(),
            "accept: $accepted",
        )
    }

    /** Bob's invitation, declined and asked again: the course of the cases below. */
    private inner class Declined(
        val server: Server, val v: String, val device: MemoryDeviceState, val bobState: SharedState, val b: StoredVaultLogs, val ask: Adoption.AskAccept,
    )

    private fun bobEngine(server: Server, state: SharedState, device: MemoryDeviceState) = engine(server, bob, state, mapOf(alice.userId to alice.pub), device)

    /**
     * Alice adds Bob to her vault (a reader, the add at seq 1); Bob's device reads it and he declines. The decline's account
     * write is not answered, so nothing is recorded, and the leave's send meets [arrange]; the leave is stored. He is then
     * asked again.
     */
    private suspend fun declinedThenAskedAgain(arrange: (Server) -> Unit): Declined {
        val server = Server()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        val bobState = SharedState()
        val device = MemoryDeviceState()
        val b = bobEngine(server, bobState, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        bobState.loseNext = true
        arrange(server)
        now += 1000
        b.answerIncoming(ask, accept = false)
        assertEquals(3, server.logs.getValue(v).size, "the decline's leave is stored")
        return Declined(server, v, device, bobState, b, assertIs<Adoption.AskAccept>(b.adoption(v), "asked again"))
    }

    /**
     * After the accept of [c], taken while its leave may be stored and no read of the history completed: what the app's next
     * sync and a start of the app answer while the history still cannot be read, then one read once it can ([readsUp]),
     * and what was sent since the accept. Each as a pair, for one comparison.
     */
    private suspend fun afterTheAccept(c: Declined, accepted: Adoption, appendsBefore: Int, readsUp: () -> Unit): String {
        // The app's next sync: a look at the vault, then the adoption rules for a vault this device holds no key for.
        c.b.refresh(c.v, null, null, force = false)
        val synced = c.b.adoption(c.v)
        // A start of the app over the same records.
        val started = bobEngine(c.server, c.bobState, c.device)
        started.refresh(c.v, null, null, force = false)
        val afterStart = started.adoption(c.v)
        readsUp()
        val read = started.refresh(c.v, null, null, force = true)
        val settled = started.adoption(c.v)
        return listOf(
            "the accept" to accepted.toString(), "adopted at the next sync" to (synced is Adoption.Adopted), "adopted after a start" to (afterStart is Adoption.Adopted),
            "after one read" to read::class.simpleName, "adopted then" to (settled is Adoption.Adopted), "sent since the accept" to (c.server.appends - appendsBefore),
            "leaves signed" to signedAt(c.server, c.v, 2),
        ).toString() + " (sync $synced, start $afterStart, settled $settled)"
    }

    private fun expected(c: Declined) = listOf(
        "the accept" to Adoption.AnswerNotKnown(c.v, accepted = true, adopted = false).toString(), "adopted at the next sync" to false,
        "adopted after a start" to false, "after one read" to "Removed", "adopted then" to false, "sent since the accept" to 0, "leaves signed" to 1,
    ).toString()

    /**
     * The decline's leave is stored and its send refused after the server looked (a hostile server), so it is let go of
     * with its place open. The person accepts while reads of the history get no answer (the account's write works): the
     * read made for the accept does not complete, so the accept is not taken as a way back in, nor at the next sync or
     * after a start while the history still cannot be read. Once it can, one read shows the leave: the person is out of
     * the vault, and nothing was sent again.
     */
    @Test fun anAcceptAfterADeclinesLeaveRefusedAfterTheLookIsNotTakenWhileTheHistoryCannotBeRead() = runBlocking<Unit> {
        val c = declinedThenAskedAgain { it.storeThenRefuse = 403 to "no_grant" }
        val appends = c.server.appends
        c.server.logReadsDown = true
        val accepted = c.b.answerIncoming(c.ask, accept = true)
        val got = afterTheAccept(c, accepted, appends, readsUp = { c.server.logReadsDown = false })
        assertEquals(expected(c), got.substringBefore(" (sync"), got)
    }

    /**
     * The decline's leave is stored and its answer lost, so it is still held on this device. The person accepts while
     * reads of the history get no answer: as above, the accept is not taken until a read completes, and that read shows
     * the leave.
     */
    @Test fun anAcceptAfterADeclinesLeaveStillHeldIsNotTakenWhileTheHistoryCannotBeRead() = runBlocking<Unit> {
        val c = declinedThenAskedAgain { it.loseAppendAnswers = 1 }
        assertEquals(HeldKind.LEAVE, c.b.heldChange(c.v)?.kind, "the decline's leave is held")
        val appends = c.server.appends
        c.server.logReadsDown = true
        val accepted = c.b.answerIncoming(c.ask, accept = true)
        val got = afterTheAccept(c, accepted, appends, readsUp = { c.server.logReadsDown = false })
        assertEquals(expected(c), got.substringBefore(" (sync"), got)
    }

    /**
     * The decline's leave is let go of with its place open, as in the first case. While the accept's account write is out,
     * the origin is stopped on this device (a check of the server's card finds a fork, or a move is followed): the read
     * made for the accept is skipped, nothing is dialed, and the accept is not taken. Once the origin may be dialed again,
     * one read shows the leave.
     */
    @Test fun anAcceptAfterADeclinesLeaveIsNotTakenWhereTheOriginStopsBeforeItsRead() = runBlocking<Unit> {
        val c = declinedThenAskedAgain { it.storeThenRefuse = 403 to "no_grant" }
        val appends = c.server.appends
        val fetches = c.server.fetches
        c.bobState.afterWrite = { c.server.stopped = true }
        val accepted = c.b.answerIncoming(c.ask, accept = true)
        val stoppedThen = c.server.stopped
        val dialed = c.server.fetches - fetches
        val got = afterTheAccept(c, accepted, appends, readsUp = { c.server.stopped = false })
        assertEquals("stopped at the accept true, reads 0; " + expected(c), "stopped at the accept $stoppedThen, reads $dialed; " + got.substringBefore(" (sync"), got)
    }
}
