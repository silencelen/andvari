package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpMethod
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A browser store can ask for a version with four parts: the Chrome Web Store build of the extension is
 * `<fleet version>.<n>` (1.0.0.1, then 1.0.0.2 for the next upload of the same release), and its client header says
 * so (`extension/1.0.0.1`). The server takes that header as it is: the device row keeps the four parts, and a
 * minimum-version pin, which is always three parts, compares the first three and counts the fourth only past them.
 */
class FourPartClientVersionTest {
    @Test
    fun aFourPartHeader_isTheDeclaredVersion_asSent() = testApplication {
        application { routing { get("/v") { call.respondText(call.declaredClientVersion() ?: "none") } } }
        suspend fun declared(h: String) = client.get("/v") { header("X-Andvari-Client", h) }.bodyAsText()
        assertEquals("1.0.0.1", declared("extension/1.0.0.1"))
        assertEquals("1.0.0.2", declared("extension/1.0.0.2"))
        assertEquals("1.0.0", declared("extension/1.0.0"), "a three-part header is unchanged")
    }

    @Test
    fun aFourPartVersion_comparesPastTheThreeParts() {
        assertEquals(0, Integer.signum(compareVersions("1.0.0", "1.0.0")))
        assertEquals(1, Integer.signum(compareVersions("1.0.0.1", "1.0.0")), "the store build is not below its own release")
        assertEquals(-1, Integer.signum(compareVersions("1.0.0.1", "1.0.1")), "nor above the next release")
        assertEquals(1, Integer.signum(compareVersions("1.0.0.2", "1.0.0.1")))
        assertEquals(-1, Integer.signum(compareVersions("1.0.0.9", "1.1.0")))
    }

    @Test
    fun aPinOfTheSameRelease_letsTheStoreBuildIn_andAPinOfTheNextRefusesIt() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = TestKit.seedAccount(s, "store@example.com")
        val token = TestKit.session(s, a, platform = "extension")
        fun pin(v: String) = s.db.tx { tx -> s.policy.storeOn(tx, s.policy.get().copy(minVersion = mapOf("extension" to v))) }

        pin("1.0.0")
        val same = c.call(HttpMethod.Get, "/api/v1/sync", token = token, client = "extension/1.0.0.1")
        assertEquals(200, same.status.value, same.bodyAsText())

        pin("1.0.1")
        val next = c.call(HttpMethod.Get, "/api/v1/sync", token = token, client = "extension/1.0.0.1")
        assertEquals(426, next.status.value, next.bodyAsText())
        assertEquals("upgrade_required", next.errorCode())
    }
}
