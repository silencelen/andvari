package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server's register check of the genesis (spec 03 §14.3 step 7; spec 01 §5.4), through `POST /auth/register` and
 * through the shared verifier the route calls (`CoreTrust.verifyGenesis`):
 *
 * 1. A new account, the operator at setup included, registers with its version-3 genesis, which is stored verbatim.
 * 2. Every other genesis is refused with the ONE answer `400 bad_genesis`, and nothing is stored (no user, vault, grant,
 *    wrap, device, kit or escrow row): a version-2 genesis; a version-3 one that is malformed (`kemKey` outside `hex64`,
 *    the whole ek where its hash belongs, keys reordered, repeated, extra or missing, white space); a filled, empty or
 *    over-long `pqSig`; a version the template does not have; a genesis signed by another key; another account's genesis;
 *    one naming another account or instance.
 * 3. accountgenesis.json: every version-2 row is refused by the register check, every `ok` row passes it.
 * 4. The version-2 genesis whose signer `genesisSigner` still reads is the same one the register check refuses.
 *
 * The server holds no seed and no ML-KEM key: it cannot know whether `kemKey` is the hash of the account's key, and does
 * not try (spec 01 §5.4). Change an assertion only with a written security review.
 */
class GenesisV3RegisterTest {

    @Test fun theOperatorAndAMemberRegisterWithVersion3AndTheGenesisIsStoredVerbatim() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = G3Flow.setup(c, s)
        assertEquals(op.v3Genesis(G3Server.instanceId(s)), G3Flow.storedGenesis(s, op), "the operator's genesis, as sent")
        val alice = G3Flow.member(c, s, V3Account("alice@example.com"))
        assertEquals(alice.v3Genesis(G3Server.instanceId(s)), G3Flow.storedGenesis(s, alice), "stored in the existing column, byte for byte")
        assertEquals(2L, G3Server.counts(s).getValue("users"))
    }

    @Test fun theOperatorCannotSetUpWithAVersion2Genesis() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = V3Account("operator@example.com")
        val before = G3Server.counts(s)
        val r = G3Flow.register(c, op.registerBody(Flow.setupAuth(s), op.v2Genesis(G3Server.instanceId(s))))
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_genesis", r.errorCode())
        assertEquals(before, G3Server.counts(s), "nothing stored")
        // The same account with its version-3 genesis sets the instance up.
        G3Flow.setup(c, s, op)
    }

    /** Every genesis but the honest version-3 one, for the would-be member [m] on instance [inst]. */
    private fun refused(m: V3Account, other: V3Account, inst: String): List<Pair<String, String>> {
        val good = G3Server.v3Fields(m.userId, m.identityPubB64, m.kemKey, inst, m.personalVaultId)
        fun with(name: String, raw: String) = good.map { if (it.first == name) name to raw else it }
        fun without(name: String) = good.filter { it.first != name }
        fun moved(name: String, after: String): List<Pair<String, String>> {
            val f = good.first { it.first == name }
            val rest = good.filter { it.first != name }
            val at = rest.indexOfFirst { it.first == after }
            return rest.subList(0, at + 1) + f + rest.subList(at + 1, rest.size)
        }
        fun doubled(name: String): List<Pair<String, String>> {
            val at = good.indexOfFirst { it.first == name }
            return good.subList(0, at + 1) + good[at] + good.subList(at + 1, good.size)
        }
        fun g(fields: List<Pair<String, String>>) = m.genesisOf(G3Server.render(fields))
        val q = G3Server::q
        return listOf(
            "version 2" to m.v2Genesis(inst),
            "version-3 key set marked 2" to g(with("v", "2")),
            "version-2 key set marked 3" to m.genesisOf(G3Server.render(G3Server.v2Fields(m.userId, m.identityPubB64, inst, m.personalVaultId, v = "3"))),
            "version 4" to g(with("v", "4")),
            "kemKey in upper case" to g(with("kemKey", q(m.kemKey.uppercase()))),
            "kemKey of 63 hex" to g(with("kemKey", q(m.kemKey.dropLast(1)))),
            "kemKey of 65 hex" to g(with("kemKey", q(m.kemKey + "0"))),
            "kemKey none" to g(with("kemKey", q("none"))),
            "kemKey empty" to g(with("kemKey", q(""))),
            "kemKey as base64url of the hash" to g(with("kemKey", q(Bytes.toB64(m.ekSha256)))),
            "kemKey is the whole 1,184-byte ek in hex" to g(with("kemKey", q(Bytes.toHexLower(m.ek)))),
            "kemKey is the whole ek in base64url" to g(with("kemKey", q(Bytes.toB64(m.ek)))),
            "pqSig before kemKey" to g(moved("kemKey", after = "pqSig")),
            "kemKey after instanceId" to g(moved("kemKey", after = "instanceId")),
            "kemKey before identityKey" to g(moved("identityKey", after = "kemKey")),
            "kemKey twice" to g(doubled("kemKey")),
            "pqSig twice" to g(doubled("pqSig")),
            "an extra ek field" to g(good + ("ek" to q(Bytes.toB64(m.ekSha256)))),
            "no kemKey" to g(without("kemKey")),
            "no pqSig" to g(without("pqSig")),
            "white space" to m.genesisOf(G3Server.render(good).replace(",\"kemKey\"", ", \"kemKey\"")),
            "pqSig filled" to g(with("pqSig", q("ed25519"))),
            "pqSig NONE" to g(with("pqSig", q("NONE"))),
            "pqSig with a space" to g(with("pqSig", q("none "))),
            "pqSig of 200 characters" to g(with("pqSig", q("x".repeat(200)))),
            "pqSig empty" to g(with("pqSig", q(""))),
            "pqSig of 201 characters" to g(with("pqSig", q("x".repeat(201)))),
            "signed by another key" to m.genesisOf(G3Server.render(good), signer = TestKit.Identity()),
            "another account's genesis" to other.v3Genesis(inst),
            "naming another account" to g(with("userId", q(other.userId))),
            "naming another identity key" to g(with("identityKey", q(other.identityPubB64))),
            "for another instance" to g(with("instanceId", q(uuid()))),
            "a frame of another purpose" to Bytes.toB64(m.identity.frame(4, G3Server.render(good))),
        )
    }

    @Test fun everyOtherGenesisIsBadGenesisAndNothingIsStored() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        G3Flow.setup(c, s)
        val inst = G3Server.instanceId(s)
        val m = V3Account("m@example.com")
        val other = V3Account("other@example.com")
        for ((name, genesis) in refused(m, other, inst)) {
            val before = G3Server.counts(s)
            val r = G3Flow.register(c, m.registerBody(Flow.enrolAuth(s), genesis))
            assertEquals(400, r.status.value, "$name: ${r.bodyAsText()}")
            assertEquals("bad_genesis", r.errorCode(), "$name: one answer for every genesis refusal")
            assertEquals(before, G3Server.counts(s), "$name: nothing stored")
            assertNull(G3Flow.storedGenesis(s, m), name)
        }
        // The same account then registers with its honest version-3 genesis: the refusals above were the genesis'.
        G3Flow.member(c, s, m)
    }

    @Test fun theRegisterCheckIsTheSharedOneAndRefusesTheSameFrames() {
        val trust = CoreTrust()
        val inst = uuid()
        val m = V3Account("m@example.com")
        val other = V3Account("other@example.com")
        val ok = assertNotNull(trust.verifyGenesis(Bytes.fromB64(m.v3Genesis(inst)), m.identityPub, m.userId, inst), "the honest version 3")
        assertEquals(m.personalVaultId, ok.personalVaultId)
        assertContentEquals(m.identityPub, ok.identityKey)
        for ((name, genesis) in refused(m, other, inst)) {
            assertNull(trust.verifyGenesis(Bytes.fromB64(genesis), m.identityPub, m.userId, inst), name)
        }
    }

    @Test fun theVectorsVersion2RowsAreRefusedAndTheirOkRowsPass() {
        val file = Json.parseToJsonElement(G3Server.vector("accountgenesis.json")).jsonObject
        val account = file["account"]!!.jsonObject
        val identityPub = Bytes.fromB64(account["identityPubB64"]!!.jsonPrimitive.content)
        val userId = account["userId"]!!.jsonPrimitive.content
        val inst = file["instanceId"]!!.jsonPrimitive.content
        val trust = CoreTrust()
        var v2 = 0
        var ok = 0
        for (row in file["rows"]!!.jsonArray.map { it.jsonObject }) {
            val name = row.s("name")
            val frame = Bytes.fromB64(row.s("genesisB64"))
            val statement = statementOf(frame)
            val verdict = row["expect"]!!.jsonObject.s("verdict")
            if (statement?.startsWith("{\"v\":2,") == true) {
                v2++
                assertNull(trust.verifyGenesis(frame, identityPub, userId, inst), "$name: a version-2 genesis is refused at register")
            }
            if (verdict == "ok") {
                ok++
                assertTrue(statement?.startsWith("{\"v\":3,") == true, "$name: an ok row is version 3")
                assertNotNull(trust.verifyGenesis(frame, identityPub, userId, inst), "$name: what an unlock takes, the register check takes")
            }
        }
        assertTrue(v2 > 0, "the file keeps version-2 refusal rows")
        assertTrue(ok > 0, "the file has version-3 rows that verify")
    }

    @Test fun theVersion2GenesisWhoseSignerTheCardCheckReadsIsRefusedAtRegister() {
        val trust = CoreTrust()
        val inst = uuid()
        val op = V3Account("operator@example.com")
        val v2 = Bytes.fromB64(op.v2Genesis(inst))
        assertContentEquals(op.identity.edPub, assertNotNull(trust.genesisSigner(v2)), "the operator card check still reads its signer")
        assertNull(trust.verifyGenesis(v2, op.identityPub, op.userId, inst), "and the register check still refuses it")
    }

    private fun JsonObject.s(key: String): String = this[key]!!.jsonPrimitive.content

    /** The statement of [frame] (its bytes after the 101-byte head), or null for a frame too short to have one. */
    private fun statementOf(frame: ByteArray): String? = if (frame.size > 101 && frame[0] == 0x61.toByte()) frame.copyOfRange(101, frame.size).decodeToString() else null
}
