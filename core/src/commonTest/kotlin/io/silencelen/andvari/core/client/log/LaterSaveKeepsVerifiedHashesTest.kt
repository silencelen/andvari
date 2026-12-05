package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * What a read saves never drops a hash this device verified: a stored hash at a position the read does not hold is kept
 * with the save, where the two share one genesis. The rules beside it stand: other hashes at a position both hold freeze
 * the vault there and save nothing, a stored head above the read's saves nothing, a stored hash record that cannot be read
 * is not written over, and the forgetting of an account still removes its hashes.
 */
class LaterSaveKeepsVerifiedHashesTest : SentPlaceBed() {

    private class Bed(val server: Server, val owner: StoredVaultLogs, val v: String, val device: MemoryDeviceState, val b: StoredVaultLogs)

    /** Alice's vault with Bob added (a reader, seq 1), read by Bob's engine [Bed.b] over [Bed.device]. */
    private suspend fun bed(): Bed {
        val server = Server()
        val owner = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub))
        val v = assertIs<AppendOutcome.Appended>(owner.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        assertIs<AppendOutcome.Appended>(owner.append(v, LogAction.Add(bob.userId, "reader")))
        val device = MemoryDeviceState()
        val b = bobOver(server, device)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        return Bed(server, owner, v, device, b)
    }

    private fun bobOver(server: Server, device: MemoryDeviceState) = engine(server, bob, SharedState(), mapOf(alice.userId to alice.pub), device)

    private suspend fun next(t: Bed, role: String) {
        now += 1000
        assertIs<AppendOutcome.Appended>(t.owner.append(t.v, LogAction.Role(bob.userId, role)))
    }

    private fun key(t: Bed, part: String) = StoredVaultLogs.recordKey(bob.userId, t.v, part)

    private fun hashAt(t: Bed, i: Int): String = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(t.server.logs.getValue(t.v)[i])))

    private fun every(t: Bed): Map<Long, String> = t.server.logs.getValue(t.v).indices.associate { it.toLong() to hashAt(t, it) }

    private fun stored(t: Bed): Map<Long, String> = t.device.get(key(t, "hashes"))
        ?.let { WireJson.json.decodeFromString(MapSerializer(Long.serializer(), String.serializer()), it) } ?: emptyMap()

    private fun store(t: Bed, hashes: Map<Long, String>) =
        t.device.set(key(t, "hashes"), WireJson.json.encodeToString(MapSerializer(Long.serializer(), String.serializer()), hashes))

    private fun describe(st: VaultLogStatus): String = when (st) {
        is VaultLogStatus.Verified -> "Verified:${st.state.headSeq}"
        is VaultLogStatus.Frozen -> "Frozen:${st.seq}"
        else -> st::class.simpleName.toString()
    }

    /**
     * Read A starts from a record that holds only the hash at seq 1; while its fetch is on its way, the record holds seq 0
     * and 1 again and read B saves seq 2 with every hash. A ends with the same head and fewer hashes: nothing is dropped.
     */
    @Test fun aLaterReadWithTheSameHeadAndFewerHashesRemovesNoStoredHash() = runBlocking<Unit> {
        val t = bed()
        next(t, "writer")
        val full = every(t)
        store(t, mapOf(1L to full.getValue(1L)))
        t.server.onFetch = {
            store(t, mapOf(0L to full.getValue(0L), 1L to full.getValue(1L)))
            assertEquals("Verified:2", describe(bobOver(t.server, t.device).refresh(t.v, null, null, force = true)))
        }
        val a = describe(t.b.refresh(t.v, null, null, force = true))
        val out = listOf("read" to a, "every hash" to (stored(t) == full), "positions" to stored(t).keys.sorted())
        println("LSK|fewer $out")
        assertEquals(listOf("read" to "Verified:2", "every hash" to true, "positions" to listOf(0L, 1L, 2L)).toString(), out.toString())
    }

    /** A stored hash other than the read's at seq 1 and 2: the vault freezes at seq 1 and nothing of the read is saved. */
    @Test fun otherHashesAtPositionsBothHoldFreezeAtTheLowestAndSaveNothing() = runBlocking<Unit> {
        val t = bed()
        next(t, "writer")
        val other = mapOf(0L to hashAt(t, 0), 1L to "ab".repeat(32), 2L to "cd".repeat(32))
        var state: String? = null
        t.server.onFetch = {
            store(t, other)
            state = t.device.get(key(t, StoredVaultLogs.STATE_PART))
        }
        val read = describe(t.b.refresh(t.v, null, null, force = true))
        val out = listOf("read" to read, "hashes as they were" to (stored(t) == other), "state as it was" to (t.device.get(key(t, StoredVaultLogs.STATE_PART)) == state))
        println("LSK|fork $out")
        assertEquals(listOf("read" to "Frozen:1", "hashes as they were" to true, "state as it was" to true).toString(), out.toString())
    }

    /** Read B saves seq 3 while read A is served only up to seq 2: A saves nothing, and its caller gets what B saved. */
    @Test fun aStoredHeadAboveTheReadsSavesNothing() = runBlocking<Unit> {
        val t = bed()
        next(t, "writer")
        var state: String? = null
        var hashes: Map<Long, String> = emptyMap()
        t.server.onFetch = {
            next(t, "reader")
            assertEquals("Verified:3", describe(bobOver(t.server, t.device).refresh(t.v, null, null, force = true)))
            state = t.device.get(key(t, StoredVaultLogs.STATE_PART))
            hashes = stored(t)
            val log = t.server.logs.getValue(t.v)
            log.removeAt(log.lastIndex)
        }
        val read = describe(t.b.refresh(t.v, null, null, force = true))
        val out = listOf("read" to read, "state as it was" to (t.device.get(key(t, StoredVaultLogs.STATE_PART)) == state), "hashes" to stored(t).keys.sorted(),
            "hashes as they were" to (stored(t) == hashes))
        println("LSK|above $out")
        assertEquals(listOf("read" to "Verified:3", "state as it was" to true, "hashes" to listOf(0L, 1L, 2L, 3L), "hashes as they were" to true).toString(), out.toString())
    }

    /** A hash record that turns unreadable while a read is on its way is not written over. */
    @Test fun aHashRecordThatCannotBeReadIsNotWrittenOver() = runBlocking<Unit> {
        val t = bed()
        next(t, "writer")
        t.server.onFetch = { t.device.set(key(t, "hashes"), "not a record") }
        val read = describe(t.b.refresh(t.v, null, null, force = true))
        assertEquals(listOf("read" to "Failed", "record as it was" to true).toString(),
            listOf("read" to read, "record as it was" to (t.device.get(key(t, "hashes")) == "not a record")).toString())
    }

    /** The one road that removes stored hashes, the forgetting of the account, still removes them all. */
    @Test fun forgettingTheAccountStillRemovesItsHashes() = runBlocking<Unit> {
        val t = bed()
        next(t, "writer")
        assertIs<VaultLogStatus.Verified>(t.b.refresh(t.v, null, null, force = true))
        val before = stored(t).size
        val all = StoredVaultLogs.forgetAccount(t.device, bob.userId)
        assertEquals(listOf("before" to 3, "forgotten" to true, "record" to null).toString(),
            listOf("before" to before, "forgotten" to all, "record" to t.device.get(key(t, "hashes"))).toString())
    }
}
