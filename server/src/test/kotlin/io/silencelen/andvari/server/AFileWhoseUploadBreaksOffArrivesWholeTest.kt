package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A file's upload can break off: the app is closed, the device locks, or the network drops. The app then sends the file
 * again under the same id, and it takes `attachment_id_taken` as "an earlier try brought the file". So the part that came
 * first must not count as the file: the next try brings all of it. Without a declared length the server could not tell a
 * part from the whole, so such an upload is refused, and nothing of it is kept.
 *
 * Over the server as the program runs it (Netty with [andvariModule]) and a plain socket, because the connection itself
 * has to break. A check that only shows the bed is as it should be starts its message with "bed:" or "presence:".
 */
class AFileWhoseUploadBreaksOffArrivesWholeTest {
    private companion object {
        const val HEADER = 24
        const val LIMIT_MS = 20_000L

        /** A file that goes up in one piece, so that nothing of the request is still on its way when the answer comes. */
        const val SMALL = 5_000

        /** Long enough for the server to give an upload's place back, once it counts no byte of it any more. */
        const val PLACE_BACK_MS = 1_000L
    }

    /** One account, one file of [bytes] after its header for a login of its own vault, and the running server. */
    private class Bed(val s: Services, val http: HttpClient, val port: Int, val me: Me, bytes: Int) {
        val item = uuid()
        val file = uuid()
        val whole = ByteArray(HEADER + bytes) { (it % 251).toByte() }

        /** How many bytes after the header the server holds as this file; null when it holds no such file. */
        fun held(): Long? = s.db.read { c -> s.attachments.rowById(c, file)?.size }

        private fun head(vararg more: String): ByteArray = (
            listOf(
                "POST /api/v1/attachments/$file?vaultId=${me.personalVaultId}&itemId=$item HTTP/1.1",
                "Host: 127.0.0.1:$port",
                "X-Andvari-Client: linux/1.0.0",
                "Authorization: Bearer ${me.token}",
                "Content-Type: application/octet-stream",
            ) + more
            ).joinToString("\r\n", postfix = "\r\n\r\n").encodeToByteArray()

        private fun send(vararg parts: ByteArray): Socket {
            val socket = Socket(InetAddress.getByName("127.0.0.1"), port)
            socket.soTimeout = LIMIT_MS.toInt()
            socket.getOutputStream().apply {
                for (part in parts) write(part)
                flush()
            }
            return socket
        }

        /** The upload's request as an app sends it, with the first [bytes] of the file, on a connection of its own. */
        fun startUpload(bytes: Int): Socket = send(head("Content-Length: ${whole.size}"), whole.copyOf(bytes))

        /** The whole file in a request that is complete but declares no length, and what the server answers. */
        fun uploadWithNoLength(): String =
            send(
                head("Transfer-Encoding: chunked", "Connection: close"),
                "${whole.size.toString(16)}\r\n".encodeToByteArray(), whole, "\r\n0\r\n\r\n".encodeToByteArray(),
            ).use { it.getInputStream().readBytes().decodeToString() }

        /** Waits until the server has read the first [bytes] of an upload that is still running. */
        suspend fun awaitRead(bytes: Int) = withTimeout(LIMIT_MS) {
            while (s.attachments.inFlightBytesOf(me.userId) < bytes - HEADER) delay(10)
        }

        /**
         * The file sent again, whole, as an app does, once the server counts no byte of a running upload any more. It takes
         * one upload of an account at a time here, and it gives the place back a moment after the count falls. So a 429, or
         * a connection that it closes while the file is still on its way, says that the broken one is still ending. The app
         * then tries exactly once more, and what that try brings is the answer.
         */
        suspend fun sendAgain(): HttpResponse = withTimeout(LIMIT_MS) {
            while (s.attachments.inFlightBytesOf(me.userId) > 0) delay(10)
            val first = tryOnce()
            if (first != null && first.status.value != 429) return@withTimeout first
            delay(PLACE_BACK_MS)
            assertNotNull(tryOnce(), "the server answers the file that is sent again")
        }

        /** One try of the whole file; null when the connection ended with no answer. */
        private suspend fun tryOnce(): HttpResponse? = try {
            http.upload(me.token, file, me.personalVaultId, item, whole)
        } catch (e: IOException) {
            null
        }

        suspend fun assertTheNextTryBringsTheWholeFile() {
            val answer = sendAgain()
            val told = "it answered ${answer.status.value} ${answer.bodyAsText()} and holds ${held()} of ${whole.size - HEADER} bytes"
            assertEquals(200, answer.status.value, "the server takes the file when it is sent again: $told")
            val back = http.call(HttpMethod.Get, "/api/v1/attachments/$file", token = me.token)
            assertEquals(200, back.status.value, "and gives it back")
            assertContentEquals(whole, back.bodyAsBytes(), "byte for byte")
        }
    }

    private fun bed(bytes: Int = 300_000, block: suspend Bed.() -> Unit) = runBlocking {
        val s = TestKit.services(TestKit.config(uploadMaxConcurrentPerUser = 1))
        val server = embeddedServer(
            Netty,
            configure = {
                connector {
                    host = "127.0.0.1"
                    port = 0
                }
            },
        ) {
            andvariModule(s)
        }.start(wait = false)
        try {
            val at = server.engine.resolvedConnectors().first().port
            val http = HttpClient(Java) {
                install(createClientPlugin("to-this-server") {
                    onRequest { request, _ ->
                        request.url.protocol = URLProtocol.HTTP
                        request.url.host = "127.0.0.1"
                        request.url.port = at
                    }
                })
            }
            http.use {
                Flow.finishSetup(http, s)
                Bed(s, http, at, Flow.member(http, s, "me@example.com"), bytes).block()
            }
        } finally {
            server.stop()
        }
    }

    /** RED: the half that came is kept as the file, and the next try is refused. */
    @Test
    fun theConnectionIsClosedHalfway_theNextTryBringsTheWholeFile() = bed {
        val half = HEADER + 150_000
        startUpload(half).use { awaitRead(half) }
        assertTheNextTryBringsTheWholeFile()
    }

    /** RED: the same where the connection is reset, as when the network under it is gone. */
    @Test
    fun theConnectionIsResetHalfway_theNextTryBringsTheWholeFile() = bed {
        val half = HEADER + 150_000
        startUpload(half).use {
            awaitRead(half)
            it.setSoLinger(true, 0)
        }
        assertTheNextTryBringsTheWholeFile()
    }

    /** RED: all but the last byte came. */
    @Test
    fun onlyTheLastByteIsMissing_theNextTryBringsTheWholeFile() = bed {
        startUpload(whole.size - 1).use { awaitRead(whole.size - 1) }
        assertTheNextTryBringsTheWholeFile()
    }

    /** RED: it is taken, so a part sent this way would pass for the file. */
    @Test
    fun noLengthIsDeclared_nothingIsKept_theNextTryBringsTheWholeFile() = bed(SMALL) {
        val answer = uploadWithNoLength()
        val told = "it answered ${answer.lineSequence().first()} and holds ${held()} bytes"
        assertTrue(answer.startsWith("HTTP/1.1 400") && "attachment_truncated" in answer, "an upload with no declared length is refused: $told")
        assertEquals(null, held(), "and nothing of it is kept")
        assertTheNextTryBringsTheWholeFile()
    }

    /** GREEN before and after: the same request with every byte is taken, and so is the file sent once more. */
    @Test
    fun nothingBreaks_theFileIsTakenAtOnce() = bed {
        startUpload(whole.size).use { socket ->
            val status = socket.getInputStream().bufferedReader().readLine()
            assertTrue(status.startsWith("HTTP/1.1 200"), "presence: the server takes the request of this test: $status")
        }
        assertEquals((whole.size - HEADER).toLong(), held(), "presence: it holds every byte")
        assertTheNextTryBringsTheWholeFile()
    }
}
