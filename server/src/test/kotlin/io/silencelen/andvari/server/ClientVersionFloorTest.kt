package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import io.silencelen.andvari.core.client.ANDVARI_CLIENT_VERSION
import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The server's own client-version floor: every API route answers `426 upgrade_required` to a client below
 * `<the server's major>.0.0`, and to a request that declares no version at all, whatever the policy says. A policy
 * minimum only raises it. The events socket, the health check, metrics, robots, downloads, the self-hosting page and
 * the web app's own files stay open without the header.
 */
class ClientVersionFloorTest {
    private val uuid = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"

    /** Every route under `/api/v1/` but the events socket, with its path parameters filled in. */
    private val apiRoutes: List<WireRoute> = WireRoute.entries.filter { it.path.startsWith("/api/v1/") && it != WireRoute.EVENTS }

    private fun pathOf(r: WireRoute): String =
        r.path.replace("{prefix}", "ABCDE").replace(Regex("\\{[A-Za-z]+\\}"), uuid)

    /** One request with exactly the headers given: [client] null sends no `X-Andvari-Client` at all. */
    private suspend fun HttpClient.bare(method: String, path: String, client: String?, token: String? = null, body: String? = null): HttpResponse =
        request(path) {
            this.method = HttpMethod(method)
            client?.let { header("X-Andvari-Client", it) }
            header("X-Forwarded-For", randomIp())
            token?.let { header("Authorization", "Bearer $it") }
            if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
        }

    private suspend fun HttpResponse.isUpgrade(): Boolean = status.value == 426 && errorCode() == "upgrade_required"

    @Test
    fun theFloor_isTheServersOwnMajor_andMovesWithTheReleaseVersion() {
        assertEquals("1.0.0", builtInFloor("1.0.0"))
        assertEquals("1.0.0", builtInFloor("1.4.2"))
        assertEquals("0.0.0", builtInFloor("0.30.0"))
        assertEquals("2.0.0", builtInFloor("2.1.0"))
        // The release step rewrites the clients' version constant; the server's version is that same constant.
        assertEquals(ANDVARI_CLIENT_VERSION, SERVER_VERSION)
    }

    @Test
    fun aOneZeroServer_refusesAnOldClient_andOneWithoutAVersion_onEveryApiRoute() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        application { andvariModule(s) }
        for (r in apiRoutes) {
            val p = pathOf(r)
            for (h in listOf("android/0.30.0", "web/0.30.0", "extension/0.30.0", "linux/0.30.0", "windows/0.30.0", "ios/0.30.0", "cli/0.30.0")) {
                val a = client.bare(r.method, p, h)
                assertTrue(a.isUpgrade(), "${r.name} $h: ${a.status.value} ${a.bodyAsText().take(120)}")
            }
            for (h in listOf(null, "android", "android/", "web/" + "9".repeat(40))) {
                val a = client.bare(r.method, p, h)
                assertTrue(a.isUpgrade(), "${r.name} declared no version ($h): ${a.status.value}")
            }
        }
    }

    @Test
    fun aOneZeroServer_letsAOneZeroClientPastTheFloor_onEveryApiRoute() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        application { andvariModule(s) }
        for (r in apiRoutes) {
            for (h in listOf("android/1.0.0", "web/1.0.0", "extension/1.0.0.1", "cli/1.2.0")) {
                val a = client.bare(r.method, pathOf(r), h)
                assertNotEquals(426, a.status.value, "${r.name} $h")
            }
        }
    }

    @Test
    fun aOneZeroClient_isServed_inEachRouteClass() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        application { andvariModule(s) }
        val member = TestKit.session(s, TestKit.seedAccount(s, "member@example.com"), platform = "android")
        val operator = TestKit.session(s, TestKit.seedAccount(s, "op@example.com", role = "operator"))
        assertEquals(200, client.bare("GET", "/api/v1/client-policy", "android/1.0.0").status.value, "instance")
        assertEquals(200, client.bare("POST", "/api/v1/auth/prelogin", "android/1.0.0", body = """{"email":"member@example.com"}""").status.value, "sign-in")
        assertEquals(200, client.bare("GET", "/api/v1/account/keys", "android/1.0.0", member).status.value, "account")
        assertEquals(200, client.bare("GET", "/api/v1/sync", "android/1.0.0", member).status.value, "sync")
        assertEquals(200, client.bare("GET", "/api/v1/vaults/deleted", "android/1.0.0", member).status.value, "vaults")
        assertEquals(200, client.bare("GET", "/api/v1/account/recovery-requests", "android/1.0.0", member).status.value, "recovery")
        assertEquals(200, client.bare("GET", "/api/v1/admin/status", "linux/1.0.0", operator).status.value, "operator")
        // The same session from a 0.30.0 app is refused in every class.
        for ((p, t) in listOf("/api/v1/account/keys" to member, "/api/v1/sync" to member, "/api/v1/admin/status" to operator)) {
            assertTrue(client.bare("GET", p, "android/0.30.0", t).isUpgrade(), p)
            assertTrue(client.bare("GET", p, null, t).isUpgrade(), "$p without a version")
        }
    }

    @Test
    fun thePolicyMinimum_raisesTheFloor_butNeverLowersIt() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        application { andvariModule(s) }
        val token = TestKit.session(s, TestKit.seedAccount(s, "pin@example.com"), platform = "android")
        fun pin(v: String) = s.db.tx { tx -> s.policy.storeOn(tx, s.policy.get().copy(minVersion = mapOf("android" to v))) }

        pin("0.1.0")
        val low = client.bare("GET", "/api/v1/sync", "android/0.30.0", token)
        assertTrue(low.isUpgrade(), "a pin under the floor does not let 0.30.0 in")
        assertTrue(low.bodyAsText().contains("min android 1.0.0"), low.bodyAsText())
        assertTrue(client.bare("GET", "/api/v1/client-policy", "android/0.30.0").isUpgrade())

        pin("1.2.0")
        val under = client.bare("GET", "/api/v1/sync", "android/1.0.0", token)
        assertTrue(under.isUpgrade(), "a pin over the floor still applies")
        assertTrue(under.bodyAsText().contains("min android 1.2.0"), under.bodyAsText())
        assertEquals(200, client.bare("GET", "/api/v1/sync", "android/1.2.0", token).status.value)
    }

    @Test
    fun signInRoutes_answer426_beforeTheBodyIsRead() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        application { andvariModule(s) }
        val a = TestKit.seedAccount(s, "old@example.com")
        val sessions = { s.db.read { it.count("SELECT COUNT(*) FROM sessions") } }
        val audits = { s.db.read { it.count("SELECT COUNT(*) FROM audit") } }
        val before = sessions() to audits()
        for (p in listOf("/api/v1/auth/prelogin", "/api/v1/auth/login")) {
            for (h in listOf("android/0.30.0", null)) {
                // A body that is not JSON: read and parsed, it would be 400 bad_request.
                assertTrue(client.bare("POST", p, h, body = "{not json").isUpgrade(), "$p $h")
            }
        }
        // The body a 0.30.0 app signs in with, carrying the account's right key.
        val oldLogin = """{"email":"old@example.com","authKey":"${a.authKey}","device":{"platform":"android","name":"Phone"}}"""
        assertTrue(client.bare("POST", "/api/v1/auth/login", "android/0.30.0", body = oldLogin).isUpgrade())
        assertEquals(before, sessions() to audits(), "no session and no audit row: the sign-in was never looked at")
    }

    @Test
    fun anInTreeServer_stillServesTheClientsOfThisTree() = testApplication {
        val s = TestKit.services(serverVersion = "0.30.0")
        application { andvariModule(s) }
        for (r in apiRoutes) {
            assertNotEquals(426, client.bare(r.method, pathOf(r), "android/0.30.0").status.value, r.name)
            assertTrue(client.bare(r.method, pathOf(r), null).isUpgrade(), "${r.name} without a version")
        }
        val token = TestKit.session(s, TestKit.seedAccount(s, "tree@example.com"), platform = "android")
        assertEquals(200, client.bare("GET", "/api/v1/sync", "android/0.30.0", token).status.value)
    }

    @Test
    fun anOldAppsSignIn_isRefusedAtItsShape_evenUnderNoFloor() = testApplication {
        val s = TestKit.services(serverVersion = "0.30.0")
        application { andvariModule(s) }
        val a = TestKit.seedAccount(s, "shape@example.com")
        val sessions = { s.db.read { it.count("SELECT COUNT(*) FROM sessions") } }
        val before = sessions()
        val oldLogin = """{"email":"shape@example.com","authKey":"${a.authKey}","device":{"platform":"android","name":"Phone"}}"""
        val r = client.bare("POST", "/api/v1/auth/login", "android/0.30.0", body = oldLogin)
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_request", r.errorCode())
        assertEquals(before, sessions())
    }

    @Test
    fun theOpenPaths_answerWithoutTheHeader_onAOneZeroServer() = testApplication {
        val dir = TestKit.tempDir()
        val web = File(dir, "web").also { it.mkdirs() }
        File(web, "index.html").writeText("<!doctype html><title>andvari</title>")
        val dl = File(dir, "dl").also { it.mkdirs() }
        File(dl, "manifest.json").writeText("""{"v":1}""")
        File(dl, "manifest.json.sig").writeText("sig")
        val s = TestKit.services(TestKit.config(dir = dir, webDir = web.path, downloadsDir = dl.path), serverVersion = "1.0.0")
        application { andvariModule(s) }
        for (p in listOf("/healthz", "/robots.txt", "/downloads/manifest.json", "/downloads/manifest.json.sig", "/selfhost", "/", "/index.html", "/vault/deep/link")) {
            val r = client.request(p)
            assertEquals(200, r.status.value, p)
        }
        // Metrics: loopback only, and no header asked.
        assertEquals(200, client.request("/metrics").status.value)
    }

    /** The close code of the socket at [path] with no client header; the first frame must be the close. */
    private suspend fun ApplicationTestBuilder.closeOf(path: String, bearer: String? = null): Short? {
        val ws = createClient { install(WebSockets) }
        var code: Short? = null
        ws.webSocket(path, request = { bearer?.let { header("Authorization", "Bearer $it") } }) {
            val f = runCatching { incoming.receive() }.getOrNull()
            assertTrue(f == null || f is Frame.Close, "the socket sent a frame before its close: $f")
            code =(f as? Frame.Close)?.readReason()?.code ?: closeReason.await()?.code
        }
        return code
    }

    private suspend fun ticketOf(c: HttpClient, token: String, client: String?): HttpResponse =
        c.bare("POST", "/api/v1/events/ticket", client, token)

    private fun ticketIn(text: String): String = Regex("\"ticket\":\"([^\"]+)\"").find(text)!!.groupValues[1]

    @Test
    fun theEventsSocket_needsNoHeader_butSendsNothingWithoutAGoodTicket() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock, serverVersion = "1.0.0")
        application { andvariModule(s) }
        val token = TestKit.session(s, TestKit.seedAccount(s, "bell@example.com"), platform = "android")

        // The ticket comes only from a floored route.
        assertTrue(ticketOf(client, token, "android/0.30.0").isUpgrade())
        assertTrue(ticketOf(client, token, null).isUpgrade())

        assertEquals(1008.toShort(), closeOf("/api/v1/events"), "no ticket and no bearer")
        assertEquals(1008.toShort(), closeOf("/api/v1/events?ticket=${b32()}"), "an unknown ticket")
        assertEquals(1008.toShort(), closeOf("/api/v1/events?ticket=$token"), "an access token is not a ticket")

        // A good ticket opens it with no client header at all (a browser cannot set one), once.
        val t = ticketIn(ticketOf(client, token, "web/1.0.0").bodyAsText())
        val ws = createClient { install(WebSockets) }
        ws.webSocket("/api/v1/events?ticket=$t") {
            send(Frame.Text("ping"))
            assertEquals("pong", (incoming.receive() as Frame.Text).readText())
        }
        assertEquals(1008.toShort(), closeOf("/api/v1/events?ticket=$t"), "a ticket is single-use")

        // A ticket past its 30 seconds is refused.
        val stale = ticketIn(ticketOf(client, token, "web/1.0.0").bodyAsText())
        clock.advance(31_000)
        assertEquals(1008.toShort(), closeOf("/api/v1/events?ticket=$stale"), "a stale ticket")
    }

    @Test
    fun theEventsSocket_sendsNothingToAnUnknownOrOldBearer() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock, serverVersion = "1.0.0")
        application { andvariModule(s) }
        val acct = TestKit.seedAccount(s, "bearer@example.com")

        // A live bearer opens it with no client header: the cases below are refused for the bearer alone.
        val live = TestKit.session(s, acct, platform = "android")
        val ws = createClient { install(WebSockets) }
        ws.webSocket("/api/v1/events", request = { header("Authorization", "Bearer $live") }) {
            send(Frame.Text("ping"))
            assertEquals("pong", (incoming.receive() as Frame.Text).readText())
        }

        assertEquals(1008.toShort(), closeOf("/api/v1/events", bearer = b32()), "an unknown bearer")

        // A bearer whose session was revoked.
        s.db.tx { c -> s.sessions.revokeAllOf(c, acct.userId) }
        assertEquals(1008.toShort(), closeOf("/api/v1/events", bearer = live), "a revoked bearer")

        // A bearer past its lifetime.
        val old = TestKit.session(s, acct, platform = "android")
        clock.advance(s.sessions.accessTtlMs + 1_000)
        assertEquals(1008.toShort(), closeOf("/api/v1/events", bearer = old), "an expired bearer")
    }
}
