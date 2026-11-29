package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A read whose merge gains a vault's `parted` mark over the served copy (a server that serves an older copy) writes the
 * merged document back once, by the road an update takes, so that the account's other devices get the mark without
 * waiting for this device's next change. A failed write-back changes nothing the read returns; a read that gains no
 * mark, an update's own read, and a read that is stopped, withheld or cannot open the served copy write nothing.
 */
class StoredAccountStatePartedWriteBackTest {
    private val u = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"
    private val v = "1c7f4d3e-5e6b-4c8d-9e0f-1a2b3c4d5e6f"
    private val w = "2d8a5e4f-6f7c-4d9e-8f10-2b3c4d5e6f70"
    private val ga = "a".repeat(64)
    private val hc = "c".repeat(64)
    private val crypto = createCryptoProvider()
    private val uvk = crypto.randomBytes(32)

    private fun rec(seq: Long, parted: Long? = null, vaultId: String = v) = VaultRecord(vaultId, ga, seq, hc, parted = parted)

    private fun device(server: Server) = StoredAccountState(u, uvk, server, crypto, MemoryDeviceState())

    private fun mark(d: AccountDocument, parted: Long) = d.copy(vaults = d.vaults + (v to d.vaults.getValue(v).copy(parted = parted)))

    /**
     * A device that wrote the vault's record with [first] as its mark, then set the mark to [then]; the server then
     * serves the first copy again (a rollback). The device's copy holds the newer mark; the served one does not.
     */
    private suspend fun rolledBack(first: Long?, then: Long): Pair<Server, StoredAccountState> {
        val server = Server()
        val a = device(server)
        assertIs<AccountStateWrite.Written>(a.update { it.copy(vaults = mapOf(v to rec(4, first))) })
        val older = server.sealed
        assertIs<AccountStateWrite.Written>(a.update { mark(it, then) })
        server.sealed = older
        server.puts = 0
        server.gets = 0
        return server to a
    }

    /** The mark a fresh device of the account reads from [server]. */
    private suspend fun markOnServer(server: Server): Long? {
        val puts = server.puts
        val r = assertIs<AccountStateRead.Ok>(device(server).read())
        assertEquals(puts, server.puts, "a device that only learns the mark from the served copy writes nothing")
        return r.document.vaults.getValue(v).parted
    }

    @Test fun aMarkTheServedCopyLacksIsWrittenBackByOneReadAndAnotherDeviceGetsIt() = runBlocking<Unit> {
        val (server, a) = rolledBack(null, 4)
        val r = assertIs<AccountStateRead.Ok>(a.read())
        assertEquals(4L, r.document.vaults.getValue(v).parted)
        assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, 2)), r.anomalies, "the rolled-back copy is reported as before")
        assertEquals(1, server.puts, "one write for the read")
        assertEquals(4L, markOnServer(server), "the server holds the mark and another device reads it")
        assertEquals(r.document, a.local(), "the read answers the document this device now holds")
    }

    @Test fun aLargerServedMarkIsReplacedByTheSmallerOne() = runBlocking<Unit> {
        val (server, a) = rolledBack(6, 2)
        assertEquals(2L, assertIs<AccountStateRead.Ok>(a.read()).document.vaults.getValue(v).parted)
        assertEquals(1, server.puts)
        assertEquals(2L, markOnServer(server))
    }

    @Test fun noMarkGainedMeansNoWrite() = runBlocking<Unit> {
        // Both copies carry the same mark.
        val server = Server()
        val a = device(server)
        assertIs<AccountStateWrite.Written>(a.update { it.copy(vaults = mapOf(v to rec(4, 3))) })
        server.puts = 0
        assertIs<AccountStateRead.Ok>(a.read())
        assertEquals(0, server.puts, "the same mark on both sides")
        // A mark only the served copy carries: this device learns it and writes nothing.
        val b = device(server)
        assertEquals(3L, assertIs<AccountStateRead.Ok>(b.read()).document.vaults.getValue(v).parted)
        assertEquals(0, server.puts, "a mark learnt from the served copy")
        // A device whose own copy is older and lacks the mark.
        val plainServer = Server()
        val c = device(plainServer)
        assertIs<AccountStateWrite.Written>(c.update { it.copy(vaults = mapOf(v to rec(4))) })
        val d = device(plainServer)
        assertIs<AccountStateWrite.Written>(d.update { mark(it, 1) })
        plainServer.puts = 0
        assertEquals(1L, assertIs<AccountStateRead.Ok>(c.read()).document.vaults.getValue(v).parted)
        assertEquals(0, plainServer.puts, "a mark the device's older copy lacks")
        // A document without marks: one GET and nothing else, as before.
        val bare = Server()
        val e = device(bare)
        assertIs<AccountStateWrite.Written>(e.update { it.copy(vaults = mapOf(v to rec(4))) })
        bare.puts = 0
        bare.gets = 0
        assertIs<AccountStateRead.Ok>(e.read())
        assertEquals(1, bare.gets)
        assertEquals(0, bare.puts)
    }

    @Test fun aFailedWriteBackChangesNothingTheReadReturnsAndTheNextReadTriesOnce() = runBlocking<Unit> {
        for (failure in listOf(Failure.NO_ANSWER, Failure.CONFLICT, Failure.SERVER_ERROR)) {
            val (server, a) = rolledBack(null, 4)
            val before = a.local()
            server.failure = failure
            val r = assertIs<AccountStateRead.Ok>(a.read(), "$failure")
            assertEquals(before, r.document, "$failure: the merged document, as without the write-back")
            assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, 2)), r.anomalies, "$failure: the same anomalies")
            assertEquals(before, a.local(), "$failure: this device's copy keeps the mark")
            assertEquals(1, server.puts, "$failure: one write tried, not retried inside the read")
            assertIs<AccountStateRead.Ok>(a.read(), "$failure")
            assertEquals(2, server.puts, "$failure: the next read tries once more")
            server.failure = null
            assertNull(markOnServer(server), "$failure: nothing reached the server")
        }
    }

    @Test fun aServerThatTakesTheWriteAndServesTheOlderCopyAgainMakesOneWritePerRead() = runBlocking<Unit> {
        val (server, a) = rolledBack(null, 4)
        server.pinned = server.sealed
        for (n in 1..3) {
            assertEquals(4L, assertIs<AccountStateRead.Ok>(a.read()).document.vaults.getValue(v).parted)
            assertEquals(n, server.puts, "one write for read $n")
            assertEquals(4L, a.local().vaults.getValue(v).parted)
        }
    }

    @Test fun anUpdateWhoseReadMeetsTheOlderCopyWritesOnceWithTheMark() = runBlocking<Unit> {
        val (server, a) = rolledBack(null, 4)
        val written = assertIs<AccountStateWrite.Written>(a.update { it.copy(vaults = it.vaults + (w to rec(1, vaultId = w))) })
        assertEquals(4L, written.document.vaults.getValue(v).parted)
        assertEquals(1, server.puts, "the update's own put carries the merged document")
        val other = assertIs<AccountStateRead.Ok>(device(server).read()).document
        assertEquals(4L, other.vaults.getValue(v).parted)
        assertTrue(w in other.vaults)
    }

    @Test fun aStoppedWithheldOrUnopenableReadWritesNothing() = runBlocking<Unit> {
        run {
            val (server, a) = rolledBack(null, 4)
            server.stopped = true
            assertIs<AccountStateRead.Stopped>(a.read())
            assertEquals(0, server.puts, "stopped")
        }
        run {
            val (server, a) = rolledBack(null, 4)
            server.stopAfterGet = true
            assertIs<AccountStateRead.Ok>(a.read())
            assertEquals(0, server.puts, "stopped once the served copy was read")
        }
        run {
            val (server, a) = rolledBack(null, 4)
            server.sealed = null
            assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Withheld), assertIs<AccountStateRead.Ok>(a.read()).anomalies)
            assertEquals(0, server.puts, "withheld")
        }
        run {
            val (server, a) = rolledBack(null, 4)
            // A copy sealed under another key.
            val alien = Server()
            assertIs<AccountStateWrite.Written>(StoredAccountState(u, crypto.randomBytes(32), alien, crypto, MemoryDeviceState()).update { it.copy(vaults = mapOf(v to rec(4))) })
            server.sealed = alien.sealed
            assertEquals(AccountStateRead.Unopenable, a.read())
            assertEquals(0, server.puts, "cannot be opened")
        }
    }

    private enum class Failure { NO_ANSWER, CONFLICT, SERVER_ERROR }

    /** A stand-in account-state server that counts its calls; [pinned], when set, is served whatever was written. */
    private class Server : WireClient {
        override val origin = "https://h.example"
        var sealed: String? = null
        var pinned: String? = null
        var cas = 0L
        var gets = 0
        var puts = 0
        var failure: Failure? = null
        override var stopped = false
        var stopAfterGet = false
        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val enc = { WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(pinned ?: sealed, cas)) }
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    gets++
                    if (stopAfterGet) stopped = true
                    WireResult.Ok(decode(enc()), 200)
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    puts++
                    when (failure) {
                        Failure.NO_ANSWER -> return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        // Another device wrote in between: the counter moved past the one this put was based on.
                        Failure.CONFLICT -> cas++
                        Failure.SERVER_ERROR -> return WireResult.Refused(500, WireError("internal", "m"))
                        null -> {}
                    }
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    if (put.baseSeq != cas) { cas++; return WireResult.Refused(409, WireError("stale_state", "m")) }
                    sealed = put.sealedState; cas++
                    WireResult.Ok(decode(enc()), 200)
                }
                else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
        }
    }
}
