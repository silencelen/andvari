package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The version-3 genesis (spec 01 §5.1 "Version-3 templates for F3", §5.4) at the level of the shared verifiers, the same
 * code the server's register check and every unlock run:
 *
 * 1. The registration's signer writes the version-3 template and nothing else: `kemKey` = `hexLower(SHA-256(ek))`,
 *    `pqSig` = `"none"`, every key once, in the template's order.
 * 2. The genesis' `kemKey` is made only from an ek that is 1,184 bytes and passes the FIPS 203 check, with one refusal.
 * 3. A version-2 genesis is `bad_statement` at registration AND at unlock (readers of 0x05 accept only version 3).
 * 4. Every malformed version-3 genesis gets the same parse verdict from both readers: a `kemKey` outside `hex64` (the
 *    full ek included), keys reordered, repeated, extra or missing, white space.
 * 5. A filled `pqSig` is `needs_newer_andvari` (decided at step 4 of the parse, before the signer), never read as empty;
 *    an empty or over-long one is `non_canonical`.
 * 6. A genesis signed by another key is `signer_not_pinned_key` at both.
 * 7. At unlock `kemKey` must be the SHA-256 of the seed's ek, checked with `identityKey` (`identity_mismatch`), after the
 *    signature and before the user.
 * 8. `AccountGenesis.signerOf` still reads a version-2 genesis (the operator card check needs its signer), while both
 *    readers refuse that same frame.
 *
 * Change an assertion only with a written security review.
 */
class GenesisV3FormTest {
    private val crypto = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice = G3.keys(crypto, rows[0].identitySeed)
    private val bob = G3.keys(crypto, rows[1].identitySeed)

    /** Alice's honest version-3 statement. */
    private fun aliceV3(): G3Fields = G3.v3(G3.USER, alice.identityB64, alice.kemKey)

    private fun atRegistration(frame: ByteArray, identityPub: ByteArray = alice.identityPub, userId: String = G3.USER) =
        G3.verdict(Seam.verifyAtRegistration(crypto, frame, identityPub, userId, G3.INSTANCE, null))

    private fun atUnlock(frame: ByteArray, ekSha256: ByteArray = alice.ekSha256, userId: String = G3.USER) =
        G3.verdict(Seam.verifyAtUnlock(crypto, frame, alice.signPub, alice.identityPub, ekSha256, userId, G3.INSTANCE, G3.VAULT))

    private fun signedByAlice(f: G3Fields): ByteArray = G3.frame(crypto, alice.signing, f.render())

    @Test fun theRigsKeysAreF3sKeys() {
        // The rig derives the ek through AccountKem; f3.json's ekSha256 came from another engine. They must agree, or every
        // kemKey below is someone else's.
        for ((row, keys) in rows.zip(listOf(alice, bob))) {
            assertContentEquals(row.identityPub, keys.identityPub, row.name)
            assertContentEquals(row.ekSha256, keys.ekSha256, row.name)
        }
    }

    // ------------------------------------------------------------------ 1. the signer writes version 3 only

    @Test fun theRegistrationsSignerWritesTheVersion3TemplateAndNothingElse() {
        for (k in listOf(alice, bob)) {
            val frame = Seam.sign(crypto, k.signing, Seam.fields(G3.USER, k.identityB64, k.kemKey, G3.INSTANCE, G3.VAULT, G3.CREATED))
            val expected = "{\"v\":3,\"purpose\":\"account-genesis\",\"userId\":\"${G3.USER}\",\"identityKey\":\"${k.identityB64}\"," +
                "\"kemKey\":\"${k.kemKey}\",\"pqSig\":\"none\",\"instanceId\":\"${G3.INSTANCE}\",\"personalVaultId\":\"${G3.VAULT}\"," +
                "\"createdAt\":${G3.CREATED}}"
            assertEquals(expected, G3.statementOf(frame), "the genesis statement, byte for byte (spec 01 §5.1, account-genesis v3)")
            val parts = assertIs<Checked.Ok<FrameParts>>(SignedFrame.split(frame)).value
            assertEquals(TrustPurpose.ACCOUNT_GENESIS, parts.purpose)
            assertContentEquals(k.signPub, parts.signerPub, "signed by the account's own Ed25519 key")
            // What the signer writes, both readers take.
            val reg = assertIs<Checked.Ok<VerifiedGenesis>>(Seam.verifyAtRegistration(crypto, frame, k.identityPub, G3.USER, G3.INSTANCE, null))
            val unlock = assertIs<Checked.Ok<VerifiedGenesis>>(
                Seam.verifyAtUnlock(crypto, frame, k.signPub, k.identityPub, k.ekSha256, G3.USER, G3.INSTANCE, G3.VAULT),
            )
            assertEquals(k.kemKey, Seam.kemKeyOfFields(reg.value.fields))
            assertEquals(k.kemKey, Seam.kemKeyOfFields(unlock.value.fields))
            assertEquals(SignedFrame.hash(crypto, frame), unlock.value.hash)
            // And the same bytes again from the fields the reader handed out.
            assertContentEquals(frame, Seam.sign(crypto, k.signing, unlock.value.fields))
        }
    }

    @Test fun theSignerRefusesAKemKeyOutsideItsGrammar() {
        val bad = listOf(
            alice.kemKey.uppercase(), alice.kemKey.dropLast(1), alice.kemKey + "0", "none", "", Bytes.toB64(alice.ekSha256),
            Bytes.toHexLower(alice.ek),
        )
        for (kemKey in bad) {
            assertFailsWith<IllegalArgumentException>("kemKey '${kemKey.take(70)}' is not hex64") {
                Seam.sign(crypto, alice.signing, Seam.fields(G3.USER, alice.identityB64, kemKey, G3.INSTANCE, G3.VAULT, G3.CREATED))
            }
        }
    }

    // ------------------------------------------------------------------ 2. kemKey only from an ek that passes

    @Test fun theGenesisKemKeyIsMadeOnlyFromAnEkThatPasses() {
        for (k in listOf(alice, bob)) {
            val got = assertIs<KemKeyOutcome.Value>(Seam.kemKeyOutcome(crypto, k.ek.copyOf()))
            assertEquals(k.kemKey, got.kemKey, "hexLower(SHA-256(ek))")
        }
        val refusals = G3.refusedEks().map { (name, ek) ->
            name to assertIs<KemKeyOutcome.Refused>(Seam.kemKeyOutcome(crypto, ek), "$name: no genesis names a key FIPS 203 refuses")
        }
        assertEquals(1, refusals.map { it.second.refusalType to it.second.message }.toSet().size, "one refusal for all four: $refusals")
    }

    // ------------------------------------------------------------------ 3. version 2 is refused by both readers

    @Test fun aVersion2GenesisIsBadStatementAtRegistrationAndAtUnlock() {
        val v2 = signedByAlice(G3.v2(G3.USER, alice.identityB64))
        assertEquals("bad_statement", atRegistration(v2), "register: readers of 0x05 accept only version 3 (spec 01 §5.1)")
        assertEquals("bad_statement", atUnlock(v2), "unlock: the identity fault, bad_statement")
        // The version-3 key set marked 2 is a version that template does not have.
        val marked2 = signedByAlice(aliceV3().with("v", "2"))
        assertEquals("bad_statement", atRegistration(marked2))
        assertEquals("bad_statement", atUnlock(marked2))
        // The version-2 key set marked 3: refused by both, with one and the same parse verdict.
        val marked3 = signedByAlice(G3.v2(G3.USER, alice.identityB64, v = "3"))
        val r = atRegistration(marked3)
        assertTrue(r in setOf("bad_statement", "non_canonical"), r)
        assertEquals(r, atUnlock(marked3))
    }

    // ------------------------------------------------------------------ 4. malformed version 3

    private fun malformed(): List<Triple<String, ByteArray, String>> {
        val good = aliceV3()
        val s = { f: G3Fields -> signedByAlice(f) }
        return listOf(
            Triple("kemKey in upper case", s(good.with("kemKey", G3.q(alice.kemKey.uppercase()))), "non_canonical"),
            Triple("kemKey of 63 hex", s(good.with("kemKey", G3.q(alice.kemKey.dropLast(1)))), "non_canonical"),
            Triple("kemKey of 65 hex", s(good.with("kemKey", G3.q(alice.kemKey + "0"))), "non_canonical"),
            Triple("kemKey none", s(good.with("kemKey", G3.q("none"))), "non_canonical"),
            Triple("kemKey as base64url", s(good.with("kemKey", G3.q(Bytes.toB64(alice.ekSha256)))), "non_canonical"),
            Triple("kemKey as a number", s(good.with("kemKey", "1")), "non_canonical"),
            // The whole 1,184-byte key where its hash belongs: the statement is over 1,024 bytes, so the frame is too long.
            Triple("kemKey is the whole ek in hex", s(good.with("kemKey", G3.q(Bytes.toHexLower(alice.ek)))), "bad_frame"),
            Triple("pqSig before kemKey", s(good.moved("kemKey", after = "pqSig")), "non_canonical"),
            Triple("kemKey after instanceId", s(good.moved("kemKey", after = "instanceId")), "non_canonical"),
            Triple("identityKey after kemKey", s(good.moved("identityKey", after = "kemKey")), "non_canonical"),
            Triple("kemKey twice", s(good.doubled("kemKey")), "non_canonical"),
            Triple("pqSig twice", s(good.doubled("pqSig")), "non_canonical"),
            Triple("an extra ek field at the end", s(good.plus("ek", G3.q(Bytes.toB64(alice.ekSha256)))), "non_canonical"),
            Triple("an extra field after kemKey", s(good.plus("kemAlg", G3.q("mlkem768"), after = "kemKey")), "non_canonical"),
            Triple("no kemKey", s(good.without("kemKey")), "non_canonical"),
            Triple("no pqSig", s(good.without("pqSig")), "non_canonical"),
            Triple("white space after a comma", G3.frame(crypto, alice.signing, good.render().replace(",\"kemKey\"", ", \"kemKey\"")), "non_canonical"),
            Triple("pqSig empty", s(good.with("pqSig", G3.q(""))), "non_canonical"),
            Triple("pqSig of 201 characters", s(good.with("pqSig", G3.q("x".repeat(201)))), "non_canonical"),
            Triple("pqSig as a number", s(good.with("pqSig", "0")), "non_canonical"),
        )
    }

    @Test fun everyMalformedVersion3GenesisGetsTheSameParseVerdictFromBothReaders() {
        for ((name, frame, verdict) in malformed()) {
            assertEquals(verdict, atRegistration(frame), "register: $name")
            assertEquals(verdict, atUnlock(frame), "unlock: $name")
        }
    }

    // ------------------------------------------------------------------ 5. a filled pqSig

    @Test fun aFilledPqSigNeedsANewerAndvariAndIsNeverReadAsEmpty() {
        // Spec 01 §5.1, `pqsig`: any value other than "none" of 1 to 200 printable ASCII characters.
        val filled = listOf("ed25519", "mldsa65:" + "ab".repeat(32), "NONE", "none ", " none", "nonE", "0", "x".repeat(200), "none,")
        for (pqSig in filled) {
            val frame = signedByAlice(aliceV3().with("pqSig", G3.q(pqSig)))
            assertEquals(G3.NEEDS_NEWER, atRegistration(frame), "register: pqSig '$pqSig'")
            assertEquals(G3.NEEDS_NEWER, atUnlock(frame), "unlock: pqSig '$pqSig'")
        }
        // Decided at step 4 of the parse: before the signer and the signature are looked at.
        val bobSigned = G3.frame(crypto, bob.signing, aliceV3().with("pqSig", G3.q("ed25519")).render())
        assertEquals(G3.NEEDS_NEWER, atRegistration(bobSigned), "the parse verdict comes before the signer")
        assertEquals(G3.NEEDS_NEWER, atUnlock(bobSigned))
        val flipped = G3.flipSignature(signedByAlice(aliceV3().with("pqSig", G3.q("ed25519"))))
        assertEquals(G3.NEEDS_NEWER, atRegistration(flipped), "and before the signature")
        assertEquals(G3.NEEDS_NEWER, atUnlock(flipped))
    }

    // ------------------------------------------------------------------ 6. signed by another key

    @Test fun aGenesisSignedByAnotherKeyIsRefusedByBothReaders() {
        // Alice's statement, framed and validly signed by bob.
        val forged = G3.frame(crypto, bob.signing, aliceV3().render())
        assertEquals("signer_not_pinned_key", atRegistration(forged))
        assertEquals("signer_not_pinned_key", atUnlock(forged))
        // Bob's own honest genesis, offered as alice's.
        val bobs = G3.frame(crypto, bob.signing, G3.v3(G3.USER, bob.identityB64, bob.kemKey).render())
        assertEquals("signer_not_pinned_key", atRegistration(bobs))
        assertEquals("signer_not_pinned_key", atUnlock(bobs))
        // A flipped signature under the right signer.
        assertEquals("bad_signature", atRegistration(G3.flipSignature(signedByAlice(aliceV3()))))
        assertEquals("bad_signature", atUnlock(G3.flipSignature(signedByAlice(aliceV3()))))
    }

    // ------------------------------------------------------------------ 7. kemKey at unlock

    @Test fun atUnlockKemKeyMustBeTheSeedsEkHashCheckedWithTheIdentityKey() {
        assertEquals("ok", atUnlock(signedByAlice(aliceV3())), "the honest genesis")
        // A genesis naming another account's ML-KEM key, validly signed by alice.
        val otherKem = signedByAlice(G3.v3(G3.USER, alice.identityB64, bob.kemKey))
        assertEquals("identity_mismatch", atUnlock(otherKem), "kemKey is not the seed's ek hash (spec 01 §5.4)")
        // The hash the caller hands in is what kemKey is held to: the honest frame against another ek hash is refused.
        assertEquals("identity_mismatch", atUnlock(signedByAlice(aliceV3()), ekSha256 = bob.ekSha256))
        // Order: the signature before kemKey; kemKey with identityKey, before the user.
        assertEquals("bad_signature", atUnlock(G3.flipSignature(otherKem)))
        assertEquals("signer_not_pinned_key", atUnlock(G3.frame(crypto, bob.signing, G3.v3(G3.USER, alice.identityB64, bob.kemKey).render())))
        assertEquals("identity_mismatch", atUnlock(signedByAlice(G3.v3(G3.OTHER_USER, alice.identityB64, bob.kemKey))))
        assertEquals("identity_mismatch", atUnlock(signedByAlice(G3.v3(G3.USER, alice.identityB64, bob.kemKey, instanceId = G3.OTHER_INSTANCE))))
        // Control: the right kemKey and another user is the user's verdict.
        assertEquals("user_mismatch", atUnlock(signedByAlice(G3.v3(G3.OTHER_USER, alice.identityB64, alice.kemKey))))
    }

    // ------------------------------------------------------------------ 8. signerOf reads version 2, nothing else does

    @Test fun signerOfStillReadsAVersion2GenesisThatNeitherReaderTakes() {
        val v2 = signedByAlice(G3.v2(G3.USER, alice.identityB64))
        assertContentEquals(alice.signPub, assertNotNull(Seam.signerOf(v2)), "the operator card check reads a version-2 genesis' signer")
        assertContentEquals(alice.signPub, assertNotNull(Seam.signerOf(signedByAlice(aliceV3()))), "and a version-3 one's")
        assertNull(Seam.signerOf(byteArrayOf(0x61, 0x76, 0x73, 0x02, 0x05)), "a frame that does not split has no signer")
        assertNull(Seam.signerOf(G3.frame(crypto, alice.signing, G3.v2(G3.USER, alice.identityB64).render(), purpose = 0x04)), "not a genesis")
        // The same version-2 frame passes neither reader: signerOf is no way in.
        assertNotEquals("ok", atRegistration(v2))
        assertNotEquals("ok", atUnlock(v2))
    }
}
