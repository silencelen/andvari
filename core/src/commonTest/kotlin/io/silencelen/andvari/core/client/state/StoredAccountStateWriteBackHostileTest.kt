package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.AccountWipedException
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.GuardedKey
import io.silencelen.andvari.core.client.onboard.KeyGuard
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A read that gains a parted mark over the served copy writes it back once; every other read and road as before. */
class StoredAccountStateWriteBackHostileTest {
    private val u = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"
    private val v = "1c7f4d3e-5e6b-4c8d-9e0f-1a2b3c4d5e6f"
    private val w = "2d8a5e4f-6f7c-4d9e-8f10-2b3c4d5e6f70"
    private val x = "4fac7061-8b9e-4f10-8b32-4d5e6f708192"
    private val friend = "3e9b6f50-7a8d-4e0f-9a21-3c4d5e6f7081"
    private val dev = "5abd8172-9caf-4a21-9c43-5e6f708192a3"
    private val ga = "a".repeat(64)
    private val hc = "c".repeat(64)
    private val crypto = createCryptoProvider()
    private val uvk = crypto.randomBytes(32)
    private val kHigh = "ovh.acct|$u|hw"
    private val kSealed = "ovh.acct|$u|sealed"

    private fun rec(id: String, seq: Long, parted: Long? = null) = VaultRecord(id, ga, seq, hc, parted = parted)
    private fun withMark(d: AccountDocument, parted: Long) = d.copy(vaults = d.vaults + (v to d.vaults.getValue(v).copy(parted = parted)))
    private fun addVault(d: AccountDocument, id: String, seq: Long) = d.copy(vaults = d.vaults + (id to rec(id, seq)))

    private class Dev(val store: StoredAccountState, val state: MemoryDeviceState, val guard: KeyGuard)

    private fun device(server: Server, state: MemoryDeviceState = MemoryDeviceState()): Dev {
        val guard = KeyGuard()
        return Dev(StoredAccountState(u, GuardedKey(uvk.copyOf(), guard), server, crypto, state), state, guard)
    }

    private fun hw(d: Dev): Long = d.state.get(kHigh)!!.toLong()

    /** The document a fresh device of the account reads from [server]; that read writes nothing. */
    private suspend fun onServer(server: Server): AccountDocument {
        val puts = server.puts
        val r = assertIs<AccountStateRead.Ok>(device(server).store.read())
        assertEquals(puts, server.puts, "a fresh device that learns a mark from the served copy writes nothing")
        return r.document
    }

    /** The device wrote v (mark [first]), then [extra] and the mark [then]; the server serves the first copy again. */
    private suspend fun rolledBack(server: Server = Server(), first: Long? = null, then: Long = 4, extra: (AccountDocument) -> AccountDocument = { it }): Dev {
        val a = device(server)
        assertIs<AccountStateWrite.Written>(a.store.update { it.copy(vaults = mapOf(v to rec(v, 4, first))) })
        val older = server.sealed
        assertIs<AccountStateWrite.Written>(a.store.update { withMark(extra(it), then) })
        server.sealed = older
        server.puts = 0
        server.gets = 0
        return a
    }

    @Test fun aReadWritesTheGainedMarkAndEverythingElseTheDeviceHeld() = runBlocking<Unit> {
        val server = Server()
        val contact = ContactRecord(friend, "A".repeat(43), "QWxpY2U", verifiedAt = 5, compared = true, madeOn = dev)
        val a = rolledBack(server) { d ->
            addVault(d, w, 7).copy(contacts = mapOf(friend to contact), accepted = mapOf(w to AcceptedRecord(w, u, 1, 9, AcceptedRecord.ACCEPT)))
        }
        val r = assertIs<AccountStateRead.Ok>(a.store.read())
        assertEquals(1, server.puts)
        assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, 2)), r.anomalies)
        assertEquals(3L, r.document.seq, "written past the high-water mark")
        assertEquals(3L, hw(a))
        val there = onServer(server)
        assertEquals(4L, there.vaults.getValue(v).parted)
        assertEquals(7L, there.vaults.getValue(w).seq, "the newer record of another vault")
        assertEquals(contact, there.contacts[friend], "the contact")
        assertEquals(AcceptedRecord.ACCEPT, there.accepted[w]?.decision, "the accepted record")
        assertEquals(there, a.store.local())
        // A served copy with a larger mark: the smaller reaches the server.
        val s2 = Server()
        val b = rolledBack(s2, first = 9, then = 3)
        assertEquals(3L, assertIs<AccountStateRead.Ok>(b.store.read()).document.vaults.getValue(v).parted)
        assertEquals(1, s2.puts)
        assertEquals(3L, onServer(s2).vaults.getValue(v).parted)
    }

    @Test fun noWriteWhereNoMarkIsGained() = runBlocking<Unit> {
        // The served copy carries a smaller mark than this device's: the device learns it and writes nothing.
        val server = Server()
        val a = device(server)
        assertIs<AccountStateWrite.Written>(a.store.update { it.copy(vaults = mapOf(v to rec(v, 4, 9))) })
        val b = device(server)
        assertIs<AccountStateWrite.Written>(b.store.update { withMark(it, 3) })
        server.puts = 0
        server.gets = 0
        assertEquals(3L, assertIs<AccountStateRead.Ok>(a.store.read()).document.vaults.getValue(v).parted)
        assertEquals(0, server.puts, "a smaller mark only the served copy carries")
        assertIs<AccountStateRead.Ok>(a.store.read())
        assertEquals(0, server.puts, "the same mark on both sides")
        assertEquals(2, server.gets)
        // A rolled-back document without marks: one GET, no PUT.
        val bare = Server()
        val e = device(bare)
        assertIs<AccountStateWrite.Written>(e.store.update { it.copy(vaults = mapOf(v to rec(v, 4))) })
        val older = bare.sealed
        assertIs<AccountStateWrite.Written>(e.store.update { addVault(it, w, 2) })
        bare.sealed = older
        bare.puts = 0
        bare.gets = 0
        assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, 2)), assertIs<AccountStateRead.Ok>(e.store.read()).anomalies)
        assertEquals(1, bare.gets)
        assertEquals(0, bare.puts)
    }

    @Test fun aFailedWriteBackLeavesTheReadAndTheNextUpdateAsWithoutIt() = runBlocking<Unit> {
        for (failure in listOf("no answer", "server error", "another device wrote")) {
            val server = Server()
            val a = rolledBack(server)
            val before = a.store.local()
            val served = onServer(server)
            val expected = AccountMerge.merge(before, served).document
            server.puts = 0
            when (failure) {
                "no answer" -> server.failure = Failure.NO_ANSWER
                "server error" -> server.failure = Failure.SERVER_ERROR
                else -> server.beforePut = {
                    assertIs<AccountStateWrite.Written>(device(server).store.update { addVault(it, w, 3) })
                }
            }
            val r = assertIs<AccountStateRead.Ok>(a.store.read(), failure)
            assertEquals(expected, r.document, "$failure: the answer")
            assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, 2)), r.anomalies, "$failure: the anomalies")
            assertEquals(expected, a.store.local(), "$failure: the device's copy keeps the mark")
            assertEquals(if (failure == "another device wrote") 2 else 1, server.puts, "$failure: one write-back tried")
            server.failure = null
            val hwBefore = hw(a)
            server.puts = 0
            val written = assertIs<AccountStateWrite.Written>(a.store.update { addVault(it, x, 2) }, "$failure: the next update")
            assertEquals(1, server.puts, "$failure: the next update writes once")
            assertTrue(written.document.seq > hwBefore, "$failure: past the high-water mark")
            val there = onServer(server)
            assertEquals(4L, there.vaults.getValue(v).parted, failure)
            assertTrue(x in there.vaults, failure)
            if (failure == "another device wrote") assertTrue(w in there.vaults, "the other device's write is kept")
        }
        // A document that cannot be written (its seq cannot be advanced): nothing is sent, the read answers as before.
        val server = Server()
        assertIs<AccountStateWrite.Written>(device(server).store.update { it.copy(vaults = mapOf(v to rec(v, 4))) })
        val state = MemoryDeviceState()
        val top = AccountDocument.EMPTY.copy(seq = StoredAccountState.MAX_SEQ, vaults = mapOf(v to rec(v, 4, 4)))
        state.set(kSealed, Envelope.sealB64(crypto, uvk, AccountDocumentCodec.encode(u, top).encodeToByteArray(), Ad.accountState(u)))
        state.set(kHigh, StoredAccountState.MAX_SEQ.toString())
        val d = device(server, state)
        server.puts = 0
        val r = assertIs<AccountStateRead.Ok>(d.store.read())
        assertEquals(top, r.document)
        assertEquals(listOf<MergeAnomaly>(MergeAnomaly.Rollback(1, StoredAccountState.MAX_SEQ)), r.anomalies)
        assertEquals(0, server.puts)
    }

    @Test fun aLockDuringTheWriteBackThrowsAsALockDuringTheReadsOwnWaitDoes() = runBlocking<Unit> {
        val server = Server()
        val a = rolledBack(server)
        server.beforePut = { a.guard.wipe() }
        assertIs<AccountWipedException>(runCatching { a.store.read() }.exceptionOrNull())
        assertEquals(1, server.puts)
        assertEquals(4L, onServer(server).vaults.getValue(v).parted, "the server took the write")
        // Opened again on the same device: the next update goes through.
        val again = device(server, a.state)
        server.puts = 0
        assertIs<AccountStateWrite.Written>(again.store.update { addVault(it, x, 2) })
        assertEquals(1, server.puts)
        val r = assertIs<AccountStateRead.Ok>(device(server).store.read())
        assertTrue(r.anomalies.isEmpty())
        assertEquals(4L, r.document.vaults.getValue(v).parted)
        // A read of a document without marks, locked while the GET waits: it throws too (no write-back is involved).
        val plain = Server()
        val b = device(plain)
        assertIs<AccountStateWrite.Written>(b.store.update { it.copy(vaults = mapOf(v to rec(v, 4))) })
        plain.beforeGetAnswer = { b.guard.wipe() }
        assertIs<AccountWipedException>(runCatching { b.store.read() }.exceptionOrNull())
        assertEquals(0, plain.puts - 1, "only the update's put")
    }

    @Test fun aHostileServerGetsOneWritePerReadAndNoSeqGoesBack() = runBlocking<Unit> {
        // Every write meets a conflict.
        val s1 = Server()
        val a = rolledBack(s1)
        s1.failure = Failure.CONFLICT
        for (n in 1..3) {
            assertEquals(4L, assertIs<AccountStateRead.Ok>(a.store.read()).document.vaults.getValue(v).parted)
            assertEquals(n, s1.puts, "conflict: one write for read $n")
        }
        assertEquals(4L, a.store.local().vaults.getValue(v).parted)
        // The write is taken and the older copy served again: one write per read, the high-water mark only rises.
        val s2 = Server()
        val b = rolledBack(s2)
        s2.pinned = s2.sealed
        for (n in 1..3) {
            assertEquals(4L, assertIs<AccountStateRead.Ok>(b.store.read()).document.vaults.getValue(v).parted)
            assertEquals(n, s2.puts, "pinned: one write for read $n")
            assertEquals(2L + n, hw(b))
        }
        // A deep rollback: the written seq goes past every seq this device has seen.
        val s3 = Server()
        val c = device(s3)
        assertIs<AccountStateWrite.Written>(c.store.update { it.copy(vaults = mapOf(v to rec(v, 4))) })
        val older = s3.sealed
        assertIs<AccountStateWrite.Written>(c.store.update { addVault(it, w, 2) })
        assertIs<AccountStateWrite.Written>(c.store.update { withMark(it, 4) })
        s3.sealed = older
        s3.puts = 0
        val r = assertIs<AccountStateRead.Ok>(c.store.read())
        assertEquals(4L, r.document.seq)
        assertEquals(4L, hw(c))
        assertEquals(1, s3.puts)
        val next = assertIs<AccountStateRead.Ok>(c.store.read())
        assertTrue(next.anomalies.isEmpty(), "the copy now served is no rollback: ${next.anomalies}")
        assertEquals(1, s3.puts)
    }

    @Test fun twoReadsAtOnceKeepTheMarkAndTheNextUpdateGoesThrough() = runBlocking<Unit> {
        // Both write-backs in flight together.
        run {
            val server = Server()
            val a = rolledBack(server)
            val g = CompletableDeferred<Unit>()
            server.holds["PUT1"] = g
            server.holds["PUT2"] = g
            val r1 = async { a.store.read() }
            val r2 = async { a.store.read() }
            var spins = 0
            while (server.puts < 2 && spins++ < 1000) yield()
            g.complete(Unit)
            for (r in listOf(r1.await(), r2.await())) assertEquals(4L, assertIs<AccountStateRead.Ok>(r).document.vaults.getValue(v).parted)
            assertEquals(2, server.puts, "one write per read")
            assertEquals(4L, a.store.local().vaults.getValue(v).parted)
            assertEquals(4L, onServer(server).vaults.getValue(v).parted)
            server.puts = 0
            assertIs<AccountStateWrite.Written>(a.store.update { addVault(it, x, 2) })
            assertEquals(1, server.puts)
        }
        // The second read's GET is answered with the older copy only after the first read's write-back landed.
        run {
            val server = Server()
            val a = rolledBack(server)
            val gA = CompletableDeferred<Unit>()
            val gB = CompletableDeferred<Unit>()
            server.holds["PUT1"] = gA
            server.holds["GET2"] = gB
            val r1 = async { a.store.read() }
            val r2 = async { a.store.read() }
            var spins = 0
            while ((server.puts < 1 || server.gets < 2) && spins++ < 1000) yield()
            gA.complete(Unit)
            val first = r1.await()
            gB.complete(Unit)
            val second = r2.await()
            for (r in listOf(first, second)) assertEquals(4L, assertIs<AccountStateRead.Ok>(r).document.vaults.getValue(v).parted)
            assertEquals(2, server.puts, "one write per read")
            assertEquals(4L, a.store.local().vaults.getValue(v).parted)
            assertEquals(4L, onServer(server).vaults.getValue(v).parted)
            val hwBefore = hw(a)
            server.puts = 0
            val written = assertIs<AccountStateWrite.Written>(a.store.update { addVault(it, x, 2) })
            assertEquals(1, server.puts)
            assertTrue(written.document.seq > hwBefore)
            assertTrue(assertIs<AccountStateRead.Ok>(device(server).store.read()).anomalies.isEmpty())
        }
    }

    @Test fun anUpdateWritesOnceAndAnUnchangedOneLeavesTheMarkToTheNextRead() = runBlocking<Unit> {
        val s1 = Server()
        val a = rolledBack(s1)
        val written = assertIs<AccountStateWrite.Written>(a.store.update { addVault(it, x, 2) })
        assertEquals(1, s1.puts)
        assertEquals(4L, written.document.vaults.getValue(v).parted)
        assertEquals(4L, onServer(s1).vaults.getValue(v).parted)
        val s2 = Server()
        val b = rolledBack(s2)
        assertIs<AccountStateWrite.Unchanged>(b.store.update { it })
        assertEquals(0, s2.puts, "an unchanged update writes nothing")
        assertNull(onServer(s2).vaults.getValue(v).parted, "so the mark is not on the server yet")
        assertIs<AccountStateRead.Ok>(b.store.read())
        assertEquals(1, s2.puts)
        assertEquals(4L, onServer(s2).vaults.getValue(v).parted)
    }

    @Test fun nothingIsSentFromAStoppedOrWithheldRead() = runBlocking<Unit> {
        run {
            val server = Server()
            val a = rolledBack(server)
            a.state.set(kHigh, "not a number")
            assertEquals(StoredAccountState.RECORD_UNREADABLE, assertIs<AccountStateRead.Stopped>(a.store.read()).code)
            assertEquals(0, server.gets + server.puts)
        }
        run {
            val server = Server()
            val a = rolledBack(server)
            server.beforeGetAnswer = { server.stopped = true }
            assertIs<AccountStateRead.Ok>(a.store.read())
            assertEquals(0, server.puts)
        }
        run {
            val server = Server()
            val a = rolledBack(server)
            server.sealed = null
            assertIs<AccountStateRead.Ok>(a.store.read())
            assertEquals(0, server.puts)
        }
    }

    private enum class Failure { NO_ANSWER, CONFLICT, SERVER_ERROR }

    /** A stand-in account-state server that counts its calls, can hold a call ("GET2", "PUT1") and can be hostile. */
    private class Server : WireClient {
        override val origin = "https://h.example"
        var sealed: String? = null
        var pinned: String? = null
        var cas = 0L
        var gets = 0
        var puts = 0
        var failure: Failure? = null
        override var stopped = false
        val holds = HashMap<String, CompletableDeferred<Unit>>()
        var beforePut: (suspend () -> Unit)? = null
        var beforeGetAnswer: (() -> Unit)? = null

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val enc = { WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(pinned ?: sealed, cas)) }
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    val n = ++gets
                    val answer = enc()
                    holds["GET$n"]?.await()
                    beforeGetAnswer?.let { beforeGetAnswer = null; it() }
                    WireResult.Ok(decode(answer), 200)
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val n = ++puts
                    holds["PUT$n"]?.await()
                    beforePut?.let { beforePut = null; it() }
                    when (failure) {
                        Failure.NO_ANSWER -> return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        Failure.CONFLICT -> cas++
                        Failure.SERVER_ERROR -> return WireResult.Refused(500, WireError("internal", "m"))
                        null -> {}
                    }
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    if (put.baseSeq != cas) return WireResult.Refused(409, WireError("stale_state", "m"))
                    sealed = put.sealedState
                    cas++
                    WireResult.Ok(decode(enc()), 200)
                }
                else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
        }
    }
}
