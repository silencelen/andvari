package io.silencelen.andvari.core.crypto

import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import java.security.SecureRandom

/**
 * ML-KEM-768 of Bouncy Castle's low-level API (bcprov-jdk18on, pinned by its SHA-256 in the build). Keys are made
 * only from the seed-form private key `d ‖ z`, never from a key pair generator fed a random source. Every input has
 * passed [MlKem768]'s checks before it gets here.
 */
internal object BouncyCastleMlKem : MlKemEngine by BouncyCastleMlKemEngine({ key ->
    MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, key)
})

/**
 * The engine itself, with every Bouncy Castle private key made by [privateKey] from a seed-form or expanded key: the
 * one place such a key object comes from. Each key object holds its own copies of the seed and the expanded key, and
 * is destroyed as soon as the operation that made it ends, whether it succeeded or threw; destroy() wipes the key
 * object's own fields. Bouncy Castle also makes working copies of its own inside key making and decapsulation (among
 * them an encoded copy of the whole decapsulation key, copies of the two seed halves, and the decoded secret vector of
 * decapsulation): this code cannot reach them to wipe, so they are left to garbage collection.
 *
 * A key whose constructor throws after it has copied its input (Bouncy Castle's check of the hash stored in an
 * expanded key) is never handed back, so its copies are not destroyed either and are left to garbage collection.
 * Through [MlKem768] that path is not reached: [MlKem768.dkPasses] makes the same check before the engine is called.
 */
internal class BouncyCastleMlKemEngine(private val privateKey: (ByteArray) -> MLKEMPrivateKeyParameters) : MlKemEngine {
    private val params = MLKEMParameters.ml_kem_768

    override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
        val key = privateKey(seed)
        try {
            // The expanded 2,400-byte encoding (FIPS 203's dk), which the seed-form key gives as its encoding.
            return KeyPairBytes(key.publicKey, key.encoded)
        } finally {
            key.destroy()
        }
    }

    override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
        // The generator draws its 32-byte message from the random source it is given, once: [m] is that draw.
        val s = MLKEMGenerator(OneDraw(m)).generateEncapsulated(MLKEMPublicKeyParameters(params, ek))
        try {
            return KemEncapsulation(s.encapsulation, s.secret)
        } finally {
            s.destroy()
        }
    }

    /** A random source that gives exactly [m], once, and refuses any other draw. */
    private class OneDraw(private val m: ByteArray) : SecureRandom() {
        private var drawn = false

        override fun nextBytes(bytes: ByteArray) {
            if (drawn || bytes.size != m.size) throw IllegalStateException("the encapsulation drew more than its message")
            m.copyInto(bytes)
            drawn = true
        }
    }

    override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
        val key = privateKey(dk)
        try {
            return MLKEMExtractor(key).extractSecret(ct)
        } finally {
            key.destroy()
        }
    }
}
