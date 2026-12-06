package io.silencelen.andvari.core.crypto.passkey

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Consumes spec/test-vectors/passkey.json: the byte layouts a passkey authenticator writes (COSE_Key,
 * authenticatorData, the signed bytes of an assertion), ECDSA signatures in DER and raw form, the P-256 PKCS#8
 * codec, base64url, and ES256 verify. The file was built by an independent implementation, so these pin "correct",
 * not merely "the engines agree".
 */
class PasskeyVectorTest {
    private val v: JsonObject = Json.parseToJsonElement(readVector("passkey.json")).jsonObject

    private fun JsonObject.b64(key: String): ByteArray = Bytes.fromB64Canonical(getValue(key).jsonPrimitive.content)
        ?: error("vector field $key is not canonical base64url")

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun list(key: String): List<JsonObject> = v.getValue(key).jsonArray.map { it.jsonObject }

    @Test
    fun coseKeyEncodesEachVector() {
        for (c in list("coseKey")) {
            val key = P256PublicKey(c.b64("xB64"), c.b64("yB64"))
            assertEquals(c.text("coseB64"), Bytes.toB64(CoseKey.encodeEs256(key)), c.text("name"))
        }
    }

    @Test
    fun coseKeyParsedBackEqualsTheKey() {
        for (c in list("coseKey")) {
            val parsed = assertNotNull(CoseKey.decodeEs256(c.b64("coseB64")), c.text("name"))
            assertEquals(P256PublicKey(c.b64("xB64"), c.b64("yB64")), parsed, c.text("name"))
            assertContentEquals(c.b64("xB64"), parsed.x, c.text("name"))
            assertContentEquals(c.b64("yB64"), parsed.y, c.text("name"))
        }
    }

    @Test
    fun coseKeyRefusesEveryOtherShape() {
        for (c in list("coseKeyRefused")) {
            assertNull(CoseKey.decodeEs256(c.b64("coseB64")), c.text("why"))
        }
    }

    @Test
    fun authenticatorDataBuildsEachVector() {
        for (c in list("authenticatorData")) {
            val name = c.text("name")
            val hash = AuthenticatorData.rpIdHash(c.text("rpId"))
            assertContentEquals(c.b64("rpIdHashB64"), hash, name)
            val attested = if ("aaguidB64" in c) {
                AttestedCredentialData(c.b64("aaguidB64"), c.b64("credentialIdB64"), c.b64("coseKeyB64"))
            } else {
                null
            }
            val built = AuthenticatorData.build(hash, c.getValue("flags").jsonPrimitive.int, c.getValue("signCount").jsonPrimitive.long, attested)
            assertEquals(c.text("authenticatorDataB64"), Bytes.toB64(built), name)
        }
    }

    @Test
    fun authenticatorDataRefusesInconsistentInputs() {
        val hash = AuthenticatorData.rpIdHash("example.com")
        val cose = Bytes.fromB64Canonical(list("coseKey")[0].text("coseB64"))!!
        val attested = AttestedCredentialData(ByteArray(16), ByteArray(16) { it.toByte() }, cose)
        for (c in list("authenticatorDataRefused")) {
            val withAttested = c.getValue("attested").jsonPrimitive.boolean
            assertFailsWith<IllegalArgumentException>(c.text("why")) {
                AuthenticatorData.build(hash, c.getValue("flags").jsonPrimitive.int, c.getValue("signCount").jsonPrimitive.long, if (withAttested) attested else null)
            }
        }
    }

    @Test
    fun attestedCredentialDataRefusesWrongSizes() {
        val cose = Bytes.fromB64Canonical(list("coseKey")[0].text("coseB64"))!!
        assertFailsWith<IllegalArgumentException> { AttestedCredentialData(ByteArray(15), ByteArray(16), cose) }
        assertFailsWith<IllegalArgumentException> { AttestedCredentialData(ByteArray(16), ByteArray(0), cose) }
        assertFailsWith<IllegalArgumentException> { AttestedCredentialData(ByteArray(16), ByteArray(1024), cose) }
        assertFailsWith<IllegalArgumentException> { AttestedCredentialData(ByteArray(16), ByteArray(16), ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { AuthenticatorData.build(ByteArray(31), AuthenticatorData.FLAG_UP, 0, null) }
    }

    @Test
    fun attestedCredentialDataTakesOnlyACoseKeyThatDecodes() {
        for (c in list("coseKeyRefused")) {
            assertFailsWith<IllegalArgumentException>(c.text("why")) {
                AttestedCredentialData(ByteArray(16), ByteArray(16), c.b64("coseB64"))
            }
        }
        assertFailsWith<IllegalArgumentException> { AttestedCredentialData(ByteArray(16), ByteArray(16), byteArrayOf(1)) }
        for (c in list("coseKey")) AttestedCredentialData(ByteArray(16), ByteArray(16), c.b64("coseB64"))
    }

    @Test
    fun aWellFormedKeyWithAnotherOnCurvePointIsRefused() {
        for (c in list("pkcs8PairRefused")) {
            val parts = assertNotNull(P256Pkcs8.decode(c.b64("pkcs8B64")), c.text("why"))
            assertContentEquals(c.b64("xB64"), parts.x, c.text("why"))
            assertContentEquals(c.b64("yB64"), parts.y, c.text("why"))
            parts.d.fill(0)
            assertNull(P256.fromPkcs8(c.b64("pkcs8B64")), c.text("why"))
        }
    }

    @Test
    fun aPlatformSignatureIsPassedOnOnlyWhenItIsStrictDer() {
        for (c in list("derRaw")) {
            val der = c.b64("derB64")
            assertContentEquals(der, P256.checkedSignature(der), c.text("name"))
        }
        for (c in list("derRefused")) {
            assertFailsWith<IllegalStateException>(c.text("why")) { P256.checkedSignature(c.b64("derB64")) }
        }
        for (c in list("derRaw")) {
            assertFailsWith<IllegalStateException>(c.text("name")) { P256.checkedSignature(c.b64("rawB64")) }
        }
    }

    @Test
    fun clientDataHashAndSignedBytes() {
        val c = v.getValue("clientData").jsonObject
        val hash = ClientData.hash(c.b64("clientDataJsonB64"))
        assertEquals(c.text("clientDataHashB64"), Bytes.toB64(hash))
        assertEquals(c.text("signedBytesB64"), Bytes.toB64(ClientData.signedBytes(c.b64("authenticatorDataB64"), hash)))
        assertFailsWith<IllegalArgumentException> { ClientData.signedBytes(c.b64("authenticatorDataB64"), ByteArray(31)) }
        assertFailsWith<IllegalArgumentException> { ClientData.signedBytes(ByteArray(36), hash) }
    }

    @Test
    fun derAndRawConvertBothWays() {
        for (c in list("derRaw")) {
            val name = c.text("name")
            assertEquals(c.text("rawB64"), Bytes.toB64(assertNotNull(EcdsaSignature.derToRaw(c.b64("derB64")), name)), name)
            assertEquals(c.text("derB64"), Bytes.toB64(assertNotNull(EcdsaSignature.rawToDer(c.b64("rawB64")), name)), name)
        }
    }

    @Test
    fun derRefusesEveryNonCanonicalForm() {
        for (c in list("derRefused")) {
            assertNull(EcdsaSignature.derToRaw(c.b64("derB64")), c.text("why"))
        }
        for (c in list("rawRefused")) {
            assertNull(EcdsaSignature.rawToDer(c.b64("rawB64")), c.text("why"))
        }
    }

    @Test
    fun pkcs8EncodesAndDecodesTheVector() {
        for (c in list("pkcs8")) {
            val name = c.text("name")
            assertEquals(c.text("pkcs8B64"), Bytes.toB64(P256Pkcs8.encode(c.b64("dB64"), c.b64("xB64"), c.b64("yB64"))), name)
            val parts = assertNotNull(P256Pkcs8.decode(c.b64("pkcs8B64")), name)
            assertContentEquals(c.b64("dB64"), parts.d, name)
            assertContentEquals(c.b64("xB64"), parts.x, name)
            assertContentEquals(c.b64("yB64"), parts.y, name)
        }
    }

    @Test
    fun pkcs8RefusesOtherShapes() {
        for (c in list("pkcs8Refused")) {
            assertNull(P256Pkcs8.decode(c.b64("pkcs8B64")), c.text("why"))
            assertNull(P256.fromPkcs8(c.b64("pkcs8B64")), c.text("why"))
        }
    }

    @Test
    fun theVectorKeyImportsAndExportsTheSameBytes() {
        val c = list("pkcs8")[0]
        val key = assertNotNull(P256.fromPkcs8(c.b64("pkcs8B64")))
        assertContentEquals(c.b64("pkcs8B64"), key.pkcs8())
        assertEquals(P256PublicKey(c.b64("xB64"), c.b64("yB64")), key.publicKey)
        key.wipe()
    }

    @Test
    fun aKeyWhosePublicHalfIsNotItsOwnIsRefused() {
        val c = list("pkcs8")[0]
        // The pattern key of the COSE vectors is not the public half of the vector's private key.
        val other = list("coseKey")[1]
        val mixed = P256Pkcs8.encode(c.b64("dB64"), other.b64("xB64"), other.b64("yB64"))
        assertNull(P256.fromPkcs8(mixed))
    }

    @Test
    fun es256VerifyMatchesEachVector() {
        for (c in list("es256Verify")) {
            val key = P256PublicKey(c.b64("xB64"), c.b64("yB64"))
            assertEquals(c.getValue("valid").jsonPrimitive.boolean, key.verify(c.b64("messageB64"), c.b64("signatureDerB64")), c.text("name"))
        }
    }

    @Test
    fun signThenVerifyRoundTrip() {
        val message = Bytes.fromB64Canonical(v.getValue("clientData").jsonObject.text("signedBytesB64"))!!
        repeat(4) {
            val key = P256.generate()
            val signature = key.sign(message)
            assertNotNull(EcdsaSignature.derToRaw(signature))
            assertTrue(key.publicKey.verify(message, signature))
            val changed = message.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            assertEquals(false, key.publicKey.verify(changed, signature))
            assertEquals(key.publicKey, CoseKey.decodeEs256(CoseKey.encodeEs256(key.publicKey)))
            val again = assertNotNull(P256.fromPkcs8(key.pkcs8()))
            assertTrue(key.publicKey.verify(message, again.sign(message)))
            key.wipe()
            again.wipe()
            assertFailsWith<IllegalStateException> { key.sign(message) }
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    @Test
    fun base64urlWithoutPadding() {
        for (c in list("base64url")) {
            val bytes = c.text("bytesHex").hexToByteArray()
            assertEquals(c.text("text"), Bytes.toB64(bytes))
            assertContentEquals(bytes, Bytes.fromB64Canonical(c.text("text")))
        }
        for (t in (v.getValue("base64urlRefused") as JsonArray)) {
            assertNull(Bytes.fromB64Canonical(t.jsonPrimitive.content), t.jsonPrimitive.content)
        }
    }
}
