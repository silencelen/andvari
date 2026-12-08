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
internal object BouncyCastleMlKem : MlKemEngine {
    private val params = MLKEMParameters.ml_kem_768

    override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
        val key = MLKEMPrivateKeyParameters(params, seed)
        // The expanded 2,400-byte encoding (FIPS 203's dk), which the seed-form key gives as its encoding.
        return KeyPairBytes(key.publicKey, key.encoded)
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

    override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray =
        MLKEMExtractor(MLKEMPrivateKeyParameters(params, dk)).extractSecret(ct)
}
