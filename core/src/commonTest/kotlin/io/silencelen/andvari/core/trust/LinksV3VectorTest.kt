package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The link vectors of the independent oracle (`tools/vector-gen/oracle`, regenerated with the version-3 forms) graded on the
 * shared verifiers, the code every engine that reads links runs (the apps and the command-line tool; the web and the
 * extension read no link). The oracle makes each account's ML-KEM key with its own FIPS 203 code; nothing here is written
 * from the Kotlin side.
 *
 * The file must keep its sections and shapes, with these additions (names in the seam: V1 to V3):
 * - `accounts.<name>.ekSha256Hex`: `hexLower(SHA-256(ek))` of the account's key from its seed (spec 01 §5.6);
 * - `fingerprint[]`: each row's `f` is over F3, and the row names the `ekSha256Hex` it is over;
 * - `link`: the offer and the answer are version-3 statements naming the accounts' key hashes; `link.f` is F3's;
 * - `recipient[]` and `creator[]`: rows whose plaintext is `frame ‖ ek`, among them at least one of each of
 *   `kem_mismatch` (a real key swap, or a named key that fails the input check), `needs_newer_andvari`, a version-2 statement (`bad_statement`), a frame with no key
 *   (`bad_frame`), and on the recipient's side a link of the old `F` (`creator_mismatch`).
 *
 * Every recipient and creator row that reaches the shared verifiers gets its exact verdict from them; a row whose expected
 * verdict comes later (the card chain, the prompt) must pass them. Change an assertion only with a written security review.
 */
class LinksV3VectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector(Seam.LINKS_VECTOR_FILE)
    private val accounts = v.o("accounts")

    /** The verdicts the recipient's shared reader answers (spec 03 §15.9 steps 3 to 6). `origin_mismatch` is also a pinning verdict. */
    private val offerVerdicts = setOf(
        "unopenable", "unknown_format", "kind_mismatch", "bad_frame", "non_canonical", "bad_statement", "needs_newer_andvari", "kem_mismatch",
        "creator_mismatch", "signer_not_pinned_key", "bad_signature", "link_mismatch", "offer_expired", "reported_creator_mismatch",
    )

    /** The verdicts the creator's shared reader answers (spec 03 §15.9, "Creator", after `unknown_link`). */
    private val answerVerdicts = setOf(
        "unopenable", "unknown_format", "bad_frame", "non_canonical", "bad_statement", "needs_newer_andvari", "kem_mismatch",
        "signer_not_pinned_key", "bad_signature", "link_mismatch", "offer_mismatch", "misaddressed", "reported_answerer_mismatch",
    )

    private class Account(val name: String, val userId: String, val identityPub: ByteArray, val ek: ByteArray, val ekSha256: ByteArray)

    private val cast: List<Account> = accounts.entries.map { (name, el) ->
        val a = el as JsonObject
        val seed = a.b64("seedB64")
        val ek = AccountKem.fromIdentitySeed(crypto, seed.copyOf()).also { it.privateKey.fill(0) }.publicKey
        Account(name, a.s("userId"), a.b64("identityPubB64"), ek, crypto.sha256(ek))
    }

    private fun accountByKey(identityPubB64: String): Account? = cast.firstOrNull { Bytes.toB64(it.identityPub) == identityPubB64 }

    @Test fun everyAccountNamesItsSeedsKeyHash() {
        assertTrue(cast.size >= 3, "the cast")
        for (a in cast) {
            val named = accounts.o(a.name).s(Seam.ACCOUNT_EK_SHA256_KEY)
            assertEquals(Bytes.toHexLower(a.ekSha256), named, "${a.name}: the oracle's key from the seed is this engine's (spec 01 §5.6)")
        }
    }

    @Test fun everyFingerprintRowIsF3AndNeverTheOldForm() {
        gradeEvery("links.fingerprint (F3)", v.rows("fingerprint")) { r ->
            val pub = r.b64("identityPubB64")
            val ekSha256 = assertNotNull(Bytes.fromHexLower(r.s(Seam.FINGERPRINT_EK_SHA256_KEY)), r.s("why"))
            assertEquals(KeyedLinks.linkF(crypto, pub, ekSha256), r.s("f"), "${r.s("why")}: F is F3's first 16 bytes")
            assertNotEquals(KeyedLinks.oldF(crypto, pub), r.s("f"), "${r.s("why")}: never the old form")
            // Where the row's key is an account's, the product's F from the full key gives the same F.
            accountByKey(r.s("identityPubB64"))?.takeIf { it.ekSha256.contentEquals(ekSha256) }?.let { a ->
                assertEquals(r.s("f"), assertIs<LinkFOutcome.Value>(Seam.linkF(crypto, a.identityPub, a.ek)).f, a.name)
            }
        }
    }

    @Test fun theFilesLinkIsVersion3() {
        val link = v.o("link")
        val offer = link.o("offer").s("statementUtf8")
        val answer = link.o("answer").s("statementUtf8")
        assertTrue(offer.startsWith("{\"v\":3,\"purpose\":\"link-offer\""), offer)
        assertTrue(answer.startsWith("{\"v\":3,\"purpose\":\"link-answer\""), answer)
        val creator = assertNotNull(accountByKey(link.o("offer").o("fields").s("fromKey")), "the offer's creator is in the cast")
        val answerer = assertNotNull(accountByKey(link.o("answer").o("fields").s("fromKey")), "the answerer is in the cast")
        assertTrue("\"fromKem\":\"${Bytes.toHexLower(creator.ekSha256)}\",\"fromPqSig\":\"none\"" in offer, "the offer names its creator's key")
        assertTrue("\"toKem\":\"${Bytes.toHexLower(creator.ekSha256)}\",\"toPqSig\":\"none\"" in answer, "the answer names the creator's key")
        assertTrue("\"fromKem\":\"${Bytes.toHexLower(answerer.ekSha256)}\",\"fromPqSig\":\"none\"" in answer, "and its own")
        assertEquals(KeyedLinks.linkF(crypto, creator.identityPub, creator.ekSha256), link.s("f"), "the link's F is the creator's F3")
        assertTrue(link.s("url").endsWith("." + link.s("f")))
        // The file's frames are what this engine's signers write.
        val frame = Bytes.fromB64(link.o("offer").s("frameB64"))
        assertEquals(offer, KeyedLinks.statementOf(frame))
    }

    @Test fun everyRecipientRowThatReachesTheSharedReaderGetsItsVerdict() {
        val seen = HashSet<String>()
        var oldFRows = 0
        var keySwapRows = 0
        var failedCheckRows = 0
        gradeEvery("links.recipient (v3)", v.rows("recipient")) { r ->
            val name = r.s("name")
            val expected = r.o("expect").s("verdict")
            seen += expected
            val link = LinkUrl.parse(r.s("link"))
            if (link == null) {
                assertEquals("bad_link", expected, name)
                return@gradeEvery
            }
            val server = r.o("server")
            if (server.l("status") != 200L) return@gradeEvery
            val body = server.o("body")
            if (body.s("state") != "open") return@gradeEvery
            val envelope = runCatching { Bytes.fromB64(body.s("offer")) }.getOrNull()
            if (envelope == null) {
                assertEquals("unopenable", expected, name)
                return@gradeEvery
            }
            val served = ServedLink(body.s("kind"), body.sOrNull("creatorUserId"), body.sOrNull("creatorIdentityPub"))
            when (val got = Seam.openOffer(crypto, link, envelope, served, r.l("now"))) {
                is Checked.Refused -> assertEquals(expected, got.verdict.code, name)
                is Checked.Ok -> {
                    assertTrue(expected !in offerVerdicts, "$name: expected $expected, but the shared reader opened it")
                    val offer = got.value
                    if (offer is OpenedOffer.Signed) {
                        val creator = assertNotNull(accountByKey(offer.fields.fromKey), "$name: the creator is in the cast")
                        assertContentEquals(creator.ek, Seam.offerEk(offer), "$name: the carried key is the creator's own")
                    }
                }
            }
            if (expected == "creator_mismatch" && link.creatorFp != null) {
                val key = body.sOrNull("creatorIdentityPub")
                if (key != null && link.creatorFp == KeyedLinks.oldF(crypto, Bytes.fromB64(key))) oldFRows++
            }
            if (expected == "kem_mismatch") {
                // The row is either a real key swap (the key is not the one the frame names) or a key the frame does name
                // that fails FIPS 203's input check. Either way the plaintext is frame ‖ ek.
                val plaintext = KeyedLinks.openOfferEnvelope(crypto, link.secret, envelope)
                assertTrue(plaintext.size >= KeyedLinks.MIN_FRAME_BYTES + KeyedLinks.EK_BYTES, name)
                val frame = plaintext.copyOf(plaintext.size - KeyedLinks.EK_BYTES)
                val ek = plaintext.copyOfRange(plaintext.size - KeyedLinks.EK_BYTES, plaintext.size)
                val statement = KeyedLinks.statementOf(frame)
                assertTrue("\"fromKem\":\"" in statement, name)
                if ("\"fromKem\":\"${Bytes.toHexLower(crypto.sha256(ek))}\"" in statement) {
                    assertTrue(!AccountKem.ekPasses(ek), "$name: the key is fromKem's, so it must fail the input check")
                    failedCheckRows++
                } else {
                    keySwapRows++
                }
            }
        }
        for (verdict in listOf("kem_mismatch", "needs_newer_andvari", "bad_statement", "bad_frame", "creator_mismatch", "ok")) {
            assertTrue(verdict in seen, "no recipient row for $verdict")
        }
        assertTrue(keySwapRows >= 1, "a recipient row swaps the carried key")
        assertTrue(failedCheckRows >= 1, "a recipient row carries the key the frame names, and the key fails the input check")
        assertTrue(oldFRows >= 1, "a recipient row opens an honest offer through a link of the old F, and it is creator_mismatch")
    }

    @Test fun everyCreatorRowThatReachesTheSharedReaderGetsItsVerdict() {
        val seen = HashSet<String>()
        gradeEvery("links.creator (v3)", v.rows("creator")) { r ->
            val name = r.s("name")
            val expected = r.o("expect").s("verdict")
            seen += expected
            val me = assertNotNull(cast.firstOrNull { it.name == r.s("me") }, name)
            val served = r.o("served")
            val record = r.o("records").oOrNull(served.s("linkId"))
            if (record == null || r.l("now") >= record.l("expiresAt")) {
                assertEquals("unknown_link", expected, name)
                return@gradeEvery
            }
            val got = Seam.openAnswer(
                crypto, record.b64("secretB64"), record.s("offerHash"), me.userId, me.identityPub, me.ekSha256, served.b64("answer"),
                served.s("answererUserId"),
            )
            when (got) {
                is Checked.Refused -> assertEquals(expected, got.verdict.code, name)
                is Checked.Ok -> {
                    assertTrue(expected !in answerVerdicts, "$name: expected $expected, but the shared reader opened it")
                    val answerer = assertNotNull(accountByKey(got.value.fields.fromKey), name)
                    assertContentEquals(answerer.ek, Seam.answerEk(got.value), "$name: the carried key is the answerer's own")
                    assertEquals(Bytes.toHexLower(me.ekSha256), Seam.toKemOf(got.value.fields), name)
                }
            }
        }
        for (verdict in listOf("kem_mismatch", "needs_newer_andvari", "bad_statement", "bad_frame", "misaddressed", "ok")) {
            assertTrue(verdict in seen, "no creator row for $verdict")
        }
    }
}
