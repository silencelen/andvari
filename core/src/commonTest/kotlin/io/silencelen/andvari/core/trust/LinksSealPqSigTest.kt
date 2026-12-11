package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The keyed sealers refuse what the readers refuse: an offer whose `fromPqSig`, or an answer whose `toPqSig` or
 * `fromPqSig`, is anything but `none` is not sealed (`IllegalArgumentException`), as a reader answers such a frame
 * `needs_newer_andvari`. The frames are made by the test from raw bytes; the same frame with `none` seals.
 */
class LinksSealPqSigTest {
    private val base = createCryptoProvider()
    private val alice = G3.keys(base, ByteArray(32) { (0x21 + it).toByte() })
    private val bob = G3.keys(base, ByteArray(32) { (0x62 + 5 * it).toByte() })
    private val linkId = KeyedLinks.linkIdOf(base, KeyedLinks.secret)
    private val filled = listOf("ed25519", "NONE", "x".repeat(200))

    private fun keys() = Links.deriveKeys(base, KeyedLinks.secret)

    @Test fun theOfferSealerRefusesAFilledFromPqSig() {
        val honest = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice))
        assertTrue(LinkOffer.sealKeyed(base, keys(), honest, alice.ek).isNotEmpty(), "the same offer with none seals")
        for (pqSig in filled) {
            val frame = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice, fromPqSig = pqSig))
            assertFailsWith<IllegalArgumentException>("fromPqSig '$pqSig'") { LinkOffer.sealKeyed(base, keys(), frame, alice.ek) }
        }
    }

    @Test fun theAnswerSealerRefusesAFilledToOrFromPqSig() {
        val offerHash = "ef".repeat(32)
        val honest = KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob))
        assertTrue(LinkAnswer.sealKeyed(base, keys(), honest, bob.ek).isNotEmpty(), "the same answer with none seals")
        for (pqSig in filled) {
            val to = KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, toPqSig = pqSig))
            assertFailsWith<IllegalArgumentException>("toPqSig '$pqSig'") { LinkAnswer.sealKeyed(base, keys(), to, bob.ek) }
            val from = KeyedLinks.answerFrame(base, bob, KeyedLinks.answerV3(linkId, offerHash, alice, bob, fromPqSig = pqSig))
            assertFailsWith<IllegalArgumentException>("fromPqSig '$pqSig'") { LinkAnswer.sealKeyed(base, keys(), from, bob.ek) }
        }
    }
}
