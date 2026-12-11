package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.G3
import io.silencelen.andvari.core.trust.KeyedLinks
import io.silencelen.andvari.core.trust.LinkUrl
import io.silencelen.andvari.core.trust.OpenedAnswer
import io.silencelen.andvari.core.trust.OpenedOffer
import io.silencelen.andvari.core.trust.ServedLink
import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The link engine ([WireLinkFlows], against [LinkServer]) with keys in links (spec 03 §15.1, §15.9; spec 01 §5.6):
 *
 * 1. A link the engine makes carries the creator's OWN key, the one its seed gives (spec 01 §5.6: never a served one), and
 *    its `F` is the creator's F3. An answer the engine sends carries the answerer's own key and names the creator's.
 * 2. A recipient stops on an offer whose carried key is not its `fromKem` (`kem_mismatch`), on a filled `fromPqSig`
 *    (`needs_newer_andvari`) and on a link of the old `F` (`creator_mismatch`), each under its own name, never folded into
 *    another: nothing is sent and nothing is pinned.
 * 3. A creator ignores an answer whose carried key is not its `fromKem` (`kem_mismatch`): nothing is pinned, no reveal is
 *    posted.
 *
 * The tampering is done by the test with the link's secret, as anyone who saw the link could. [LinkPerson]'s account
 * holds the ML-KEM pair its seed gives (`AccountKem.fromIdentitySeed`). Change an assertion only with a written security review.
 */
class LinksV3EngineTest {
    private val crypto = createCryptoProvider()
    private val hour = 3_600_000L

    private suspend fun pair(server: LinkServer = LinkServer(crypto)): Pair<LinkPerson, LinkPerson> =
        LinkPerson(crypto, server, 1, KeyedLinks.ALICE, "Alice").start() to LinkPerson(crypto, server, 2, KeyedLinks.BOB, "Bob").start()

    /** The ML-KEM key [p]'s seed gives, by spec 01 §5.6. */
    private fun ekOf(p: LinkPerson): ByteArray = AccountKem.fromIdentitySeed(crypto, p.seed.copyOf()).also { it.privateKey.fill(0) }.publicKey

    private val malloryEk: ByteArray = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { (0x4D + 3 * it).toByte() }).also { it.privateKey.fill(0) }.publicKey

    private fun replaceOffer(server: LinkServer, linkId: String, envelopeB64: String) {
        val row = server.rows.getValue(linkId)
        server.rows[linkId] = LinkServer.Row(row.linkId, row.kind, envelopeB64, row.expiresAt, row.creator, row.creatorKey, row.tokenHash)
    }

    @Test fun aLinkTheEngineMakesCarriesTheCreatorsOwnKeyAndItsF3() = runBlocking<Unit> {
        val (a, _) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        val parsed = assertNotNull(LinkUrl.parse(link.url))
        val ekA = ekOf(a)
        assertEquals(KeyedLinks.linkF(crypto, a.identity.publicKey, crypto.sha256(ekA)), parsed.creatorFp, "F is the creator's F3 (spec 03 §15.1)")
        assertNotEquals(KeyedLinks.oldF(crypto, a.identity.publicKey), parsed.creatorFp)
        val row = a.server.rows.getValue(link.linkId)
        assertTrue(row.offer.length <= 4_311, "${row.offer.length} characters")
        val plaintext = KeyedLinks.openOfferEnvelope(crypto, parsed.secret, Bytes.fromB64(row.offer))
        assertContentEquals(ekA, plaintext.copyOfRange(plaintext.size - KeyedLinks.EK_BYTES, plaintext.size), "the key carried last is the seed's")
        val opened = Seam.openOffer(crypto, parsed, Bytes.fromB64(row.offer), ServedLink(row.kind, row.creator, row.creatorKey), a.server.instance.now)
        val offer = assertIs<OpenedOffer.Signed>(assertIs<Checked.Ok<OpenedOffer>>(opened).value)
        assertContentEquals(ekA, Seam.offerEk(offer))
        assertEquals(Bytes.toHexLower(crypto.sha256(ekA)), Seam.fromKemOf(offer.fields))
        assertTrue(KeyedLinks.statementOf(plaintext.copyOf(plaintext.size - KeyedLinks.EK_BYTES)).startsWith("{\"v\":3,\"purpose\":\"link-offer\""))
    }

    @Test fun anAnswerTheEngineSendsCarriesTheAnswerersOwnKeyAndNamesTheCreators() = runBlocking<Unit> {
        val (a, b) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        val confirm = assertIs<RecipientStep.Confirm>(b.flows.open(link.url, GateEntry.SCAN_INVITE))
        assertIs<RecipientStep.Answered>(b.flows.confirm(confirm))
        val parsed = assertNotNull(LinkUrl.parse(link.url))
        val row = a.server.rows.getValue(link.linkId)
        val offer = assertIs<OpenedOffer.Signed>(
            assertIs<Checked.Ok<OpenedOffer>>(Seam.openOffer(crypto, parsed, Bytes.fromB64(row.offer), ServedLink(row.kind, row.creator, row.creatorKey), a.server.instance.now)).value,
        )
        val ekA = ekOf(a)
        val ekB = ekOf(b)
        val answer = Seam.openAnswer(
            crypto, parsed.secret, offer.offerHash, a.userId, a.identity.publicKey, crypto.sha256(ekA), Bytes.fromB64(assertNotNull(row.answer)), b.userId,
        )
        val opened = assertIs<Checked.Ok<OpenedAnswer>>(answer).value
        assertContentEquals(ekB, Seam.answerEk(opened), "the answerer's own key")
        assertEquals(Bytes.toHexLower(crypto.sha256(ekA)), Seam.toKemOf(opened.fields), "toKem is the creator's key from the offer it opened")
        assertEquals(Bytes.toHexLower(crypto.sha256(ekB)), Seam.fromKemOf(opened.fields))
        assertTrue(assertNotNull(row.answer).length <= 4_311)
    }

    @Test fun aRecipientStopsOnASwappedKeyAndSendsAndPinsNothing() = runBlocking<Unit> {
        val (a, b) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        val secret = assertNotNull(LinkUrl.parse(link.url)).secret
        val plaintext = KeyedLinks.openOfferEnvelope(crypto, secret, Bytes.fromB64(a.server.rows.getValue(link.linkId).offer))
        val frame = plaintext.copyOf(plaintext.size - KeyedLinks.EK_BYTES)
        replaceOffer(a.server, link.linkId, Bytes.toB64(KeyedLinks.offerEnvelope(crypto, secret, frame + malloryEk)))
        val before = a.server.calls.size
        val step = assertIs<RecipientStep.Stopped>(b.flows.open(link.url, GateEntry.SCAN_INVITE))
        assertEquals("kem_mismatch", step.reason.code, "its own name, never another verdict")
        assertFalse(a.server.calls.drop(before).any { it == WireRoute.LINK_ANSWER || it == WireRoute.REGISTER }, "nothing is sent")
        assertTrue(b.store.doc.contacts.isEmpty(), "nothing is pinned")
    }

    @Test fun aRecipientStopsOnAFilledPlaceAsNeedsNewer() = runBlocking<Unit> {
        val (a, b) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        val secret = assertNotNull(LinkUrl.parse(link.url)).secret
        val plaintext = KeyedLinks.openOfferEnvelope(crypto, secret, Bytes.fromB64(a.server.rows.getValue(link.linkId).offer))
        val statement = KeyedLinks.statementOf(plaintext.copyOf(plaintext.size - KeyedLinks.EK_BYTES))
        assertTrue("\"fromPqSig\":\"none\"" in statement, statement)
        // The creator's own key signs a statement whose place is filled (as a later version would write it).
        val filled = G3.frame(crypto, a.signing, statement.replace("\"fromPqSig\":\"none\"", "\"fromPqSig\":\"ed25519\""), purpose = 0x06)
        replaceOffer(a.server, link.linkId, Bytes.toB64(KeyedLinks.offerEnvelope(crypto, secret, filled + ekOf(a))))
        val before = a.server.calls.size
        val step = assertIs<RecipientStep.Stopped>(b.flows.open(link.url, GateEntry.SCAN_INVITE))
        assertEquals("needs_newer_andvari", step.reason.code)
        assertFalse(a.server.calls.drop(before).any { it == WireRoute.LINK_ANSWER })
        assertTrue(b.store.doc.contacts.isEmpty())
    }

    @Test fun aRecipientStopsOnALinkOfTheOldF() = runBlocking<Unit> {
        val (a, b) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        val oldForm = link.url.substringBeforeLast('.') + "." + KeyedLinks.oldF(crypto, a.identity.publicKey)
        assertNotEquals(link.url, oldForm)
        val before = a.server.calls.size
        val step = assertIs<RecipientStep.Stopped>(b.flows.open(oldForm, GateEntry.SCAN_INVITE))
        assertEquals("creator_mismatch", step.reason.code, "no compare accepts the old form")
        assertFalse(a.server.calls.drop(before).any { it == WireRoute.LINK_ANSWER })
        assertTrue(b.store.doc.contacts.isEmpty())
    }

    @Test fun aCreatorIgnoresAnAnswerWithASwappedKeyAndPinsNothing() = runBlocking<Unit> {
        val (a, b) = pair()
        val link = assertIs<CreateOutcome.Created>(a.flows.create("connect", hour, emptyList())).link
        assertIs<RecipientStep.Answered>(b.flows.confirm(assertIs<RecipientStep.Confirm>(b.flows.open(link.url, GateEntry.SCAN_INVITE))))
        val secret = assertNotNull(LinkUrl.parse(link.url)).secret
        val row = a.server.rows.getValue(link.linkId)
        val plaintext = KeyedLinks.openAnswerEnvelope(crypto, secret, Bytes.fromB64(assertNotNull(row.answer)))
        val frame = plaintext.copyOf(plaintext.size - KeyedLinks.EK_BYTES)
        row.answer = Bytes.toB64(KeyedLinks.answerEnvelope(crypto, secret, frame + malloryEk))
        val before = a.server.calls.size
        val steps = a.flows.processAnswers()
        val ignored = assertIs<CreatorStep.Ignored>(steps.single())
        assertEquals("kem_mismatch", ignored.reason)
        assertFalse(KeyedLinks.BOB in a.store.doc.contacts, "nothing is pinned")
        assertFalse(a.server.calls.drop(before).any { it == WireRoute.LINK_REVEAL }, "no reveal is posted")
    }
}
