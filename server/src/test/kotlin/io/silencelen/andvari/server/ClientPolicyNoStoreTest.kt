package io.silencelen.andvari.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The answer that carries the server's rules says that it is not to be kept (decided on 26 November 2026): `GET
 * /client-policy` is served with `Cache-Control: no-store`, with a token and without one. The answer carries the number
 * of the last restore jump (`lastJumpRev`), and a proxy that keeps answers could otherwise serve an old rule with an old
 * number after a restore.
 */
class ClientPolicyNoStoreTest {
    @Test
    fun theRulesAnswerIsServedNoStore_withAndWithoutAToken() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")

        for ((what, token) in listOf("without a token" to null, "with a token" to me.token)) {
            val res = c.call(HttpMethod.Get, "/api/v1/client-policy", token = token)
            assertEquals(200, res.status.value, "the rules' answer $what")
            assertEquals(listOf("no-store"), res.headers.getAll(HttpHeaders.CacheControl), "the rules' answer $what: Cache-Control")
        }
    }
}
