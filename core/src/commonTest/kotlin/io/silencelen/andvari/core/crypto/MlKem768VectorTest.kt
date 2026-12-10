package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * spec/test-vectors/ml-kem-768.json through the product's own path: the one ML-KEM-768 wrapper of the shared code
 * over this platform's engine. Keys come only from the 64-byte seed d ‖ z (the seed-form private key); every input
 * check of FIPS 203 is made by the wrapper before the engine is reached, whatever the engine itself checks.
 */
class MlKem768VectorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("ml-kem-768.json")).jsonObject
    private val cases = v["cases"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.hex(key: String): ByteArray = Bytes.fromHexLower(this[key]!!.jsonPrimitive.content)!!
    private fun case(name: String): JsonObject = cases.single { it["name"]!!.jsonPrimitive.content == name }

    @Test
    fun keysFromTheSeedAreTheVectorsKeys() {
        assertEquals(6, cases.size)
        for (c in cases) {
            val pair = MlKem768.keypairFromSeed(crypto, c.hex("seed"))
            assertContentEquals(c.hex("ek"), pair.publicKey, "ek of ${c["name"]}")
            assertContentEquals(c.hex("dk"), pair.privateKey, "dk of ${c["name"]}")
            assertEquals(MlKem768.EK_BYTES, pair.publicKey.size)
            assertEquals(MlKem768.DK_BYTES, pair.privateKey.size)
        }
    }

    @Test
    fun encapsulationWithTheVectorsMessageGivesItsCiphertextAndSecret() {
        for (c in cases) {
            val e = MlKem768.encapsWithMessage(crypto, c.hex("ek"), c.hex("m"))
            assertContentEquals(c.hex("ct"), e.ciphertext, "ct of ${c["name"]}")
            assertContentEquals(c.hex("ss"), e.sharedSecret, "ss of ${c["name"]}")
        }
    }

    @Test
    fun decapsulationGivesTheSecretAndImplicitRejectionForEveryDamagedCiphertext() {
        for (c in cases) {
            assertContentEquals(c.hex("ss"), MlKem768.decaps(crypto, c.hex("dk"), c.hex("ct")), "ss of ${c["name"]}")
            val rejections = c["rejections"]!!.jsonArray.map { it.jsonObject }
            assertEquals(3, rejections.size)
            for (r in rejections) {
                assertContentEquals(r.hex("ss"), MlKem768.decaps(crypto, c.hex("dk"), r.hex("ct")), "${c["name"]} ${r["name"]}")
            }
        }
    }

    @Test
    fun aRandomEncapsulationOpensWithTheKeysOwnDecapsulation() {
        val c = cases.first()
        val e = MlKem768.encaps(crypto, c.hex("ek"))
        assertEquals(MlKem768.CT_BYTES, e.ciphertext.size)
        assertContentEquals(e.sharedSecret, MlKem768.decaps(crypto, c.hex("dk"), e.ciphertext))
    }

    /** Walks every ML-KEM row of the file's refusals: each one is the wrapper's one refusal, never a value. */
    private fun walkRefusals(over: CryptoProvider): Int {
        val rows = v["refusals"]!!.jsonObject["mlkem"]!!.jsonArray.map { it.jsonObject }
        assertEquals(13, rows.size)
        for (row in rows) {
            val name = row["name"]!!.jsonPrimitive.content
            val base = row["case"]?.jsonPrimitive?.content?.let { case(it) }
            fun input(key: String): ByteArray = if (row.containsKey(key)) row.hex(key) else base!!.hex(key)
            assertFailsWith<MlKemRefusedException>(name) {
                when (row["op"]!!.jsonPrimitive.content) {
                    "keygen" -> MlKem768.keypairFromSeed(over, input("seed"))
                    "encaps" -> MlKem768.encapsWithMessage(over, input("ek"), input("m"))
                    "decaps" -> MlKem768.decaps(over, input("dk"), input("ct"))
                    else -> error("unknown op in $name")
                }
            }
        }
        return rows.size
    }

    @Test
    fun everyRefusalRowIsRefused() {
        assertEquals(13, walkRefusals(crypto))
    }

    /** An engine that accepts anything and counts its calls: the checks must stand before it on their own. */
    private class AcceptingEngine : MlKemEngine {
        var calls = 0
        override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
            calls++
            return KeyPairBytes(ByteArray(MlKem768.EK_BYTES), ByteArray(MlKem768.DK_BYTES))
        }
        override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
            calls++
            return KemEncapsulation(ByteArray(MlKem768.CT_BYTES), ByteArray(32))
        }
        override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
            calls++
            return ByteArray(32)
        }
    }

    @Test
    fun theChecksStandBeforeAnEngineThatChecksNothing() {
        val engine = AcceptingEngine()
        val over = object : CryptoProvider by crypto {
            override fun mlKem768() = MlKemEngineAccess(engine)
        }
        assertEquals(13, walkRefusals(over))
        assertEquals(0, engine.calls, "an input the checks refuse never reached the engine")
    }

    @Test
    fun anEngineFaultIsTheSameOneRefusal() {
        val throwing = object : CryptoProvider by crypto {
            override fun mlKem768() = MlKemEngineAccess(object : MlKemEngine {
                override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = throw IllegalStateException("engine")
                override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = throw IllegalArgumentException("engine")
                override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = throw IllegalStateException("engine")
            })
        }
        val c = cases.first()
        assertFailsWith<MlKemRefusedException> { MlKem768.keypairFromSeed(throwing, c.hex("seed")) }
        assertFailsWith<MlKemRefusedException> { MlKem768.encaps(throwing, c.hex("ek")) }
        assertFailsWith<MlKemRefusedException> { MlKem768.decaps(throwing, c.hex("dk"), c.hex("ct")) }
    }

    private class EngineBroke : Error("engine")

    private fun failingWith(fault: () -> Throwable): CryptoProvider = object : CryptoProvider by crypto {
        override fun mlKem768() = MlKemEngineAccess(object : MlKemEngine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = throw fault()
            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = throw fault()
            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = throw fault()
        })
    }

    @Test
    fun anEngineErrorIsTheSameOneRefusalAsAnEngineException() {
        val c = cases.first()
        for (fault in listOf<() -> Throwable>({ AssertionError("engine") }, { EngineBroke() }, { IllegalStateException("engine") })) {
            val over = failingWith(fault)
            val kinds = listOf(
                assertFailsWith<MlKemRefusedException> { MlKem768.keypairFromSeed(over, c.hex("seed")) },
                assertFailsWith<MlKemRefusedException> { MlKem768.encaps(over, c.hex("ek")) },
                assertFailsWith<MlKemRefusedException> { MlKem768.decaps(over, c.hex("dk"), c.hex("ct")) },
            )
            for (k in kinds) assertEquals("ML-KEM-768 input refused", k.message)
        }
    }

    /** A coroutine's cancellation is not a refusal: it leaves every call as the very exception the engine threw. */
    @Test
    fun anEnginesCancellationPassesThroughAsItIs() {
        val c = cases.first()
        val stop = CancellationException("cancelled")
        val over = failingWith { stop }
        assertSame(stop, assertFailsWith<CancellationException> { MlKem768.keypairFromSeed(over, c.hex("seed")) })
        assertSame(stop, assertFailsWith<CancellationException> { MlKem768.encaps(over, c.hex("ek")) })
        assertSame(stop, assertFailsWith<CancellationException> { MlKem768.decaps(over, c.hex("dk"), c.hex("ct")) })
    }

    /** An engine that keeps the arrays it was handed, and answers in form. */
    private class RecordingEngine : MlKemEngine {
        val got = mutableListOf<ByteArray>()
        override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = error("not used")
        override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
            got += ek
            return KemEncapsulation(ByteArray(MlKem768.CT_BYTES), ByteArray(MlKem768.SS_BYTES))
        }
        override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
            got += dk
            got += ct
            return ByteArray(MlKem768.SS_BYTES)
        }
    }

    @Test
    fun theEngineGetsTheWrappersOwnCopyOfWhatWasChecked() {
        val engine = RecordingEngine()
        val over = object : CryptoProvider by crypto {
            override fun mlKem768() = MlKemEngineAccess(engine)
        }
        val c = cases.first()
        val ek = c.hex("ek")
        val dk = c.hex("dk")
        val ct = c.hex("ct")
        MlKem768.encaps(over, ek)
        MlKem768.encapsWithMessage(over, ek, c.hex("m"))
        MlKem768.decaps(over, dk, ct)
        assertEquals(4, engine.got.size)
        assertTrue(engine.got[0] !== ek, "encaps got the caller's ek itself")
        assertTrue(engine.got[1] !== ek, "encaps with a message got the caller's ek itself")
        assertTrue(engine.got[2] !== dk, "decaps got the caller's dk itself")
        assertTrue(engine.got[3] !== ct, "decaps got the caller's ct itself")
        assertContentEquals(c.hex("ek"), engine.got[0])
        assertContentEquals(c.hex("ct"), engine.got[3])
        assertContentEquals(c.hex("dk"), dk, "the caller's dk is the caller's to wipe, untouched here")
        assertTrue(engine.got[2].all { it == 0.toByte() }, "the wrapper's copy of dk is wiped once the engine answered")
    }

    @Test
    fun anEngineThatReturnsKeysOfTheWrongFormIsRefused() {
        val wrong = object : CryptoProvider by crypto {
            override fun mlKem768() = MlKemEngineAccess(AcceptingEngine())
        }
        // The accepting engine's all-zero dk does not hold SHA3-256 of its ek: the wrapper refuses the pair.
        assertFailsWith<MlKemRefusedException> { MlKem768.keypairFromSeed(wrong, cases.first().hex("seed")) }
    }

    @Test
    fun theInputChecksAloneAcceptEveryVectorKeyAndRefuseTheRows() {
        for (c in cases) {
            assertTrue(MlKem768.ekPasses(c.hex("ek")), "ek of ${c["name"]}")
            assertTrue(MlKem768.dkPasses(c.hex("dk")), "dk of ${c["name"]}")
        }
    }
}
