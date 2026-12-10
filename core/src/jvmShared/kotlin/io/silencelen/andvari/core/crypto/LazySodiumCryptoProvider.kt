package io.silencelen.andvari.core.crypto

import com.goterl.lazysodium.LazySodium
import com.goterl.lazysodium.interfaces.AEAD
import com.goterl.lazysodium.interfaces.Box
import com.goterl.lazysodium.interfaces.PwHash
import com.goterl.lazysodium.interfaces.SecretStream
import com.goterl.lazysodium.interfaces.Sign
import com.sun.jna.NativeLong
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Adapter from [CryptoProvider] to a lazysodium binding. This file is compiled into
 * BOTH the jvm and android targets (srcDir-shared, see core/build.gradle.kts) against
 * their respective lazysodium artifacts — the com.goterl.lazysodium API is identical.
 */
internal class LazySodiumCryptoProvider(
    private val ls: LazySodium,
    makeMlKem: () -> MlKemEngineAccess = { MlKemEngineAccess(BouncyCastleMlKem) },
) : CryptoProvider {

    override fun randomBytes(n: Int): ByteArray = ls.randomBytesBuf(n)

    override fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        outLen: Int,
        opsLimit: Long,
        memLimitBytes: Long,
    ): ByteArray {
        require(salt.size == PwHash.SALTBYTES) { "argon2id salt must be ${PwHash.SALTBYTES} bytes" }
        val out = ByteArray(outLen)
        val ok = ls.cryptoPwHash(
            out, out.size, password, password.size, salt,
            opsLimit, NativeLong(memLimitBytes), PwHash.Alg.PWHASH_ALG_ARGON2ID13,
        )
        if (!ok) throw CryptoException("crypto_pwhash (argon2id) failed")
        return out
    }

    private fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(key, algorithm))
        return mac.doFinal(data)
    }

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = hmac("HmacSHA256", key, data)

    override fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray = hmac("HmacSHA1", key, data)

    override fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray = hmac("HmacSHA512", key, data)

    override fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    override fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    override fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        require(key.size == AEAD.XCHACHA20POLY1305_IETF_KEYBYTES) { "AEAD key must be 32 bytes" }
        require(nonce.size == AEAD.XCHACHA20POLY1305_IETF_NPUBBYTES) { "AEAD nonce must be 24 bytes" }
        val out = ByteArray(plaintext.size + AEAD.XCHACHA20POLY1305_IETF_ABYTES)
        val outLen = LongArray(1)
        val ok = ls.cryptoAeadXChaCha20Poly1305IetfEncrypt(
            out, outLen, plaintext, plaintext.size.toLong(), ad, ad.size.toLong(), null, nonce, key,
        )
        if (!ok) throw CryptoException("xchacha20poly1305 encrypt failed")
        return out
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        // Audit F32: the same two lengths [aeadEncrypt] requires, guarded on the way IN to native
        // code — JNA reads KEYBYTES/NPUBBYTES from the pointer regardless of how long the Kotlin
        // array actually is, so a short key here was an out-of-bounds native read, and the
        // encrypt-side-only guards left every OPEN path (unlock, escrow recovery, grants) exposed.
        //
        // CryptoException, NOT `require` as on the encrypt side: a decrypt failure is a RESULT
        // callers classify (Envelope.open reports every structural refusal this way, and
        // quick-unlock's "the key you were handed is not this account's UVK" verdict is exactly a
        // short/garbage key reaching here — see AccountUnlockWithUvkTest.emptyAndTruncatedUvkFail).
        // Throwing IllegalArgumentException would reclassify a bad secret as an app bug and turn
        // "wrong master password" into "couldn't unlock". Encrypt is the opposite case: we supply
        // both inputs ourselves, so a wrong length there IS a programming error.
        if (key.size != AEAD.XCHACHA20POLY1305_IETF_KEYBYTES) throw CryptoException("AEAD key must be 32 bytes")
        if (nonce.size != AEAD.XCHACHA20POLY1305_IETF_NPUBBYTES) throw CryptoException("AEAD nonce must be 24 bytes")
        if (ciphertext.size < AEAD.XCHACHA20POLY1305_IETF_ABYTES) throw CryptoException("ciphertext too short")
        val out = ByteArray(ciphertext.size - AEAD.XCHACHA20POLY1305_IETF_ABYTES)
        val outLen = LongArray(1)
        val ok = ls.cryptoAeadXChaCha20Poly1305IetfDecrypt(
            out, outLen, null, ciphertext, ciphertext.size.toLong(), ad, ad.size.toLong(), nonce, key,
        )
        if (!ok) throw CryptoException("xchacha20poly1305 decrypt failed (bad MAC or AD)")
        return out
    }

    override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        require(seed.size == Box.SEEDBYTES) { "box seed must be ${Box.SEEDBYTES} bytes" }
        val pk = ByteArray(Box.PUBLICKEYBYTES)
        val sk = ByteArray(Box.SECRETKEYBYTES)
        if (!ls.cryptoBoxSeedKeypair(pk, sk, seed)) throw CryptoException("crypto_box_seed_keypair failed")
        return KeyPairBytes(pk, sk)
    }

    override fun sealTo(recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray {
        // F32: the sealed-box pair had no length guards at all, unlike every neighbour here.
        // The recipient key is the org recovery pubkey or a member's identity pubkey — both
        // server-fetched — and it is read as PUBLICKEYBYTES by native code either way, so a
        // short one is an out-of-bounds read. CryptoException (not require) because the whole
        // sealed-box family already reports its structural refusals that way, so this rides the
        // callers' existing fail-closed paths unchanged.
        if (recipientPublicKey.size != Box.PUBLICKEYBYTES) throw CryptoException("box public key must be ${Box.PUBLICKEYBYTES} bytes")
        val out = ByteArray(plaintext.size + Box.SEALBYTES)
        if (!ls.cryptoBoxSeal(out, plaintext, plaintext.size.toLong(), recipientPublicKey)) {
            throw CryptoException("crypto_box_seal failed")
        }
        return out
    }

    override fun sealOpen(publicKey: ByteArray, privateKey: ByteArray, sealed: ByteArray): ByteArray {
        if (publicKey.size != Box.PUBLICKEYBYTES) throw CryptoException("box public key must be ${Box.PUBLICKEYBYTES} bytes")
        if (privateKey.size != Box.SECRETKEYBYTES) throw CryptoException("box private key must be ${Box.SECRETKEYBYTES} bytes")
        if (sealed.size < Box.SEALBYTES) throw CryptoException("sealed box too short")
        val out = ByteArray(sealed.size - Box.SEALBYTES)
        if (!ls.cryptoBoxSealOpen(out, sealed, sealed.size.toLong(), publicKey, privateKey)) {
            throw CryptoException("crypto_box_seal_open failed (wrong key or corrupt box)")
        }
        return out
    }

    override fun secretstreamEncrypt(key: ByteArray, chunks: List<ByteArray>): SecretStreamResult {
        require(key.size == SecretStream.KEYBYTES) { "secretstream key must be ${SecretStream.KEYBYTES} bytes" }
        val state = SecretStream.State()
        val header = ByteArray(SecretStream.HEADERBYTES)
        try {
            if (!ls.cryptoSecretStreamInitPush(state, header, key)) {
                throw CryptoException("secretstream init_push failed")
            }
            val out = chunks.mapIndexed { i, chunk ->
                val tag = if (i == chunks.lastIndex) SecretStream.TAG_FINAL else SecretStream.TAG_MESSAGE
                val cipher = ByteArray(chunk.size + SecretStream.ABYTES)
                if (!ls.cryptoSecretStreamPush(state, cipher, chunk, chunk.size.toLong(), tag)) {
                    throw CryptoException("secretstream push failed at chunk $i")
                }
                cipher
            }
            return SecretStreamResult(header, out)
        } finally {
            wipe(state)
        }
    }

    override fun secretstreamDecrypt(key: ByteArray, header: ByteArray, chunks: List<ByteArray>): List<ByteArray> {
        // F32 residue: init_pull reads KEYBYTES/HEADERBYTES through JNA regardless of the
        // Kotlin array lengths, and both inputs can arrive attacker-authored (a backup
        // manifest's fileKey, a co-member item doc's attachment ref). CryptoException, not
        // require — same decrypt-side classification as [aeadDecrypt] above.
        if (key.size != SecretStream.KEYBYTES) throw CryptoException("secretstream key must be ${SecretStream.KEYBYTES} bytes")
        if (header.size != SecretStream.HEADERBYTES) throw CryptoException("secretstream header must be ${SecretStream.HEADERBYTES} bytes")
        val state = SecretStream.State()
        // Round-10 review 6 (the iOS provider's twin): the state is key material, wiped however the stream ends, and a
        // chunk that fails leaves none of the chunks opened before it.
        try {
            if (!ls.cryptoSecretStreamInitPull(state, header, key)) {
                throw CryptoException("secretstream init_pull failed (bad header)")
            }
            val tag = ByteArray(1)
            return StreamChunks.open(chunks.size, { i ->
                if (chunks[i].size < SecretStream.ABYTES) throw CryptoException("secretstream chunk $i too short")
                chunks[i].size - SecretStream.ABYTES
            }) { i, message ->
                val cipher = chunks[i]
                if (!ls.cryptoSecretStreamPull(state, message, tag, cipher, cipher.size.toLong())) {
                    throw CryptoException("secretstream pull failed at chunk $i (corrupt or reordered)")
                }
                val isLast = i == chunks.lastIndex
                val isFinal = tag[0] == SecretStream.TAG_FINAL
                if (isLast != isFinal) throw CryptoException("secretstream truncated or trailing data (final-tag mismatch)")
            }
        } finally {
            wipe(state)
        }
    }

    /** A stream's state, in the JVM's copy and in native memory. */
    private fun wipe(state: SecretStream.State) {
        state.k.fill(0)
        state.nonce.fill(0)
        state._pad.fill(0)
        runCatching { state.write() }
    }

    // Ed25519 crypto_sign_verify_detached (H2 update channel + root cause A SignedStatement).
    // Fail-closed on bad sizes; lazysodium returns false on a bad signature (never throws here).
    override fun signVerifyDetached(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean =
        signature.size == 64 && publicKey.size == 32 &&
            ls.cryptoSignVerifyDetached(signature, message, message.size, publicKey)

    override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        require(seed.size == Sign.SEEDBYTES) { "sign seed must be ${Sign.SEEDBYTES} bytes" }
        val pk = ByteArray(Sign.PUBLICKEYBYTES)
        val sk = ByteArray(Sign.SECRETKEYBYTES)
        if (!ls.cryptoSignSeedKeypair(pk, sk, seed)) throw CryptoException("crypto_sign_seed_keypair failed")
        return KeyPairBytes(pk, sk)
    }

    override fun signDetached(secretKey: ByteArray, message: ByteArray): ByteArray {
        // Our own key on the way in (encrypt-side classification: a wrong length is a bug, so require).
        require(secretKey.size == Sign.SECRETKEYBYTES) { "sign secret key must be ${Sign.SECRETKEYBYTES} bytes" }
        val sig = ByteArray(Sign.BYTES)
        if (!ls.cryptoSignDetached(sig, message, message.size.toLong(), secretKey)) {
            throw CryptoException("crypto_sign_detached failed")
        }
        return sig
    }

    override fun ed25519PkToCurve25519(ed25519PublicKey: ByteArray): ByteArray {
        // Attacker-supplied (a signerPub inside an envelope): F32-style length guard before native code,
        // and libsodium's own refusal (non-point / small order) surfaces as CryptoException, never a key.
        if (ed25519PublicKey.size != Sign.PUBLICKEYBYTES) throw CryptoException("ed25519 public key must be ${Sign.PUBLICKEYBYTES} bytes")
        val out = ByteArray(Box.PUBLICKEYBYTES)
        if (!ls.convertPublicKeyEd25519ToCurve25519(out, ed25519PublicKey)) {
            throw CryptoException("ed25519 public key has no curve25519 image (invalid or small-order point)")
        }
        return out
    }

    /** Raw X25519 through libsodium's crypto_scalarmult (RFC 7748). */
    override fun x25519(secretKey: ByteArray, publicKey: ByteArray): ByteArray {
        if (secretKey.size != Box.SECRETKEYBYTES) throw CryptoException("X25519 secret key must be ${Box.SECRETKEYBYTES} bytes")
        if (publicKey.size != Box.PUBLICKEYBYTES) throw CryptoException("X25519 public key must be ${Box.PUBLICKEYBYTES} bytes")
        val out = ByteArray(Box.PUBLICKEYBYTES)
        // libsodium's crypto_scalarmult answers -1 for an all-zero result (a point of small order).
        if (ls.sodium.crypto_scalarmult(out, secretKey, publicKey) != 0) {
            out.fill(0)
            throw CryptoException("X25519 refused the point")
        }
        return out
    }

    /**
     * Bouncy Castle's ML-KEM-768, the same on the JVM and Android; [MlKem768] checks every input first. Whatever the
     * holder's making throws (a Bouncy Castle that is missing or fails to load gives an error, not an exception, and
     * on later calls the virtual machine's plain error for a class whose loading failed) becomes the same
     * not-available [CryptoException] a provider with no engine throws, on every call; only a coroutine's
     * cancellation passes through as it is.
     */
    override fun mlKem768(): MlKemEngineAccess = try {
        bouncyCastleMlKem.value
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw CryptoException(ML_KEM_NOT_AVAILABLE, e)
    }

    /**
     * Made on the first [mlKem768] call, not with the provider: a Bouncy Castle that is missing or fails to load then
     * fails only that call and the ML-KEM work that asked for it, never the provider's other crypto. A making that
     * throws is tried again on the next call.
     */
    private val bouncyCastleMlKem = lazy(makeMlKem)

    /** Whether this provider has made its ML-KEM engine holder yet (and so touched Bouncy Castle's engine). */
    internal val mlKemMade: Boolean get() = bouncyCastleMlKem.isInitialized()
}
