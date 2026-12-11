package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.client.net.ResponseCaps
import io.silencelen.andvari.core.client.state.AccountLimits
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The sizes that change with keys in links (spec 01 §6.9; spec 03 §0.4, §3, §15.1, §15.9), on the client:
 *
 * 1. An offer or answer envelope is at most 3,233 bytes (the old 2,049 plus the 1,184-byte key), 4,311 characters.
 * 2. Both readers open an envelope of exactly 3,233 bytes (the key is derived and the AEAD runs) and refuse one of 3,234
 *    bytes as `unopenable` before ANY key is derived (no HMAC, no AEAD).
 * 3. The sealers make an envelope of exactly the cap and refuse one byte more; the largest real offer (the longest origin
 *    and name of the grammar) fits, and its statement stays within 1,024 bytes.
 * 4. The account state: `ACCOUNT_STATE_SEALED_MAX` is 4,194,304 characters on the client, and the client reads the
 *    account-state routes' answers to 5 MiB; the link routes' answers hold a full envelope.
 *
 * Change an assertion only with a written security review.
 */
class LinksV3CapsTest {
    private val base = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice = G3.keys(base, rows[0].identitySeed)
    private val bob = G3.keys(base, rows[1].identitySeed)
    private val linkId = KeyedLinks.linkIdOf(base, KeyedLinks.secret)

    /** ceil(4n / 3): unpadded base64url characters of n bytes. */
    private fun chars(bytes: Int): Int = (4 * bytes + 2) / 3

    /** [n] bytes that look like an envelope (version 1, alg 1) and open under no key. */
    private fun envelopeOf(n: Int): ByteArray = ByteArray(n) { (it * 31 + 7).toByte() }.also { it[0] = 1; it[1] = 1 }

    // ------------------------------------------------------------------ 1. the cap

    @Test fun theEnvelopeCapIs3233BytesAnd4311Characters() {
        assertEquals(3_233, KeyedLinks.OLD_MAX_ENVELOPE_BYTES + KeyedLinks.EK_BYTES, "spec 01 §6.9: the old 2,049 plus the 1,184-byte key")
        assertEquals(3_233, Seam.maxEnvelopeBytes)
        assertEquals(4_311, chars(Seam.maxEnvelopeBytes), "4,311 characters (spec 03 §15.1, §15.2, §15.4)")
        assertTrue(chars(Seam.maxEnvelopeBytes + 1) > 4_311, "and no more bytes fit in 4,311 characters")
    }

    // ------------------------------------------------------------------ 2. the readers

    @Test fun theOfferReaderOpensAnEnvelopeOfExactlyTheCapAndRefusesOneByteMoreBeforeAnyKey() {
        val link = KeyedLinks.link(KeyedLinks.linkF(base, alice.identityPub, alice.ekSha256))
        val atCap = LinkSpy(base)
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openOffer(atCap, link, envelopeOf(3_233), KeyedLinks.served(alice), KeyedLinks.T0)))
        assertEquals(1, atCap.aeadDecrypts, "an envelope of exactly the cap is opened (and does not open)")
        assertTrue(atCap.hmacs > 0, "its key was derived")
        val over = LinkSpy(base)
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openOffer(over, link, envelopeOf(3_234), KeyedLinks.served(alice), KeyedLinks.T0)))
        assertEquals(0, over.aeadDecrypts, "one byte over the cap: nothing is opened")
        assertEquals(0, over.hmacs, "and no key is derived (spec 03 §15.9 step 3)")
        // Control: an honest keyed offer, which carries the whole 1,184-byte key, fits under the cap and opens.
        val frame = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice))
        val honest = KeyedLinks.offerEnvelope(base, KeyedLinks.secret, frame + alice.ek)
        assertTrue(honest.size > 1_184 && honest.size <= 3_233, "${honest.size} bytes")
        assertEquals("ok", KeyedLinks.verdict(Seam.openOffer(base, link, honest, KeyedLinks.served(alice), KeyedLinks.T0)))
    }

    @Test fun theAnswerReaderOpensAnEnvelopeOfExactlyTheCapAndRefusesOneByteMoreBeforeAnyKey() {
        val offerHash = "00".repeat(32)
        val atCap = LinkSpy(base)
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openAnswer(atCap, KeyedLinks.secret, offerHash, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, envelopeOf(3_233), KeyedLinks.BOB)))
        assertEquals(1, atCap.aeadDecrypts)
        assertTrue(atCap.hmacs > 0)
        val over = LinkSpy(base)
        assertEquals("unopenable", KeyedLinks.verdict(Seam.openAnswer(over, KeyedLinks.secret, offerHash, KeyedLinks.ALICE, alice.identityPub, alice.ekSha256, envelopeOf(3_234), KeyedLinks.BOB)))
        assertEquals(0, over.aeadDecrypts)
        assertEquals(0, over.hmacs)
    }

    // ------------------------------------------------------------------ 3. the sealers

    @Test fun theSealersMakeAnEnvelopeOfExactlyTheCapAndRefuseOneByteMore() {
        val keys = Links.deriveKeys(base, KeyedLinks.secret)
        val most = 3_233 - KeyedLinks.ENVELOPE_OVERHEAD
        fun json(n: Int): ByteArray = ("{\"purpose\":\"enrol-offer\",\"x\":\"" + "a".repeat(n - 32) + "\"}").encodeToByteArray().also { assertEquals(n, it.size) }
        assertEquals(3_233, Seam.sealHostOffer(base, keys, json(most)).size, "a plaintext of 3,191 bytes makes an envelope of exactly the cap")
        assertFailsWith<IllegalArgumentException>("3,192 bytes would make 3,234") { Seam.sealHostOffer(base, keys, json(most + 1)) }
        // Every keyed plaintext fits: the longest frame (1,125 bytes) and the key.
        assertTrue(SignedFrame.MAX_FRAME_BYTES + KeyedLinks.EK_BYTES + KeyedLinks.ENVELOPE_OVERHEAD <= 3_233)
    }

    @Test fun theLongestRealOfferFitsTheCapAndItsStatementFitsAFrame() {
        val longestOrigin = "https://" + listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".") + ":65535"
        assertTrue(TrustGrammar.isOrigin(longestOrigin))
        val longestName = "\u00e9".repeat(32) // 64 UTF-8 bytes, the most a name holds
        val fields = Seam.offerFields(
            linkId, LinkKind.REGISTER, longestOrigin, KeyedLinks.INSTANCE, KeyedLinks.CARD_HASH, KeyedLinks.ALICE, alice.identityB64, alice.kemKey, longestName,
            "cd".repeat(32), 9_007_199_254_740_991L, 9_007_199_254_740_990L,
        )
        val frame = Seam.signOffer(base, alice.signing, fields)
        val statement = KeyedLinks.statementOf(frame)
        assertTrue(statement.length <= 1_024, "the longest offer statement is ${statement.length} bytes (spec 01 §5.1: about 940)")
        val keys = Links.deriveKeys(base, KeyedLinks.secret)
        val envelope = assertIs<KeyedSeal.Sealed>(Seam.sealOffer(base, keys, frame, alice.ek)).envelope
        assertTrue(envelope.size <= 3_233, "${envelope.size} bytes")
        assertTrue(Bytes.toB64(envelope).length <= 4_311)
        val link = KeyedLinks.link(KeyedLinks.linkF(base, alice.identityPub, alice.ekSha256), origin = longestOrigin)
        assertEquals("ok", KeyedLinks.verdict(Seam.openOffer(base, link, envelope, KeyedLinks.served(alice, kind = "register"), KeyedLinks.T0)))
        // And the longest answer.
        val answer = Seam.signAnswer(
            base, bob.signing,
            Seam.answerFields(linkId, "00".repeat(32), KeyedLinks.ALICE, alice.identityB64, alice.kemKey, KeyedLinks.BOB, bob.identityB64, bob.kemKey, longestName, Bytes.toB64(KeyedLinks.nonceB), 9_007_199_254_740_991L),
        )
        assertTrue(assertIs<KeyedSeal.Sealed>(Seam.sealAnswer(base, keys, answer, bob.ek)).envelope.size <= 3_233)
    }

    // ------------------------------------------------------------------ 4. the account state and the answer caps

    @Test fun theAccountStateCapIs4MiBOfBase64OnTheClient() {
        assertEquals(4_194_304, AccountLimits.SEALED_MAX, "spec 02 §9, spec 03 §3: ACCOUNT_STATE_SEALED_MAX")
        assertEquals(4_194_304, AccountLimits.DEFAULT.sealedChars, "the limit every store uses unless a test hands it another")
        assertEquals(4_194_304, StoredAccountState.SEALED_MAX)
    }

    @Test fun theClientReadsTheAccountStateRoutesTo5MiBAndTheLinkRoutesHoldAFullEnvelope() {
        val mib = 1024L * 1024
        for (route in listOf(WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_STATE_PUT, WireRoute.ACCOUNT_RECOVERY_PUT)) {
            assertEquals(5 * mib, ResponseCaps.of(route), "$route: spec 03 §0.4, a sealed state of at most 4 MiB with its frame")
            assertTrue(ResponseCaps.of(route) >= 4_194_304L + 64 * 1024, "$route holds a full state")
        }
        // GET /links/{linkId}: one offer of 4,311 characters and its fields; GET /links/answers: rows of 4,311 characters.
        assertTrue(ResponseCaps.of(WireRoute.LINK_FETCH) >= 4_311L + 1_024, "a served offer at the cap is read")
        assertTrue(ResponseCaps.of(WireRoute.LINK_ANSWERS) >= 200L * (4_311 + 200), "a list of answers at the cap is read")
    }
}
