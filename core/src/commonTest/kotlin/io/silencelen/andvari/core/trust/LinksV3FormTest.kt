package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The version-3 link templates (spec 01 §5.1 "Version-3 templates for F3"; spec 03 §15.1, §15.9) at the level of the shared
 * verifiers, the code every native client and the command-line tool run:
 *
 * 1. The offer and answer signers write the version-3 template and nothing else: `fromKem` (and in an answer `toKem`) is
 *    `hexLower(SHA-256(ek))`, every `pqSig` place is `"none"`, every key once, in the template's order.
 * 2. The statement writer has no version-2 link template left: a version-2 key set is refused whatever version is asked.
 * 3. A version-2 offer or answer is refused by its reader: as `bad_frame` in the form an older client sends it (a frame with
 *    no key after it) and as `bad_statement` when a key is put after it; the version-3 key set marked 2 is `bad_statement`.
 * 4. Every malformed version-3 statement gets its parse verdict: a key hash outside `hex64` (the full key included), keys
 *    reordered, repeated, extra or missing, white space, a `pqSig` place outside its grammar.
 * 5. A filled `pqSig` place is `needs_newer_andvari`, never read as empty, and it is a parse verdict: it comes before the
 *    kind, the key check, `F`, the signer, the signature and the field checks.
 *
 * Every frame here carries the signer's real key after it and comes through a link whose `F` is the signer's F3, so only
 * the defect a row names can decide it. Change an assertion only with a written security review.
 */
class LinksV3FormTest {
    private val crypto = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice = G3.keys(crypto, rows[0].identitySeed)
    private val bob = G3.keys(crypto, rows[1].identitySeed)
    private val linkId = KeyedLinks.linkIdOf(crypto, KeyedLinks.secret)
    private val aliceF = KeyedLinks.linkF(crypto, alice.identityPub, alice.ekSha256)

    private fun aliceOffer(): G3Fields = KeyedLinks.offerV3(linkId, alice)

    /** The recipient's verdict on [frame] with [ek] after it, sealed by the test under this link, through a link of alice's F3. */
    private fun offerVerdict(frame: ByteArray, ek: ByteArray = alice.ek, kind: String = "connect"): String =
        KeyedLinks.verdict(Seam.openOffer(crypto, KeyedLinks.link(aliceF), KeyedLinks.offerEnvelope(crypto, KeyedLinks.secret, frame + ek), KeyedLinks.served(alice, kind = kind), KeyedLinks.T0))

    private fun offerHash(): String = KeyedLinks.frameHash(crypto, KeyedLinks.offerFrame(crypto, alice, aliceOffer()))

    private fun bobAnswer(): G3Fields = KeyedLinks.answerV3(linkId, offerHash(), to = alice, from = bob)

    /** Alice's (the creator's) verdict on [frame] with [ek] after it, sealed by the test under this link's answer key. */
    private fun answerVerdict(frame: ByteArray, ek: ByteArray = bob.ek): String =
        KeyedLinks.verdict(
            Seam.openAnswer(
                crypto, KeyedLinks.secret, offerHash(), KeyedLinks.ALICE, alice.identityPub, alice.ekSha256,
                KeyedLinks.answerEnvelope(crypto, KeyedLinks.secret, frame + ek), KeyedLinks.BOB,
            ),
        )

    @Test fun theRigsKeysAreF3sKeys() {
        for ((row, keys) in rows.zip(listOf(alice, bob))) {
            assertContentEquals(row.identityPub, keys.identityPub, row.name)
            assertContentEquals(row.ekSha256, keys.ekSha256, row.name)
            assertContentEquals(row.f3, KeyedLinks.f3(crypto, keys.identityPub, keys.ekSha256), "${row.name}: the rig's F3 by hand is f3.json's")
        }
    }

    @Test fun controls_theHonestOfferAndAnswerOpen() {
        assertEquals("ok", offerVerdict(KeyedLinks.offerFrame(crypto, alice, aliceOffer())))
        assertEquals("ok", answerVerdict(KeyedLinks.answerFrame(crypto, bob, bobAnswer())))
    }

    // ------------------------------------------------------------------ 1. the signers write version 3 only

    @Test fun theOfferSignerWritesTheVersion3TemplateAndNothingElse() {
        val commit = "cd".repeat(32)
        val fields = Seam.offerFields(
            linkId, LinkKind.CONNECT, KeyedLinks.ORIGIN, KeyedLinks.INSTANCE, KeyedLinks.CARD_HASH, KeyedLinks.ALICE, alice.identityB64, alice.kemKey, "Alice", commit,
            KeyedLinks.EXPIRES, KeyedLinks.T0,
        )
        val frame = Seam.signOffer(crypto, alice.signing, fields)
        val expected = "{\"v\":3,\"purpose\":\"link-offer\",\"linkId\":\"$linkId\",\"kind\":\"connect\",\"origin\":\"${KeyedLinks.ORIGIN}\"," +
            "\"instanceId\":\"${KeyedLinks.INSTANCE}\",\"cardHash\":\"${KeyedLinks.CARD_HASH}\",\"from\":\"${KeyedLinks.ALICE}\",\"fromKey\":\"${alice.identityB64}\"," +
            "\"fromKem\":\"${alice.kemKey}\",\"fromPqSig\":\"none\",\"name\":\"${KeyedLinks.nameB64("Alice")}\",\"commit\":\"$commit\"," +
            "\"expiresAt\":${KeyedLinks.EXPIRES},\"issuedAt\":${KeyedLinks.T0}}"
        assertEquals(expected, KeyedLinks.statementOf(frame), "the offer statement, byte for byte (spec 01 §5.1, link-offer v3)")
        assertEquals(expected, aliceOffer().render(), "the rig writes the same template")
        val parts = assertIs<Checked.Ok<FrameParts>>(SignedFrame.split(frame)).value
        assertEquals(TrustPurpose.LINK_OFFER, parts.purpose)
        assertContentEquals(alice.signPub, parts.signerPub)
        // What the signer writes, the reader takes, and the fields it hands out sign to the same bytes.
        val opened = assertIs<Checked.Ok<OpenedOffer>>(
            Seam.openOffer(crypto, KeyedLinks.link(aliceF), KeyedLinks.offerEnvelope(crypto, KeyedLinks.secret, frame + alice.ek), KeyedLinks.served(alice), KeyedLinks.T0),
        ).value
        val signed = assertIs<OpenedOffer.Signed>(opened)
        assertEquals(alice.kemKey, Seam.fromKemOf(signed.fields))
        assertContentEquals(frame, Seam.signOffer(crypto, alice.signing, signed.fields))
    }

    @Test fun theAnswerSignerWritesTheVersion3TemplateAndNothingElse() {
        val oh = offerHash()
        val nonce = Bytes.toB64(KeyedLinks.nonceB)
        val fields = Seam.answerFields(linkId, oh, KeyedLinks.ALICE, alice.identityB64, alice.kemKey, KeyedLinks.BOB, bob.identityB64, bob.kemKey, "Bob", nonce, KeyedLinks.T0 + 60_000)
        val frame = Seam.signAnswer(crypto, bob.signing, fields)
        val expected = "{\"v\":3,\"purpose\":\"link-answer\",\"linkId\":\"$linkId\",\"offerHash\":\"$oh\",\"to\":\"${KeyedLinks.ALICE}\"," +
            "\"toKey\":\"${alice.identityB64}\",\"toKem\":\"${alice.kemKey}\",\"toPqSig\":\"none\",\"from\":\"${KeyedLinks.BOB}\"," +
            "\"fromKey\":\"${bob.identityB64}\",\"fromKem\":\"${bob.kemKey}\",\"fromPqSig\":\"none\",\"name\":\"${KeyedLinks.nameB64("Bob")}\"," +
            "\"nonce\":\"$nonce\",\"issuedAt\":${KeyedLinks.T0 + 60_000}}"
        assertEquals(expected, KeyedLinks.statementOf(frame), "the answer statement, byte for byte (spec 01 §5.1, link-answer v3)")
        assertEquals(expected, bobAnswer().render())
        assertEquals(TrustPurpose.LINK_ANSWER, assertIs<Checked.Ok<FrameParts>>(SignedFrame.split(frame)).value.purpose)
        val opened = assertIs<Checked.Ok<OpenedAnswer>>(
            Seam.openAnswer(crypto, KeyedLinks.secret, oh, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, KeyedLinks.answerEnvelope(crypto, KeyedLinks.secret, frame + bob.ek), KeyedLinks.BOB),
        ).value
        assertEquals(alice.kemKey, Seam.toKemOf(opened.fields))
        assertEquals(bob.kemKey, Seam.fromKemOf(opened.fields))
        assertContentEquals(frame, Seam.signAnswer(crypto, bob.signing, opened.fields))
    }

    @Test fun theSignersRefuseAKeyHashOutsideItsGrammar() {
        val bad = listOf(
            alice.kemKey.uppercase(), alice.kemKey.dropLast(1), alice.kemKey + "0", "none", "", Bytes.toB64(alice.ekSha256),
            Bytes.toHexLower(alice.ek),
        )
        for (kem in bad) {
            assertFailsWith<IllegalArgumentException>("offer fromKem '${kem.take(70)}'") {
                Seam.signOffer(
                    crypto, alice.signing,
                    Seam.offerFields(linkId, LinkKind.CONNECT, KeyedLinks.ORIGIN, KeyedLinks.INSTANCE, KeyedLinks.CARD_HASH, KeyedLinks.ALICE, alice.identityB64, kem, "Alice", "cd".repeat(32), KeyedLinks.EXPIRES, KeyedLinks.T0),
                )
            }
            assertFailsWith<IllegalArgumentException>("answer toKem '${kem.take(70)}'") {
                Seam.signAnswer(
                    crypto, bob.signing,
                    Seam.answerFields(linkId, offerHash(), KeyedLinks.ALICE, alice.identityB64, kem, KeyedLinks.BOB, bob.identityB64, bob.kemKey, "Bob", Bytes.toB64(KeyedLinks.nonceB), KeyedLinks.T0),
                )
            }
            assertFailsWith<IllegalArgumentException>("answer fromKem '${kem.take(70)}'") {
                Seam.signAnswer(
                    crypto, bob.signing,
                    Seam.answerFields(linkId, offerHash(), KeyedLinks.ALICE, alice.identityB64, alice.kemKey, KeyedLinks.BOB, bob.identityB64, kem, "Bob", Bytes.toB64(KeyedLinks.nonceB), KeyedLinks.T0),
                )
            }
        }
    }

    // ------------------------------------------------------------------ 2. no version-2 link writer

    @Test fun theStatementWriterHasNoVersion2LinkTemplate() {
        val v2Offer = KeyedLinks.offerV2(linkId, alice).list.filter { it.first != "v" && it.first != "purpose" }.associate { (k, raw) -> k to raw.trim('"') }
        val v2Answer = KeyedLinks.answerV2(linkId, offerHash(), alice, bob).list.filter { it.first != "v" && it.first != "purpose" }.associate { (k, raw) -> k to raw.trim('"') }
        assertFailsWith<IllegalArgumentException>("a version-2 offer key set is not written") { StatementCodec.encode(TrustPurpose.LINK_OFFER, v2Offer) }
        assertFailsWith<IllegalArgumentException>("not even when version 2 is asked for") { StatementCodec.encode(TrustPurpose.LINK_OFFER, v2Offer, version = 2) }
        assertFailsWith<IllegalArgumentException>("a version-2 answer key set is not written") { StatementCodec.encode(TrustPurpose.LINK_ANSWER, v2Answer) }
        assertFailsWith<IllegalArgumentException> { StatementCodec.encode(TrustPurpose.LINK_ANSWER, v2Answer, version = 2) }
    }

    // ------------------------------------------------------------------ 3. version 2 is refused by both readers

    @Test fun aVersion2OfferIsRefused() {
        val v2 = KeyedLinks.offerFrame(crypto, alice, KeyedLinks.offerV2(linkId, alice))
        // As an older client sends it: the frame alone, which is shorter than 103 + 1,184 bytes.
        assertEquals("bad_frame", offerVerdict(v2, ek = ByteArray(0)), "a frame with no key after it (spec 03 §15.1)")
        // With a key after it, the statement itself is refused: readers of 0x06 accept only version 3.
        assertEquals("bad_statement", offerVerdict(v2), "version 2 with a key after it")
        assertEquals("bad_statement", offerVerdict(KeyedLinks.offerFrame(crypto, alice, aliceOffer().with("v", "2"))), "the version-3 key set marked 2")
        assertEquals("bad_statement", offerVerdict(KeyedLinks.offerFrame(crypto, alice, aliceOffer().with("v", "4"))), "marked 4")
        val marked3 = offerVerdict(KeyedLinks.offerFrame(crypto, alice, KeyedLinks.offerV2(linkId, alice, v = "3")))
        assertTrue(marked3 in setOf("bad_statement", "non_canonical"), "the version-2 key set marked 3: $marked3")
    }

    @Test fun aVersion2AnswerIsRefused() {
        val v2 = KeyedLinks.answerFrame(crypto, bob, KeyedLinks.answerV2(linkId, offerHash(), alice, bob))
        assertEquals("bad_frame", answerVerdict(v2, ek = ByteArray(0)), "a frame with no key after it")
        assertEquals("bad_statement", answerVerdict(v2), "version 2 with a key after it")
        assertEquals("bad_statement", answerVerdict(KeyedLinks.answerFrame(crypto, bob, bobAnswer().with("v", "2"))))
        val marked3 = answerVerdict(KeyedLinks.answerFrame(crypto, bob, KeyedLinks.answerV2(linkId, offerHash(), alice, bob, v = "3")))
        assertTrue(marked3 in setOf("bad_statement", "non_canonical"), "the version-2 key set marked 3: $marked3")
    }

    // ------------------------------------------------------------------ 4. malformed version 3

    private fun malformedOffers(): List<Triple<String, ByteArray, String>> {
        val good = aliceOffer()
        val s = { f: G3Fields -> KeyedLinks.offerFrame(crypto, alice, f) }
        return listOf(
            Triple("fromKem in upper case", s(good.with("fromKem", KeyedLinks.q(alice.kemKey.uppercase()))), "non_canonical"),
            Triple("fromKem of 63 hex", s(good.with("fromKem", KeyedLinks.q(alice.kemKey.dropLast(1)))), "non_canonical"),
            Triple("fromKem of 65 hex", s(good.with("fromKem", KeyedLinks.q(alice.kemKey + "0"))), "non_canonical"),
            Triple("fromKem none", s(good.with("fromKem", KeyedLinks.q("none"))), "non_canonical"),
            Triple("fromKem as base64url", s(good.with("fromKem", KeyedLinks.q(Bytes.toB64(alice.ekSha256)))), "non_canonical"),
            Triple("fromKem as a number", s(good.with("fromKem", "1")), "non_canonical"),
            // The whole 1,184-byte key where its hash belongs: the statement is over 1,024 bytes, so the frame is too long.
            Triple("fromKem of 960 hex characters, so the statement is over 1,024 bytes while the envelope fits", s(good.with("fromKem", KeyedLinks.q(Bytes.toHexLower(alice.ek.copyOf(480))))), "bad_frame"),
            Triple("fromPqSig before fromKem", s(good.moved("fromKem", after = "fromPqSig")), "non_canonical"),
            Triple("fromKem before fromKey", s(good.moved("fromKey", after = "fromKem")), "non_canonical"),
            Triple("fromKem after name", s(good.moved("fromKem", after = "name")), "non_canonical"),
            Triple("fromKem twice", s(good.doubled("fromKem")), "non_canonical"),
            Triple("fromPqSig twice", s(good.doubled("fromPqSig")), "non_canonical"),
            Triple("an extra ek field at the end", s(good.plus("ek", KeyedLinks.q(Bytes.toB64(alice.ekSha256)))), "non_canonical"),
            Triple("an extra kemKey field after fromKem", s(good.plus("kemKey", KeyedLinks.q(alice.kemKey), after = "fromKem")), "non_canonical"),
            Triple("no fromKem", s(good.without("fromKem")), "non_canonical"),
            Triple("no fromPqSig", s(good.without("fromPqSig")), "non_canonical"),
            Triple("white space after a comma", G3.frame(crypto, alice.signing, good.render().replace(",\"fromKem\"", ", \"fromKem\""), purpose = 0x06), "non_canonical"),
            Triple("fromPqSig empty", s(good.with("fromPqSig", KeyedLinks.q(""))), "non_canonical"),
            Triple("fromPqSig of 201 characters", s(good.with("fromPqSig", KeyedLinks.q("x".repeat(201)))), "non_canonical"),
            Triple("fromPqSig as a number", s(good.with("fromPqSig", "0")), "non_canonical"),
        )
    }

    @Test fun everyMalformedVersion3OfferGetsItsParseVerdict() {
        for ((name, frame, verdict) in malformedOffers()) assertEquals(verdict, offerVerdict(frame), name)
    }

    @Test fun everyMalformedVersion3AnswerGetsItsParseVerdict() {
        val good = bobAnswer()
        val s = { f: G3Fields -> KeyedLinks.answerFrame(crypto, bob, f) }
        val cases = listOf(
            Triple("toKem in upper case", s(good.with("toKem", KeyedLinks.q(alice.kemKey.uppercase()))), "non_canonical"),
            Triple("fromKem of 63 hex", s(good.with("fromKem", KeyedLinks.q(bob.kemKey.dropLast(1)))), "non_canonical"),
            Triple("toKem none", s(good.with("toKem", KeyedLinks.q("none"))), "non_canonical"),
            Triple("fromKem and toKem swapped in place", s(good.moved("toKem", after = "fromKem")), "non_canonical"),
            Triple("toPqSig before toKem", s(good.moved("toKem", after = "toPqSig")), "non_canonical"),
            Triple("toKem twice", s(good.doubled("toKem")), "non_canonical"),
            Triple("no toKem", s(good.without("toKem")), "non_canonical"),
            Triple("no fromPqSig", s(good.without("fromPqSig")), "non_canonical"),
            Triple("an extra ek field", s(good.plus("ek", KeyedLinks.q(Bytes.toB64(bob.ekSha256)), after = "fromKem")), "non_canonical"),
            Triple("toPqSig empty", s(good.with("toPqSig", KeyedLinks.q(""))), "non_canonical"),
            Triple("fromPqSig of 201 characters", s(good.with("fromPqSig", KeyedLinks.q("x".repeat(201)))), "non_canonical"),
        )
        for ((name, frame, verdict) in cases) assertEquals(verdict, answerVerdict(frame), name)
    }

    // ------------------------------------------------------------------ 5. a filled pqSig place

    @Test fun aFilledFromPqSigNeedsANewerAndvariAndComesBeforeEveryLaterCheck() {
        val filled = listOf("ed25519", "mldsa65:" + "ab".repeat(32), "NONE", "none ", " none", "nonE", "0", "x".repeat(200), "none,")
        for (pqSig in filled) {
            assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, alice, aliceOffer().with("fromPqSig", KeyedLinks.q(pqSig)))), "fromPqSig '$pqSig'")
        }
        val filledOffer = aliceOffer().with("fromPqSig", KeyedLinks.q("ed25519"))
        // A reader never computes F3 as if the place were empty, nor checks the key, the kind, the signer or the fields.
        assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, alice, filledOffer), kind = "register"), "before kind_mismatch")
        assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, alice, filledOffer), ek = bob.ek), "before kem_mismatch")
        assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, bob, filledOffer)), "before the signer")
        assertEquals(G3.NEEDS_NEWER, offerVerdict(G3.flipSignature(KeyedLinks.offerFrame(crypto, alice, filledOffer))), "before the signature")
        assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, alice, filledOffer.with("expiresAt", "1"))), "before the expiry")
        assertEquals(G3.NEEDS_NEWER, offerVerdict(KeyedLinks.offerFrame(crypto, alice, filledOffer.with("linkId", KeyedLinks.q(Ids.id16(9))))), "before the link id")
        // F over a place that is not empty: still refused as a newer form, never as creator_mismatch.
        val otherF = KeyedLinks.link(KeyedLinks.oldF(crypto, alice.identityPub))
        val r = Seam.openOffer(crypto, otherF, KeyedLinks.offerEnvelope(crypto, KeyedLinks.secret, KeyedLinks.offerFrame(crypto, alice, filledOffer) + alice.ek), KeyedLinks.served(alice), KeyedLinks.T0)
        assertEquals(G3.NEEDS_NEWER, KeyedLinks.verdict(r), "before F")
    }

    @Test fun aFilledToOrFromPqSigInAnAnswerNeedsANewerAndvari() {
        for (place in listOf("toPqSig", "fromPqSig")) {
            for (pqSig in listOf("ed25519", "NONE", "x".repeat(200))) {
                assertEquals(G3.NEEDS_NEWER, answerVerdict(KeyedLinks.answerFrame(crypto, bob, bobAnswer().with(place, KeyedLinks.q(pqSig)))), "$place '$pqSig'")
            }
            val filled = bobAnswer().with(place, KeyedLinks.q("ed25519"))
            assertEquals(G3.NEEDS_NEWER, answerVerdict(KeyedLinks.answerFrame(crypto, bob, filled), ek = alice.ek), "$place: before kem_mismatch")
            assertEquals(G3.NEEDS_NEWER, answerVerdict(KeyedLinks.answerFrame(crypto, alice, filled)), "$place: before the signer")
            assertEquals(G3.NEEDS_NEWER, answerVerdict(G3.flipSignature(KeyedLinks.answerFrame(crypto, bob, filled))), "$place: before the signature")
            assertEquals(G3.NEEDS_NEWER, answerVerdict(KeyedLinks.answerFrame(crypto, bob, filled.with("toKem", KeyedLinks.q(bob.kemKey)))), "$place: before misaddressed")
        }
    }
}
