package io.silencelen.andvari.core.crypto

/** Raised whenever a primitive fails — bad MAC, malformed input, unavailable backend. */
open class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The platform's native libsodium binding could not be LOADED at all (audit H15/H89): the
 * JVM/Android [createCryptoProvider] actuals wrap whatever the loader threw — an
 * `UnsatisfiedLinkError`, lazysodium's `LibraryLoadingException`, a `NoClassDefFoundError`
 * — in this ONE common type so household copy can name the condition without knowing a
 * platform class.
 *
 * Deliberately NOT a [CryptoException]: the unlock and save ladders read a bare
 * [CryptoException] as "wrong master password" (the AEAD-open contract), and a library that
 * never loaded is neither the password's fault nor retryable. It is permanent and local for
 * the life of the process — every later `createCryptoProvider()` re-throws it — so clients
 * treat it as a blocking state, not a per-action error.
 */
class CryptoUnavailableException(cause: Throwable) :
    RuntimeException("native crypto library did not load: ${cause::class.simpleName}: ${cause.message}", cause)

class KeyPairBytes(val publicKey: ByteArray, val privateKey: ByteArray)

class SecretStreamResult(val header: ByteArray, val chunks: List<ByteArray>)

/** Opening a secretstream's chunks, as both providers do it (round-10 review 6). */
internal object StreamChunks {
    /**
     * The [count] chunks of a stream opened in order: [pull] fills chunk i's plaintext into the array it is given (of
     * [sizeOf] bytes) and throws when it does not open or its tag is out of place. Every chunk opened before one that
     * fails is wiped, so a later chunk, or the final tag, cannot leave earlier plaintext behind.
     */
    inline fun open(count: Int, sizeOf: (Int) -> Int, pull: (Int, ByteArray) -> Unit): List<ByteArray> {
        val out = ArrayList<ByteArray>(count)
        try {
            for (i in 0 until count) {
                val message = ByteArray(sizeOf(i))
                out += message
                pull(i, message)
            }
        } catch (t: Throwable) {
            out.forEach { it.fill(0) }
            throw t
        }
        return out
    }
}

/**
 * Platform gateway to libsodium plus the two platform hash primitives the spec
 * needs that libsodium does not ship (HMAC-SHA-1 for TOTP, SHA-1 for HIBP).
 *
 * Implementations: lazysodium-java (jvm), lazysodium-android (android),
 * libsodium-wrappers-sumo + WebCrypto (the independent TS implementation in web/).
 * All higher-level constructions (KDF chains, envelopes, wrapping, escrow) live in
 * common code against this interface and are pinned by spec/test-vectors.
 */
interface CryptoProvider {
    fun randomBytes(n: Int): ByteArray

    /** Argon2id v1.3 via libsodium crypto_pwhash. */
    fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        outLen: Int,
        opsLimit: Long,
        memLimitBytes: Long,
    ): ByteArray

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
    fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray
    fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray
    fun sha256(data: ByteArray): ByteArray
    fun sha1(data: ByteArray): ByteArray

    /** XChaCha20-Poly1305-IETF; returns ciphertext||tag. */
    fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray

    /** Throws [CryptoException] on MAC failure. */
    fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray

    /** X25519 keypair derived deterministically from a 32-byte seed (crypto_box_seed_keypair). */
    fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes

    /** crypto_box_seal — anonymous sealed box to a recipient public key. */
    fun sealTo(recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray

    /** crypto_box_seal_open. Throws [CryptoException] if the box does not open. */
    fun sealOpen(publicKey: ByteArray, privateKey: ByteArray, sealed: ByteArray): ByteArray

    /** crypto_secretstream_xchacha20poly1305 push over pre-chunked plaintext (attachments). */
    fun secretstreamEncrypt(key: ByteArray, chunks: List<ByteArray>): SecretStreamResult

    /** Pull counterpart; throws [CryptoException] on any corrupt/truncated chunk. */
    fun secretstreamDecrypt(key: ByteArray, header: ByteArray, chunks: List<ByteArray>): List<ByteArray>

    /**
     * Ed25519 detached-signature VERIFY (crypto_sign_verify_detached). True iff [signature] (64
     * bytes) is a valid signature of [message] by [publicKey] (32 bytes). Never throws — bad sizes
     * or a bad signature return false (fail-closed). Two callers: the signed-update channel (H2,
     * whose release-signing key lives on the owner's workstation, design 2026-07-13-signed-updates)
     * and [SignedStatement.verify] (security review 2026-10, root cause A).
     */
    fun signVerifyDetached(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean

    /**
     * Ed25519 keypair from a 32-byte seed (crypto_sign_seed_keypair): public 32 bytes, secret 64
     * bytes (seed ‖ public, libsodium's layout). Clients DO sign, with exactly one key: the JOINT
     * key over the existing identity seed (security review 2026-10, root cause A §1.1; owner
     * decision: joint key). Both this and [boxKeypairFromSeed] take the clamped low half of SHA-512(seed) as
     * the scalar, so `ed25519PkToCurve25519(sign.publicKey) == box.publicKey` for every account and
     * no identity fingerprint changes. The secret is as sensitive as the seed itself (it CONTAINS
     * the seed): derive it at unlock, never persist it, and give its input the seed's zeroization.
     */
    fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes

    /** Ed25519 detached signature (crypto_sign_detached) with a 64-byte [secretKey]; deterministic. */
    fun signDetached(secretKey: ByteArray, message: ByteArray): ByteArray

    /**
     * crypto_sign_ed25519_pk_to_curve25519: the Montgomery (X25519) image of an Ed25519 public key.
     * The input is attacker-supplied in every use (a signerPub shipped inside an envelope), so a
     * wrong length, a non-point or a small-order point throws [CryptoException] and never returns.
     * NOTE: `A` and `−A` map to the SAME output; the mapping check alone is not authentication,
     * the signature check that follows it is ([SignedStatement.verify] does both, in order).
     */
    fun ed25519PkToCurve25519(ed25519PublicKey: ByteArray): ByteArray

    /**
     * Raw X25519 (RFC 7748 scalar multiplication, `crypto_scalarmult`): the 32-byte result of [secretKey] (32 bytes,
     * clamped by X25519 itself) times the point [publicKey] (32 bytes). A wrong length or a result the library refuses
     * (all zero, from a point of small order) throws [CryptoException] and never returns. Its one caller is
     * [HybridSeal], which also tests the result for all zero itself. A platform without it throws here, so no hybrid
     * seal can be made or opened on it.
     */
    fun x25519(secretKey: ByteArray, publicKey: ByteArray): ByteArray =
        throw CryptoException("X25519 is not available on this platform")

    /**
     * This platform's ML-KEM-768 engine (FIPS 203). Never called directly: [MlKem768] is the one way in, and it makes
     * every FIPS 203 input check before the engine is reached. A platform without an engine throws
     * [CryptoException] here, so no key of the account can be made or used on it. A Kotlin interface cannot hold an
     * internal member, so this one is public but hands out an [MlKemEngineAccess], whose engine only core can read and
     * which only core can make; a source test of core holds every call of it inside core's crypto code.
     */
    fun mlKem768(): MlKemEngineAccess = throw CryptoException(ML_KEM_NOT_AVAILABLE)
}

/** The message of the [CryptoException] a provider throws when it has no working ML-KEM-768 engine. */
internal const val ML_KEM_NOT_AVAILABLE = "ML-KEM-768 is not available on this platform"

/** Platform factory; each target wires its libsodium binding here. */
expect fun createCryptoProvider(): CryptoProvider
