package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes

/*
 * THE SEAM OF THE VERSION-3 LINK TESTS (core): the ONE file of the core tests that names an API before it exists (spec 01
 * §5.1 "Version-3 templates for F3", §5.6, §6.8 "Links do not seal", §6.9; spec 03 §15.1 "Keyed frame", §15.9).
 *
 * A signed link offer (0x06) or answer (0x07) is a version-3 statement naming its signer's ML-KEM key by its hash
 * (`fromKem`; an answer also names the creator's, `toKem`), and the envelope's plaintext is `frame ‖ ek`, the signer's
 * full 1,184-byte key last. The link's `F` is the first 16 bytes of F3. The envelope cap is 3,233 bytes (4,311
 * characters).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds or changes. Whoever builds it replaces the RIGHT-HAND
 * SIDE of a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it
 * must MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here hashes, splits, joins, re-encodes or re-checks a key, a frame or a field before it reaches the product.
 *   In particular no entry compares an `ek` with a `fromKem` or `toKem`: that comparison is what is tested.
 * - The lists below (the files allowed to name a thing) are closed. A file added to one is a change of the tests, and needs
 *   a written security review like any assertion; renaming a listed file is an alignment.
 * - Each refusal mapping catches exactly one product type. Never widen it to `Exception` or `Throwable`: an unexpected
 *   exception must reach the test and fail it.
 */

/** What the keyed sealer did. */
sealed interface KeyedSeal {
    /** The envelope bytes (version, alg, nonce, ciphertext and tag), not yet base64url. */
    class Sealed(val envelope: ByteArray) : KeyedSeal

    /** A named refusal: the product's own type (simple name) and message, so a test can prove several refusals are one. */
    class Refused(val refusalType: String, val message: String?) : KeyedSeal
}

/** What asking for a link's `F` came to. */
sealed interface LinkFOutcome {
    class Value(val f: String) : LinkFOutcome

    /** A named refusal: the product's own type (simple name) and message. */
    class Refused(val refusalType: String, val message: String?) : LinkFOutcome
}

internal object LinksV3TestSeam {

    // ------------------------------------------------------------------ the fields

    /**
     * PLACEHOLDER O1: the fields of a version-3 connect or register offer as the engine fills them: [fromKemHex] is
     * `hexLower(SHA-256(ek))` of the creator's ML-KEM-768 key. `fromPqSig` is the empty place (`"none"`), which this entry
     * does not name because no caller may choose another value; if the real type carries it as a field, it is `"none"` by
     * its default, never a value a test hands in.
     */
    fun offerFields(
        linkId: String, kind: LinkKind, origin: String, instanceId: String, cardHash: String, from: String, fromKey: String,
        fromKemHex: String, name: String, commit: String, expiresAt: Long, issuedAt: Long,
    ): LinkOfferFields = LinkOfferFields(
        linkId = linkId, kind = kind, origin = origin, instanceId = instanceId, cardHash = cardHash, from = from, fromKey = fromKey,
        fromKem = fromKemHex, name = name, commit = commit, expiresAt = expiresAt, issuedAt = issuedAt,
    )

    /** PLACEHOLDER O2: the `fromKem` text an offer's fields carry (64 lowercase hex), as the reader hands it out. */
    fun fromKemOf(fields: LinkOfferFields): String = fields.fromKem

    /**
     * PLACEHOLDER A1: the fields of a version-3 answer: [toKemHex] the creator's key hash (the offer's `fromKem`),
     * [fromKemHex] the answerer's. Both `pqSig` places are `"none"` by default, as in [offerFields].
     */
    fun answerFields(
        linkId: String, offerHash: String, to: String, toKey: String, toKemHex: String, from: String, fromKey: String,
        fromKemHex: String, name: String, nonce: String, issuedAt: Long,
    ): LinkAnswerFields = LinkAnswerFields(
        linkId = linkId, offerHash = offerHash, to = to, toKey = toKey, toKem = toKemHex, from = from, fromKey = fromKey,
        fromKem = fromKemHex, name = name, nonce = nonce, issuedAt = issuedAt,
    )

    /** PLACEHOLDER A2: the `toKem` text an answer's fields carry. */
    fun toKemOf(fields: LinkAnswerFields): String = fields.toKem

    /** PLACEHOLDER A3: the `fromKem` text an answer's fields carry. */
    fun fromKemOf(fields: LinkAnswerFields): String = fields.fromKem

    // ------------------------------------------------------------------ signing and sealing

    /** EXISTS TODAY (S1): the one signer of an offer frame. After the change it writes the version-3 template only. */
    fun signOffer(crypto: CryptoProvider, signer: KeyPairBytes, fields: LinkOfferFields): ByteArray = LinkOffer.sign(crypto, signer, fields)

    /** EXISTS TODAY (S2): the one signer of an answer frame. After the change it writes the version-3 template only. */
    fun signAnswer(crypto: CryptoProvider, signer: KeyPairBytes, fields: LinkAnswerFields): ByteArray = LinkAnswer.sign(crypto, signer, fields)

    /**
     * PLACEHOLDER K1: the ONE sealer of a signed offer: `Envelope(offerKey, frame ‖ ek, AD = "andvari/v2|link-offer|" +
     * linkId)`, where [ek] is the creator's full ML-KEM-768 key. It refuses (R1) an [ek] that is not 1,184 bytes or fails
     * the FIPS 203 check, an [ek] whose SHA-256 is not the frame's `fromKem` (an offer every reader would refuse as
     * `kem_mismatch`), a frame that is not a version-3 0x06 frame, and a result over the cap. The engine seals every offer
     * through this call (source guard: [KEYED_OFFER_SEAL_CALL]).
     */
    fun sealOffer(crypto: CryptoProvider, keys: LinkKeys, frame: ByteArray, ek: ByteArray): KeyedSeal =
        keyed { LinkOffer.sealKeyed(crypto, keys, frame, ek) }

    /** PLACEHOLDER K2: the same for an answer: `Envelope(answerKey, frame ‖ ek, AD = "andvari/v2|link-answer|" + linkId)`. */
    fun sealAnswer(crypto: CryptoProvider, keys: LinkKeys, frame: ByteArray, ek: ByteArray): KeyedSeal =
        keyed { LinkAnswer.sealKeyed(crypto, keys, frame, ek) }

    /** PLACEHOLDER R1: the keyed sealers' one refusal type (what this package's builders throw when a caller breaks their contract). */
    private inline fun keyed(block: () -> ByteArray): KeyedSeal = try {
        KeyedSeal.Sealed(block())
    } catch (e: IllegalArgumentException) { // PLACEHOLDER R1
        KeyedSeal.Refused(e::class.simpleName ?: "?", e.message)
    }

    /**
     * EXISTS TODAY (H1): the envelope of a host offer's JSON (setup, enrol), which carries no key. Refuses a result over the
     * cap with `IllegalArgumentException`. If the change gives host offers a sealer of their own, it is aligned here.
     */
    fun sealHostOffer(crypto: CryptoProvider, keys: LinkKeys, json: ByteArray): ByteArray = LinkOffer.seal(crypto, keys, json)

    // ------------------------------------------------------------------ the two readers

    /** EXISTS TODAY (R2): the recipient's checks on an offer (spec 03 §15.9, recipient steps 3 to 6), in their order. */
    fun openOffer(crypto: CryptoProvider, link: ParsedLink, envelope: ByteArray, served: ServedLink, nowMs: Long): Checked<OpenedOffer, LinkVerdict> =
        LinkOffer.open(crypto, link, envelope, served, nowMs)

    /**
     * PLACEHOLDER P1: the creator's full ML-KEM key an opened offer carries (the last 1,184 bytes of the plaintext), as a
     * copy the caller owns. Handed out only once `SHA-256(ek)` equals `fromKem`.
     */
    fun offerEk(offer: OpenedOffer.Signed): ByteArray = offer.ek

    /**
     * PLACEHOLDER X1: the creating device's checks on an answer (spec 03 §15.9, creator steps 2 onwards), with [myEkSha256]
     * the SHA-256 of THIS account's own seed-derived ML-KEM key, which the answer's `toKem` must name (`misaddressed`).
     */
    fun openAnswer(
        crypto: CryptoProvider, secret: ByteArray, offerHash: String, myUserId: String, myIdentityPub: ByteArray, myEkSha256: ByteArray,
        envelope: ByteArray, servedAnswererUserId: String,
    ): Checked<OpenedAnswer, LinkVerdict> =
        LinkAnswer.open(crypto, secret, offerHash, myUserId, myIdentityPub, myEkSha256, envelope, servedAnswererUserId)

    /** PLACEHOLDER P2: the answerer's full ML-KEM key an opened answer carries, as a copy the caller owns. */
    fun answerEk(answer: OpenedAnswer): ByteArray = answer.ek

    // ------------------------------------------------------------------ the link's F

    /**
     * PLACEHOLDER F1: the link's `F` for a creator with identity key [identityPub] and ML-KEM key [ek]: base64url of the
     * first 16 bytes of F3 (spec 01 §5.6) with the empty place. Refuses (R3) an [ek] that fails the FIPS 203 check and keys
     * of the wrong length: no `F` is ever made of a key no engine may encapsulate to. The engine composes every link's `F`
     * through this call (source guard: [F_CALL]).
     */
    fun linkF(crypto: CryptoProvider, identityPub: ByteArray, ek: ByteArray): LinkFOutcome = try {
        LinkFOutcome.Value(LinkUrl.creatorFingerprint(crypto, identityPub, ek))
    } catch (e: CryptoException) { // PLACEHOLDER R3: today IdentityF3.ofEmptyPlace refuses with a CryptoException
        LinkFOutcome.Refused(e::class.simpleName ?: "?", e.message)
    }

    // ------------------------------------------------------------------ sizes

    /** EXISTS TODAY (Z1): the client's cap on an offer or answer envelope, in bytes. 3,233 after the change. */
    val maxEnvelopeBytes: Int get() = Links.MAX_ENVELOPE_BYTES

    // ------------------------------------------------------------------ the vectors

    /** PLACEHOLDER V1: the oracle's link vector file, regenerated in place with the version-3 forms. */
    const val LINKS_VECTOR_FILE = "links.json"

    /** PLACEHOLDER V2: the key under which each account of the vector file names `hexLower(SHA-256(ek))` of its seed's key. */
    const val ACCOUNT_EK_SHA256_KEY = "ekSha256Hex"

    /** PLACEHOLDER V3: the key under which each `fingerprint` row names the `hexLower(SHA-256(ek))` its `f` is over. */
    const val FINGERPRINT_EK_SHA256_KEY = "ekSha256Hex"

    // ------------------------------------------------------------------ names and closed lists for the source guards

    /** PLACEHOLDER N1: the call [linkF] makes, as written in the engine's source. */
    const val F_CALL = "LinkUrl.creatorFingerprint"

    /** PLACEHOLDER N2: the call [sealOffer] makes, as written in the engine's source. */
    const val KEYED_OFFER_SEAL_CALL = "LinkOffer.sealKeyed"

    /** PLACEHOLDER N3: the call [sealAnswer] makes, as written in the engine's source. */
    const val KEYED_ANSWER_SEAL_CALL = "LinkAnswer.sealKeyed"

    private const val CORE = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"

    /** The file that holds the link formats, their sealers and readers. */
    const val LINKS_SOURCE = CORE + "trust/Links.kt"

    /** The engine of links: it makes offers and answers and reads both. */
    const val ENGINE_SOURCE = CORE + "client/link/WireLinkFlows.kt"

    /**
     * Every main file that makes, carries or reads a link offer or answer (closed): none of them may seal to a public key,
     * encapsulate, decapsulate or run X25519. Links are envelopes under keys from the link's secret (spec 01 §6.8, "Links
     * do not seal").
     */
    val LINK_SOURCES: List<String> = listOf(
        LINKS_SOURCE,
        ENGINE_SOURCE,
        CORE + "client/link/LinkFlows.kt",
        CORE + "client/link/LinkStores.kt",
        CORE + "client/link/Contacts.kt",
        CORE + "app/LinksApi.kt",
        CORE + "app/engine/EngineLinks.kt",
        CORE + "model/wire/WireLinks.kt",
        CORE + "iphone/IphoneLinksRows.kt",
    )

    /**
     * Main files that may name a link's envelope AD (`Ad.linkOffer`, `Ad.linkAnswer`, or the AD text itself), closed: the
     * AD's definition, the link formats, and the host's minting of setup and enrol offers (host JSON, no key).
     */
    val LINK_AD_SITES: List<String> = listOf(
        CORE + "crypto/Ad.kt",
        LINKS_SOURCE,
        "server/src/main/kotlin/io/silencelen/andvari/server/HostLinks.kt",
    )
}
