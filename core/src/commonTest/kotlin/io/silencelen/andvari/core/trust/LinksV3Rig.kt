package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KemEncapsulation
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemEngine
import io.silencelen.andvari.core.crypto.MlKemEngineAccess
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/*
 * Support for the version-3 link tests. No placeholder: every name here exists (the seam holds the rest). The test's own
 * work is done here with the plain provider and raw bytes, never through the product's link code, so a statement, a frame,
 * a plaintext or an envelope a test hands in is exactly the bytes it wrote. The accounts' keys come from the version-3
 * genesis rig ([G3.keys]), whose ML-KEM keys f3.json (another engine's) confirms.
 */

internal object KeyedLinks {
    const val ORIGIN = "https://vault.example.org"
    const val INSTANCE = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    const val ALICE = "11111111-1111-4111-8111-111111111111"
    const val BOB = "22222222-2222-4222-8222-222222222222"
    const val CAROL = "33333333-3333-4333-8333-333333333333"
    const val MALLORY = "44444444-4444-4444-8444-444444444444"
    const val T0 = 1_794_744_000_000L
    const val EXPIRES = T0 + 600_000
    val CARD_HASH = "ab".repeat(32)

    /** The F3 label and the plaintext's key length (spec 01 §5.6; FIPS 203). */
    const val F3_LABEL = "andvari/v2|identity-f3"
    const val EK_BYTES = 1184

    /** The smallest frame (spec 01 §5.1): header 5, signer 32, signature 64, statement at least 2. */
    const val MIN_FRAME_BYTES = 103

    /** The envelope's own bytes besides the plaintext (spec 02 §2): version, alg, 24-byte nonce, 16-byte tag. */
    const val ENVELOPE_OVERHEAD = 42

    /** The cap before keys travelled in links, and the key's share of the new one (spec 01 §6.9). */
    const val OLD_MAX_ENVELOPE_BYTES = 2049

    val secret: ByteArray get() = ByteArray(32) { (0x11 + it).toByte() }
    val otherSecret: ByteArray get() = ByteArray(32) { (0x51 + it).toByte() }
    val nonceA: ByteArray get() = ByteArray(32) { (0x70 + it).toByte() }
    val nonceB: ByteArray get() = ByteArray(32) { (0x30 + it).toByte() }

    fun q(text: String): String = G3.q(text)

    /** A display name as the `name` type writes it (unpadded base64url of its UTF-8). */
    fun nameB64(text: String): String = Bytes.toB64(text.encodeToByteArray())

    /**
     * F3 by hand (spec 01 §5.6): `SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub ‖ SHA-256(ek) ‖ 00 00 00)`. Made
     * here from the base provider's SHA-256 alone, so a test never takes F3 from the product it grades.
     */
    fun f3(crypto: CryptoProvider, identityPub: ByteArray, ekSha256: ByteArray): ByteArray =
        crypto.sha256(F3_LABEL.encodeToByteArray() + byteArrayOf(0) + identityPub + ekSha256 + byteArrayOf(0, 0, 0))

    /** The link's `F` by hand: base64url of F3's first 16 bytes. */
    fun linkF(crypto: CryptoProvider, identityPub: ByteArray, ekSha256: ByteArray): String = Bytes.toB64(f3(crypto, identityPub, ekSha256).copyOf(16))

    /** The `F` links had before F3: base64url of the first 16 bytes of SHA-256(identityPub). Never accepted any more. */
    fun oldF(crypto: CryptoProvider, identityPub: ByteArray): String = Bytes.toB64(crypto.sha256(identityPub).copyOf(16))

    /** The version-3 offer template (spec 01 §5.1), in its order. [v] is the `v` value as written. */
    fun offerV3(
        linkId: String, from: G3Keys, fromUser: String = ALICE, kind: String = "connect", origin: String = ORIGIN,
        fromKey: String = from.identityB64, fromKem: String = from.kemKey, fromPqSig: String = "none", name: String = nameB64("Alice"),
        commit: String = "cd".repeat(32), expiresAt: Long = EXPIRES, issuedAt: Long = T0, v: String = "3",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("link-offer"), "linkId" to q(linkId), "kind" to q(kind), "origin" to q(origin),
            "instanceId" to q(INSTANCE), "cardHash" to q(CARD_HASH), "from" to q(fromUser), "fromKey" to q(fromKey),
            "fromKem" to q(fromKem), "fromPqSig" to q(fromPqSig), "name" to q(name), "commit" to q(commit),
            "expiresAt" to expiresAt.toString(), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** The version-2 offer template (what every offer was before F3), in its order. */
    fun offerV2(
        linkId: String, from: G3Keys, fromUser: String = ALICE, kind: String = "connect", origin: String = ORIGIN,
        name: String = nameB64("Alice"), commit: String = "cd".repeat(32), expiresAt: Long = EXPIRES, issuedAt: Long = T0, v: String = "2",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("link-offer"), "linkId" to q(linkId), "kind" to q(kind), "origin" to q(origin),
            "instanceId" to q(INSTANCE), "cardHash" to q(CARD_HASH), "from" to q(fromUser), "fromKey" to q(from.identityB64),
            "name" to q(name), "commit" to q(commit), "expiresAt" to expiresAt.toString(), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** The version-3 answer template (spec 01 §5.1), in its order. */
    fun answerV3(
        linkId: String, offerHash: String, to: G3Keys, from: G3Keys, toUser: String = ALICE, fromUser: String = BOB,
        toKey: String = to.identityB64, toKem: String = to.kemKey, toPqSig: String = "none",
        fromKey: String = from.identityB64, fromKem: String = from.kemKey, fromPqSig: String = "none",
        name: String = nameB64("Bob"), nonce: String = Bytes.toB64(nonceB), issuedAt: Long = T0 + 60_000, v: String = "3",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("link-answer"), "linkId" to q(linkId), "offerHash" to q(offerHash), "to" to q(toUser),
            "toKey" to q(toKey), "toKem" to q(toKem), "toPqSig" to q(toPqSig), "from" to q(fromUser), "fromKey" to q(fromKey),
            "fromKem" to q(fromKem), "fromPqSig" to q(fromPqSig), "name" to q(name), "nonce" to q(nonce), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** The version-2 answer template, in its order. */
    fun answerV2(
        linkId: String, offerHash: String, to: G3Keys, from: G3Keys, toUser: String = ALICE, fromUser: String = BOB,
        name: String = nameB64("Bob"), nonce: String = Bytes.toB64(nonceB), issuedAt: Long = T0 + 60_000, v: String = "2",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("link-answer"), "linkId" to q(linkId), "offerHash" to q(offerHash), "to" to q(toUser),
            "toKey" to q(to.identityB64), "from" to q(fromUser), "fromKey" to q(from.identityB64), "name" to q(name),
            "nonce" to q(nonce), "issuedAt" to issuedAt.toString(),
        ),
    )

    /** An offer frame (0x06) of [fields], signed by [by], from raw bytes. */
    fun offerFrame(crypto: CryptoProvider, by: G3Keys, fields: G3Fields): ByteArray = G3.frame(crypto, by.signing, fields.render(), purpose = 0x06)

    /** An answer frame (0x07) of [fields], signed by [by], from raw bytes. */
    fun answerFrame(crypto: CryptoProvider, by: G3Keys, fields: G3Fields): ByteArray = G3.frame(crypto, by.signing, fields.render(), purpose = 0x07)

    /** `H(frame)`: lowercase hex SHA-256 of the whole frame, by hand. */
    fun frameHash(crypto: CryptoProvider, frame: ByteArray): String = Bytes.toHexLower(crypto.sha256(frame))

    /** An offer envelope of exactly [plaintext] under the link's offer key and AD, made by the test (not the product's sealer). */
    fun offerEnvelope(crypto: CryptoProvider, secret: ByteArray, plaintext: ByteArray): ByteArray {
        val keys = Links.deriveKeys(crypto, secret)
        val key = keys.offerKey
        try {
            return Envelope.seal(crypto, key, plaintext, Ad.linkOffer(keys.linkId))
        } finally {
            key.fill(0)
            keys.wipe()
        }
    }

    /** An answer envelope of exactly [plaintext] under the link's answer key and AD, made by the test. */
    fun answerEnvelope(crypto: CryptoProvider, secret: ByteArray, plaintext: ByteArray): ByteArray {
        val keys = Links.deriveKeys(crypto, secret)
        val key = keys.answerKey
        try {
            return Envelope.seal(crypto, key, plaintext, Ad.linkAnswer(keys.linkId))
        } finally {
            key.fill(0)
            keys.wipe()
        }
    }

    /** What an offer envelope holds, opened by the test under the link's offer key and AD. */
    fun openOfferEnvelope(crypto: CryptoProvider, secret: ByteArray, envelope: ByteArray): ByteArray {
        val keys = Links.deriveKeys(crypto, secret)
        val key = keys.offerKey
        try {
            return Envelope.open(crypto, key, envelope, Ad.linkOffer(keys.linkId))
        } finally {
            key.fill(0)
            keys.wipe()
        }
    }

    /** What an answer envelope holds, opened by the test under the link's answer key and AD. */
    fun openAnswerEnvelope(crypto: CryptoProvider, secret: ByteArray, envelope: ByteArray): ByteArray {
        val keys = Links.deriveKeys(crypto, secret)
        val key = keys.answerKey
        try {
            return Envelope.open(crypto, key, envelope, Ad.linkAnswer(keys.linkId))
        } finally {
            key.fill(0)
            keys.wipe()
        }
    }

    fun linkIdOf(crypto: CryptoProvider, secret: ByteArray): String = Links.deriveKeys(crypto, secret).also { it.wipe() }.linkId

    /** The `/l` link at [origin] for [secret] and the creator fingerprint [f] (null: `-`), parsed. */
    fun link(f: String?, secret: ByteArray = this.secret, origin: String = ORIGIN): ParsedLink =
        assertNotNull(LinkUrl.parse(assertNotNull(LinkUrl.compose(origin, secret, f), "the test's link composes")), "the test's link parses")

    /** What the server reports for a link made by [creator] with key [key]. */
    fun served(key: G3Keys, user: String = ALICE, kind: String = "connect"): ServedLink = ServedLink(kind, user, key.identityB64)

    /** The verdict of a reader as one word: `ok`, or the verdict's code. */
    fun <T> verdict(r: Checked<T, LinkVerdict>): String = when (r) {
        is Checked.Ok -> "ok"
        is Checked.Refused -> r.verdict.code
    }

    /** [a] with bit 0 of byte [at] flipped. */
    fun flip(a: ByteArray, at: Int): ByteArray = a.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }

    /**
     * [ek] with one bit flipped in its last 32 bytes (FIPS 203's `rho`), which the modulus check does not read: a key that
     * still passes every input check and has another hash.
     */
    fun ekOtherRho(ek: ByteArray): ByteArray = flip(ek, ek.size - 1)

    /** The statement text of a frame. */
    fun statementOf(frame: ByteArray): String = assertIs<Checked.Ok<FrameParts>>(SignedFrame.split(frame)).value.statement.decodeToString()

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }
}

/**
 * A provider that counts what reaches the platform and records every AEAD key it is handed, so a test can prove a refusal
 * came BEFORE a key was derived or used, that no seal or ML-KEM call is made for a link, and that every key a reader used is
 * wiped when it returns, a throw included. [throwOnSha256OfSize]: the next SHA-256 of an input of exactly that many bytes
 * throws [Injected] instead of answering (an engine fault in the middle of a check).
 */
internal class LinkSpy(private val base: CryptoProvider) : CryptoProvider by base {
    class Injected : Error("a fault injected by the test")

    var hmacs = 0; var aeadEncrypts = 0; var aeadDecrypts = 0
    var sealTos = 0; var sealOpens = 0; var x25519Calls = 0
    var kemKeygens = 0; var kemEncaps = 0; var kemDecaps = 0
    var sha256OfEkSize = 0
    var throwOnSha256OfSize: Int? = null

    /** Every AEAD key this spy was handed, as the very array the caller passed. Each must be all zero after the call returns. */
    val aeadKeys = ArrayList<Pair<String, ByteArray>>()

    fun reset() {
        hmacs = 0; aeadEncrypts = 0; aeadDecrypts = 0; sealTos = 0; sealOpens = 0; x25519Calls = 0
        kemKeygens = 0; kemEncaps = 0; kemDecaps = 0; sha256OfEkSize = 0; throwOnSha256OfSize = null; aeadKeys.clear()
    }

    /** The names of recorded AEAD keys that are not all zero. */
    fun unwipedKeys(): List<String> = aeadKeys.filter { (_, k) -> k.any { it != 0.toByte() } }.map { it.first }

    fun kemCalls(): Int = kemKeygens + kemEncaps + kemDecaps

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        hmacs++
        return base.hmacSha256(key, data)
    }

    override fun sha256(data: ByteArray): ByteArray {
        if (data.size == KeyedLinks.EK_BYTES) sha256OfEkSize++
        if (throwOnSha256OfSize == data.size) {
            throwOnSha256OfSize = null
            throw Injected()
        }
        return base.sha256(data)
    }

    override fun aeadEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        aeadEncrypts++
        aeadKeys += "AEAD key (seal #$aeadEncrypts)" to key
        return base.aeadEncrypt(key, nonce, plaintext, ad)
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        aeadDecrypts++
        aeadKeys += "AEAD key (open #$aeadDecrypts)" to key
        return base.aeadDecrypt(key, nonce, ciphertext, ad)
    }

    override fun sealTo(recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray {
        sealTos++
        return base.sealTo(recipientPublicKey, plaintext)
    }

    override fun sealOpen(publicKey: ByteArray, privateKey: ByteArray, sealed: ByteArray): ByteArray {
        sealOpens++
        return base.sealOpen(publicKey, privateKey, sealed)
    }

    override fun x25519(secretKey: ByteArray, publicKey: ByteArray): ByteArray {
        x25519Calls++
        return base.x25519(secretKey, publicKey)
    }

    override fun mlKem768(): MlKemEngineAccess {
        val inner = base.mlKem768().engine
        val spy = this
        return MlKemEngineAccess(object : MlKemEngine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
                spy.kemKeygens++
                return inner.keypairFromSeed(seed)
            }

            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation {
                spy.kemEncaps++
                return inner.encaps(ek, m)
            }

            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray {
                spy.kemDecaps++
                return inner.decaps(dk, ct)
            }
        })
    }
}
