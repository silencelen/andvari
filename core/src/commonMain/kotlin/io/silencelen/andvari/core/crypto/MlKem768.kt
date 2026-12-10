package io.silencelen.andvari.core.crypto

import kotlin.coroutines.cancellation.CancellationException

/** One ML-KEM encapsulation: the 1,088-byte ciphertext and the 32-byte shared secret. */
class KemEncapsulation(val ciphertext: ByteArray, val sharedSecret: ByteArray)

/**
 * A platform's raw ML-KEM-768 engine. It is reached only through [MlKem768], which has checked every input against
 * FIPS 203 before any call here, so an engine is never trusted to make those checks itself. It is internal to core,
 * and a source test of core holds every reference to it inside core's crypto code.
 */
internal interface MlKemEngine {
    /** The key pair of the seed-form private key `d ‖ z` (64 bytes): `ek` 1,184 bytes, the expanded `dk` 2,400. */
    fun keypairFromSeed(seed: ByteArray): KeyPairBytes

    /** Encapsulation to [ek] with the 32-byte message [m] (FIPS 203 `Encaps_internal`). */
    fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation

    /** Decapsulation of [ct] with [dk]; a damaged [ct] gives the implicit-rejection secret, never an error. */
    fun decaps(dk: ByteArray, ct: ByteArray): ByteArray
}

/**
 * What [CryptoProvider.mlKem768] hands out: the platform's engine, which only core can read, in a holder only core
 * can make. Code outside core can hold one but can neither reach the engine in it nor make one of its own, so the
 * checked [MlKem768] stays the one way to the engine.
 */
class MlKemEngineAccess internal constructor(internal val engine: MlKemEngine)

/**
 * The single refusal of the ML-KEM wrapper: an input FIPS 203 refuses (a wrong length, an `ek` that fails the modulus
 * check, a `dk` whose stored hash is not the hash of its `ek`), or an engine that failed or answered out of form. A
 * caller never learns which, and never gets a value.
 */
class MlKemRefusedException internal constructor() : CryptoException("ML-KEM-768 input refused")

/**
 * ML-KEM-768 (FIPS 203) for every engine: the shared code makes every input check of FIPS 203 §7.1-§7.3 itself, before
 * the engine is called, whatever the engine checks or leaves out, so every platform refuses the same inputs (spec 01
 * §6.8). Keys are made only from the 64-byte seed `d ‖ z` (spec 01 §5.6).
 */
object MlKem768 {
    const val SEED_BYTES = 64
    const val EK_BYTES = 1184
    const val DK_BYTES = 2400
    const val CT_BYTES = 1088
    const val SS_BYTES = 32
    const val MESSAGE_BYTES = 32

    private const val Q = 3329
    private const val T_HAT_BYTES = 1152 // 3 polynomials of 256 12-bit coefficients
    private const val DK_PKE_BYTES = 1152
    private const val DK_EK_AT = DK_PKE_BYTES
    private const val DK_HASH_AT = DK_EK_AT + EK_BYTES

    /** The FIPS 203 §7.2 check of an encapsulation key: its length and every 12-bit coefficient below q. */
    fun ekPasses(ek: ByteArray): Boolean {
        if (ek.size != EK_BYTES) return false
        var i = 0
        while (i < T_HAT_BYTES) {
            val b0 = ek[i].toInt() and 0xff
            val b1 = ek[i + 1].toInt() and 0xff
            val b2 = ek[i + 2].toInt() and 0xff
            if ((b0 or ((b1 and 0x0f) shl 8)) >= Q) return false
            if (((b1 shr 4) or (b2 shl 4)) >= Q) return false
            i += 3
        }
        return true
    }

    /** The FIPS 203 §7.3 check of a decapsulation key: its length, and the SHA3-256 of its `ek` stored inside it. */
    fun dkPasses(dk: ByteArray): Boolean {
        if (dk.size != DK_BYTES) return false
        val hash = Sha3.digest256(dk.copyOfRange(DK_EK_AT, DK_HASH_AT))
        return Bytes.ctEquals(hash, dk.copyOfRange(DK_HASH_AT, DK_HASH_AT + 32))
    }

    /** The key pair of the seed `d ‖ z`. The seed is the caller's to wipe. */
    fun keypairFromSeed(crypto: CryptoProvider, seed: ByteArray): KeyPairBytes {
        if (seed.size != SEED_BYTES) throw MlKemRefusedException()
        val pair = engineCall(crypto) { keypairFromSeed(seed) }
        // An engine's answer is held to the same form: an ek that would be refused, or a dk that does not carry its ek
        // and that ek's hash, is never handed on.
        if (!ekPasses(pair.publicKey) || !dkPasses(pair.privateKey) ||
            !pair.privateKey.copyOfRange(DK_EK_AT, DK_HASH_AT).contentEquals(pair.publicKey)
        ) {
            pair.privateKey.fill(0)
            throw MlKemRefusedException()
        }
        return pair
    }

    /**
     * A fresh encapsulation to [ek]; its 32-byte message comes from the platform's random source and is wiped. The
     * key is copied once on entry, and only the copy is checked and handed to the engine, so a caller that changes its
     * array afterwards cannot slip a key past the check.
     */
    fun encaps(crypto: CryptoProvider, ek: ByteArray): KemEncapsulation {
        val key = ek.copyOf()
        if (!ekPasses(key)) throw MlKemRefusedException()
        val m = crypto.randomBytes(MESSAGE_BYTES)
        try {
            return encapsChecked(crypto, key, m)
        } finally {
            m.fill(0)
        }
    }

    /**
     * An encapsulation with a given message: for the cross-engine vectors only, since a message used twice gives the
     * same secret twice. No product path calls it; [encaps] is the one that ships.
     */
    internal fun encapsWithMessage(crypto: CryptoProvider, ek: ByteArray, m: ByteArray): KemEncapsulation {
        val key = ek.copyOf()
        if (!ekPasses(key)) throw MlKemRefusedException()
        return encapsChecked(crypto, key, m)
    }

    private fun encapsChecked(crypto: CryptoProvider, ek: ByteArray, m: ByteArray): KemEncapsulation {
        if (m.size != MESSAGE_BYTES) throw MlKemRefusedException()
        val e = engineCall(crypto) { encaps(ek, m) }
        if (e.ciphertext.size != CT_BYTES || e.sharedSecret.size != SS_BYTES) {
            e.sharedSecret.fill(0)
            throw MlKemRefusedException()
        }
        return e
    }

    /**
     * The shared secret of [ct] under [dk]. Both are copied once on entry, and only the copies are checked and handed
     * to the engine; the copy of [dk] is wiped when the engine has answered, and [dk] itself stays the caller's to wipe.
     */
    fun decaps(crypto: CryptoProvider, dk: ByteArray, ct: ByteArray): ByteArray {
        val key = dk.copyOf()
        val text = ct.copyOf()
        try {
            if (text.size != CT_BYTES || !dkPasses(key)) throw MlKemRefusedException()
            val ss = engineCall(crypto) { decaps(key, text) }
            if (ss.size != SS_BYTES) {
                ss.fill(0)
                throw MlKemRefusedException()
            }
            return ss
        } finally {
            key.fill(0)
        }
    }

    /**
     * Whatever an engine throws while it runs becomes the one refusal: an exception, an assertion, a class that fails
     * to load only then, or any other error alike. Only a coroutine's cancellation passes through as it is. Common
     * Kotlin has no type for the virtual machine's own faults (out of memory, stack overflow), so those cannot be told
     * apart here and become the refusal too. Getting the engine is outside that: [CryptoProvider.mlKem768] throws
     * its not-available [CryptoException] before the engine is called, both on a platform with no engine at all and
     * on the JVM and Android when Bouncy Castle is missing or fails to load as the engine is first made.
     */
    private inline fun <T> engineCall(crypto: CryptoProvider, call: MlKemEngine.() -> T): T {
        val engine = crypto.mlKem768().engine
        return try {
            engine.call()
        } catch (e: CancellationException) {
            // A coroutine that is cancelled must stop as cancelled: turned into a refusal, the cancellation would be
            // lost and the caller would go on as if the input had been bad.
            throw e
        } catch (e: Throwable) {
            throw MlKemRefusedException()
        }
    }
}
