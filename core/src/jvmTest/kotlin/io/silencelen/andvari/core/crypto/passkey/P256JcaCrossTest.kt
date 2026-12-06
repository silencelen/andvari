package io.silencelen.andvari.core.crypto.passkey

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The passkey vectors and the P-256 signer checked against the JDK's own EC code, used here as a second
 * implementation: JCA verifies the vector signatures, reads the vector PKCS#8, verifies what [P256] signs, and
 * signs what [P256PublicKey.verify] must accept.
 */
class P256JcaCrossTest {
    private val v: JsonObject = Json.parseToJsonElement(readVector("passkey.json")).jsonObject

    private fun JsonObject.b64(key: String): ByteArray = Bytes.fromB64Canonical(getValue(key).jsonPrimitive.content)!!

    private val params = (KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public as ECPublicKey).params

    private fun jcaPublic(x: ByteArray, y: ByteArray) =
        KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, x), BigInteger(1, y)), params))

    private fun fixed32(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b
    }

    @Test
    fun jcaAgreesWithEveryVerifyVectorThatIsWellFormed() {
        for (c in v.getValue("es256Verify").jsonArray.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val der = c.b64("signatureDerB64")
            if (EcdsaSignature.derToRaw(der) == null) continue // not DER: JCA's answer to it is not a contract
            val x = c.b64("xB64")
            val y = c.b64("yB64")
            val jca = runCatching {
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(jcaPublic(x, y))
                    update(c.b64("messageB64"))
                    verify(der)
                }
            }.getOrDefault(false)
            assertEquals(c.getValue("valid").jsonPrimitive.boolean, jca, name)
        }
    }

    @Test
    fun jcaReadsTheVectorPkcs8() {
        val c = v.getValue("pkcs8").jsonArray[0].jsonObject
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(c.b64("pkcs8B64"))) as ECPrivateKey
        assertContentEquals(c.b64("dB64"), fixed32(key.s))
    }

    @Test
    fun jcaVerifiesWhatP256SignsAndTheOtherWayRound() {
        val message = "an assertion's bytes".encodeToByteArray()
        repeat(4) {
            val key = P256.generate()
            val ours = key.sign(message)
            val jcaVerifies = Signature.getInstance("SHA256withECDSA").run {
                initVerify(jcaPublic(key.publicKey.x, key.publicKey.y))
                update(message)
                verify(ours)
            }
            assertTrue(jcaVerifies)
            val jcaKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key.pkcs8()))
            val theirs = Signature.getInstance("SHA256withECDSA").run {
                initSign(jcaKey)
                update(message)
                sign()
            }
            assertTrue(key.publicKey.verify(message, theirs))
            key.wipe()
        }
    }

    @Test
    fun aJcaKeyPairImportsThroughPkcs8WithItsPublicHalf() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val d = fixed32((pair.private as ECPrivateKey).s)
        val w = (pair.public as ECPublicKey).w
        val pkcs8 = P256Pkcs8.encode(d, fixed32(w.affineX), fixed32(w.affineY))
        val key = assertNotNull(P256.fromPkcs8(pkcs8))
        assertEquals(P256PublicKey(fixed32(w.affineX), fixed32(w.affineY)), key.publicKey)
        assertContentEquals(pkcs8, key.pkcs8())
        key.wipe()
    }
}
