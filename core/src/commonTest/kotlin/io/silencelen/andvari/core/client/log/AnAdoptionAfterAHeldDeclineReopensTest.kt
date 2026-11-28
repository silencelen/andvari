package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A vault this device adopted for an add reopens at an unlock with no connection, also while the leave of an earlier
 * decline of that add is still held: this device's own record of the add it adopted ends the accept's wait for a read.
 * Where the decline came after the adoption, the decline takes that record, and the wait holds.
 */
class AnAdoptionAfterAHeldDeclineReopensTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 20_000L
    }

    /** A case that runs at most [BOUND_MS]. */
    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val adoptedKey get() = "ovh.log|${bob.userId}|adopted"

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

    private fun notKnown(v: String) = Adoption.AnswerNotKnown(v, accepted = true, adopted = false).toString()

    private fun unlocked(server: Server, state: SharedState, device: MemoryDeviceState) = engine(server, bob, state, mapOf(alice.userId to alice.pub), device)

    /** A new engine over a copy of the records as they were stored, the earlier engine never used again. */
    private fun restarted(server: Server, state: SharedState, device: MemoryDeviceState): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in device.keys()) copy.set(key, device.get(key))
        val account = SharedState()
        account.doc = state.doc
        return engine(server, bob, account, mapOf(alice.userId to alice.pub), copy)
    }

    /** Alice's vault with Bob added (a reader, the add at seq 1), read by [b]. */
    private suspend fun invited(server: Server, b: StoredVaultLogs): String {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return v
    }

    /**
     * Bob declines; neither the answer's write nor the leave gets an answer, so the leave is held. He accepts on the same
     * device, and the sync adopts the vault. Then a lock and a restart with no connection: each unlock reopens the vault,
     * the offline sync answers it adopted, and no read is asked of the server.
     */
    @Test fun anAcceptAfterAHeldDeclineAdoptedReopensWithNoConnection() = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        val v = invited(server, b)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        state.loseNext = true
        server.dropAppends = 1
        now += 1000
        b.answerIncoming(ask, accept = false)
        val heldAfterDecline = b.heldChange(v) != null
        now += 1000
        b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true)
        val synced = sync(server, b, v)
        val heldAfter = b.heldChange(v) != null
        server.down = true
        val fetches = server.fetches
        val lock = unlocked(server, state, device)
        val lockReopen = lock.reopenAdopted(v)
        val again = restarted(server, state, device)
        val restartReopen = again.reopenAdopted(v)
        val offline = sync(server, again, v)
        val out = listOf("held after the decline" to heldAfterDecline, "synced" to (synced is Adoption.Adopted), "the leave still held" to heldAfter,
            "lock reopens" to (lockReopen is Adoption.Adopted), "lock writes" to lock.writeAllowed(v),
            "restart reopens" to (restartReopen is Adoption.Adopted), "restart writes" to again.writeAllowed(v),
            "offline sync" to (offline is Adoption.Adopted), "reads" to (server.fetches - fetches))
        println("AHD|reopens synced=$synced lock=$lockReopen restart=$restartReopen offline=$offline $out")
        assertEquals(
            listOf("held after the decline" to true, "synced" to true, "the leave still held" to true, "lock reopens" to true, "lock writes" to true,
                "restart reopens" to true, "restart writes" to true, "offline sync" to true, "reads" to 0).toString(),
            out.toString(),
        )
    }

    /**
     * The twin: this device's record names the add (adopted in an earlier run); then Bob declines that add here and the
     * leave is held, which takes the record; an accept of that add is given later on another device of the account. At an
     * unlock after a lock, and after a restart, with no connection, nothing opens and the sync answers that the accept
     * waits for a read.
     */
    @Test fun adoptedThenADeclineWhoseLeaveIsHeldOpensNothingWithNoConnection() = bounded {
        val server = Server()
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        val v = invited(server, b)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        device.set(adoptedKey, "{\"$v\":${ask.addSeq}}")
        state.loseNext = true
        server.dropAppends = 1
        now += 1000
        b.answerIncoming(ask, accept = false)
        val held = b.heldChange(v) != null
        val record = device.get(adoptedKey)
        now += 1000
        state.doc = state.doc.copy(accepted = state.doc.accepted + (v to AcceptedRecord(v, ask.owner, ask.addSeq, now, AcceptedRecord.ACCEPT)))
        server.down = true
        val lock = unlocked(server, state, device)
        val lockReopen = lock.reopenAdopted(v)
        val again = restarted(server, state, device)
        val restartReopen = again.reopenAdopted(v)
        val offline = sync(server, again, v)
        val out = listOf("held" to held, "the record" to record, "lock reopens" to (lockReopen is Adoption.Adopted), "lock writes" to lock.writeAllowed(v),
            "restart reopens" to (restartReopen is Adoption.Adopted), "restart writes" to again.writeAllowed(v), "offline sync" to offline.toString())
        println("AHD|twin lock=$lockReopen restart=$restartReopen $out")
        assertEquals(
            listOf("held" to true, "the record" to null, "lock reopens" to false, "lock writes" to false, "restart reopens" to false, "restart writes" to false,
                "offline sync" to notKnown(v)).toString(),
            out.toString(),
        )
    }
}
