package io.silencelen.andvari.cli.e2e

import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Every send of the test rigs' clients that ended without an answer, for the whole test process. A request that was
 * answered leaves its line in the server's trail; one that failed before an answer left nothing, and the shared code
 * hands such a failure on as "no answer". Each line keeps the time, the thread, the address dialed, the method, the
 * path, how long the send took and the failure with its causes. It keeps no body, no header and no query.
 */
object FailedSends {
    private const val KEPT = 100
    private const val MESSAGE_CHARS = 120
    private const val CHAIN_LINKS = 5

    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private var total = 0
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    /** A query inside a failure's own message (a timeout names the whole address it asked): cut to its question mark. */
    private val query = Regex("\\?[^\\s,\\]\\)]*")

    fun note(method: String, path: String, dial: String, t: Throwable, tookMs: Long) {
        val parts = ArrayList<String>()
        var c: Throwable? = t
        while (c != null && parts.size < CHAIN_LINKS) {
            parts += c::class.simpleName + (c.message?.let { ": " + it.replace(query, "?").take(MESSAGE_CHARS) } ?: "")
            c = c.cause.takeIf { it !== c }
        }
        val line = "${LocalTime.now().format(clock)} ${Thread.currentThread().name} $dial $method $path ${tookMs}ms ${parts.joinToString(" <- ")}"
        synchronized(lock) {
            lines.addLast(line)
            while (lines.size > KEPT) lines.removeFirst()
            total++
        }
    }

    fun tail(n: Int = 40): String {
        val last = synchronized(lock) { lines.toList().takeLast(n.coerceAtLeast(0)) }
        return if (last.isEmpty()) "no failed send recorded" else last.joinToString("\n")
    }

    fun count(): Int = synchronized(lock) { total }

    /** A client plugin that notes every send that throws and throws the same failure on, changing nothing else. */
    val plugin: ClientPlugin<Unit> = createClientPlugin("failed-sends") {
        on(Send) { req ->
            val started = System.nanoTime()
            try {
                proceed(req)
            } catch (t: Throwable) {
                val url = req.url.build()
                note(req.method.value, url.encodedPath, "${url.host}:${url.port}", t, (System.nanoTime() - started) / 1_000_000)
                throw t
            }
        }
    }
}
