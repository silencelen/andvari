package io.silencelen.andvari.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The server's built-in client-version floor fails closed: a version of its own that is empty, missing or has no plain
 * whole-number major never gives the floor "0.0.0" (which would serve every client). The server refuses to start with
 * it, in one plain line that names the value, and the version guard refuses a request when no floor can be read.
 */
class ServerVersionFailClosedTest {
    /** Versions whose major is not a plain whole number: each must be refused, never read as "0". */
    private val unreadable = listOf("", "dev", "unknown", "x.1.0", " 1.0.0", "1x.0", "-1.0.0", "+1.0.0")

    /** A version that is missing altogether: a Java null, as an unset property or environment value reads. */
    private val missing = System.getProperty("andvari.test.no.such.server.version")

    /** The approved start-up lines (voice, batch 66), as the batch file holds them; `{0}` is the version as given. */
    private val valueLine = "[andvari] not starting: this server's version \"{0}\" doesn't start with a whole number (like 1.0.0), so it can't tell which app versions to accept. Use a release build, or fix the version you set."
    private val missingLine = "[andvari] not starting: this server has no version set, so it can't tell which app versions to accept. Use a release build, or set a version like 1.0.0."

    @Test
    fun anUnreadableVersion_hasNoFloor_neverZero() {
        for (v in unreadable) {
            assertFailsWith<IllegalArgumentException>("\"$v\" must have no floor") { builtInFloor(v) }
        }
    }

    @Test
    fun aMissingVersion_hasNoFloor_neverZero() {
        assertEquals(null, missing, "the test's missing value must be missing")
        assertFailsWith<IllegalArgumentException>("a missing version must have no floor") { builtInFloor(missing) }
    }

    @Test
    fun aServerWithAnUnreadableVersion_refusesToStart_inOnePlainLineNamingIt() {
        for (v in listOf("", "dev", "x.1.0", " 1.0.0")) {
            val s = TestKit.services(serverVersion = v)
            try {
                val thrown = runCatching {
                    testApplication {
                        application { andvariModule(s) }
                        startApplication()
                    }
                }.exceptionOrNull()
                assertNotNull(thrown, "a server whose own version is \"$v\" must refuse to start")
                val expected = valueLine.replace("{0}", v)
                val line = generateSequence(thrown) { it.cause }.mapNotNull { it.message }.firstOrNull { it == expected }
                assertNotNull(line, "\"$v\": the refusal must be the approved line naming the value: $thrown")
                assertTrue("\"$v\"" in line, "\"$v\": the line must name the value: $line")
                assertFalse('\n' in line || '\r' in line, "\"$v\": one line only: $line")
            } finally {
                s.close()
            }
        }
    }

    @Test
    fun theStartLine_isTheApprovedLine_forAValue_aMissingVersion_andAControlCharacter() {
        assertEquals(valueLine.replace("{0}", "dev"), serverVersionRefusal("dev"))
        assertEquals(missingLine, serverVersionRefusal(missing))
        assertEquals(valueLine.replace("{0}", "dev?x?"), serverVersionRefusal("dev\nx\r"), "control characters show as ?")
        assertEquals(null, serverVersionRefusal("1.0.0"), "a good version has no refusal")
        for (line in listOf(valueLine, missingLine)) {
            assertFalse('\n' in line || '\r' in line, "one line only: $line")
        }
    }

    @Test
    fun theGuard_reachedWithNoFloor_answersUnavailable_neverUpgrade() = testApplication {
        // A server that never ran the start check: the guard itself must still refuse rather than serve.
        val s = TestKit.services(serverVersion = "dev")
        try {
            application {
                routing {
                    get("/guard") {
                        val e = runCatching { enforceMinVersion(s, call, policyPin = false) }.exceptionOrNull()
                        val answer = if (e is ApiException) "${e.status} ${e.body.error}" else "served"
                        call.respondText(answer)
                    }
                }
            }
            for (h in listOf("android/1.0.0", "web/1.4.2", "cli/99.0.0")) {
                val r = client.get("/guard") { header("X-Andvari-Client", h) }
                assertEquals("503 ${WireErrors.INTERNAL}", r.bodyAsText(), "$h with no floor: the server is broken, no update is asked for")
            }
        } finally {
            s.close()
        }
    }

    @Test
    fun aGoodVersion_stillStarts_andServesAClientAtItsFloor() = testApplication {
        val s = TestKit.services(serverVersion = "1.0.0")
        try {
            application {
                routing {
                    get("/guard") {
                        val e = runCatching { enforceMinVersion(s, call, policyPin = false) }.exceptionOrNull()
                        val answer = if (e is ApiException) "${e.status} ${e.body.error}" else "served"
                        call.respondText(answer)
                    }
                }
            }
            assertEquals("served", client.get("/guard") { header("X-Andvari-Client", "android/1.0.0") }.bodyAsText())
            assertEquals("426 ${WireErrors.UPGRADE_REQUIRED}", client.get("/guard") { header("X-Andvari-Client", "android/0.30.0") }.bodyAsText())
        } finally {
            s.close()
        }
    }
}
