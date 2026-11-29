package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [FaceIdFrame]: the bytes Apple's ECIES seals, which bind the associated data that ECIES itself does not take. */
class FaceIdFrameTest {
    private val crypto = createCryptoProvider()
    private val aad = "andvari/ovh|quick-unlock|https://vault.example|user-1".encodeToByteArray()
    private val secret = ByteArray(32) { (it + 1).toByte() }

    /**
     * The attack: a frame that does not carry the digest of the associated data, so a record bound to one account
     * would open for another. The frame is the version, SHA-256 of the associated data, then the secret, 65 bytes; the
     * secret lent to it is only read.
     */
    @Test fun theFrameIsTheVersionTheDigestOfTheAssociatedDataAndTheSecret() {
        val lent = secret.copyOf()
        val frame = assertNotNull(FaceIdFrame.frame(FaceIdFrame.digest(crypto, aad), lent))
        assertEquals(FaceIdFrame.SIZE, frame.size)
        assertEquals(65, frame.size)
        assertEquals(FaceIdFrame.VERSION, frame[0])
        assertContentEquals(crypto.sha256(aad), frame.copyOfRange(1, 33))
        assertContentEquals(secret, frame.copyOfRange(33, 65))
        assertContentEquals(secret, lent, "the lent secret is neither zeroed nor changed")
        assertNull(FaceIdFrame.frame(FaceIdFrame.digest(crypto, aad), ByteArray(31)), "only the account's 32-byte key is framed")
        assertNull(FaceIdFrame.frame(ByteArray(31), lent), "only a whole digest")
    }

    /**
     * The attack: the decrypted bytes left behind in memory (an old path's opened key was never zeroed). Unframing
     * consumes what it is handed: it is zero afterwards, whether it opened or not, and the secret is a new array.
     */
    @Test fun unframingZeroesWhatItWasHandedWhetherItOpensOrNot() {
        val plain = assertNotNull(FaceIdFrame.frame(FaceIdFrame.digest(crypto, aad), secret))
        val out = assertNotNull(FaceIdFrame.unframe(crypto, plain, aad))
        assertContentEquals(secret, out)
        assertNotSame(plain, out)
        assertTrue(plain.all { it == 0.toByte() }, "the buffer it opened is zero")
        val refused = assertNotNull(FaceIdFrame.frame(FaceIdFrame.digest(crypto, aad), secret))
        assertNull(FaceIdFrame.unframe(crypto, refused, "another".encodeToByteArray()))
        assertTrue(refused.all { it == 0.toByte() }, "the buffer it refused is zero too")
    }
}
