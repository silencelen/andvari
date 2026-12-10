package io.silencelen.andvari.core.crypto

import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Bouncy Castle's private-key object holds its own copies of the seed and the expanded key. The engine destroys every
 * such object it makes as soon as the operation ends, when it succeeds and when Bouncy Castle throws, so the object's
 * own copies are wiped then instead of being left for garbage collection. Bouncy Castle also makes working copies of
 * its own inside key making and decapsulation (among them an encoded copy of the whole decapsulation key, copies of
 * the two seed halves, and the decoded secret vector of decapsulation), which the code cannot reach to wipe and which
 * are left to garbage collection; these tests do not cover them.
 */
class BouncyCastleMlKemWipeTest {
    private val params = MLKEMParameters.ml_kem_768
    private val seed = ByteArray(64) { (it * 7 + 1).toByte() }
    private val m = ByteArray(32) { (it * 3 + 5).toByte() }

    /** A private key that throws when its encoding is asked for, once [fail] is set after it was made. */
    private class FailingKey(params: MLKEMParameters, key: ByteArray) : MLKEMPrivateKeyParameters(params, key) {
        var fail = false

        override fun getEncoded(): ByteArray = if (fail) throw IllegalStateException("engine") else super.getEncoded()
    }

    /** An engine whose private keys are made through the test, which keeps each one in [made]. */
    private fun recording(made: MutableList<MLKEMPrivateKeyParameters>, failing: Boolean = false) =
        BouncyCastleMlKemEngine { key -> FailingKey(params, key).also { it.fail = failing; made += it } }

    @Test
    fun theKeyMadeForAKeyPairIsDestroyedOnceItsEncodingsAreTaken() {
        val made = mutableListOf<MLKEMPrivateKeyParameters>()
        val pair = recording(made).keypairFromSeed(seed)
        assertEquals(1, made.size)
        assertTrue(made.single().isDestroyed)
        // The encodings were taken before the wipe: they are the key's own, not zeros.
        val untouched = MLKEMPrivateKeyParameters(params, seed)
        assertContentEquals(untouched.publicKey, pair.publicKey)
        assertContentEquals(untouched.encoded, pair.privateKey)
        assertFalse(pair.privateKey.all { it == 0.toByte() })
    }

    @Test
    fun theKeyMadeForAKeyPairIsDestroyedWhenBouncyCastleThrows() {
        val made = mutableListOf<MLKEMPrivateKeyParameters>()
        assertFailsWith<IllegalStateException> { recording(made, failing = true).keypairFromSeed(seed) }
        assertEquals(1, made.size)
        assertTrue(made.single().isDestroyed)
    }

    @Test
    fun theKeyMadeForADecapsulationIsDestroyedOnceTheSecretIsOut() {
        val pair = BouncyCastleMlKem.keypairFromSeed(seed)
        val sent = BouncyCastleMlKem.encaps(pair.publicKey, m)
        val made = mutableListOf<MLKEMPrivateKeyParameters>()
        val ss = recording(made).decaps(pair.privateKey, sent.ciphertext)
        assertContentEquals(sent.sharedSecret, ss)
        assertEquals(1, made.size)
        assertTrue(made.single().isDestroyed)
    }

    @Test
    fun theKeyMadeForADecapsulationIsDestroyedWhenBouncyCastleThrows() {
        val pair = BouncyCastleMlKem.keypairFromSeed(seed)
        val made = mutableListOf<MLKEMPrivateKeyParameters>()
        // Bouncy Castle refuses a ciphertext of the wrong length after the key is made.
        assertFailsWith<IllegalArgumentException> { recording(made).decaps(pair.privateKey, ByteArray(10)) }
        assertEquals(1, made.size)
        assertTrue(made.single().isDestroyed)
    }
}
