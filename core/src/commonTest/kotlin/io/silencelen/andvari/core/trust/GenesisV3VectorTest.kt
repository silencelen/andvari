package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `spec/test-vectors/accountgenesis.json` after the version-3 genesis (spec 01 §5.4), graded with the unlock's check as it
 * is after the change (the seed-derived ML-KEM key's hash handed in) and with the server's register check:
 *
 * 1. Every row's `expect.verdict` is what the unlock check answers.
 * 2. The file has version-3 rows that verify (`ok`), each naming the seed's `kemKey` and `pqSig` `"none"`, and each also
 *    passing the register check; refusal rows for an honest version-2 genesis (`bad_statement`), a filled `pqSig`
 *    (`needs_newer_andvari`) and a `kemKey` that is not the seed's (`identity_mismatch`).
 * 3. Every row whose statement is version 2 is refused at registration and is no `ok` row.
 *
 * The rows come from the independent oracle (tools/vector-gen/oracle), not from this engine; `GenesisV3SourceGuardTest`
 * holds that. The seed's `kemKey` is derived here with `AccountKem` (this engine), so a v3 `ok` row is a cross-check of
 * the two. Change an assertion only with a written security review.
 */
class GenesisV3VectorTest {
    private val crypto = createCryptoProvider()
    private val file = Json.parseToJsonElement(readVector("accountgenesis.json")).jsonObject
    private val account = file["account"]!!.jsonObject
    private val seed = Bytes.fromB64(account.text("seedB64"))
    private val identityPub = crypto.boxKeypairFromSeed(seed.copyOf()).publicKey
    private val signPub = crypto.signKeypairFromSeed(seed.copyOf()).publicKey
    private val ekSha256 = AccountKem.fromIdentitySeed(crypto, seed.copyOf()).let { kem ->
        kem.privateKey.fill(0)
        crypto.sha256(kem.publicKey)
    }
    private val kemKey = Bytes.toHexLower(ekSha256)
    private val rows = file["rows"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content

    private fun JsonObject.verdict(): String = this["expect"]!!.jsonObject.text("verdict")

    private fun JsonObject.frame(): ByteArray = Bytes.fromB64(text("genesisB64"))

    private fun JsonObject.statement(): String? = G3.statementOf(frame())

    private fun JsonObject.wrapVaultId(): String? =
        this["personalWrap"]?.takeIf { it != JsonNull }?.jsonObject?.text("vaultId")

    private fun atUnlock(r: JsonObject): String = G3.verdict(
        Seam.verifyAtUnlock(crypto, r.frame(), signPub, identityPub, ekSha256, r.text("sessionUserId"), r.text("pinnedInstanceId"), r.wrapVaultId()),
    )

    private fun atRegistration(r: JsonObject): String =
        G3.verdict(Seam.verifyAtRegistration(crypto, r.frame(), identityPub, account.text("userId"), file.text("instanceId"), null))

    private fun kemKeyIn(statement: String): String? = Regex("\"kemKey\":\"([^\"]*)\"").find(statement)?.groupValues?.get(1)

    @Test fun everyRowGetsItsVerdictFromTheUnlockCheck() {
        assertContentEquals(Bytes.fromB64(account.text("identityPubB64")), identityPub)
        assertContentEquals(Bytes.fromB64(account.text("signPubB64")), signPub)
        for (r in rows) assertEquals(r.verdict(), atUnlock(r), "${r.text("name")}: ${r.text("why")}")
    }

    @Test fun version3RowsVerifyAndTheFileHasARefusalRowForEachNewRule() {
        val ok = rows.filter { it.verdict() == "ok" }
        assertTrue(ok.isNotEmpty(), "the file has rows that verify")
        for (r in ok) {
            val st = r.statement() ?: error("${r.text("name")}: an ok row splits")
            assertTrue(st.startsWith("{\"v\":3,\"purpose\":\"account-genesis\","), "${r.text("name")}: an ok row is version 3: $st")
            assertEquals(kemKey, kemKeyIn(st), "${r.text("name")}: names the seed's ML-KEM key (oracle and engine agree)")
            assertTrue("\"pqSig\":\"none\"," in st, "${r.text("name")}: the empty place")
            assertEquals("ok", atRegistration(r), "${r.text("name")}: what an unlock takes, the register check takes")
        }
        val v3 = rows.filter { it.statement()?.startsWith("{\"v\":3,\"purpose\":\"account-genesis\",") == true }
        assertTrue(rows.any { it.verdict() == G3.NEEDS_NEWER }, "a row with a filled pqSig")
        assertTrue(
            v3.any { r ->
                val st = r.statement()!!
                "\"identityKey\":\"${account.text("identityPubB64")}\"" in st && kemKeyIn(st).let { it != null && it != kemKey } &&
                    r.verdict() == "identity_mismatch"
            },
            "a row whose kemKey is not the seed's (identity_mismatch)",
        )
        // An honest version-2 genesis of the account: right signer, right fields, refused as bad_statement.
        assertTrue(
            rows.any { r ->
                val st = r.statement() ?: return@any false
                st == G3.v2(account.text("userId"), account.text("identityPubB64"), file.text("instanceId"), file.text("personalVaultId"),
                    createdAt = Regex("\"createdAt\":(\\d+)").find(st)?.groupValues?.get(1)?.toLongOrNull() ?: -1).render() &&
                    r.verdict() == "bad_statement"
            },
            "a row with the account's honest version-2 genesis, bad_statement",
        )
    }

    @Test fun everyVersion2RowIsRefusedAtRegistrationAndIsNoOkRow() {
        val v2 = rows.filter { it.statement()?.startsWith("{\"v\":2,") == true }
        assertTrue(v2.isNotEmpty(), "the file keeps version-2 rows as refusal rows")
        for (r in v2) {
            assertNotEquals("ok", r.verdict(), "${r.text("name")}: a version-2 genesis is no ok row")
            assertNotEquals("ok", atRegistration(r), "${r.text("name")}: the register check refuses a version-2 genesis")
        }
    }

    @Test fun theFilesAccountIsAnAccountOfThisEngine() {
        // The account's genesis names keys this engine derives from the seed; a v3 ok row is only a check if they agree.
        val any = rows.first { it.verdict() == "ok" }
        val v = assertIs<Checked.Ok<VerifiedGenesis>>(
            Seam.verifyAtUnlock(crypto, any.frame(), signPub, identityPub, ekSha256, any.text("sessionUserId"), any.text("pinnedInstanceId"), any.wrapVaultId()),
        )
        assertEquals(kemKey, Seam.kemKeyOfFields(v.value.fields))
        assertEquals(account.text("identityPubB64"), v.value.fields.identityKey)
    }
}
