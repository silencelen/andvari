package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RegisterAuth
import io.silencelen.andvari.server.LinksV3ServerTestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server's limits with keys in links (spec 01 §6.9, server limits 2 and 7; spec 03 §3, §14.3, §15.2, §15.4), at their
 * exact edges over the real routes:
 *
 * 1. A link offer (`POST /links`), an answer (`POST /links/{linkId}/answer`) and a register link's answer (`POST
 *    /auth/register`) of exactly 4,311 characters are taken and kept byte for byte; one of 4,312 is refused with the
 *    field's own code, before anything is stored, and the link is as it was.
 * 2. `sealedState` of exactly 4,194,304 characters is stored and served back; one of 4,194,305 is `400
 *    bad_account_state` and the stored one stays.
 * 3. The body cap of `PUT /account/state` and `PUT /account/recovery` lets a full state reach its own check: a body of
 *    exactly the cap is read (its refusal is the route's own), one byte more is `413 body_too_large` before anything is
 *    parsed. The cap keeps the 64 KiB of framing headroom the 1 MiB state had, and stays bounded.
 *
 * The server never opens an offer or an answer: what it checks is the size and the base64url. Change an assertion only with
 * a written security review.
 */
class LinksV3ServerCapsTest {
    private fun id() = Bytes.toB64(TestKit.crypto.randomBytes(16))

    /** [n] characters of canonical unpadded base64url (all `A`: zero bytes; 4,311 decode to 3,233 bytes, 4,312 to 3,234). */
    private fun b64Of(n: Int): String = "A".repeat(n)

    private fun create(linkId: String, kind: String, expiresAt: Long, offer: String, tokenHash: String? = null) =
        """{"linkId":"$linkId","kind":"$kind","offer":"$offer","expiresAt":$expiresAt${tokenHash?.let { ",\"tokenHash\":\"$it\"" } ?: ""}}"""

    @Test fun theCapsAreTheSpecs() {
        assertEquals(4_311, Seam.linkEnvelopeChars, "spec 03 §15.2: 3,233 bytes of envelope as unpadded base64url")
        assertEquals(4_311, (4 * 3_233 + 2) / 3)
        assertEquals(4_194_304, Seam.accountStateSealedMax, "spec 03 §3: 4 MiB of base64")
        val state = assertNotNull(Seam.bodyCap("/api/v1/account/state"))
        assertEquals(state, Seam.bodyCap("/api/v1/account/recovery"), "both account-state routes share one cap")
        assertTrue(state >= 4_194_304L + 64 * 1024, "the cap leaves the framing headroom a full state needs ($state)")
        assertTrue(state <= 5L * 1024 * 1024, "and stays bounded ($state)")
    }

    private fun <T> assertNotNull(v: T?): T = kotlin.test.assertNotNull(v)

    @Test fun anOfferOfExactlyTheCapIsTakenAndOneCharacterMoreIsRefused() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = Flow.member(c, s, "a@example.com")
        val exp = clock.now() + 3_600_000
        val over = id()
        val r = c.call(HttpMethod.Post, "/api/v1/links", create(over, "connect", exp, b64Of(4_312)), a.token)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_offer", r.errorCode())
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM links WHERE linkId=?", over) }, "nothing is stored")
        val atCap = id()
        assertEquals(201, c.call(HttpMethod.Post, "/api/v1/links", create(atCap, "connect", exp, b64Of(4_311)), a.token).status.value)
        assertEquals(b64Of(4_311), s.db.read { it.queryOne("SELECT offer FROM links WHERE linkId=?", atCap) { rs -> rs.getString(1) } })
        val fetched = c.call(HttpMethod.Get, "/api/v1/links/$atCap").bodyAsText()
        assertTrue("\"offer\":\"${b64Of(4_311)}\"" in fetched, "served byte for byte")
    }

    @Test fun anAnswerOfExactlyTheCapIsTakenAndOneCharacterMoreIsRefused() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = Flow.member(c, s, "a@example.com")
        val b = Flow.member(c, s, "b@example.com")
        val linkId = id()
        assertEquals(201, c.call(HttpMethod.Post, "/api/v1/links", create(linkId, "connect", clock.now() + 3_600_000, b64Of(4_311)), a.token).status.value)
        val over = c.call(HttpMethod.Post, "/api/v1/links/$linkId/answer", """{"answer":"${b64Of(4_312)}"}""", b.token)
        assertEquals(400, over.status.value, over.bodyAsText())
        assertEquals("bad_answer", over.errorCode())
        assertEquals("open", s.db.read { it.queryOne("SELECT state FROM links WHERE linkId=?", linkId) { rs -> rs.getString(1) } }, "the link is as it was")
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM connections") })
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/links/$linkId/answer", """{"answer":"${b64Of(4_311)}"}""", b.token).status.value)
        assertEquals(b64Of(4_311), s.db.read { it.queryOne("SELECT answer FROM links WHERE linkId=?", linkId) { rs -> rs.getString(1) } })
        assertTrue(b64Of(4_311) in c.call(HttpMethod.Get, "/api/v1/links/answers", token = a.token).bodyAsText(), "the creator's inbox serves it")
    }

    @Test fun aRegisterLinksAnswerOfExactlyTheCapIsTakenAndOneCharacterMoreIsRefused() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = Flow.member(c, s, "a@example.com")
        val (linkId, _, token) = HostLinks.clientView(TestKit.crypto.randomBytes(32))
        assertEquals(
            201,
            c.call(HttpMethod.Post, "/api/v1/links", create(linkId, "register", clock.now() + 3_600_000, b64Of(4_311), ServerCrypto.hashToken(token)), a.token).status.value,
        )
        val refused = Me("over@example.com")
        val r = c.call(HttpMethod.Post, "/api/v1/auth/register", refused.register(s, RegisterAuth.Link(linkId, token, b64Of(4_312))))
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_auth", r.errorCode())
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM users WHERE userId=?", refused.userId) }, "no account")
        assertEquals("open", s.db.read { it.queryOne("SELECT state FROM links WHERE linkId=?", linkId) { rs -> rs.getString(1) } })
        val n = Me("new@example.com")
        Flow.register(c, s, n, RegisterAuth.Link(linkId, token, b64Of(4_311)))
        assertEquals(b64Of(4_311), s.db.read { it.queryOne("SELECT answer FROM links WHERE linkId=?", linkId) { rs -> rs.getString(1) } })
    }

    @Test fun theAccountStateTakesExactly4MiBAndRefusesOneCharacterMore() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val full = b64Of(4_194_304)
        val put = c.call(HttpMethod.Put, "/api/v1/account/state", """{"sealedState":"$full","baseSeq":0}""", me.token)
        assertEquals(200, put.status.value, put.bodyAsText().take(200))
        assertTrue("\"sealedState\":\"$full\"" in c.call(HttpMethod.Get, "/api/v1/account/state", token = me.token).bodyAsText(), "served back whole")
        val over = c.call(HttpMethod.Put, "/api/v1/account/state", """{"sealedState":"${b64Of(4_194_305)}","baseSeq":1}""", me.token)
        assertEquals(400, over.status.value, over.bodyAsText().take(200))
        assertEquals("bad_account_state", over.errorCode())
        val stored = s.db.read { it.queryOne("SELECT sealedState FROM account_state WHERE userId=?", me.userId) { rs -> rs.getString(1) } }
        assertEquals(full.length, stored?.length, "the stored state is the one before")
        val empty = c.call(HttpMethod.Put, "/api/v1/account/state", """{"sealedState":"","baseSeq":1}""", me.token)
        assertEquals("bad_account_state", empty.errorCode())
    }

    @Test fun theBodyCapLetsAFullStateReachItsOwnCheckAndRefusesOneByteMoreBeforeParsing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val cap = assertNotNull(Seam.bodyCap("/api/v1/account/state"))
        val head = "{\"sealedState\":\""
        val tail = "\",\"baseSeq\":1}"
        fun body(total: Long): String = head + "A".repeat((total - head.length - tail.length).toInt()) + tail
        // Exactly the cap: read, and refused by the route's own check (the state is over 4 MiB), never as too large a body.
        val atCap = c.call(HttpMethod.Put, "/api/v1/account/state", body(cap).also { assertEquals(cap, it.length.toLong()) }, me.token)
        assertEquals(400, atCap.status.value, atCap.bodyAsText().take(200))
        assertEquals("bad_account_state", atCap.errorCode())
        // One byte more: refused before routing.
        val over = c.call(HttpMethod.Put, "/api/v1/account/state", body(cap + 1), me.token)
        assertEquals(413, over.status.value)
        assertEquals("body_too_large", over.errorCode())
        // The recovery route: one byte over its cap is refused before anything is parsed; exactly the cap is not.
        val recoveryCap = assertNotNull(Seam.bodyCap("/api/v1/account/recovery"))
        val recoveryOver = c.call(HttpMethod.Put, "/api/v1/account/recovery", body(recoveryCap + 1), me.token)
        assertEquals(413, recoveryOver.status.value)
        val recoveryAt = c.call(HttpMethod.Put, "/api/v1/account/recovery", body(recoveryCap), me.token)
        assertNotEquals(413, recoveryAt.status.value, "a body of exactly the cap is read")
        assertNull(s.db.read { it.queryOne("SELECT 1 FROM account_state WHERE userId=? AND length(sealedState) > ?", me.userId, 4_194_304) { 1 } })
    }
}
