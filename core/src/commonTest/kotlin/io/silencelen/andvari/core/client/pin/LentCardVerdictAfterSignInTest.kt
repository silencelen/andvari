package io.silencelen.andvari.core.client.pin

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.model.wire.InstanceResponse
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A lent verdict judged before the account's key was held, whose chain names that account in a MIDDLE card. */
class LentCardVerdictAfterSignInTest {
    private val crypto = createCryptoProvider()
    private val inst = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"
    private val op = "1c7f4d3e-5e6b-4c8d-9e0f-1a2b3c4d5e6f"
    private val other = "2d8e5f4a-6f7c-4d9e-8f1a-2b3c4d5e6f70"
    private val home = "https://home.example"

    private fun opened(userId: String, seedByte: Int = 7): io.silencelen.andvari.core.client.onboard.OpenedAccount {
        val seed = ByteArray(32) { seedByte.toByte() }
        val identity = crypto.boxKeypairFromSeed(seed)
        val genesis = io.silencelen.andvari.core.trust.VerifiedGenesis(
            io.silencelen.andvari.core.trust.GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), inst, "v-personal", 0), "00".repeat(32))
        return io.silencelen.andvari.core.client.onboard.OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, null, null)
    }

    @Test fun aVerdictLentBeforeTheSessionOpenedIsJudgedAgainWithTheAccountsKey() = runBlocking<Unit> {
        val a = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
        val b = crypto.signKeypairFromSeed(ByteArray(32) { 8 })
        val c = crypto.signKeypairFromSeed(ByteArray(32) { 9 })
        fun fields(seq: Long, prev: String, operator: String, key: ByteArray) = io.silencelen.andvari.core.trust.CardFields(
            inst, seq, prev, home, "Home", io.silencelen.andvari.core.trust.InstanceKind.PRIVATE, operator, Bytes.toB64(key), null, 1_763_164_800_000 + seq)
        val f0 = io.silencelen.andvari.core.trust.InstanceCard.sign(crypto, a, fields(0, io.silencelen.andvari.core.trust.TrustGrammar.ZERO_HASH, op, a.publicKey))
        val h0 = Bytes.toHexLower(crypto.sha256(f0))
        // f1: signed by a, names the account (op) as operator under key b (a mismatch for op's own device).
        val f1 = io.silencelen.andvari.core.trust.InstanceCard.sign(crypto, a, fields(1, h0, op, b.publicKey))
        val h1 = Bytes.toHexLower(crypto.sha256(f1))
        // f2: signed by b, hands over to another account under key c.
        val f2 = io.silencelen.andvari.core.trust.InstanceCard.sign(crypto, b, fields(2, h1, other, c.publicKey))
        var calls = 0
        val real = object : WireClient {
            override val origin = home
            var frames = listOf(f0)
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                calls++
                return WireResult.Ok(decode(WireJson.json.encodeToString(InstanceResponse.serializer(), InstanceResponse(frames.map { Bytes.toB64(it) }, emptyList()))), 200)
            }
        }
        val state = MemoryDeviceState()
        fun trustOn(s: DeviceState) = CardTrust(PinStore(s), TrustCardChainVerifier(crypto), { real }, crypto, null, false)
        assertEquals(0, assertIs<FirstPin.Pinned>(trustOn(state).pinFromKit(home, h0, "a@x.example")).pin.seq)

        // Control: a fresh start whose account is signed in first refuses the chain.
        real.frames = listOf(f0, f1, f2)
        val control = trustOn(MemoryDeviceState().also { s -> trustOn(s).also { real.frames = listOf(f0); it.pinFromKit(home, h0, "a@x.example") } })
        real.frames = listOf(f0, f1, f2)
        control.signedIn(opened(op))
        assertEquals("operator_key_mismatch", assertIs<CardStatus.Refused>(control.refresh(home)).verdict)

        // The lend: a new start, the card read in front of the first credential (no key held yet), then the session opens.
        val t = trustOn(state)
        val first = CardFirst(lendRead = true) { t }
        assertNull(first.check(home), "the read in front of the first credential verifies (no key held)")
        assertEquals(2, t.pinFor(home)!!.seq)
        val before = calls
        t.signedIn(opened(op))
        val st = t.refresh(home)
        assertTrue(st is CardStatus.Refused, "the account's key is held now: the chain names it under another key, so a read refuses; got $st (reads ${calls - before})")
    }

    /** The command-line tool's ordinary run: the session that opens is of an account no card of the chain names. */
    @Test fun aVerdictLentBeforeASessionOfAnAccountNoCardNamesStandsForTheNextRead() = runBlocking<Unit> {
        val a = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
        val c = crypto.signKeypairFromSeed(ByteArray(32) { 9 })
        fun fields(seq: Long, prev: String, operator: String, key: ByteArray) = io.silencelen.andvari.core.trust.CardFields(
            inst, seq, prev, home, "Home", io.silencelen.andvari.core.trust.InstanceKind.PRIVATE, operator, Bytes.toB64(key), null, 1_763_164_800_000 + seq)
        val f0 = io.silencelen.andvari.core.trust.InstanceCard.sign(crypto, a, fields(0, io.silencelen.andvari.core.trust.TrustGrammar.ZERO_HASH, op, a.publicKey))
        val h0 = Bytes.toHexLower(crypto.sha256(f0))
        val f1 = io.silencelen.andvari.core.trust.InstanceCard.sign(crypto, a, fields(1, h0, other, c.publicKey))
        var calls = 0
        val real = object : WireClient {
            override val origin = home
            var frames = listOf(f0)
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                calls++
                return WireResult.Ok(decode(WireJson.json.encodeToString(InstanceResponse.serializer(), InstanceResponse(frames.map { Bytes.toB64(it) }, emptyList()))), 200)
            }
        }
        val state = MemoryDeviceState()
        fun trustOn(s: DeviceState) = CardTrust(PinStore(s), TrustCardChainVerifier(crypto), { real }, crypto, null, false)
        assertEquals(0, assertIs<FirstPin.Pinned>(trustOn(state).pinFromKit(home, h0, "a@x.example")).pin.seq)
        real.frames = listOf(f0, f1)

        val t = trustOn(state)
        val first = CardFirst(lendRead = true) { t }
        assertNull(first.check(home), "the read in front of the first credential verifies")
        assertEquals(1, t.pinFor(home)!!.seq)
        val before = calls
        t.signedIn(opened("3e9f6a5b-7a8d-4e0f-9a2b-3c4d5e6f7081", seedByte = 11))
        val st = t.refresh(home)
        assertEquals(1, assertIs<CardStatus.Ok>(st, "the lent verdict stands; got $st").pin.seq)
        assertEquals(0, calls - before, "the run's next read is the lent one: the card is not read again")
        assertTrue(t.checkedHere(home))
        t.refresh(home)
        assertEquals(1, calls - before, "the lend is taken once: the read after it asks the server")
    }
}
