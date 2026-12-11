package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The keyed frame of a link (spec 03 §15.1 "Keyed frame", §15.9; spec 01 §5.6, §6.8 "Links do not seal"):
 *
 * 1. The envelope's plaintext is exactly `frame ‖ ek`, the signer's 1,184-byte key last; the sealers refuse a key that is not
 *    the frame's `fromKem`, a key FIPS 203 refuses, and no key at all, with one refusal, before anything is sealed.
 * 2. A reader splits at exactly 1,184 bytes from the end: a plaintext shorter than `103 + 1,184` bytes is `bad_frame`; a key
 *    one byte short or long, or put before the frame, never opens.
 * 3. `kem_mismatch`: a carried key whose SHA-256 is not `fromKem` (another account's, one bit off, an attacker's) is refused,
 *    nothing is handed out, and it comes in its place: after the parse and the kind, before `F`, the signer, the signature
 *    and the field checks. On the creator's side: after the parse, before the signer, `link_mismatch`, `offer_mismatch`,
 *    `misaddressed`; and an answer naming another `toKem` than this account's is `misaddressed`.
 * 4. The link's `F` is F3 over the identity key and `SHA-256(ek)`, never the old `SHA-256(identityPub)` form, and both
 *    sides compute the same one; a key swapped in, with a frame signed to match, changes F3 and is `creator_mismatch`.
 * 5. The bindings: an envelope moved to another link, another AD or the other direction does not open; a frame of another
 *    link sealed under this one is `link_mismatch`.
 * 6. Every AEAD key a reader used is wiped when it returns: after an open, after every refusal, and when a fault throws in
 *    the middle of the key check. No answer is ever made of a throw.
 * 7. Links seal nothing to a public key: no `crypto_box_seal`, no ML-KEM call, no X25519, on either side.
 *
 * Change an assertion only with a written security review.
 */
class LinksV3KeyedFrameTest {
    private val base = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice = G3.keys(base, rows[0].identitySeed)
    private val bob = G3.keys(base, rows[1].identitySeed)
    private val carol = G3.keys(base, ByteArray(32) { (0xC0 + it).toByte() })
    private val mallory = G3.keys(base, ByteArray(32) { (0x4D + 3 * it).toByte() })
    private val linkId = KeyedLinks.linkIdOf(base, KeyedLinks.secret)
    private val aliceF = KeyedLinks.linkF(base, alice.identityPub, alice.ekSha256)

    private val aliceFrame: ByteArray = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice))
    private val offerHash: String = KeyedLinks.frameHash(base, aliceFrame)
    private val bobFrame: ByteArray = KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, to = alice, from = bob))

    private fun openOffer(
        plaintext: ByteArray, crypto: CryptoProvider = base, link: ParsedLink = KeyedLinks.link(aliceF), served: ServedLink = KeyedLinks.served(alice),
        now: Long = KeyedLinks.T0, secret: ByteArray = KeyedLinks.secret,
    ): Checked<OpenedOffer, LinkVerdict> = Seam.openOffer(crypto, link, KeyedLinks.offerEnvelope(base, secret, plaintext), served, now)

    private fun offerVerdict(plaintext: ByteArray, link: ParsedLink = KeyedLinks.link(aliceF), served: ServedLink = KeyedLinks.served(alice), now: Long = KeyedLinks.T0): String =
        KeyedLinks.verdict(openOffer(plaintext, link = link, served = served, now = now))

    private fun openAnswer(
        plaintext: ByteArray, crypto: CryptoProvider = base, myEkSha256: ByteArray = alice.ekSha256, servedAnswerer: String = KeyedLinks.BOB,
        offer: String = offerHash,
    ): Checked<OpenedAnswer, LinkVerdict> =
        Seam.openAnswer(crypto, KeyedLinks.secret, offer, KeyedLinks.ALICE, alice.identityPub, myEkSha256, KeyedLinks.answerEnvelope(base, KeyedLinks.secret, plaintext), servedAnswerer)

    private fun answerVerdict(plaintext: ByteArray, myEkSha256: ByteArray = alice.ekSha256, servedAnswerer: String = KeyedLinks.BOB, offer: String = offerHash): String =
        KeyedLinks.verdict(openAnswer(plaintext, myEkSha256 = myEkSha256, servedAnswerer = servedAnswerer, offer = offer))

    // ------------------------------------------------------------------ 1. frame ‖ ek, and the sealers

    @Test fun anHonestOfferCarriesTheCreatorsKeyLastAndTheReaderHandsItOut() {
        val keys = Links.deriveKeys(base, KeyedLinks.secret)
        val sealed = assertIs<KeyedSeal.Sealed>(Seam.sealOffer(base, keys, aliceFrame, alice.ek), "the creator's own key is carried").envelope
        // The plaintext, opened by the test: the frame, then the key, nothing else.
        assertContentEquals(aliceFrame + alice.ek, KeyedLinks.openOfferEnvelope(base, KeyedLinks.secret, sealed), "plaintext = frame ‖ ek (spec 03 §15.1)")
        val opened = assertIs<OpenedOffer.Signed>(
            assertIs<Checked.Ok<OpenedOffer>>(Seam.openOffer(base, KeyedLinks.link(aliceF), sealed, KeyedLinks.served(alice), KeyedLinks.T0)).value,
        )
        assertEquals(offerHash, opened.offerHash, "the offer hash is over the frame alone, never over the key")
        val ek1 = Seam.offerEk(opened)
        assertContentEquals(alice.ek, ek1, "the key handed out is the one carried")
        ek1.fill(0)
        assertContentEquals(alice.ek, Seam.offerEk(opened), "and it is a copy: the caller's array is the caller's")
    }

    @Test fun anHonestAnswerCarriesTheAnswerersKeyLastAndTheReaderHandsItOut() {
        val keys = Links.deriveKeys(base, KeyedLinks.secret)
        val sealed = assertIs<KeyedSeal.Sealed>(Seam.sealAnswer(base, keys, bobFrame, bob.ek)).envelope
        assertContentEquals(bobFrame + bob.ek, KeyedLinks.openAnswerEnvelope(base, KeyedLinks.secret, sealed))
        val opened = assertIs<Checked.Ok<OpenedAnswer>>(
            Seam.openAnswer(base, KeyedLinks.secret, offerHash, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, sealed, KeyedLinks.BOB),
        ).value
        assertEquals(KeyedLinks.frameHash(base, bobFrame), opened.answerHash, "the answer hash is over the frame alone")
        val ek1 = Seam.answerEk(opened)
        assertContentEquals(bob.ek, ek1)
        ek1.fill(0)
        assertContentEquals(bob.ek, Seam.answerEk(opened))
    }

    @Test fun theSealersRefuseEveryKeyThatIsNotTheFramesOwnAndSealNothing() {
        val keys = Links.deriveKeys(base, KeyedLinks.secret)
        val wrong = listOf(
            "another account's key" to bob.ek,
            "the key one bit off" to KeyedLinks.ekOtherRho(alice.ek),
            "no key" to ByteArray(0),
            "the key's hash" to alice.ekSha256,
        ) + G3.refusedEks()
        val refusals = ArrayList<Pair<String, KeyedSeal.Refused>>()
        for ((what, ek) in wrong) {
            val spy = LinkSpy(base)
            refusals += what to assertIs<KeyedSeal.Refused>(Seam.sealOffer(spy, keys, aliceFrame, ek), "offer: $what")
            assertEquals(0, spy.aeadEncrypts, "offer: $what: nothing is sealed")
            refusals += what to assertIs<KeyedSeal.Refused>(Seam.sealAnswer(spy, keys, bobFrame, if (ek.contentEquals(bob.ek)) alice.ek else ek), "answer: $what")
            assertEquals(0, spy.aeadEncrypts, "answer: $what: nothing is sealed")
        }
        assertEquals(1, refusals.map { it.second.refusalType }.toSet().size, "one refusal type: ${refusals.map { it.first to it.second.refusalType }}")
        // A frame that is not a version-3 frame of the direction is not sealed either.
        assertIs<KeyedSeal.Refused>(Seam.sealOffer(base, keys, bobFrame, bob.ek), "an answer frame is not sealed as an offer")
        assertIs<KeyedSeal.Refused>(Seam.sealAnswer(base, keys, aliceFrame, alice.ek), "an offer frame is not sealed as an answer")
        assertIs<KeyedSeal.Refused>(Seam.sealOffer(base, keys, KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV2(linkId, alice)), alice.ek), "a version-2 frame")
    }

    // ------------------------------------------------------------------ 2. the split

    @Test fun theReaderSplitsAtExactly1184BytesFromTheEnd() {
        assertEquals("ok", offerVerdict(aliceFrame + alice.ek), "control")
        assertEquals("bad_frame", offerVerdict(aliceFrame), "the frame alone (spec 03 §15.1: fewer than 103 + 1,184 bytes)")
        // At the bound: the smallest frame's length plus the key's, one byte under and exactly.
        val smallest = byteArrayOf(0x61, 0x76, 0x73, 0x02, 0x06) + ByteArray(32 + 64) + "{}".encodeToByteArray()
        assertEquals(KeyedLinks.MIN_FRAME_BYTES, smallest.size)
        assertEquals("bad_frame", offerVerdict(smallest.copyOf(KeyedLinks.MIN_FRAME_BYTES - 1) + alice.ek), "103 + 1,184 - 1 bytes")
        assertNotEquals("bad_frame", offerVerdict(smallest + alice.ek), "103 + 1,184 bytes reaches the frame's own parse")
        // The key one byte short, one byte long, or before the frame: never opened.
        for ((what, plaintext) in listOf(
            "a key of 1,183 bytes" to aliceFrame + alice.ek.copyOf(KeyedLinks.EK_BYTES - 1),
            "a key of 1,185 bytes" to aliceFrame + alice.ek + byteArrayOf(0),
            "a byte between the frame and the key" to aliceFrame + byteArrayOf(0) + alice.ek,
            "the key twice" to aliceFrame + alice.ek + alice.ek,
        )) {
            val v = offerVerdict(plaintext)
            assertTrue(v in setOf("non_canonical", "bad_frame", "kem_mismatch"), "$what: $v")
        }
        val swapped = offerVerdict(alice.ek + aliceFrame)
        assertEquals(if (alice.ek[0] == '{'.code.toByte()) "kind_mismatch" else "unknown_format", swapped, "the key before the frame")
    }

    // ------------------------------------------------------------------ 3. kem_mismatch

    @Test fun anOfferWhoseKeyIsNotFromKemIsKemMismatchAndNothingIsHandedOut() {
        for ((what, ek) in listOf(
            "another account's key" to bob.ek,
            "an attacker's key" to mallory.ek,
            "the creator's key one bit off" to KeyedLinks.ekOtherRho(alice.ek),
            "the creator's key with its first byte changed" to KeyedLinks.flip(alice.ek, 0),
        )) {
            val spy = LinkSpy(base)
            val r = openOffer(aliceFrame + ek, crypto = spy)
            assertEquals("kem_mismatch", KeyedLinks.verdict(r), what)
            assertTrue(spy.aeadKeys.isNotEmpty(), "$what: the envelope was opened")
            assertEquals(emptyList(), spy.unwipedKeys(), "$what: the link's key is wiped")
        }
    }

    @Test fun aCarriedKeyThatFips203RefusesIsNeverHandedOut() {
        // A frame naming the hash of a key no engine may encapsulate to, signed by its own maker through a link of its own F.
        for ((name, ek) in G3.refusedEks().filter { it.second.size == KeyedLinks.EK_BYTES }) {
            val kem = Bytes.toHexLower(base.sha256(ek))
            val frame = KeyedLinks.offerFrame(base, mallory, KeyedLinks.offerV3(linkId, mallory, fromUser = KeyedLinks.MALLORY, fromKem = kem))
            val f = KeyedLinks.linkF(base, mallory.identityPub, base.sha256(ek))
            val v = offerVerdict(frame + ek, link = KeyedLinks.link(f), served = KeyedLinks.served(mallory, user = KeyedLinks.MALLORY))
            assertTrue(v in setOf("kem_mismatch", "bad_frame"), "$name: a key FIPS 203 refuses is refused at the link ($v)")
        }
    }

    @Test fun kemMismatchComesInItsPlaceOnTheRecipientsSide() {
        val bobs = bob.ek
        // Before it: the parse and the kind.
        assertEquals("non_canonical", offerVerdict(KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice).doubled("fromKem")) + bobs))
        assertEquals("kind_mismatch", offerVerdict(aliceFrame + bobs, served = KeyedLinks.served(alice, kind = "register")))
        // After it: F, the signer, the signature, the link id, the origin, the expiry, the reported creator.
        assertEquals("kem_mismatch", offerVerdict(aliceFrame + bobs, link = KeyedLinks.link(KeyedLinks.linkF(base, bob.identityPub, bob.ekSha256))), "before F")
        assertEquals("kem_mismatch", offerVerdict(KeyedLinks.offerFrame(base, bob, KeyedLinks.offerV3(linkId, alice)) + bobs), "before the signer")
        assertEquals("kem_mismatch", offerVerdict(G3.flipSignature(aliceFrame) + bobs), "before the signature")
        assertEquals("kem_mismatch", offerVerdict(KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(Ids.id16(7), alice)) + bobs), "before the link id")
        assertEquals("kem_mismatch", offerVerdict(KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice, origin = "https://other.example.org")) + bobs), "before the origin")
        assertEquals("kem_mismatch", offerVerdict(aliceFrame + bobs, now = KeyedLinks.EXPIRES), "before the expiry")
        assertEquals("kem_mismatch", offerVerdict(aliceFrame + bobs, served = KeyedLinks.served(bob, user = KeyedLinks.BOB)), "before the reported creator")
        // Controls: each of those, with the right key, is its own verdict.
        assertEquals("creator_mismatch", offerVerdict(aliceFrame + alice.ek, link = KeyedLinks.link(KeyedLinks.linkF(base, bob.identityPub, bob.ekSha256))))
        assertEquals("signer_not_pinned_key", offerVerdict(KeyedLinks.offerFrame(base, bob, KeyedLinks.offerV3(linkId, alice)) + alice.ek))
        assertEquals("bad_signature", offerVerdict(G3.flipSignature(aliceFrame) + alice.ek))
        assertEquals("link_mismatch", offerVerdict(KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(Ids.id16(7), alice)) + alice.ek))
        assertEquals("offer_expired", offerVerdict(aliceFrame + alice.ek, now = KeyedLinks.EXPIRES))
        assertEquals("reported_creator_mismatch", offerVerdict(aliceFrame + alice.ek, served = KeyedLinks.served(bob, user = KeyedLinks.BOB)))
    }

    @Test fun anAnswerWhoseKeyIsNotFromKemIsKemMismatchInItsPlace() {
        assertEquals("ok", answerVerdict(bobFrame + bob.ek), "control")
        for ((what, ek) in listOf("the creator's own key" to alice.ek, "an attacker's key" to mallory.ek, "one bit off" to KeyedLinks.ekOtherRho(bob.ek))) {
            val spy = LinkSpy(base)
            assertEquals("kem_mismatch", KeyedLinks.verdict(openAnswer(bobFrame + ek, crypto = spy)), what)
            assertEquals(emptyList(), spy.unwipedKeys(), "$what: the answer key is wiped")
        }
        val swapped = mallory.ek
        // Before it: the parse.
        assertEquals("non_canonical", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob).doubled("toKem")) + swapped))
        // After it: the signer, the signature, the link id, the offer, the address, the reported answerer.
        assertEquals("kem_mismatch", answerVerdict(KeyedLinks.answerFrame(base, mallory, KeyedLinks.answerV3(linkId, offerHash, alice, bob)) + swapped), "before the signer")
        assertEquals("kem_mismatch", answerVerdict(G3.flipSignature(bobFrame) + swapped), "before the signature")
        assertEquals("kem_mismatch", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(Ids.id16(7), offerHash, alice, bob)) + swapped), "before the link id")
        assertEquals("kem_mismatch", answerVerdict(bobFrame + swapped, offer = "00".repeat(32)), "before the offer")
        assertEquals("kem_mismatch", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, toKem = carol.kemKey)) + swapped), "before misaddressed")
        assertEquals("kem_mismatch", answerVerdict(bobFrame + swapped, servedAnswerer = KeyedLinks.CAROL), "before the reported answerer")
    }

    @Test fun anAnswerNamingAnotherToKemThanThisAccountsIsMisaddressed() {
        // Validly signed by bob, carrying bob's key, but naming another key for the creator.
        for ((what, kem) in listOf("carol's key" to carol.kemKey, "bob's own key" to bob.kemKey, "an attacker's key" to mallory.kemKey)) {
            assertEquals("misaddressed", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, toKem = kem)) + bob.ek), what)
        }
        // The honest answer, read by a creator whose own key is another one: the hash handed in is what toKem is held to.
        assertEquals("misaddressed", answerVerdict(bobFrame + bob.ek, myEkSha256 = carol.ekSha256))
        // toKem right, toKey wrong, and the reverse.
        assertEquals("misaddressed", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, toKey = carol.identityB64)) + bob.ek))
        // Order inside the step: the reported answerer comes after it.
        assertEquals("misaddressed", answerVerdict(KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, toKem = carol.kemKey)) + bob.ek, servedAnswerer = KeyedLinks.CAROL))
    }

    // ------------------------------------------------------------------ 4. F is F3

    @Test fun theLinksFIsF3AndNeverTheOldForm() {
        for ((row, keys) in rows.zip(listOf(alice, bob))) {
            val f = assertIs<LinkFOutcome.Value>(Seam.linkF(base, keys.identityPub, keys.ek), row.name).f
            assertEquals(Bytes.toB64(row.f3.copyOf(16)), f, "${row.name}: F is f3.json's F3, first 16 bytes")
            assertEquals(22, f.length)
            assertNotEquals(KeyedLinks.oldF(base, keys.identityPub), f, "${row.name}: never SHA-256(identityPub)")
        }
        val refused = G3.refusedEks().map { (name, ek) -> name to assertIs<LinkFOutcome.Refused>(Seam.linkF(base, alice.identityPub, ek), name) } +
            listOf(
                "an identity key of 31 bytes" to assertIs<LinkFOutcome.Refused>(Seam.linkF(base, alice.identityPub.copyOf(31), alice.ek)),
                "no key" to assertIs<LinkFOutcome.Refused>(Seam.linkF(base, alice.identityPub, ByteArray(0))),
            )
        assertEquals(1, refused.map { it.second.refusalType }.toSet().size, "one refusal: $refused")
    }

    @Test fun anOldFormLinkIsCreatorMismatchAndNoEitherFormCompareExists() {
        assertEquals("ok", offerVerdict(aliceFrame + alice.ek), "control: the link of alice's F3")
        assertEquals("creator_mismatch", offerVerdict(aliceFrame + alice.ek, link = KeyedLinks.link(KeyedLinks.oldF(base, alice.identityPub))), "the old F (spec 01 §5.6)")
        // F3 over its inputs in another order, or over the key's text: not F.
        val reordered = Bytes.toB64(
            base.sha256(KeyedLinks.F3_LABEL.encodeToByteArray() + byteArrayOf(0) + alice.ekSha256 + alice.identityPub + byteArrayOf(0, 0, 0)).copyOf(16),
        )
        assertEquals("creator_mismatch", offerVerdict(aliceFrame + alice.ek, link = KeyedLinks.link(reordered)))
        val noPlace = Bytes.toB64(base.sha256(KeyedLinks.F3_LABEL.encodeToByteArray() + byteArrayOf(0) + alice.identityPub + alice.ekSha256).copyOf(16))
        assertEquals("creator_mismatch", offerVerdict(aliceFrame + alice.ek, link = KeyedLinks.link(noPlace)))
        // A host-minted link (`-`) never carries a signed offer.
        assertEquals("creator_mismatch", offerVerdict(aliceFrame + alice.ek, link = KeyedLinks.link(null)))
    }

    @Test fun aKeySwappedInChangesF3EvenWhenTheFrameIsSignedToMatch() {
        // Someone holding the link's secret puts their own key in, and signs a frame that names alice's identity key with it.
        val forged = KeyedLinks.offerFrame(base, mallory, KeyedLinks.offerV3(linkId, alice, fromKem = mallory.kemKey))
        assertEquals("creator_mismatch", offerVerdict(forged + mallory.ek), "F3 covers the key: alice's F does not match (alice's key, mallory's key)")
        // Alice herself naming bob's key (a device that took a served key): the same.
        val lying = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice, fromKem = bob.kemKey))
        assertEquals("creator_mismatch", offerVerdict(lying + bob.ek))
        // The swap without a new frame is the key check's.
        assertEquals("kem_mismatch", offerVerdict(aliceFrame + mallory.ek))
    }

    @Test fun bothSidesComputeTheSameF3() {
        // The creator's F from its own keys, by the product, is the F under which the recipient's reader opens the offer.
        val f = assertIs<LinkFOutcome.Value>(Seam.linkF(base, alice.identityPub, alice.ek)).f
        assertEquals(aliceF, f)
        val opened = assertIs<OpenedOffer.Signed>(assertIs<Checked.Ok<OpenedOffer>>(openOffer(aliceFrame + alice.ek, link = KeyedLinks.link(f))).value)
        // And the recipient's own F3 from what it opened, by hand, is that F.
        val carried = Seam.offerEk(opened)
        assertEquals(f, KeyedLinks.linkF(base, Bytes.fromB64(opened.fields.fromKey), base.sha256(carried)))
    }

    // ------------------------------------------------------------------ 5. bindings

    @Test fun anEnvelopeMovedToAnotherLinkAdOrDirectionDoesNotOpen() {
        val plaintext = aliceFrame + alice.ek
        // Sealed under another link's keys.
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openOffer(base, KeyedLinks.link(aliceF), KeyedLinks.offerEnvelope(base, KeyedLinks.otherSecret, plaintext), KeyedLinks.served(alice), KeyedLinks.T0)))
        // The offer handed in as the answer, and the answer as the offer.
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openAnswer(base, KeyedLinks.secret, offerHash, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, KeyedLinks.offerEnvelope(base, KeyedLinks.secret, bobFrame + bob.ek), KeyedLinks.BOB)))
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openOffer(base, KeyedLinks.link(aliceF), KeyedLinks.answerEnvelope(base, KeyedLinks.secret, plaintext), KeyedLinks.served(alice), KeyedLinks.T0)))
        // An answer's frame and key, sealed as an offer: the frame's purpose decides.
        assertEquals("bad_frame", offerVerdict(bobFrame + bob.ek))
        assertEquals("bad_frame", answerVerdict(aliceFrame + alice.ek))
        // Another link's offer, frame and key unchanged, sealed under this link by someone who holds both secrets.
        val otherLinkFrame = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(KeyedLinks.linkIdOf(base, KeyedLinks.otherSecret), alice))
        assertEquals("link_mismatch", offerVerdict(otherLinkFrame + alice.ek))
    }

    // ------------------------------------------------------------------ 6. wipes

    @Test fun everyKeyAReaderUsedIsWipedOnEveryOutcome() {
        val offers = listOf(
            "ok" to aliceFrame + alice.ek,
            "kem_mismatch" to aliceFrame + bob.ek,
            "bad_frame" to aliceFrame,
            "bad_statement" to KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV2(linkId, alice)) + alice.ek,
            "needs_newer" to KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice, fromPqSig = "ed25519")) + alice.ek,
            "bad_signature" to G3.flipSignature(aliceFrame) + alice.ek,
        )
        for ((what, plaintext) in offers) {
            val spy = LinkSpy(base)
            openOffer(plaintext, crypto = spy)
            assertTrue(spy.aeadKeys.isNotEmpty(), what)
            assertEquals(emptyList(), spy.unwipedKeys(), "offer, $what")
        }
        for ((what, plaintext) in listOf("ok" to bobFrame + bob.ek, "kem_mismatch" to bobFrame + alice.ek, "bad_frame" to bobFrame)) {
            val spy = LinkSpy(base)
            openAnswer(plaintext, crypto = spy)
            assertTrue(spy.aeadKeys.isNotEmpty(), what)
            assertEquals(emptyList(), spy.unwipedKeys(), "answer, $what")
        }
    }

    @Test fun aFaultThrownInTheMiddleOfTheKeyCheckStillWipesAndNeverOpens() {
        // The key check hashes the 1,184-byte key; the fault is thrown exactly there.
        for ((side, run) in listOf<Pair<String, (LinkSpy) -> Checked<*, LinkVerdict>>>(
            "offer" to { spy -> openOffer(aliceFrame + alice.ek, crypto = spy) },
            "answer" to { spy -> openAnswer(bobFrame + bob.ek, crypto = spy) },
        )) {
            val spy = LinkSpy(base)
            spy.throwOnSha256OfSize = KeyedLinks.EK_BYTES
            val outcome = try {
                run(spy)
            } catch (e: Throwable) {
                e
            }
            assertEquals(null, spy.throwOnSha256OfSize, "$side: the key check hashed the carried key (the fault fired)")
            assertFalse(outcome is Checked.Ok<*>, "$side: a fault is never an opened link: $outcome")
            assertTrue(spy.aeadKeys.isNotEmpty(), side)
            assertEquals(emptyList(), spy.unwipedKeys(), "$side: the key is wiped when a fault throws through the reader")
        }
    }

    // ------------------------------------------------------------------ 7. links seal nothing

    @Test fun linksSealNothingToAPublicKeyOnEitherSide() {
        val spy = LinkSpy(base)
        val keys = Links.deriveKeys(spy, KeyedLinks.secret)
        val offer = assertIs<KeyedSeal.Sealed>(Seam.sealOffer(spy, keys, aliceFrame, alice.ek)).envelope
        assertIs<Checked.Ok<OpenedOffer>>(Seam.openOffer(spy, KeyedLinks.link(aliceF), offer, KeyedLinks.served(alice), KeyedLinks.T0))
        val answer = assertIs<KeyedSeal.Sealed>(Seam.sealAnswer(spy, keys, bobFrame, bob.ek)).envelope
        assertIs<Checked.Ok<OpenedAnswer>>(Seam.openAnswer(spy, KeyedLinks.secret, offerHash, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, answer, KeyedLinks.BOB))
        assertEquals(0, spy.sealTos, "no crypto_box_seal")
        assertEquals(0, spy.sealOpens)
        assertEquals(0, spy.kemCalls(), "no ML-KEM call: the key travels, nothing is encapsulated to it (spec 01 §6.8)")
        assertEquals(0, spy.x25519Calls)
        assertEquals(2, spy.aeadEncrypts, "one envelope each")
        assertEquals(2, spy.aeadDecrypts)
    }
}
