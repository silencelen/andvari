package io.silencelen.andvari.core.client.passkey

import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A vault record becomes the authenticator's value only when the authenticator can use it: every id in strict
 * base64url, a credential id of 1 to 1023 bytes, a user handle of 1 to 64 bytes, ES256 and a key that parses. Any
 * other record answers null, never a throw, so one bad record never stops a list of them.
 */
class PasskeyRecordToKeyTest {
    private val keyBytes: ByteArray = P256.generate().let { k -> k.pkcs8().also { k.wipe() } }
    private val idBytes = ByteArray(16) { (it * 7 + 1).toByte() }
    private val handleBytes = ByteArray(8) { (it + 40).toByte() }

    private fun record(
        id: String = Bytes.toB64(idBytes), handle: String = Bytes.toB64(handleBytes), alg: Long = -7,
        key: String = Bytes.toB64(keyBytes), rp: String = "example.com",
    ) = PasskeyRecord(
        credentialId = id, rpId = rp, rpName = "Example", userHandle = handle, userName = "ana@example.com",
        userDisplayName = "Ana", alg = alg, privateKey = key, createdAt = 1_000L,
    )

    @Test
    fun aUsableRecord_carriesItsBytes() {
        val k = assertNotNull(record().toKeyRecord())
        assertContentEquals(idBytes, k.credentialId)
        assertContentEquals(handleBytes, k.userHandle)
        assertContentEquals(keyBytes, k.privateKeyPkcs8())
        assertEquals("example.com", k.rpId)
        assertEquals(-7L, k.alg)
    }

    @Test
    fun theIdLengthsAtTheirBounds_areTaken() {
        assertNotNull(record(id = Bytes.toB64(ByteArray(1) { 3 })).toKeyRecord())
        assertNotNull(record(id = Bytes.toB64(ByteArray(1023) { 3 })).toKeyRecord())
        assertNotNull(record(handle = Bytes.toB64(ByteArray(1) { 3 })).toKeyRecord())
        assertNotNull(record(handle = Bytes.toB64(ByteArray(64) { 3 })).toKeyRecord())
    }

    @Test
    fun aCredentialIdOfNoBytesOrOver1023_isNull_and1023IsTaken() {
        assertNull(record(id = "").toKeyRecord())
        assertNull(record(id = Bytes.toB64(ByteArray(1024) { 5 })).toKeyRecord())
        val k = assertNotNull(record(id = Bytes.toB64(ByteArray(1023) { 5 })).toKeyRecord())
        assertEquals(1023, k.credentialId.size)
        k.wipe()
    }

    @Test
    fun everyShapeTheAuthenticatorCannotUse_isNull_neverAThrow() {
        val garbage = Bytes.toB64(ByteArray(40) { 9 })
        val bad = mapOf(
            "empty id" to record(id = ""),
            "id of 1024 bytes" to record(id = Bytes.toB64(ByteArray(1024) { 3 })),
            "id padded" to record(id = Bytes.toB64(idBytes) + "=="),
            "id in the standard alphabet" to record(id = "ab+/cd"),
            "id with a space" to record(id = "Y3Jl ZA"),
            "id of one char too many" to record(id = "Y3JlZ"),
            "id with trailing bits" to record(id = "Y3JlZB"),
            "empty handle" to record(handle = ""),
            "handle of 65 bytes" to record(handle = Bytes.toB64(ByteArray(65) { 3 })),
            "handle not base64url" to record(handle = "dXNl*"),
            "alg -8" to record(alg = -8),
            "alg -257" to record(alg = -257),
            "alg 7" to record(alg = 7),
            "key not base64url" to record(key = "S0VZ.LUJZ"),
            "key empty" to record(key = ""),
            "key that does not parse" to record(key = garbage),
        )
        for ((why, r) in bad) assertNull(r.toKeyRecord(), why)
    }
}
