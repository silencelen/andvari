package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * An accept that this device has taken stays taken across a lock or a restart, and an accept that waits for a read of the
 * vault's history keeps waiting: what decides is this device's own record of the add it adopted the vault's key for, never
 * a wrapped key in the server's grant row (a server put back from a backup has lost it, and a server can put an old one of
 * the account's own there).
 */
class AcceptTakenHereStaysTakenTest : SentPlaceBed() {

    /** The device's record of the adds it adopted a vault's key for, as stored ([StoredVaultLogs.ADOPTED_PART]). */
    private fun adoptedRecord(device: DeviceState): String? = device.get("ovh.log|${bob.userId}|adopted")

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
    private fun restarted(server: Server, state: SharedState, device: MemoryDeviceState): StoredVaultLogs {
        val copy = MemoryDeviceState()
        for (key in device.keys()) copy.set(key, device.get(key))
        val account = SharedState()
        account.doc = state.doc
        return engine(server, bob, account, mapOf(alice.userId to alice.pub), copy)
    }

    /** Alice's vault with Bob added (a reader, the add at seq 1). */
    private suspend fun shared(server: Server): Pair<StoredVaultLogs, String> {
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        return a to v
    }

    /**
     * Bob's first device accepts and adopts (its wrap goes into the row, and is kept); the server then holds no wrap. His
     * second device accepts while reads fail: it waits. After a lock (or a restart) the server puts the first device's wrap
     * into the row: the accept still waits, and nothing opens, until a read of the history completes.
     */
    private fun aWrapPutIntoTheRow(again: (Server, SharedState, MemoryDeviceState) -> StoredVaultLogs) = runBlocking<Unit> {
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
        val down = sync(server, b, v)
        server.logReadsDown = false
        val up = sync(server, b, v)
        assertEquals(
            listOf("a wrap kept" to true, "the accept" to notKnown(v), "the row's wrap back, reads failing" to notKnown(v), "once a read completes" to true).toString(),
            listOf("a wrap kept" to wrap.isNotEmpty(), "the accept" to accepted.toString(), "the row's wrap back, reads failing" to down.toString(),
                "once a read completes" to (up is Adoption.Adopted)).toString(),
            "then: $up",
        )
    }

    @Test fun aWrapPutIntoTheRowDoesNotEndTheWaitAfterALock() = aWrapPutIntoTheRow(::unlocked)

    @Test fun aWrapPutIntoTheRowDoesNotEndTheWaitAfterARestart() = aWrapPutIntoTheRow(::restarted)

    /**
     * Bob accepts on this device and the key is adopted; the server then loses his wrap, and its history cannot be read.
     * After a restart the accept does not wait: the vault opens with no read.
     */
    @Test fun anAdoptionHereOpensAfterARestartWithTheWrapOutOfTheRow() = runBlocking<Unit> {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertEquals(Adoption.Adopted(v, KeySource.GRANT), b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true))
        server.grants[v to bob.userId] = server.grants.getValue(v to bob.userId).copy(wrappedVk = "")
        server.logReadsDown = true
        val again = restarted(server, state, device)
        assertEquals(Adoption.Adopted(v, KeySource.GRANT), sync(server, again, v), "opened with no read")
    }

    /**
     * Bob adopts the add at seq 1, leaves, and Alice adds him again (seq 3). His accept of the new add, given while reads
     * fail, waits; the server puts his old wrap into the new row; after a restart the accept still waits: the record of the
     * earlier add does not let it through. The leave, once read, keeps the record of the earlier add (a replay of the leave
     * tells the same leave); the read of the new add takes it out.
     */
    @Test fun aLeaveAndANewAddWaitForTheNewAddsRead() = runBlocking<Unit> {
        val server = Server()
        val (a, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true))
        val oldWrap = server.grants.getValue(v to bob.userId).wrappedVk
        val recordAfterAdoption = adoptedRecord(device)
        now += 1000
        assertIs<AppendOutcome.Appended>(b.append(v, LogAction.Leave))
        assertIs<VaultLogStatus.Removed>(b.refresh(v, null, null, force = true))
        val recordAfterLeave = adoptedRecord(device)
        now += 1000
        assertIs<VaultLogStatus.Verified>(a.refresh(v, null, null, force = true))
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(bob.userId, "reader")))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val recordAfterNewAdd = adoptedRecord(device)
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        server.logReadsDown = true
        val accepted = b.answerIncoming(ask, accept = true)
        server.grants[v to bob.userId] = server.grants.getValue(v to bob.userId).copy(wrappedVk = oldWrap)
        val again = restarted(server, state, device)
        val down = sync(server, again, v)
        assertEquals(
            listOf("recorded at the adoption" to true, "after the leave" to """{"$v":1}""", "once the new add is read" to null, "the new add" to 3L,
                "the accept" to notKnown(v), "after a restart, the old wrap in the row" to notKnown(v)).toString(),
            listOf("recorded at the adoption" to (recordAfterAdoption != null), "after the leave" to recordAfterLeave,
                "once the new add is read" to recordAfterNewAdd, "the new add" to ask.addSeq,
                "the accept" to accepted.toString(), "after a restart, the old wrap in the row" to down.toString()).toString(),
        )
    }

    /**
     * Bob's second device, which never adopted the vault, with the account's accept recorded and his wrap in the row: one
     * complete read, then the vault opens; nothing is sent; at the next start no read.
     */
    @Test fun aSecondDeviceReadsOnceThenOpens() = runBlocking<Unit> {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val one = unlocked(server, state, MemoryDeviceState())
        val device = MemoryDeviceState()
        val two = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(one.refresh(v, null, null, force = true))
        assertIs<VaultLogStatus.Verified>(two.refresh(v, null, null, force = true))
        assertIs<Adoption.Adopted>(one.answerIncoming(assertIs<Adoption.AskAccept>(one.adoption(v)), accept = true))
        val appends = server.appends
        val wraps = server.selfWraps
        val b = unlocked(server, state, device)
        val fetches = server.fetches
        val first = sync(server, b, v)
        val firstReads = server.fetches - fetches
        val next = restarted(server, state, device)
        val before = server.fetches
        val then = sync(server, next, v)
        assertEquals(
            listOf("first sync reads" to 1, "then" to true, "sent" to 0, "self-wraps" to 0, "next start reads" to 0, "next start" to true).toString(),
            listOf("first sync reads" to firstReads, "then" to (first is Adoption.Adopted), "sent" to (server.appends - appends),
                "self-wraps" to (server.selfWraps - wraps), "next start reads" to (server.fetches - before), "next start" to (then is Adoption.Adopted)).toString(),
            "first: $first, then: $then",
        )
    }

    /**
     * A record that names the very add Bob is asked about (as a device could hold where its decline is asked again): his
     * decline takes it, and an accept of that add after a restart waits for its read.
     */
    @Test fun aDeclineTakesTheRecord() = runBlocking<Unit> {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val ask = assertIs<Adoption.AskAccept>(b.adoption(v))
        device.set("ovh.log|${bob.userId}|adopted", "{\"$v\":${ask.addSeq}}")
        b.answerIncoming(ask, accept = false)
        assertNull(adoptedRecord(device), "the decline took the record")
    }

    /** The record written before this build (none) or one that cannot be read: a start, a sync and an accept do not throw. */
    private fun anOldForm(record: String?) = runBlocking<Unit> {
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        device.set("ovh.log|${bob.userId}|adopted", record)
        val again = restarted(server, state, device)
        val ask = assertIs<Adoption.AskAccept>(sync(server, again, v))
        assertIs<Adoption.Adopted>(again.answerIncoming(ask, accept = true))
    }

    @Test fun aStoredStateWithoutTheRecordDoesNotThrow() = anOldForm(null)

    @Test fun aRecordThatCannotBeReadDoesNotThrowAndOpensNothing() = runBlocking<Unit> {
        anOldForm("not a record")
        // Unreadable, it names no add: a waiting accept keeps waiting.
        val server = Server()
        val (_, v) = shared(server)
        val state = SharedState()
        val device = MemoryDeviceState()
        val b = unlocked(server, state, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        server.logReadsDown = true
        assertEquals(notKnown(v), b.answerIncoming(assertIs<Adoption.AskAccept>(b.adoption(v)), accept = true).toString())
        device.set("ovh.log|${bob.userId}|adopted", "{\"$v\":")
        assertEquals(notKnown(v), sync(server, restarted(server, state, device), v).toString())
    }
}
