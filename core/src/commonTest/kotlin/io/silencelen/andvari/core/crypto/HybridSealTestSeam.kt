package io.silencelen.andvari.core.crypto

/*
 * THE HYBRID SEAL'S TEST SEAM: the ONE file that names the hybrid seal's API before it exists (spec 01 §6.7, §6.8).
 *
 * Every name marked PLACEHOLDER is a guess at an API the seal's change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
 * MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Each verdict comes from exactly ONE product type or value. Never catch `CryptoException`, `Exception` or
 *   `Throwable` here: an unexpected exception must reach the test and fail it ("never a crash").
 * - If the product's refusal types share a hierarchy, catch the most specific first, and say so in a comment.
 * - Nothing here may retry, re-shape or trim a blob, a key or a purpose before it reaches the product.
 */

/** What a reader said about a blob, as the tests compare it. */
sealed interface HOpen {
    class Opened(val plaintext: ByteArray) : HOpen

    /**
     * A named refusal. [refusalType] and [message] are the product's own (class simple name and message), so a test can
     * prove two refusals are the same one; [id] is the algorithm id the refusal names, where the product reports one.
     */
    class Refused(val verdict: HVerdict, val refusalType: String, val message: String?, val id: Int?) : HOpen
}

enum class HVerdict { OLD_SEAL, NEEDS_NEWER_ANDVARI, UNOPENABLE }

/** What a sender's seal did. */
sealed interface HSeal {
    class Blob(val blob: ByteArray) : HSeal
    class Refused(val kind: HSealRefusal, val refusalType: String) : HSeal
}

enum class HSealRefusal {
    /** The one FIPS 203 input refusal of the shared ML-KEM code (a wrong length, a coefficient >= 3,329, an engine fault). */
    EK_INPUT,

    /** The `ek` does not hash to the SHA-256 its anchor covers, or there is no `ek`: a security fault, no fall-back. */
    EK_NOT_ANCHORED,

    /** The recipient's X25519 key is not one a seal may go to (wrong length, small order, all-zero `ssX`). */
    RECIPIENT_X25519,
}

object HybridSealTestSeam {

    // ---------------------------------------------------------------- names the jvm source guards read

    /** PLACEHOLDER S1: the repository path of the one file that holds the hybrid sealer and opener. */
    const val SEALER_SOURCE = "core/src/commonMain/kotlin/io/silencelen/andvari/core/crypto/HybridSeal.kt"

    /** PLACEHOLDER S2: the simple name of the closed purpose type (an enum, or a sealed type). */
    const val PURPOSE_TYPE_NAME = "HybridPurpose"

    /** PLACEHOLDER S3: the simple name of the test-only sealer that takes a fixed `ephPriv` and ML-KEM message. */
    const val DETERMINISTIC_SEAL_NAME = "sealWithFixedEphAndMessage"

    // ---------------------------------------------------------------- the closed purpose table

    /** PLACEHOLDER P1: the ASCII of every entry of the product's closed purpose table. */
    fun purposeAsciiTable(): List<String> = HybridPurpose.entries.map { it.ascii }

    /**
     * PLACEHOLDER P2: the product's own parse of a purpose's text (wherever a purpose comes from text, it comes through
     * this): true only when the product takes [ascii] as one of its purposes. It must not trim, fold case or normalise.
     */
    fun productAcceptsPurpose(ascii: String): Boolean = HybridPurpose.fromAscii(ascii) != null

    private fun purpose(ascii: String): HybridPurpose =
        HybridPurpose.fromAscii(ascii) ?: error("test bug: '$ascii' is not one of the product's purposes")

    // ---------------------------------------------------------------- seal

    /**
     * PLACEHOLDER H1: the ONE shipped sealer. Seals [plaintext] for [purpose] to the recipient's X25519 key [pkX] and
     * ML-KEM key [ek], where [anchorEkSha256] is the SHA-256 of `ek` that the purpose's anchor covers (a pin's F3, the
     * recovery fingerprint, the request code, the device-link MAC). It draws its own `eph` and ML-KEM message.
     */
    fun seal(crypto: CryptoProvider, purpose: String, pkX: ByteArray, ek: ByteArray, anchorEkSha256: ByteArray, plaintext: ByteArray): HSeal =
        sealing { HybridSeal.seal(crypto, purpose(purpose), pkX, ek, anchorEkSha256, plaintext) }

    /**
     * PLACEHOLDER H2: the TEST-ONLY sealer (named [DETERMINISTIC_SEAL_NAME], `internal`, called by no product code):
     * the same steps as [seal], every check included, with `ephPriv` (the raw 32-byte X25519 private key, RFC 7748,
     * `eph = X25519(ephPriv, 9)`) and the 32-byte ML-KEM message `m` (FIPS 203 `Encaps_internal`) given.
     */
    fun sealDeterministic(
        crypto: CryptoProvider, purpose: String, pkX: ByteArray, ek: ByteArray, anchorEkSha256: ByteArray, plaintext: ByteArray,
        ephPriv: ByteArray, m: ByteArray,
    ): HSeal = sealing {
        HybridSeal.sealWithFixedEphAndMessage(crypto, purpose(purpose), pkX, ek, anchorEkSha256, plaintext, ephPriv, m)
    }

    /** PLACEHOLDER H3: the product's seal refusal types, one per kind. */
    private inline fun sealing(block: () -> ByteArray): HSeal = try {
        HSeal.Blob(block())
    } catch (e: MlKemRefusedException) { // exists today: the shared ML-KEM code's one refusal
        HSeal.Refused(HSealRefusal.EK_INPUT, e::class.simpleName ?: "?")
    } catch (e: HybridKeyNotAnchoredException) { // PLACEHOLDER
        HSeal.Refused(HSealRefusal.EK_NOT_ANCHORED, e::class.simpleName ?: "?")
    } catch (e: HybridRecipientKeyRefusedException) { // PLACEHOLDER
        HSeal.Refused(HSealRefusal.RECIPIENT_X25519, e::class.simpleName ?: "?")
    }

    // ---------------------------------------------------------------- open

    /**
     * PLACEHOLDER H4: the ONE opener for the hybrid purposes, with the reader's own keys: X25519 [skX] / [pkX] (raw
     * RFC 7748 keys, the same form `crypto_box` keys have) and ML-KEM [dk] (2,400 bytes) / [ek]. If the product takes
     * fewer keys (it reads `ek` from `dk`, or `pkX` from `skX`), it ignores the extra ones here; it never takes more.
     */
    fun open(crypto: CryptoProvider, purpose: String, skX: ByteArray, pkX: ByteArray, dk: ByteArray, ek: ByteArray, blob: ByteArray): HOpen = try {
        HOpen.Opened(HybridSeal.open(crypto, purpose(purpose), skX, pkX, dk, ek, blob))
    } catch (e: SealedOldFormException) { // PLACEHOLDER H5: `old_seal`
        HOpen.Refused(HVerdict.OLD_SEAL, e::class.simpleName ?: "?", e.message, 0x01)
    } catch (e: SealedAlgorithmUnknownException) { // exists today: `needs_newer_andvari`
        HOpen.Refused(HVerdict.NEEDS_NEWER_ANDVARI, e::class.simpleName ?: "?", e.message, e.algorithm)
    } catch (e: HybridUnopenableException) { // PLACEHOLDER H6: `unopenable`, the one verdict after the id
        HOpen.Refused(HVerdict.UNOPENABLE, e::class.simpleName ?: "?", e.message, 0x02)
    }

    // ---------------------------------------------------------------- X25519

    /** PLACEHOLDER X1: the provider's raw X25519 (RFC 7748 scalar multiplication) that the seal's change adds for `ssX`. */
    fun x25519(crypto: CryptoProvider, secretKey: ByteArray, publicKey: ByteArray): ByteArray = crypto.x25519(secretKey, publicKey)

    // ---------------------------------------------------------------- sizes (spec 01 §6.8 "Overhead", §6.9)

    /** PLACEHOLDER Z1..Z9: the product's constants. Where one does not exist yet, the seal's change adds it in core's crypto package. */
    object Sizes {
        val ID: Int get() = HybridSeal.ID // 0x02
        val OVERHEAD: Int get() = HybridSeal.OVERHEAD // 1,137
        val MIN_BLOB_BYTES: Int get() = HybridSeal.MIN_BLOB_BYTES // 1 + 32 + 1,088 + 16
        val INFO_LABEL: String get() = HybridSeal.INFO_LABEL // "andvari/v2|seal|x25519mlkem768"
        val GRANT_SEALED_MAX_BYTES: Int get() = HybridSizes.GRANT_SEALED_MAX_BYTES // 2,663
        val GRANT_SEALED_MAX_CHARS: Int get() = HybridSizes.GRANT_SEALED_MAX_CHARS // 3,551
        val OUTER_MAX_BYTES: Int get() = HybridSizes.OUTER_MAX_BYTES // 2,138
        val OUTER_MAX_CHARS: Int get() = HybridSizes.OUTER_MAX_CHARS // 2,851
        val RECOVERY_COPY_BYTES_WITHOUT_ADDRESS: Int get() = HybridSizes.RECOVERY_COPY_BYTES_WITHOUT_ADDRESS // 1,544
        val ANSWER_SEALED_BYTES_WITHOUT_ADDRESS: Int get() = HybridSizes.ANSWER_SEALED_BYTES_WITHOUT_ADDRESS // 1,613

        /** The exact recovery copy size for an address of [addressOctets] octets: 1,544 + ceil(4n/3). */
        fun recoveryCopyBytes(addressOctets: Int): Int = HybridSizes.recoveryCopyBytes(addressOctets)

        /** The exact sealed-answer size (the seal without its id byte) for an address of [addressOctets] octets: 1,613 + ceil(4n/3). */
        fun answerSealedBytes(addressOctets: Int): Int = HybridSizes.answerSealedBytes(addressOctets)
    }

    // ---------------------------------------------------------------- the spy

    /**
     * A provider that counts what reaches the platform and records every secret array that passes through it, so a test
     * can prove a refusal came BEFORE an engine call and that the seal wiped what spec 01 §6.8 step 6 lists.
     *
     * PLACEHOLDER X2: if the seal makes the ephemeral X25519 pair by another provider call than [randomBytes] then
     * [x25519], or [boxKeypairFromSeed], whoever builds the seal adds that call here (counted, its secret recorded). Nothing else in
     * the spy changes.
     */
    class Spy(private val base: CryptoProvider) : CryptoProvider by base {
        var engineKeygen = 0; var engineEncaps = 0; var engineDecaps = 0
        var x25519Calls = 0
        var aeadEncrypts = 0; var aeadDecrypts = 0
        var sealTos = 0; var sealOpens = 0

        /**
         * Replaces the platform's ML-KEM engine (an engine that checks nothing, or one that throws). `internal`, as the
         * engine type itself is: core's tests reach it, nothing outside core does.
         */
        internal var engine: MlKemEngine? = null

        /** Every secret this spy handed out or was handed as a key, by what it was. Each must be all zero after a seal/open. */
        val secrets = ArrayList<Pair<String, ByteArray>>()

        fun engineCalls() = engineKeygen + engineEncaps + engineDecaps

        fun reset() {
            engineKeygen = 0; engineEncaps = 0; engineDecaps = 0; x25519Calls = 0
            aeadEncrypts = 0; aeadDecrypts = 0; sealTos = 0; sealOpens = 0; secrets.clear()
        }

        /** The names of recorded secrets that are not all zero. */
        fun unwiped(): List<String> = secrets.filter { (_, a) -> a.any { it != 0.toByte() } }.map { it.first }

        override fun randomBytes(n: Int): ByteArray = base.randomBytes(n).also { secrets += "randomBytes($n)" to it }

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes =
            base.boxKeypairFromSeed(seed).also { secrets += "box secret key" to it.privateKey }

        override fun x25519(secretKey: ByteArray, publicKey: ByteArray): ByteArray { // PLACEHOLDER X1 (same name)
            x25519Calls++
            // A multiplication by the base point gives a public key (eph): not a secret. Every other output is a shared secret.
            val basePoint = publicKey.size == 32 && publicKey[0] == 9.toByte() && (1 until 32).all { publicKey[it] == 0.toByte() }
            return base.x25519(secretKey, publicKey).also { if (!basePoint) secrets += "X25519 output" to it }
        }

        override fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
            aeadEncrypts++
            secrets += "AEAD key (seal)" to key
            return base.aeadEncrypt(key, nonce, plaintext, ad)
        }

        override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
            aeadDecrypts++
            secrets += "AEAD key (open)" to key
            return base.aeadDecrypt(key, nonce, ciphertext, ad)
        }

        /** HKDF with an empty salt starts with HMAC(32 zero bytes, ikm): the 64-byte `ikm = ssK ‖ ssX` is recorded there. */
        override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            if (key.size == 32 && key.all { it == 0.toByte() } && data.size == 64) secrets += "HKDF ikm" to data
            return base.hmacSha256(key, data)
        }

        override fun sealTo(recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray {
            sealTos++
            return base.sealTo(recipientPublicKey, plaintext)
        }

        override fun sealOpen(publicKey: ByteArray, privateKey: ByteArray, sealed: ByteArray): ByteArray {
            sealOpens++
            return base.sealOpen(publicKey, privateKey, sealed)
        }

        override fun mlKem768(): MlKemEngineAccess {
            val inner = engine ?: base.mlKem768().engine
            val spy = this
            return MlKemEngineAccess(object : MlKemEngine {
                override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
                    spy.engineKeygen++
                    return inner.keypairFromSeed(seed)
                }

                override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
                    spy.engineEncaps++
                    return inner.encaps(ek, m).also { spy.secrets += "ML-KEM ssK (encaps)" to it.sharedSecret }
                }

                override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
                    spy.engineDecaps++
                    return inner.decaps(dk, ct).also { spy.secrets += "ML-KEM ssK (decaps)" to it }
                }
            })
        }
    }
}
