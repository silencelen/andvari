package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.model.wire.TokenPair
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * A 429 that something in front of the server answers with its own page (a rate rule at the edge answers with HTML,
 * not the spec 03 §0.1 envelope) is still a wait: it reads as the server's own `429 rate_limited`, with the
 * `Retry-After` header when there is one. Any other answer whose body is not the envelope stays as it was.
 */
class KtorWireClientForeign429Test {
    private val o = "https://h.example"
    private val page = "<!DOCTYPE html><html><head><title>Rate limited</title></head><body>Too many requests</body></html>"

    private fun client(status: HttpStatusCode, body: String, vararg headers: Pair<String, String>) =
        KtorWireClient(o, HttpClient(MockEngine { respond(body, status, headersOf(*headers.map { it.first to listOf(it.second) }.toTypedArray())) }), "ios")

    private suspend fun KtorWireClient.refresh() =
        call(WireRoute.REFRESH, bodyJson = "{}", decode = { WireJson.json.decodeFromString(TokenPair.serializer(), it) })

    @Test fun anHtml429WithRetryAfterIsTheServersWait() = runBlocking<Unit> {
        val r = assertIs<WireResult.Refused>(client(HttpStatusCode.TooManyRequests, page, "Retry-After" to "30").refresh())
        assertEquals(429, r.status)
        assertEquals(WireErrors.RATE_LIMITED, r.code)
        assertEquals(30, r.retryAfterSeconds)
    }

    @Test fun anHtml429WithoutRetryAfterIsAWaitOfNoNamedLength() = runBlocking<Unit> {
        val r = assertIs<WireResult.Refused>(client(HttpStatusCode.TooManyRequests, page).refresh())
        assertEquals(WireErrors.RATE_LIMITED, r.code)
        assertNull(r.retryAfterSeconds)
    }

    @Test fun anEmpty429IsAWaitToo() = runBlocking<Unit> {
        val r = assertIs<WireResult.Refused>(client(HttpStatusCode.TooManyRequests, "", "Retry-After" to "5").refresh())
        assertEquals(WireErrors.RATE_LIMITED, r.code)
        assertEquals(5, r.retryAfterSeconds)
    }

    @Test fun anotherHtml4xxIsStillNoReadableAnswer() = runBlocking<Unit> {
        val forbidden = assertIs<WireResult.NoAnswer>(client(HttpStatusCode.Forbidden, page).refresh())
        assertEquals(NoAnswerKind.UNDECODABLE, forbidden.kind)
        val gone = assertIs<WireResult.NoAnswer>(client(HttpStatusCode.BadGateway, page).refresh())
        assertEquals(NoAnswerKind.SERVER_ERROR, gone.kind)
    }

    @Test fun theServersOwn429IsUnchanged() = runBlocking<Unit> {
        val r = assertIs<WireResult.Refused>(client(HttpStatusCode.TooManyRequests, """{"error":"rate_limited","message":"m"}""", "Retry-After" to "17").refresh())
        assertEquals(WireErrors.RATE_LIMITED, r.code)
        assertEquals("m", r.error.message)
        assertEquals(17, r.retryAfterSeconds)
    }
}
