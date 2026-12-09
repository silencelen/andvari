package io.silencelen.andvari.core.client.passkey

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PrivateKey
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.passkey.AuthenticatorData
import io.silencelen.andvari.core.crypto.passkey.Cbor
import io.silencelen.andvari.core.crypto.passkey.CborValue
import io.silencelen.andvari.core.crypto.passkey.ClientData
import io.silencelen.andvari.core.crypto.passkey.CoseKey
import io.silencelen.andvari.core.crypto.passkey.P256Pkcs8
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The authenticator's create and get: the attestation object it writes, the flags it sets, when it declines, and
 * that it never signs for a site other than the record's own. The known answers come from the "authenticator"
 * section of spec/test-vectors/passkey.json, built by an independent implementation.
 */
class PasskeyAuthenticatorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("passkey.json")).jsonObject.getValue("authenticator").jsonObject

    private fun JsonObject.b64(key: String): ByteArray = Bytes.fromB64Canonical(getValue(key).jsonPrimitive.content)
        ?: error("vector field $key is not canonical base64url")

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private val rpId = "example.com"
    private val es256 = listOf(PublicKeyCredentialParam("public-key", -7))
    private val hash = ByteArray(32) { it.toByte() }
    private val user = ByteArray(16) { (0xB0 + it).toByte() }

    private fun createRequest(
        rp: String = rpId,
        params: List<PublicKeyCredentialParam> = es256,
        exclude: List<ByteArray> = emptyList(),
        verified: Boolean = true,
        userHandle: ByteArray = user,
        clientDataHash: ByteArray = hash,
    ) = PasskeyCreateRequest(rp, "Example", userHandle, "sam", "Sam", params, exclude, clientDataHash, verified)

    private fun created(request: PasskeyCreateRequest = createRequest()): PasskeyCreateOutcome.Created =
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, request, emptyList()))

    private fun record(rp: String = rpId, id: ByteArray = ByteArray(16) { 7 }, alg: Long = -7, pkcs8: ByteArray? = null): PasskeyKeyRecord {
        val key = pkcs8 ?: P256.generate().let { k -> k.pkcs8().also { k.wipe() } }
        return PasskeyKeyRecord(id, rp, user, key, alg)
    }

    private fun getRequest(rp: String = rpId, allow: List<ByteArray> = emptyList(), verified: Boolean = true) =
        PasskeyGetRequest(rp, allow, hash, verified)

    /** The COSE key inside the attested credential data of a creation's authenticator data. */
    private fun coseKeyOf(authData: ByteArray): P256PublicKey {
        val idLength = ((authData[53].toInt() and 0xFF) shl 8) or (authData[54].toInt() and 0xFF)
        return assertNotNull(CoseKey.decodeEs256(authData.copyOfRange(55 + idLength, authData.size)))
    }

    @Test
    fun createWritesANoneAttestationWithTheRightAuthenticatorData() {
        val c = created()
        val decoded = assertIs<CborValue.Map>(Cbor.decode(c.attestationObject))
        val byKey = decoded.entries.associate { (k, value) -> assertIs<CborValue.Text>(k).value to value }
        assertEquals(setOf("fmt", "attStmt", "authData"), byKey.keys)
        assertEquals(CborValue.Text("none"), byKey["fmt"])
        assertEquals(CborValue.Map(emptyList()), byKey["attStmt"])
        val authData = assertIs<CborValue.Bytes>(byKey["authData"]).value
        assertContentEquals(c.authenticatorData, authData)

        assertEquals(37 + 16 + 2 + 16 + 77, authData.size)
        assertContentEquals(AuthenticatorData.rpIdHash(rpId), authData.copyOfRange(0, 32))
        assertEquals(0x5D, authData[32].toInt() and 0xFF) // UP UV BE BS AT
        assertContentEquals(ByteArray(4), authData.copyOfRange(33, 37))
        assertContentEquals(Bytes.fromHexLower("6d7d2a6603b5451a8df2548cef2f342a"), authData.copyOfRange(37, 53))
        assertContentEquals(PasskeyAuthenticator.AAGUID, authData.copyOfRange(37, 53))
        assertContentEquals(byteArrayOf(0, 16), authData.copyOfRange(53, 55))
        assertContentEquals(c.record.credentialId, authData.copyOfRange(55, 71))
        assertEquals(c.publicKey, coseKeyOf(authData))

        assertEquals(rpId, c.record.rpId)
        assertContentEquals(user, c.record.userHandle)
        assertEquals(-7L, c.record.alg)
        assertEquals(c.publicKey, assertNotNull(P256.fromPkcs8(c.record.privateKeyPkcs8())).publicKey)
    }

    @Test
    fun eachCreationHasAFreshKeyAndId() {
        val a = created()
        val b = created()
        assertTrue(!a.record.credentialId.contentEquals(b.record.credentialId))
        assertTrue(a.publicKey != b.publicKey)
    }

    @Test
    fun uvIsSetOnlyWhenThePersonWasVerifiedForThisRequest() {
        assertEquals(0x5D, created(createRequest(verified = true)).authenticatorData[32].toInt() and 0xFF)
        assertEquals(0x59, created(createRequest(verified = false)).authenticatorData[32].toInt() and 0xFF)
        val r = record()
        val yes = assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(verified = true), r))
        val no = assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(verified = false), r))
        assertEquals(0x1D, yes.authenticatorData[32].toInt() and 0xFF) // UP UV BE BS
        assertEquals(0x19, no.authenticatorData[32].toInt() and 0xFF) // UP BE BS
        for (s in listOf(yes, no)) {
            assertEquals(37, s.authenticatorData.size)
            assertContentEquals(AuthenticatorData.rpIdHash(rpId), s.authenticatorData.copyOfRange(0, 32))
            assertContentEquals(ByteArray(4), s.authenticatorData.copyOfRange(33, 37))
        }
    }

    @Test
    fun aCreationNotYetBackedUp_clearsOnlyBs_andLeavesTheRestOfTheAuthenticatorDataAsItWas() {
        for (verified in listOf(true, false)) {
            val request = createRequest(verified = verified)
            val id = ByteArray(16) { (0x40 + it).toByte() }
            val usual = assertIs<PasskeyCreateOutcome.Created>(
                PasskeyAuthenticator.create(request, emptyList(), id, assertNotNull(P256.fromPkcs8(v.b64("pkcs8B64")))),
            ).authenticatorData
            val waiting = assertIs<PasskeyCreateOutcome.Created>(
                PasskeyAuthenticator.create(request, emptyList(), id, assertNotNull(P256.fromPkcs8(v.b64("pkcs8B64"))), backedUp = false),
            ).authenticatorData
            assertEquals(usual.size, waiting.size)
            val usualFlags = usual[32].toInt() and 0xFF
            val waitingFlags = waiting[32].toInt() and 0xFF
            assertEquals(AuthenticatorData.FLAG_BE or AuthenticatorData.FLAG_BS, usualFlags and (AuthenticatorData.FLAG_BE or AuthenticatorData.FLAG_BS))
            assertEquals(AuthenticatorData.FLAG_BE, waitingFlags and (AuthenticatorData.FLAG_BE or AuthenticatorData.FLAG_BS))
            assertEquals(usualFlags and AuthenticatorData.FLAG_BS.inv(), waitingFlags, "no other flag changes")
            assertContentEquals(usual.copyOfRange(0, 32), waiting.copyOfRange(0, 32))
            assertContentEquals(usual.copyOfRange(33, usual.size), waiting.copyOfRange(33, waiting.size), "the same counter and attested data")
        }
        val fresh = assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(), emptyList(), backedUp = false))
        assertEquals(0x4D, fresh.authenticatorData[32].toInt() and 0xFF) // UP UV BE AT
    }

    @Test
    fun theCreatedKeyVerifiesAGetSignature() {
        val c = created()
        val out = assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(), c.record))
        val key = coseKeyOf(c.authenticatorData)
        assertTrue(key.verify(ClientData.signedBytes(out.authenticatorData, hash), out.signature))
        assertTrue(!key.verify(ClientData.signedBytes(out.authenticatorData, ByteArray(32)), out.signature))
        assertContentEquals(c.record.credentialId, out.credentialId)
        assertContentEquals(user, out.userHandle)
    }

    @Test
    fun aCreationWithoutEs256IsDeclined() {
        val offers = listOf(
            emptyList(),
            listOf(PublicKeyCredentialParam("public-key", -8), PublicKeyCredentialParam("public-key", -257)),
            listOf(PublicKeyCredentialParam("other", -7)),
        )
        for (params in offers) {
            assertSame(PasskeyCreateOutcome.NotSupported, PasskeyAuthenticator.create(crypto, createRequest(params = params), emptyList()))
        }
        val mixed = listOf(PublicKeyCredentialParam("public-key", -8), PublicKeyCredentialParam("public-key", -7))
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(params = mixed), emptyList()))
    }

    @Test
    fun aCreationIsDeclinedWhenTheCallersRecordIsExcluded() {
        val id = ByteArray(16) { 9 }
        val mine = record(id = id)
        val listed = listOf(ByteArray(16) { 1 }, id.copyOf())
        assertSame(PasskeyCreateOutcome.Excluded, PasskeyAuthenticator.create(crypto, createRequest(exclude = listed), listOf(mine)))
        // The listed id belongs to another site's record: that is no reason to decline here.
        val elsewhere = record(rp = "other.example", id = id)
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(exclude = listed), listOf(elsewhere)))
        // A list that names none of the caller's records.
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(exclude = listOf(ByteArray(16))), listOf(mine)))
    }

    @Test
    fun aRecordIsNeverSignedWithForAnRpIdThatDiffersByOneCharacter() {
        val r = record(rp = "example.com")
        for (asked in listOf("Example.com", "example.com.", "www.example.com", "xample.com", "example.co", "example.com ")) {
            assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(PasskeyGetRequest(asked, emptyList(), hash, true), r), asked)
            assertTrue(PasskeyAuthenticator.candidates(PasskeyGetRequest(asked, emptyList(), hash, true), listOf(r)).isEmpty(), asked)
        }
        // An empty rpId is a malformed request, not a mismatch (see anEmptyRpIdIsTheSameFaultInCreateAndGet).
        assertTrue(PasskeyAuthenticator.candidates(PasskeyGetRequest("", emptyList(), hash, true), listOf(r)).isEmpty())
        val upper = record(rp = "Example.com")
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(), upper))
        assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(), r))
    }

    @Test
    fun anEmptyAllowListPicksAmongTheCallersRecordsForThatRpId() {
        val a = record(id = ByteArray(16) { 1 })
        val b = record(id = ByteArray(16) { 2 })
        val otherSite = record(rp = "example.org", id = ByteArray(16) { 3 })
        val otherAlg = record(id = ByteArray(16) { 4 }, alg = -8)
        val all = listOf(a, otherSite, b, otherAlg)
        assertEquals(listOf(a, b), PasskeyAuthenticator.candidates(getRequest(), all))
        assertEquals(listOf(b), PasskeyAuthenticator.candidates(getRequest(allow = listOf(ByteArray(16) { 2 }, ByteArray(16) { 3 })), all))
        assertTrue(PasskeyAuthenticator.candidates(getRequest(allow = listOf(ByteArray(16) { 5 })), all).isEmpty())
        // A record the caller chose against the allow list, or of an algorithm other than ES256, is not signed with.
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(allow = listOf(ByteArray(16) { 2 })), a))
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(), otherAlg))
    }

    @Test
    fun aRecordWhoseKeyCannotBeReadIsNotSignedWith() {
        assertSame(PasskeyGetOutcome.UnusableKey, PasskeyAuthenticator.get(getRequest(), record(pkcs8 = byteArrayOf(1, 2, 3))))
    }

    @Test
    fun malformedRequestsAreRefused() {
        fun fault(r: PasskeyCreateRequest) = assertIs<PasskeyCreateOutcome.Invalid>(PasskeyAuthenticator.create(crypto, r, emptyList())).fault
        assertEquals(PasskeyRequestFault.USER_HANDLE_SIZE, fault(createRequest(userHandle = ByteArray(0))))
        assertEquals(PasskeyRequestFault.USER_HANDLE_SIZE, fault(createRequest(userHandle = ByteArray(65))))
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(userHandle = ByteArray(64)), emptyList()))
        assertEquals(PasskeyRequestFault.CLIENT_DATA_HASH_SIZE, fault(createRequest(clientDataHash = ByteArray(31))))
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, fault(createRequest(rp = "")))
        val g = PasskeyAuthenticator.get(PasskeyGetRequest(rpId, emptyList(), ByteArray(33), true), record())
        assertEquals(PasskeyRequestFault.CLIENT_DATA_HASH_SIZE, assertIs<PasskeyGetOutcome.Invalid>(g).fault)
    }

    @Test
    fun anEmptyRpIdIsTheSameFaultInCreateAndGet() {
        val create = assertIs<PasskeyCreateOutcome.Invalid>(PasskeyAuthenticator.create(crypto, createRequest(rp = ""), emptyList()))
        val get = assertIs<PasskeyGetOutcome.Invalid>(PasskeyAuthenticator.get(getRequest(rp = ""), record()))
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, create.fault)
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, get.fault)
        // With a wrong hash as well, both name the empty rpId first.
        val createBoth = PasskeyAuthenticator.create(crypto, createRequest(rp = "", clientDataHash = ByteArray(31)), emptyList())
        val getBoth = PasskeyAuthenticator.get(PasskeyGetRequest("", emptyList(), ByteArray(31), true), record())
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, assertIs<PasskeyCreateOutcome.Invalid>(createBoth).fault)
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, assertIs<PasskeyGetOutcome.Invalid>(getBoth).fault)
    }

    @Test
    fun aRecordTakesOnlyACredentialIdOf1To1023Bytes() {
        for (size in listOf(0, 1024, 4096)) {
            val e = assertFailsWith<IllegalArgumentException>("$size") { record(id = ByteArray(size)) }
            assertEquals("a credential id is 1 to 1023 bytes", e.message, "$size")
        }
        for (size in listOf(1, 16, 1023)) {
            val r = record(id = ByteArray(size) { 5 })
            assertContentEquals(ByteArray(size) { 5 }, r.credentialId, "$size")
            assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(allow = listOf(ByteArray(size) { 5 })), r), "$size")
        }
    }

    @Test
    fun anEmptyEntryInTheAllowOrExcludeListMatchesNoRecord() {
        val r = record()
        val emptyEntry = listOf(ByteArray(0))
        assertTrue(PasskeyAuthenticator.candidates(getRequest(allow = emptyEntry), listOf(r)).isEmpty())
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(allow = emptyEntry), r))
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(exclude = emptyEntry), listOf(r)))
    }

    @Test
    fun aNonAsciiRpIdIsComparedAndHashedExactlyAsGiven() {
        val composed = "b${Char(0xFC)}cher.example" // u with diaeresis as one code point
        val decomposed = "bu${Char(0x308)}cher.example" // u, then a combining diaeresis
        val punycode = "xn--bcher-kva.example"
        val c = created(createRequest(rp = composed))
        assertEquals(composed, c.record.rpId)
        // The rpId hash is SHA-256 of the UTF-8 bytes as given, with no case, form or IDNA change.
        assertContentEquals(ClientData.hash(composed.encodeToByteArray()), c.authenticatorData.copyOfRange(0, 32))
        for (asked in listOf(decomposed, punycode, composed.uppercase())) {
            assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(rp = asked), c.record), asked)
            assertTrue(PasskeyAuthenticator.candidates(getRequest(rp = asked), listOf(c.record)).isEmpty(), asked)
        }
        val signed = assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(rp = composed), c.record))
        assertContentEquals(ClientData.hash(composed.encodeToByteArray()), signed.authenticatorData.copyOfRange(0, 32))
    }

    @Test
    fun aVeryLongRpIdIsTakenAsGivenAndMatchedExactly() {
        val long = "a".repeat(100_000) + ".example"
        val c = created(createRequest(rp = long))
        assertEquals(long, c.record.rpId)
        assertContentEquals(AuthenticatorData.rpIdHash(long), c.authenticatorData.copyOfRange(0, 32))
        assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(rp = long), c.record))
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(rp = long.dropLast(1)), c.record))
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(rp = long + "x"), c.record))
    }

    @Test
    fun largeAllowAndExcludeListsAreReadWhole() {
        val mine = record(id = ByteArray(16) { 9 })
        // 20,000 distinct ids, none of them the record's (bytes 4 to 15 are 0x55).
        val others = List(20_000) { i -> ByteArray(16) { b -> if (b < 4) (i shr (8 * b)).toByte() else 0x55 } }
        val withMine = others + listOf(mine.credentialId)
        assertIs<PasskeyCreateOutcome.Created>(PasskeyAuthenticator.create(crypto, createRequest(exclude = others), listOf(mine)))
        assertSame(PasskeyCreateOutcome.Excluded, PasskeyAuthenticator.create(crypto, createRequest(exclude = withMine), listOf(mine)))
        assertTrue(PasskeyAuthenticator.candidates(getRequest(allow = others), listOf(mine)).isEmpty())
        assertSame(PasskeyGetOutcome.NotAllowed, PasskeyAuthenticator.get(getRequest(allow = others), mine))
        assertEquals(listOf(mine), PasskeyAuthenticator.candidates(getRequest(allow = withMine), listOf(mine)))
        assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(getRequest(allow = withMine), mine))
    }

    @Test
    fun anotherCurvesKeyIsNotSignedWith() {
        val k1 = assertNotNull(Bytes.fromHexLower(SECP256K1_PKCS8))
        val p384 = assertNotNull(Bytes.fromHexLower(P384_PKCS8))
        // secp256k1's scalar and point put into the P-256 shape: the shape reads, the pair check refuses it.
        val wrapped = P256Pkcs8.encode(k1.copyOfRange(33, 65), k1.copyOfRange(k1.size - 64, k1.size - 32), k1.copyOfRange(k1.size - 32, k1.size))
        for ((name, pkcs8) in listOf("secp256k1" to k1, "P-384" to p384, "secp256k1 in the P-256 shape" to wrapped)) {
            assertSame(PasskeyGetOutcome.UnusableKey, PasskeyAuthenticator.get(getRequest(), record(pkcs8 = pkcs8)), name)
        }
    }

    @Test
    fun aSignatureThatIsNotStrictDerThrowsAFixedMessageAndTheKeyIsWiped() {
        val r = record()
        var used: P256PrivateKey? = null
        val e = assertFailsWith<IllegalStateException> {
            PasskeyAuthenticator.get(getRequest(), r) { key, message ->
                used = key
                // A platform answer with one byte too many, put through the same check every platform answer passes.
                P256.checkedSignature(key.sign(message) + byteArrayOf(0))
            }
        }
        assertEquals("the platform's signature is not strict DER", e.message)
        val wiped = assertFailsWith<IllegalStateException> { assertNotNull(used).sign(hash) }
        assertEquals("the key was wiped", wiped.message)
    }

    /** Throwaway test keys of other curves, as PKCS#8 DER written by OpenSSL. */
    private val SECP256K1_PKCS8 =
        "308184020100301006072a8648ce3d020106052b8104000a046d306b020101042075cf7a92bece2aad47bc4c1116caf7310dd09a602fdf480f" +
            "e6aa675e87dfb26fa144034200047b34c0d229719ee9b723c1a52bf13d7af4365d67859d2ba18f0b9d3160cc8de0f127cb5b6834c0e177" +
            "4e620aca068e3e87e36912b0240625b2187352dfbca531"
    private val P384_PKCS8 =
        "3081b6020100301006072a8648ce3d020106052b8104002204819e30819b0201010430d0918e9b40583d6a24942ae23385ed425321ec3864" +
            "cf884b18330d65889d452279ca1ae5b78df3708b350749aab0779ba1640362000440b3f0abbdaf0a0acf4998f4837120635be5419944f1fd" +
            "5cbbada8fb28f1c5e0752da02510a3b6cbab5bf1a7bb80b5030e84f362d40cb781bc1a7add385faadcc808c56d06aa0907575b729b901cf8" +
            "3e1a367a3d7d542240b4203d7a50ed9399"

    @Test
    fun createMatchesTheKnownAnswers() {
        val exclude = emptyList<ByteArray>()
        for (c in v.getValue("create").jsonArray.map { it.jsonObject }) {
            val name = c.text("name")
            val cdj = v.b64("createClientDataJsonB64")
            assertContentEquals(c.b64("clientDataHashB64"), ClientData.hash(cdj), name)
            val request = PasskeyCreateRequest(
                v.text("rpId"), "Example", v.b64("userHandleB64"), "sam", null, es256, exclude, ClientData.hash(cdj),
                c.getValue("userVerified").jsonPrimitive.boolean,
            )
            val out = assertIs<PasskeyCreateOutcome.Created>(
                PasskeyAuthenticator.create(request, emptyList(), v.b64("credentialIdB64"), assertNotNull(P256.fromPkcs8(v.b64("pkcs8B64")))),
                name,
            )
            assertEquals(c.getValue("flags").jsonPrimitive.int, out.authenticatorData[32].toInt() and 0xFF, name)
            assertEquals(c.text("authenticatorDataB64"), Bytes.toB64(out.authenticatorData), name)
            assertEquals(c.text("attestationObjectB64"), Bytes.toB64(out.attestationObject), name)
            assertEquals(v.text("publicKeySpkiB64"), Bytes.toB64(out.publicKeySpki()), name)
            assertEquals(v.text("aaguidB64"), Bytes.toB64(PasskeyAuthenticator.AAGUID), name)
            assertContentEquals(v.b64("pkcs8B64"), out.record.privateKeyPkcs8(), name)
            assertEquals(c.text("registrationResponseJson"), PasskeyResponseJson.registration(out, cdj), name)
        }
    }

    @Test
    fun getMatchesTheKnownAnswersAndItsSignatureVerifies() {
        val r = PasskeyKeyRecord(v.b64("credentialIdB64"), v.text("rpId"), v.b64("userHandleB64"), v.b64("pkcs8B64"), -7)
        val publicKey = assertNotNull(P256.fromPkcs8(v.b64("pkcs8B64"))).publicKey
        for (c in v.getValue("get").jsonArray.map { it.jsonObject }) {
            val name = c.text("name")
            val cdj = v.b64("getClientDataJsonB64")
            assertContentEquals(c.b64("clientDataHashB64"), ClientData.hash(cdj), name)
            val request = PasskeyGetRequest(v.text("rpId"), listOf(v.b64("credentialIdB64")), ClientData.hash(cdj), c.getValue("userVerified").jsonPrimitive.boolean)
            val out = assertIs<PasskeyGetOutcome.Signed>(PasskeyAuthenticator.get(request, r), name)
            assertEquals(c.getValue("flags").jsonPrimitive.int, out.authenticatorData[32].toInt() and 0xFF, name)
            assertEquals(c.text("authenticatorDataB64"), Bytes.toB64(out.authenticatorData), name)
            val signed = ClientData.signedBytes(out.authenticatorData, ClientData.hash(cdj))
            assertTrue(publicKey.verify(signed, out.signature), name)
            // The fixed signature of the vector verifies too, and the response JSON carries it in the fixed shape.
            assertTrue(publicKey.verify(signed, c.b64("signatureDerB64")), name)
            val fixed = PasskeyGetOutcome.Signed(out.credentialId, out.authenticatorData, c.b64("signatureDerB64"), out.userHandle)
            assertEquals(c.text("authenticationResponseJson"), PasskeyResponseJson.authentication(fixed, cdj), name)
        }
    }
}
