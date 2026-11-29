package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * What the iPhone's Face ID key seals, so that the associated data is bound to it. Apple's ECIES
 * (`kSecKeyAlgorithmECIESEncryptionCofactorX963SHA256AESGCM`) takes no associated data of its own, so the plaintext it
 * seals is a frame that carries a digest of it:
 *
 *     version (1 byte, [VERSION]) | SHA-256(aad) (32 bytes) | secret (32 bytes, the account's key)
 *
 * 65 bytes, always. Opening checks the length, the version and then the digest, in constant time, before any byte of
 * the secret is handed on: a record bound to another origin or account, a frame of another version or length, and the
 * app of today's bare 32-byte key (sealed under the same algorithm with no frame) all open to nothing.
 */
internal object FaceIdFrame {
    /** The frame's first byte. */
    const val VERSION: Byte = 1

    /** SHA-256. */
    const val DIGEST_BYTES: Int = 32

    /** The account's key. */
    const val SECRET_BYTES: Int = 32

    /** The frame's one length. */
    const val SIZE: Int = 1 + DIGEST_BYTES + SECRET_BYTES

    /** The digest of [aad] a frame carries. */
    fun digest(crypto: CryptoProvider, aad: ByteArray): ByteArray = crypto.sha256(aad)

    /**
     * The frame of [secret] bound to [digest] ([FaceIdFrame.digest] of the associated data): a new buffer, which the
     * caller zeroes once the enclave has read it. [secret] is only read. Null when [secret] is not [SECRET_BYTES] long
     * or [digest] not [DIGEST_BYTES].
     */
    fun frame(digest: ByteArray, secret: ByteArray): ByteArray? {
        if (digest.size != DIGEST_BYTES || secret.size != SECRET_BYTES) return null
        val frame = ByteArray(SIZE)
        frame[0] = VERSION
        digest.copyInto(frame, 1)
        secret.copyInto(frame, 1 + DIGEST_BYTES)
        return frame
    }

    /**
     * The secret in [plain] (what the enclave decrypted) when it is a frame of this version bound to [aad]: a new array,
     * which the receiver owns. Null otherwise. [plain] is consumed: it is all zero when this returns, whatever it held.
     */
    fun unframe(crypto: CryptoProvider, plain: ByteArray, aad: ByteArray): ByteArray? {
        try {
            if (plain.size != SIZE || plain[0] != VERSION) return null
            // The digest is compared in constant time, and before any byte of the secret is copied out.
            if (!Bytes.ctEquals(plain.copyOfRange(1, 1 + DIGEST_BYTES), digest(crypto, aad))) return null
            return plain.copyOfRange(1 + DIGEST_BYTES, SIZE)
        } finally {
            plain.fill(0)
        }
    }
}
