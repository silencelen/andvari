package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.HybridSealTestSeam as H
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The sender (spec 01 §6.8, "Recipient keys" and "Seal"): `ek` is checked (1,184 bytes, every 12-bit coefficient below
 * 3,329) before every encapsulation, by the shared code, whatever the engine checks; `ek` must hash to the SHA-256 its
 * anchor covers, and a key that does not, or no key, stops the seal; a recipient X25519 key of small order stops it;
 * a purpose comes only from the closed table; these purposes are sealed only as 0x02, with no fall-back to X25519
 * alone; every seal has its own eph and ML-KEM message.
 *
 * These cases pin the seal's required behaviour; change one only with a written security review.
 */
class HybridSealSealSideTest {
    private val crypto = createCryptoProvider()
    private val f = HybridSealFile()
    private val row = f.row("grant", "typical")
    private val rc = f.recipientOf(row)

    /** Seals through a spy (over [engine] if given), and asserts nothing left the sealer and nothing fell back. */
    private fun refusedSeal(
        kind: Set<HSealRefusal>, purpose: String, pkX: ByteArray, ek: ByteArray, anchor: ByteArray, what: String,
        engine: MlKemEngine? = null,
    ): H.Spy {
        val spy = H.Spy(crypto).also { it.engine = engine }
        val got = H.seal(spy, purpose, pkX, ek, anchor, row.plaintext)
        val r = assertIs<HSeal.Refused>(got, "$what: not sealed")
        assertTrue(r.kind in kind, "$what: refused as one of $kind, was ${r.kind}")
        assertEquals(0, spy.aeadEncrypts, "$what: nothing was encrypted")
        assertEquals(0, spy.sealTos, "$what: no fall-back to crypto_box_seal")
        return spy
    }

    // ------------------------------------------------------------------ ek: the FIPS 203 input checks

    private fun badEks(): List<Pair<String, ByteArray>> = listOf(
        "ek of 1,183 bytes" to rc.ek.copyOf(HybridSpec.EK_BYTES - 1),
        "ek of 1,185 bytes" to rc.ek + byteArrayOf(0),
        "ek coefficient 0 = 3,329" to withCoefficient(rc.ek, 0, HybridSpec.Q),
        "ek coefficient 1 = 3,329" to withCoefficient(rc.ek, 1, HybridSpec.Q),
        "ek coefficient 384 = 3,329" to withCoefficient(rc.ek, 384, HybridSpec.Q),
        "ek last coefficient (767) = 3,329" to withCoefficient(rc.ek, 767, HybridSpec.Q),
        "ek coefficient 0 = 4,095" to withCoefficient(rc.ek, 0, 4095),
        "ek last coefficient (767) = 4,095" to withCoefficient(rc.ek, 767, 4095),
    )

    /** The anchor is the bad ek's own hash, so only the input checks can refuse it. */
    @Test
    fun anEkFailingTheInputChecksIsRefusedBeforeEncapsulation() {
        for ((what, ek) in badEks()) {
            val spy = refusedSeal(setOf(HSealRefusal.EK_INPUT), row.purpose, rc.pkX, ek, crypto.sha256(ek), what)
            assertEquals(0, spy.engineEncaps, "$what: no encapsulation")
        }
    }

    /** The same refusals stand before an engine that checks nothing (spec 01 §6.8: the shared code makes every check). */
    @Test
    fun theEkChecksStandBeforeAnEngineThatChecksNothing() {
        for ((what, ek) in badEks()) {
            val spy = refusedSeal(setOf(HSealRefusal.EK_INPUT), row.purpose, rc.pkX, ek, crypto.sha256(ek), "$what (accepting engine)", HAcceptingEngine())
            assertEquals(0, spy.engineCalls(), what)
        }
    }

    /** Controls: a coefficient of 3,328 is below q, so that ek is sealed to; the modulus check is not over-strict. */
    @Test
    fun aCoefficientOf3328IsAccepted() {
        for (i in listOf(0, 1, 384, 767)) {
            val ek = withCoefficient(rc.ek, i, HybridSpec.Q - 1)
            assertTrue(MlKem768.ekPasses(ek))
            val got = assertIs<HSeal.Blob>(H.seal(crypto, row.purpose, rc.pkX, ek, crypto.sha256(ek), row.plaintext), "coefficient $i = 3,328")
            assertEquals(HybridSpec.ID, got.blob[0].toInt())
            assertEquals(row.plaintext.size + HybridSpec.OVERHEAD, got.blob.size)
        }
    }

    @Test
    fun anEngineFaultOnSealIsTheOneInputRefusalAndNoFallBack() {
        refusedSeal(setOf(HSealRefusal.EK_INPUT), row.purpose, rc.pkX, rc.ek, rc.ekSha256, "a throwing engine", HThrowingEngine())
    }

    // ------------------------------------------------------------------ ek: the anchor

    @Test
    fun anEkThatDoesNotHashToItsAnchorIsRefusedBeforeEncapsulation() {
        val anchors = listOf(
            "the anchor with one bit changed" to rc.ekSha256.flipBit(0),
            "the anchor's last bit changed" to rc.ekSha256.flipBit(31, 7),
            "another recipient's anchor" to f.other(row).ekSha256,
            "SHA3-256(ek), not SHA-256(ek)" to Sha3.digest256(rc.ek),
            "an all-zero anchor" to ByteArray(32),
            "an empty anchor" to ByteArray(0),
            "a 31-byte anchor" to rc.ekSha256.copyOf(31),
        )
        for ((what, anchor) in anchors) {
            val spy = refusedSeal(setOf(HSealRefusal.EK_NOT_ANCHORED), row.purpose, rc.pkX, rc.ek, anchor, what)
            assertEquals(0, spy.engineEncaps, "$what: no encapsulation")
        }
        // Another recipient's valid ek under this recipient's anchor: the server swapped only the ML-KEM key.
        val o = f.other(row)
        val spy = refusedSeal(setOf(HSealRefusal.EK_NOT_ANCHORED), row.purpose, rc.pkX, o.ek, rc.ekSha256, "a swapped ek")
        assertEquals(0, spy.engineEncaps)
    }

    /** No key at all stops the seal (spec 01 §6.8: "a missing key"); the refusal is the anchor's or the input checks'. */
    @Test
    fun aMissingEkStopsTheSealWithNoFallBack() {
        refusedSeal(setOf(HSealRefusal.EK_NOT_ANCHORED, HSealRefusal.EK_INPUT), row.purpose, rc.pkX, ByteArray(0), rc.ekSha256, "no ek")
    }

    // ------------------------------------------------------------------ pkX

    @Test
    fun aRecipientX25519KeyOfSmallOrderIsRefused() {
        val points = smallOrderPoints()
        assertEquals(7, points.size)
        for (p in points) {
            refusedSeal(setOf(HSealRefusal.RECIPIENT_X25519), row.purpose, p, rc.ek, rc.ekSha256, "pkX ${Bytes.toHexLower(p).take(8)}..")
            // The same point with the top bit set (X25519 ignores it, RFC 7748 §5).
            val high = p.withByte(31, (p[31].toInt() or 0x80))
            refusedSeal(setOf(HSealRefusal.RECIPIENT_X25519), row.purpose, high, rc.ek, rc.ekSha256, "pkX ${Bytes.toHexLower(p).take(8)}.. top bit set")
        }
    }

    @Test
    fun aRecipientX25519KeyOfTheWrongLengthIsRefused() {
        for (n in listOf(0, 31, 33, 64)) {
            val pk = ByteArray(n) { (it + 7).toByte() }
            refusedSeal(setOf(HSealRefusal.RECIPIENT_X25519), row.purpose, pk, rc.ek, rc.ekSha256, "pkX of $n bytes")
        }
    }

    // ------------------------------------------------------------------ the purpose table

    @Test
    fun thePurposesAreExactlyTheClosedTable() {
        val table = H.purposeAsciiTable()
        assertEquals(4, table.size, "four purposes: $table")
        assertEquals(HybridSpec.PURPOSES.toSet(), table.toSet())
        for (p in table) {
            assertTrue(H.productAcceptsPurpose(p), p)
            assertTrue(p.all { it in 'a'..'z' || it == '-' }, "$p is lowercase ASCII and '-' only")
            for (q in table) if (p != q) assertFalse(q.startsWith(p), "$p is a prefix of $q: the info would be ambiguous")
        }
    }

    @Test
    fun aPurposeOutsideTheClosedTableIsRefused() {
        val outside = listOf(
            "", " ", "Grant", "GRANT", "grant ", " grant", "grant\u0000", "grant|", "grant\n", "grants", "gran",
            "recovery", "recovery-", "recovery-copy2", "recovery_copy", "recoverycopy", "recovery-answer ",
            "device-link", "device-link-outer\n", "device-link-outer-", "outer", "seal", "vk", "vault-grant",
            HybridSpec.LABEL, "andvari/v2|seal|x25519mlkem768|grant", "gr\u0430nt", // Cyrillic a
            "grant\u200B", "\uFEFFgrant",
        )
        for (s in outside) assertFalse(H.productAcceptsPurpose(s), "'$s' is not a purpose")
    }

    // ------------------------------------------------------------------ only 0x02, fresh every time

    @Test
    fun everyPurposeIsSealedAs02AndOpens() {
        for (p in HybridSpec.PURPOSES) {
            val spy = H.Spy(crypto)
            val blob = assertIs<HSeal.Blob>(H.seal(spy, p, rc.pkX, rc.ek, rc.ekSha256, row.plaintext), p).blob
            assertEquals(HybridSpec.ID, blob[0].toInt(), "$p is written as 0x02")
            assertEquals(row.plaintext.size + HybridSpec.OVERHEAD, blob.size, p)
            assertEquals(0, spy.sealTos, "$p: crypto_box_seal is never called")
            assertEquals(1, spy.engineEncaps, "$p: one encapsulation")
            assertEquals(1, spy.aeadEncrypts, "$p: one AEAD, so each derived key seals exactly one message")
            assertContentEquals(row.plaintext, assertIs<HOpen.Opened>(H.open(crypto, p, rc.skX, rc.pkX, rc.dk, rc.ek, blob)).plaintext)
        }
    }

    @Test
    fun twoSealsOfTheSamePlaintextDifferAndEachOpens() {
        val seen = HashSet<List<Byte>>()
        val ephs = HashSet<List<Byte>>()
        val cts = HashSet<List<Byte>>()
        repeat(8) {
            val blob = assertIs<HSeal.Blob>(H.seal(crypto, row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext)).blob
            assertTrue(seen.add(blob.toList()), "a blob repeated")
            assertTrue(ephs.add(blob.copyOfRange(HybridSpec.AT_EPH, HybridSpec.AT_CT).toList()), "an eph repeated")
            assertTrue(cts.add(blob.copyOfRange(HybridSpec.AT_CT, HybridSpec.AT_AEAD).toList()), "a ct repeated (the ML-KEM message repeated)")
            assertContentEquals(row.plaintext, assertIs<HOpen.Opened>(H.open(crypto, row.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, blob)).plaintext)
        }
    }

    /** The test-only sealer is deterministic, which is exactly why it must never ship (the source guard checks that). */
    @Test
    fun theDeterministicSealerRepeatsItselfAndIsTheOnlyOneThatDoes() {
        val a = assertIs<HSeal.Blob>(H.sealDeterministic(crypto, row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext, row.ephPriv.copyOf(), row.m.copyOf())).blob
        val b = assertIs<HSeal.Blob>(H.sealDeterministic(crypto, row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext, row.ephPriv.copyOf(), row.m.copyOf())).blob
        assertContentEquals(a, b)
        assertContentEquals(row.blob, a)
        // It makes every check the shipped sealer makes.
        val bad = withCoefficient(rc.ek, 0, HybridSpec.Q)
        assertEquals(HSealRefusal.EK_INPUT, assertIs<HSeal.Refused>(H.sealDeterministic(crypto, row.purpose, rc.pkX, bad, crypto.sha256(bad), row.plaintext, row.ephPriv.copyOf(), row.m.copyOf())).kind)
        assertEquals(HSealRefusal.EK_NOT_ANCHORED, assertIs<HSeal.Refused>(H.sealDeterministic(crypto, row.purpose, rc.pkX, rc.ek, rc.ekSha256.flipBit(0), row.plaintext, row.ephPriv.copyOf(), row.m.copyOf())).kind)
        assertEquals(HSealRefusal.RECIPIENT_X25519, assertIs<HSeal.Refused>(H.sealDeterministic(crypto, row.purpose, ByteArray(32), rc.ek, rc.ekSha256, row.plaintext, row.ephPriv.copyOf(), row.m.copyOf())).kind)
    }

    /** A refused seal wipes too: nothing it drew or derived before the refusal is left behind. */
    @Test
    fun aRefusedSealLeavesNoSecretBehind() {
        for (p in smallOrderPoints()) {
            val spy = refusedSeal(setOf(HSealRefusal.RECIPIENT_X25519), row.purpose, p, rc.ek, rc.ekSha256, "small-order pkX")
            assertEquals(emptyList(), spy.unwiped(), "small-order pkX: every secret drawn before the refusal is wiped")
        }
    }
}
