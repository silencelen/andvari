package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `sealed-prefix.json` (spec 01 §6.7): the algorithm id in front of every seal, graded row by row through [Sealed]. */
class SealedPrefixVectorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("sealed-prefix.json")).jsonObject

    private fun b(key: String) = Bytes.fromB64(v[key]!!.jsonPrimitive.content)

    @Test
    fun everyRowHasItsOutcome() {
        val pub = b("recipientPubB64")
        val priv = b("recipientPrivB64")
        val plain = b("plaintextB64")
        val rows = v["open"]!!.jsonArray
        assertTrue(rows.size >= 8)
        for (row in rows) {
            val r = row.jsonObject
            val name = r["name"]!!.jsonPrimitive.content
            val sealed = Bytes.fromB64(r["sealedB64"]!!.jsonPrimitive.content)
            val expect = r["expect"]!!.jsonObject
            val algorithm = expect["algorithm"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.int }
            assertEquals(algorithm, Sealed.algorithmOf(sealed), name)
            if (expect["ok"]!!.jsonPrimitive.boolean) {
                assertContentEquals(plain, Sealed.open(crypto, pub, priv, sealed), name)
            } else {
                assertEquals("needs_newer_andvari", expect["verdict"]!!.jsonPrimitive.content, name)
                val e = assertFailsWith<SealedAlgorithmUnknownException>(name) { Sealed.open(crypto, pub, priv, sealed) }
                assertEquals(algorithm, e.algorithm, name)
            }
        }
    }

    @Test
    fun theBareSealIsSealJsonsAndANewSealHasTheId() {
        val bare = b("bareSealB64")
        assertEquals(0x48, Sealed.algorithmOf(bare))
        // The bare seal still opens with crypto_box_seal_open itself: the refusal is the reader's rule, not a broken seal.
        assertContentEquals(b("plaintextB64"), crypto.sealOpen(b("recipientPubB64"), b("recipientPrivB64"), bare))
        val fresh = Sealed.seal(crypto, b("recipientPubB64"), b("plaintextB64"))
        assertEquals(Sealed.X25519_SEALED_BOX, Sealed.algorithmOf(fresh))
        assertEquals(1 + 48 + b("plaintextB64").size, fresh.size)
        assertContentEquals(b("plaintextB64"), Sealed.open(crypto, b("recipientPubB64"), b("recipientPrivB64"), fresh))
    }
}
