package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [LinkOffer.seal] seals a host offer's JSON only: a plaintext that starts with the frame magic is refused
 * (`IllegalArgumentException`), so a signed offer is sealed only with its key, by the keyed sealer. A setup offer's
 * JSON seals, as the control.
 */
class LinkOfferSealHostOnlyTest {
    private val base = createCryptoProvider()
    private val alice = G3.keys(base, ByteArray(32) { (0x21 + it).toByte() })
    private val linkId = KeyedLinks.linkIdOf(base, KeyedLinks.secret)

    private fun keys() = Links.deriveKeys(base, KeyedLinks.secret)

    @Test fun aSignedOfferFrameIsRefusedWithOrWithoutItsKey() {
        val frame = KeyedLinks.offerFrame(base, alice, KeyedLinks.offerV3(linkId, alice))
        assertFailsWith<IllegalArgumentException>("the frame alone") { LinkOffer.seal(base, keys(), frame) }
        assertFailsWith<IllegalArgumentException>("the frame and its key") { LinkOffer.seal(base, keys(), frame + alice.ek) }
        assertTrue(LinkOffer.sealKeyed(base, keys(), frame, alice.ek).isNotEmpty(), "the keyed sealer seals the same offer")
    }

    @Test fun aHostOffersJsonSeals() {
        val json = """{"v":2,"purpose":"setup-offer"}""".encodeToByteArray()
        assertTrue(LinkOffer.seal(base, keys(), json).isNotEmpty(), "host JSON seals")
    }
}
