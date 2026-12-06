package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.passkey.EcdsaSignature
import io.silencelen.andvari.core.crypto.passkey.P256Pkcs8

/**
 * ECDSA on P-256 with SHA-256 (ES256), the passkey signature, done by each platform's own code: JCA on the JVM and
 * Android, the Security framework on the iPhone ([P256Platform]). Keys travel as PKCS#8 ([P256Pkcs8]) and public
 * keys as their coordinates x and y.
 *
 * The scalar d is held in a buffer of our own that [P256PrivateKey.wipe] zeroes. The platforms' own copies (a JCA
 * key object and its BigInteger, an NSData handed to the Security framework) cannot be wiped by us.
 */
object P256 {
    /** A new random key pair. */
    fun generate(): P256PrivateKey {
        val parts = P256Platform.generate()
        return P256PrivateKey(parts[0], P256PublicKey(parts[1], parts[2]))
    }

    /**
     * The key [pkcs8] holds, or null: not the shape [P256Pkcs8] reads, d out of range, or a public key that is not
     * d's own (checked by signing a fixed message with d and verifying it with x and y).
     */
    fun fromPkcs8(pkcs8: ByteArray): P256PrivateKey? {
        val parts = P256Pkcs8.decode(pkcs8) ?: return null
        val key = P256PrivateKey(parts.d, P256PublicKey(parts.x, parts.y))
        val matches = runCatching { key.publicKey.verify(PAIR_CHECK, key.sign(PAIR_CHECK)) }.getOrDefault(false)
        if (!matches) {
            key.wipe()
            return null
        }
        return key
    }

    /**
     * [der] when it is a strict DER ES256 signature; otherwise throws [IllegalStateException]. A platform's signer
     * answer goes through this before it leaves, so a malformed one is never handed to a relying party.
     */
    internal fun checkedSignature(der: ByteArray): ByteArray {
        check(EcdsaSignature.derToRaw(der) != null) { "the platform's signature is not strict DER" }
        return der
    }

    private val PAIR_CHECK = "andvari/v1|p256 pair check".encodeToByteArray()
}

/** A P-256 public key by its affine coordinates, 32 bytes each, big-endian. */
class P256PublicKey(x: ByteArray, y: ByteArray) {
    private val xs: ByteArray = x.copyOf()
    private val ys: ByteArray = y.copyOf()

    init {
        require(x.size == 32 && y.size == 32) { "x and y are 32 bytes each" }
    }

    val x: ByteArray get() = xs.copyOf()
    val y: ByteArray get() = ys.copyOf()

    /**
     * True when [derSignature] is a strict DER ES256 signature of [message] by this key. A signature that is not
     * strict DER, or a point that is not on the curve, is false.
     */
    fun verify(message: ByteArray, derSignature: ByteArray): Boolean {
        if (EcdsaSignature.derToRaw(derSignature) == null) return false
        return P256Platform.verify(xs, ys, message, derSignature)
    }

    override fun equals(other: Any?): Boolean = other is P256PublicKey && xs.contentEquals(other.xs) && ys.contentEquals(other.ys)

    override fun hashCode(): Int = 31 * xs.contentHashCode() + ys.contentHashCode()
}

/** A P-256 private key with its public half. [wipe] it once it is no longer needed; it then refuses to sign. */
class P256PrivateKey internal constructor(private val d: ByteArray, val publicKey: P256PublicKey) {
    private var wiped = false

    init {
        require(d.size == 32) { "d is 32 bytes" }
    }

    /** An ES256 signature of [message] (SHA-256 is applied here), in DER. */
    fun sign(message: ByteArray): ByteArray {
        check(!wiped) { "the key was wiped" }
        return P256.checkedSignature(P256Platform.sign(d, publicKey.x, publicKey.y, message))
    }

    /** The key as PKCS#8 DER ([P256Pkcs8]); the caller wipes the result once it has sealed it. */
    fun pkcs8(): ByteArray {
        check(!wiped) { "the key was wiped" }
        return P256Pkcs8.encode(d, publicKey.x, publicKey.y)
    }

    fun wipe() {
        d.fill(0)
        wiped = true
    }
}

/**
 * The platform's P-256 code. Raw values are 32 bytes each, big-endian; signatures are DER. [generate] answers
 * `[d, x, y]`.
 */
internal expect object P256Platform {
    fun generate(): Array<ByteArray>

    fun sign(d: ByteArray, x: ByteArray, y: ByteArray, message: ByteArray): ByteArray

    fun verify(x: ByteArray, y: ByteArray, message: ByteArray, derSignature: ByteArray): Boolean
}
