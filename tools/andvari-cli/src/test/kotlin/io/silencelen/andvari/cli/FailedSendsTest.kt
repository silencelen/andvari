package io.silencelen.andvari.cli

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.request.get
import io.silencelen.andvari.cli.e2e.FailedSends
import io.silencelen.andvari.cli.e2e.TestServer
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The test rigs' record of the sends that ended without an answer. */
class FailedSendsTest {
    private fun deadPort(): Int = ServerSocket(0).use { it.localPort }

    private fun failure(block: suspend () -> Unit): Throwable {
        try {
            runBlocking { block() }
        } catch (t: Throwable) {
            return t
        }
        throw AssertionError("the send was answered, but nothing listens there")
    }

    @Test
    fun aSendToADeadPortIsKeptWithItsFailureAndNoQuery() {
        val port = deadPort()
        TestServer().use { s ->
            val dial = "http://127.0.0.1:$port"
            val t = failure { s.httpFor(dial).get("${s.origin}/api/v1/instance?x=onlymyquery77") }
            val mine = FailedSends.tail(100).lines().filter { "127.0.0.1:$port" in it }
            assertTrue(mine.isNotEmpty(), "no line for the dead port in: ${FailedSends.tail(100)}")
            val line = mine.last()
            assertTrue("GET" in line && "/api/v1/instance" in line, line)
            assertTrue(t::class.simpleName!! in line, line)
            assertFalse("onlymyquery77" in line || "?" in line, line)
        }
    }

    @Test
    fun anAnsweredRequestAddsNothing() {
        TestServer().use { s ->
            val before = FailedSends.count()
            val http = s.httpFor()
            val status = runBlocking { http.get("${s.listenAddress}/api/v1/instance").status.value }
            assertTrue(status in 100..599)
            assertEquals(before, FailedSends.count())
        }
    }

    @Test
    fun theCallerSeesTheSameFailureAsWithoutTheRecord() {
        val port = deadPort()
        val plain = HttpClient(Java)
        val expected = try {
            failure { plain.get("http://127.0.0.1:$port/api/v1/instance") }
        } finally {
            plain.close()
        }
        TestServer().use { s ->
            val dial = "http://127.0.0.1:$port"
            val seen = failure { s.httpFor(dial).get("${s.origin}/api/v1/instance") }
            assertEquals(expected::class, seen::class)
            assertEquals(expected.message, seen.message)
        }
    }

    @Test
    fun theRecordKeepsAtMostAHundredLines() {
        val before = FailedSends.count()
        repeat(150) { FailedSends.note("GET", "/bounded-case/$it", "127.0.0.1:1", java.io.IOException("x"), 1L) }
        assertEquals(100, FailedSends.tail(1000).lines().size)
        assertEquals(before + 150, FailedSends.count())
    }

    @Test
    fun aLongMessageAndALongChainAreCut() {
        val long = RuntimeException("Q".repeat(500))
        FailedSends.note("GET", "/cut-case-message", "127.0.0.1:2", long, 1L)
        val one = FailedSends.tail(100).lines().last { "/cut-case-message" in it }
        val run = Regex("Q+").findAll(one).maxOf { it.value.length }
        assertEquals(120, run, one)

        var chain: Throwable = IllegalStateException("link0")
        for (i in 1..7) chain = IllegalStateException("link$i", chain)
        FailedSends.note("GET", "/cut-case-chain", "127.0.0.1:3", chain, 1L)
        val two = FailedSends.tail(100).lines().last { "/cut-case-chain" in it }
        assertNotNull(two)
        assertEquals(5, Regex("IllegalStateException").findAll(two).count(), two)
        assertEquals(4, two.split(" <- ").size - 1, two)
    }

    @Test
    fun aQueryInsideAFailuresOwnMessageIsNotKept() {
        val named = RuntimeException("Request timeout has expired [url=http://127.0.0.1:4/api/v1/x?k=onlymyvalue88&m=2, request_timeout=60000 ms]")
        FailedSends.note("GET", "/cut-case-query", "127.0.0.1:4", named, 1L)
        val line = FailedSends.tail(100).lines().last { "/cut-case-query" in it }
        assertFalse("onlymyvalue88" in line || "m=2" in line, line)
        assertTrue("url=http://127.0.0.1:4/api/v1/x?, request_timeout=60000 ms]" in line, line)
    }
}
