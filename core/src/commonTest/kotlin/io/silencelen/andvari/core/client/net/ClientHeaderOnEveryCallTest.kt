package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.silencelen.andvari.core.client.ANDVARI_CLIENT_VERSION
import io.silencelen.andvari.core.client.AndvariApi
import io.silencelen.andvari.core.client.Tokens
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The server refuses a request that declares no client version, and one below its own major version. Both of the
 * shared code's clients (the one the apps and the command line use, and the older call surface) send
 * `X-Andvari-Client: <platform>/<this build's version>` on every call, signed in or not, and on the token refresh.
 */
class ClientHeaderOnEveryCallTest {
    private class Seen {
        val headers = ArrayList<String?>()
        val paths = ArrayList<String>()
        val engine = MockEngine { req ->
            headers += req.headers["X-Andvari-Client"]
            paths += req.url.encodedPath
            if (req.url.encodedPath == "/api/v1/sync") {
                respond("""{"error":"invalid_credentials","message":"m"}""", HttpStatusCode.Unauthorized)
            } else {
                respond("""{"error":"internal","message":"m"}""", HttpStatusCode.InternalServerError)
            }
        }
    }

    @Test fun theWireClient_sendsItsVersion_onEveryRoute() = runBlocking<Unit> {
        val seen = Seen()
        val tokens = object : TokenSource {
            override fun accessToken() = "a"
            override suspend fun refresh(staleAccessToken: String): Boolean = false
        }
        val c = KtorWireClient("https://h.example", HttpClient(seen.engine), "ios", tokens)
        c.call(WireRoute.CLIENT_POLICY, emptyMap(), null, null, false) { it }
        c.call(WireRoute.PRELOGIN, emptyMap(), null, "{}", false) { it }
        c.call(WireRoute.SYNC, emptyMap(), "since=0", null, true) { it }
        c.call(WireRoute.REFRESH, emptyMap(), null, "{}", false) { it }
        assertTrue(seen.paths.size >= 4, "every call reached the engine: ${seen.paths}")
        assertTrue(seen.headers.all { it == "ios/$ANDVARI_CLIENT_VERSION" }, "${seen.headers}")
    }

    @Test fun theCallSurface_sendsItsVersion_onEveryCall_andTheRefresh() = runBlocking<Unit> {
        val seen = Seen()
        val api = AndvariApi("https://h.example", HttpClient(seen.engine), Tokens("a", "r"), platform = "windows")
        runCatching { api.clientPolicy() }
        runCatching { api.prelogin("a@example.com") }
        runCatching { api.accountKeys() }
        runCatching { api.sync(0) }
        assertTrue(seen.paths.size >= 4, "${seen.paths}")
        assertTrue(seen.headers.all { it == "windows/$ANDVARI_CLIENT_VERSION" }, "${seen.paths} ${seen.headers}")
    }
}
