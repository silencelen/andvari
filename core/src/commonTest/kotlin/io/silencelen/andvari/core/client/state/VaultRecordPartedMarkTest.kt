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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The `parted` mark of a vault record (spec 02 §9): the place in the vault's history at which a device of the
 * account saw two histories of the vault part. It is read, written and merged so that no copy of the document
 * can take it away: a malformed mark reads as parted at 0, the merge keeps the smaller of the marks present in
 * every case of the pick, and the size cut never sheds a marked record.
 */
class VaultRecordPartedMarkTest {
    private val u = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"
    private val v = "1c7f4d3e-5e6b-4c8d-9e0f-1a2b3c4d5e6f"
    private val w = "2d8a5e4f-6f7c-4d9e-8f10-2b3c4d5e6f70"
    private val ga = "a".repeat(64)
    private val gb = "b".repeat(64)
    private val hc = "c".repeat(64)
    private val hd = "d".repeat(64)

    private fun doc(seq: Long = 1, vaults: List<VaultRecord> = emptyList(), accepted: List<AcceptedRecord> = emptyList()) =
        AccountDocument(seq, emptyMap(), emptyMap(), vaults.associateBy { it.vaultId }, accepted.associateBy { it.vaultId }, null, emptyMap())

    private fun rec(seq: Long, hash: String = hc, parted: Long? = null, genesis: String = ga, vaultId: String = v) =
        VaultRecord(vaultId, genesis, seq, hash, parted = parted)

    private fun merged(local: VaultRecord, served: VaultRecord): MergeResult = AccountMerge.merge(doc(vaults = listOf(local)), doc(vaults = listOf(served)))

    /** A document's text with one vault record whose fields after `hash` are [tail], exactly as given. */
    private fun textWith(tail: String, vaultId: String = v): String =
        "{\"v\":2,\"userId\":\"$u\",\"seq\":3,\"vaults\":{\"$vaultId\":{\"genesisHash\":\"$ga\",\"seq\":4,\"hash\":\"$hc\"$tail}}}"

    private fun decoded(tail: String): AccountDocumentCodec.Decoded = assertNotNull(AccountDocumentCodec.decode(u, textWith(tail)))

    private val malformed = listOf("-1", "1.5", "2.0", "1e2", "\"3\"", "true", "false", "null", "9007199254740993", "99999999999999999999", "[]", "{}")

    // ---- reading the text ----

    @Test fun aMalformedMarkKeepsTheRecord() {
        for (raw in malformed) {
            val d = decoded(",\"parted\":$raw")
            assertEquals(0, d.droppedRecords, "a malformed mark never drops the record: $raw")
            assertNotNull(d.document.vaults[v], "the record stays: $raw")
        }
    }

    @Test fun aMalformedMarkReadsAsPartedAtZero() {
        for (raw in malformed) assertEquals(0L, decoded(",\"parted\":$raw").document.vaults.getValue(v).parted, "read as parted at 0: $raw")
    }

    @Test fun anAbsentMarkStaysAbsentAndAMarkOfZeroIsAMark() {
        assertNull(decoded("").document.vaults.getValue(v).parted)
        assertEquals(0L, decoded(",\"parted\":0").document.vaults.getValue(v).parted)
        assertEquals(5L, decoded(",\"parted\":5").document.vaults.getValue(v).parted)
    }

    @Test fun aKeyNamedPartedNeverLandsAmongTheUnknownFields() {
        for (raw in malformed + listOf("0", "5")) {
            val r = assertNotNull(decoded(",\"parted\":$raw").document.vaults[v])
            assertFalse("parted" in r.extra, "the mark is a known field: $raw")
        }
    }

    // ---- writing the text ----

    @Test fun aRecordWithoutAMarkWritesTheTextOfToday() {
        val text = AccountDocumentCodec.encode(u, doc(vaults = listOf(rec(4))))
        assertEquals("{\"v\":2,\"userId\":\"$u\",\"seq\":1,\"contacts\":{},\"contactTombstones\":{},\"vaults\":{\"$v\":{\"genesisHash\":\"$ga\",\"seq\":4,\"hash\":\"$hc\"}},\"accepted\":{}}", text)
        assertFalse("parted" in text)
    }

    @Test fun aMarkIsWrittenAfterTheHashAndAnUnknownFieldBesideItIsKept() {
        val d = decoded(",\"pinnedBy\":\"x\",\"parted\":3")
        val r = d.document.vaults.getValue(v)
        assertEquals(3L, r.parted)
        assertEquals(mapOf("pinnedBy" to "\"x\""), r.extra)
        val text = AccountDocumentCodec.encode(u, d.document)
        assertTrue("\"hash\":\"$hc\",\"parted\":3,\"pinnedBy\":\"x\"}" in text, text)
        assertEquals(d.document, AccountDocumentCodec.decode(u, text)!!.document, "read, write, read gives the same record")
    }

    @Test fun aRoundTripKeepsEveryMark() {
        for ((tail, want) in listOf("" to null, ",\"parted\":0" to 0L, ",\"parted\":7" to 7L, ",\"parted\":-2" to 0L, ",\"parted\":\"7\"" to 0L)) {
            val first = decoded(tail).document
            val again = AccountDocumentCodec.decode(u, AccountDocumentCodec.encode(u, first))!!.document
            assertEquals(first, again, tail)
            assertEquals(want, again.vaults.getValue(v).parted, tail)
        }
    }

    // ---- the merge ----

    @Test fun theMarkOfTheSmallerSeqSurvivesInBothOrders() {
        val lowMarked = rec(3, hc, parted = 2)
        val high = rec(7, hd)
        val a = merged(lowMarked, high).document.vaults.getValue(v)
        assertEquals(rec(7, hd, parted = 2), a, "the served record wins by seq and carries the local mark")
        val b = merged(high, lowMarked).document.vaults.getValue(v)
        assertEquals(rec(7, hd, parted = 2), b, "the local record wins by seq and carries the served mark")
    }

    @Test fun twoMarksGiveTheSmallerAndEqualMarksGiveThatMark() {
        for ((x, y) in listOf(5L to 2L, 2L to 5L, 0L to 3L, 3L to 0L)) {
            assertEquals(minOf(x, y), merged(rec(3, hc, parted = x), rec(7, hd, parted = y)).document.vaults.getValue(v).parted, "$x, $y")
            assertEquals(minOf(x, y), merged(rec(7, hd, parted = x), rec(3, hc, parted = y)).document.vaults.getValue(v).parted, "$x, $y")
        }
        assertEquals(4L, merged(rec(3, hc, parted = 4), rec(7, hd, parted = 4)).document.vaults.getValue(v).parted)
        assertEquals(4L, merged(rec(5, hc, parted = 4), rec(5, hc, parted = 4)).document.vaults.getValue(v).parted)
    }

    @Test fun anotherGenesisKeepsTheLocalRecordWithTheSmallerMark() {
        for ((lm, sm, want) in listOf(Triple(null, 5L, 5L), Triple(7L, 3L, 3L), Triple(3L, 7L, 3L), Triple(6L, null, 6L))) {
            val l = rec(3, hc, parted = lm)
            val s = rec(9, hd, parted = sm, genesis = gb)
            val m = merged(l, s)
            val kept = m.document.vaults.getValue(v)
            assertEquals(ga, kept.genesisHash, "the local record is kept")
            assertEquals(3L, kept.seq)
            assertEquals(hc, kept.hash)
            assertEquals(want, kept.parted, "$lm, $sm")
            assertEquals(listOf<MergeAnomaly>(MergeAnomaly.VaultGenesisMismatch(l, s)), m.anomalies, "reported as before, with both copies as they came")
        }
    }

    @Test fun aForkKeepsTheLocalRecordWithTheSmallerMark() {
        for ((lm, sm, want) in listOf(Triple(null, 5L, 5L), Triple(7L, 3L, 3L), Triple(3L, 7L, 3L), Triple(6L, null, 6L))) {
            val l = rec(4, hc, parted = lm)
            val s = rec(4, hd, parted = sm)
            val m = merged(l, s)
            val kept = m.document.vaults.getValue(v)
            assertEquals(hc, kept.hash, "the local record is kept")
            assertEquals(want, kept.parted, "$lm, $sm")
            assertEquals(listOf<MergeAnomaly>(MergeAnomaly.VaultRecordFork(l, s)), m.anomalies, "reported as before, with both copies as they came")
        }
    }

    @Test fun aRecordOnlyOneCopyHoldsIsTakenWithItsOwnMark() {
        val r = rec(3, hc, parted = 1)
        assertEquals(r, AccountMerge.merge(doc(vaults = listOf(r)), doc()).document.vaults.getValue(v))
        assertEquals(r, AccountMerge.merge(doc(), doc(vaults = listOf(r))).document.vaults.getValue(v))
        val plain = rec(3, hc)
        assertNull(AccountMerge.merge(doc(), doc(vaults = listOf(plain))).document.vaults.getValue(v).parted, "the merge never makes a mark")
    }

    @Test fun mergingWithItselfChangesNothingAndBothOrdersAgree() {
        val a = doc(seq = 4, vaults = listOf(rec(3, hc, parted = 2), rec(5, hd, vaultId = w)))
        assertEquals(a, AccountMerge.merge(a, a).document)
        val copies = listOf(
            doc(seq = 2, vaults = listOf(rec(3, hc, parted = 5), rec(5, hd, parted = 1, vaultId = w))),
            doc(seq = 6, vaults = listOf(rec(7, hd), rec(5, hd, vaultId = w))),
            doc(seq = 3, vaults = listOf(rec(3, hc, parted = 0), rec(5, hc, parted = 9, vaultId = w))),
            doc(seq = 1, vaults = listOf(rec(9, hd, parted = 4, genesis = gb))),
            a,
        )
        for (x in copies) for (y in copies) {
            val xy = AccountMerge.merge(x, y).document.vaults.mapValues { it.value.parted }
            val yx = AccountMerge.merge(y, x).document.vaults.mapValues { it.value.parted }
            assertEquals(xy, yx, "the same mark for every vault in both orders")
        }
    }

    // ---- the merged document and the copy that lacks the mark ----

    @Test fun aMergedDocumentThatGainedAMarkDiffersFromTheServedCopy() {
        val served = doc(seq = 5, vaults = listOf(rec(7, hd)))
        val local = doc(seq = 2, vaults = listOf(rec(3, hc, parted = 1)))
        val m = AccountMerge.merge(local, served).document
        assertNotEquals(served, m, "a mark the served copy lacks makes the merged document differ from it")
        assertEquals(served.vaults.getValue(v).copy(parted = 1), m.vaults.getValue(v))
    }

    @Test fun aChangeThatOnlyAddsAMarkIsWrittenAndAnotherDeviceReadsIt() = runBlocking<Unit> {
        val crypto = createCryptoProvider()
        val uvk = crypto.randomBytes(32)
        val server = Server()
        val store = StoredAccountState(u, uvk, server, crypto, MemoryDeviceState())
        assertIs<AccountStateWrite.Written>(store.update { it.copy(vaults = mapOf(v to rec(4))) })
        val marked = assertIs<AccountStateWrite.Written>(store.update { d -> d.copy(vaults = d.vaults + (v to d.vaults.getValue(v).copy(parted = 4))) })
        assertEquals(4L, marked.document.vaults.getValue(v).parted)
        assertIs<AccountStateWrite.Unchanged>(store.update { it })
        val other = StoredAccountState(u, uvk, server, crypto, MemoryDeviceState())
        assertEquals(4L, assertIs<AccountStateRead.Ok>(other.read()).document.vaults.getValue(v).parted)
    }

    // ---- the caps ----

    @Test fun theSizeCutNeverShedsAMarkedRecord() {
        // A vault the account has left goes first at the size cut; one whose record carries the mark stays.
        val marked = assertNotNull(AccountDocumentCodec.decode(u, textWith(",\"parted\":2", vaultId = v))).document.vaults.getValue(v)
        val plain = VaultRecord(w, ga, 1, gb)
        val full = doc(vaults = listOf(marked, plain), accepted = listOf(AcceptedRecord(v, u, 1, 10, AcceptedRecord.DECLINE), AcceptedRecord(w, u, 1, 20, AcceptedRecord.DECLINE)))
        val b = AccountMerge.bound(full, AccountLimits(sealedChars = 10))
        assertFalse(b.fits, "a document that keeps its marked record and is still over the size is not written")
        assertEquals(marked, b.document.vaults[v], "the marked record is never cut")
        assertTrue(v in b.document.accepted, "nor the answer beside it")
        assertTrue(w !in b.document.vaults, "an unmarked record of a left vault is cut as before")
    }

    @Test fun aMergeCutToTheSizeKeepsEveryMark() {
        // The older left vault is the marked one: the cut passes over it and sheds the unmarked one, and then fits.
        val marked = rec(3, hc, parted = 1)
        val plain = rec(1, gb, vaultId = w)
        val acc = listOf(AcceptedRecord(v, u, 1, 10, AcceptedRecord.DECLINE), AcceptedRecord(w, u, 1, 20, AcceptedRecord.DECLINE))
        val withoutPlain = doc(seq = 2, vaults = listOf(marked), accepted = acc.take(1))
        val m = AccountMerge.merge(doc(seq = 2, vaults = listOf(marked), accepted = acc), doc(vaults = listOf(plain)), AccountLimits(sealedChars = AccountMerge.sealedChars(withoutPlain)))
        assertTrue(m.fits)
        assertEquals(withoutPlain, m.document)
    }

    private class Server : WireClient {
        override val origin = "https://h.example"
        var sealed: String? = null
        var cas = 0L
        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val enc = { WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, cas)) }
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> WireResult.Ok(decode(enc()), 200)
                WireRoute.ACCOUNT_STATE_PUT -> {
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
