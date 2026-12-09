package io.silencelen.andvari.server

import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.websocket.Frame
import io.ktor.websocket.readReason
import io.silencelen.andvari.core.crypto.Base32
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A frame over the cap closes the events socket with 1009 even when the server's writes reach the wire late.
 * The test holds every flush of the server's socket output for a while, as a slow network does. The close the
 * socket queues must still reach the client once the hold ends; a socket torn down while its close waits
 * delivers no close at all.
 */
class EventsSocketCloseFlushTest {
    @Test
    fun aFrameOverTheCap_closes1009_whenTheWireIsSlow() = testApplication {
        val s = TestKit.services(TestKit.config(totpRequired = true))
        application {
            andvariModule(s)
            sendPipeline.intercept(ApplicationSendPipeline.After) { body ->
                if (body is OutgoingContent.ProtocolUpgrade) proceedWith(SlowWire(body, HOLD_MS))
            }
        }
        val ok = TestKit.seedAccount(s, "ok@example.com")
        // Enrolled in two-step with a freshly made secret, as the server makes one.
        val enrolled = Base32.encode(TestKit.crypto.randomBytes(20))
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", enrolled, ok.userId) }
        val tok = TestKit.session(s, ok)
        val ws = createClient { install(WebSockets) }
        repeat(ROUNDS) { round ->
            val t = Regex("\"ticket\":\"([^\"]+)\"")
                .find(client.call(HttpMethod.Post, "/api/v1/events/ticket", token = tok).bodyAsText())!!.groupValues[1]
            var code: Short? = null
            runCatching {
                ws.webSocket("/api/v1/events?ticket=$t") {
                    outgoing.send(Frame.Text("x".repeat(WS_MAX_FRAME_BYTES.toInt() + 1)))
                    val f = runCatching { incoming.receive() }.getOrNull()
                    code = (f as? Frame.Close)?.readReason()?.code ?: runCatching { closeReason.await()?.code }.getOrNull()
                }
            }
            assertEquals(1009.toShort(), code, "round $round: the close for a frame over the cap")
        }
    }

    /** The upgrade as the server built it, with its output behind [HeldFlush]. */
    private class SlowWire(private val inner: OutgoingContent.ProtocolUpgrade, private val holdMs: Long) : OutgoingContent.ProtocolUpgrade() {
        override val headers: Headers get() = inner.headers

        override suspend fun upgrade(
            input: ByteReadChannel,
            output: ByteWriteChannel,
            engineContext: CoroutineContext,
            userContext: CoroutineContext,
        ): Job = inner.upgrade(input, HeldFlush(output, holdMs), engineContext, userContext)
    }

    /**
     * Bytes written here reach the reader only when flushed, and no flush completes before [holdMs] after the first
     * one began. A writer cancelled during the hold loses what it had not flushed, and the reader sees the channel end.
     */
    @OptIn(InternalAPI::class)
    private class HeldFlush(private val wire: ByteWriteChannel, private val holdMs: Long) : ByteWriteChannel by wire {
        private val firstFlushAt = AtomicLong(0)

        private suspend fun hold() {
            val now = System.nanoTime()
            val start = if (firstFlushAt.compareAndSet(0, now)) now else firstFlushAt.get()
            val left = holdMs - (now - start) / 1_000_000
            try {
                if (left > 0) withContext(Dispatchers.Default) { delay(left) }
            } catch (e: CancellationException) {
                wire.cancel(e)
                throw e
            }
        }

        override suspend fun flush() {
            hold()
            wire.flush()
        }

        override suspend fun flushAndClose() {
            hold()
            wire.flushAndClose()
        }
    }

    private companion object {
        const val HOLD_MS = 500L
        const val ROUNDS = 3
    }
}
