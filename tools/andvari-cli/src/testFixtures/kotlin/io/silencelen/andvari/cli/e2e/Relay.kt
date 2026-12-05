package io.silencelen.andvari.cli.e2e

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * A byte relay on the loopback: it binds port 0 at construction and keeps that port ([port]) until [close], so a port
 * that a test names before anything listens on it (an origin a setup bakes into its card) can never be taken by another
 * process between a pick and a bind. Each connection is relayed, byte for byte both ways, to the loopback port [target]
 * names when the connection arrives; a port that is 0 (nothing to relay to yet) closes the connection. [bindPort] other
 * than 0 binds that port instead, for a port something else had to hold first.
 *
 * The relay also reads the HTTP/1.1 messages it passes on, without changing a byte of them, and keeps a [record] of
 * each request's method, path and answer (or how its connection ended without one). It keeps no body and no header.
 */
class Relay(@Volatile var target: Int = 0, bindPort: Int = 0) : AutoCloseable {
    private val server = ServerSocket(bindPort, 128, InetAddress.getLoopbackAddress())
    private val open: MutableSet<Socket> = Collections.synchronizedSet(HashSet())

    /** The port this relay holds. */
    val port: Int = server.localPort

    /** What this relay passed on and what came back, for failure messages. */
    val record = RelayRecord()

    init {
        thread("relay-$port-accept") {
            while (!server.isClosed) {
                val inbound = try { server.accept() } catch (e: IOException) { break }
                thread("relay-$port-conn") { relay(inbound) }
            }
        }
    }

    private fun relay(inbound: Socket) {
        open += inbound
        val outbound = try {
            val t = target
            if (t == 0) throw IOException("nothing to relay to")
            Socket().apply { connect(InetSocketAddress(InetAddress.getLoopbackAddress(), t), 10_000) }
        } catch (e: IOException) {
            unrouted(inbound, e)
            close(inbound)
            return
        }
        open += outbound
        val talk = Conversation(record)
        val back = thread("relay-$port-back") { pump(outbound, inbound, talk.answers, "the server") }
        pump(inbound, outbound, talk.requests, "the client")
        back.join()
        close(inbound)
        close(outbound)
        talk.finish()
    }

    /**
     * A connection the relay could not pass on: the request line it brings (read for at most two seconds in all,
     * however slowly its bytes come, then dropped) goes into the [record] with the reason, as a request that got no
     * answer.
     */
    private fun unrouted(inbound: Socket, e: IOException) {
        val why = if (e is SocketTimeoutException) "timed out connecting to the server" else "refused (${e.message})"
        val line = try {
            val until = System.nanoTime() + 2_000_000_000L
            val input = inbound.getInputStream()
            val buf = ByteArrayOutputStream()
            while (buf.size() < 8_192) {
                val left = (until - System.nanoTime()) / 1_000_000L
                if (left <= 0) break
                inbound.soTimeout = left.toInt()
                val b = input.read()
                if (b < 0 || b == '\n'.code) break
                buf.write(b)
            }
            buf.toString(Charsets.ISO_8859_1).trim()
        } catch (x: IOException) { "" }
        val parts = line.split(' ')
        val started = if (parts.size >= 2) record.start(parts[0], parts[1]) else record.start("-", "(no request read)")
        record.end(started, null, why)
    }

    /** Copies [from] to [to] until [from] ends, then ends [to]'s output half (an orderly close carries over). */
    private fun pump(from: Socket, to: Socket, watch: Conversation.Side, who: String) {
        try {
            val buf = ByteArray(16 * 1024)
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val n = try { input.read(buf) } catch (e: IOException) { watch.ended("reset while reading from $who (${e.message})"); throw e }
                if (n < 0) { watch.ended("$who closed the connection"); break }
                watch.feed(buf, n)
                try { output.write(buf, 0, n); output.flush() } catch (e: IOException) { watch.ended("reset while passing on what $who sent (${e.message})"); throw e }
            }
            to.shutdownOutput()
        } catch (e: IOException) {
            close(from)
            close(to)
        }
    }

    private fun close(s: Socket) {
        open -= s
        try { s.close() } catch (e: IOException) { }
    }

    override fun close() {
        try { server.close() } catch (e: IOException) { }
        synchronized(open) { open.toList() }.forEach(::close)
    }

    private companion object {
        fun thread(name: String, body: () -> Unit): Thread = Thread(body, name).apply { isDaemon = true; start() }
    }
}

/**
 * The latest requests one relay passed on ([latest], at most [keep]): method, path without its query, the status of the
 * answer or the way the connection ended without one, and the milliseconds between the request and its answer. Plus
 * how many requests each path had in the last minute ([lastMinute]). Bodies, headers and queries are never kept.
 */
class RelayRecord(private val keep: Int = 60) {
    /** One request: [status] when an answer came, otherwise [ending] says how the connection ended without one. */
    class Exchange(val seq: Long, val method: String, val path: String, val status: Int?, val ending: String?, val ms: Long) {
        override fun toString(): String = "$method $path -> ${status?.toString() ?: "no answer: $ending"} in $ms ms"
    }

    /** A request on its way: what [start] gave back, for [end]. */
    class Started internal constructor(val seq: Long, val method: String, val path: String, val at: Long)

    private val lock = Any()
    private var next = 0L
    private val done = ArrayDeque<Exchange>()
    private val waiting = LinkedHashMap<Long, Started>()
    private val window = ArrayDeque<Pair<Long, String>>()
    private var windowFull = false

    /** The number the next request will get: what [text] counts from, for the requests of one run. */
    fun mark(): Long = synchronized(lock) { next }

    internal fun start(method: String, target: String): Started = synchronized(lock) {
        val now = System.nanoTime()
        val s = Started(next++, method.take(16), pathOf(target), now)
        if (waiting.size < MAX_WAITING) waiting[s.seq] = s
        prune(now)
        if (window.size >= MAX_WINDOW) { window.removeFirst(); windowFull = true }
        window.addLast(now to s.path)
        s
    }

    internal fun end(s: Started, status: Int?, ending: String?) = synchronized(lock) {
        waiting.remove(s.seq)
        done.addLast(Exchange(s.seq, s.method, s.path, status, ending?.take(200), (System.nanoTime() - s.at) / 1_000_000))
        while (done.size > keep) done.removeFirst()
    }

    /** The latest requests that got an answer or ended without one, oldest first. */
    fun latest(): List<Exchange> = synchronized(lock) { done.sortedBy { it.seq } }

    /** How many requests each path had in the last minute. */
    fun lastMinute(): Map<String, Int> = synchronized(lock) {
        prune(System.nanoTime())
        window.groupingBy { it.second }.eachCount()
    }

    /** The record as a failure message shows it: the requests from [since] on (all kept ones when null) and the counts. */
    fun text(since: Long? = null): String = synchronized(lock) {
        val now = System.nanoTime()
        val ended = done.filter { since == null || it.seq >= since }.sortedBy { it.seq }
        val open = waiting.values.filter { since == null || it.seq >= since }
        val lost = since != null && ended.size + open.size < next - since
        buildString {
            append(if (since == null) "--- the test server's record, oldest first" else "--- the test server's record of this run, oldest first")
            append(" (the latest $keep are kept):\n")
            if (lost) append("  (earlier requests of this run are no longer kept)\n")
            if (ended.isEmpty() && open.isEmpty()) append("  (no request)\n")
            ended.forEach { append("  ").append(it).append('\n') }
            open.forEach { append("  ${it.method} ${it.path} -> no answer yet after ${(now - it.at) / 1_000_000} ms\n") }
            append("--- requests per path in the last minute")
            append(if (windowFull) " (at least):\n" else ":\n")
            prune(now)
            window.groupingBy { it.second }.eachCount().forEach { (p, n) -> append("  $p: $n\n") }
        }
    }

    private fun prune(now: Long) {
        while (window.isNotEmpty() && now - window.first().first > MINUTE_NS) window.removeFirst()
        if (window.isEmpty()) windowFull = false
    }

    private companion object {
        const val MINUTE_NS = 60_000_000_000L
        const val MAX_WINDOW = 10_000
        const val MAX_WAITING = 1_000

        /** The path of a request target: the query and anything after it dropped, a scheme and host too. */
        fun pathOf(target: String): String {
            val noScheme = if (target.startsWith("http://") || target.startsWith("https://")) "/" + target.substringAfter("://").substringAfter('/', "") else target
            return noScheme.substringBefore('?').substringBefore('#').take(200)
        }
    }
}

/**
 * One relayed connection read as HTTP/1.1: [requests] sees what the client sent, [answers] what the server sent back.
 * Each request's head starts an entry of the [record]; the answer's status line ends it, in order. Only the start line
 * and the two headers that say where a body ends are read; nothing of a head or a body is kept. A stream it cannot read
 * (an upgrade, a malformed head) stops the reading of that connection, never the relaying.
 */
internal class Conversation(private val record: RelayRecord) {
    private val pending = ConcurrentLinkedQueue<RelayRecord.Started>()
    @Volatile private var lost: String? = null
    @Volatile private var ending: String? = null

    val requests = Side(true)
    val answers = Side(false)

    /** Every request still without an answer once the connection is over, with the first way it ended. */
    fun finish() {
        val why = lost ?: ending ?: "the connection ended"
        while (true) record.end(pending.poll() ?: break, null, why)
    }

    inner class Side(private val isRequest: Boolean) {
        private val head = ByteArrayOutputStream()
        private var last = 0
        private var mode = HEAD
        private var left = 0L

        fun ended(why: String) { synchronized(this@Conversation) { if (ending == null) ending = why } }

        fun feed(buf: ByteArray, n: Int) {
            if (lost != null) return
            try { read(buf, n) } catch (e: RuntimeException) { lost = "the relay could not read this connection (${e.javaClass.simpleName})" }
        }

        private fun read(buf: ByteArray, n: Int) {
            var i = 0
            while (i < n && lost == null) {
                when (mode) {
                    LENGTH, CHUNK_DATA -> {
                        val k = minOf(left, (n - i).toLong()).toInt()
                        i += k
                        left -= k
                        if (left == 0L) mode = if (mode == LENGTH) HEAD else CHUNK_SIZE
                    }
                    UNTIL_CLOSE -> i = n
                    else -> {
                        val b = buf[i++].toInt() and 0xff
                        head.write(b)
                        last = (last shl 8) or b
                        check(head.size() <= 65_536) { "head too long" }
                        if (mode == HEAD) {
                            if (head.size() == 2 && (last and 0xffff) == CRLF) { head.reset(); last = 0; continue }
                            if (last == CRLFCRLF) { val h = head.toString(Charsets.ISO_8859_1); head.reset(); last = 0; onHead(h) }
                        } else if ((last and 0xffff) == CRLF) {
                            val line = head.toString(Charsets.ISO_8859_1).trim()
                            head.reset()
                            last = 0
                            if (mode == CHUNK_SIZE) {
                                val size = line.substringBefore(';').trim().toLong(16)
                                if (size == 0L) mode = TRAILER else { left = size + 2; mode = CHUNK_DATA }
                            } else if (line.isEmpty()) {
                                mode = HEAD
                            }
                        }
                    }
                }
            }
        }

        private fun onHead(h: String) {
            val lines = h.split("\r\n")
            val first = lines[0].split(' ')
            check(first.size >= 2) { "no start line" }
            var length = 0L
            var chunked = false
            var hasLength = false
            for (l in lines.drop(1)) {
                val name = l.substringBefore(':').trim().lowercase()
                if (name == "content-length") { length = l.substringAfter(':').trim().toLong(); hasLength = true }
                if (name == "transfer-encoding" && l.substringAfter(':').lowercase().contains("chunked")) chunked = true
            }
            if (isRequest) {
                pending.add(record.start(first[0], first[1]))
                mode = when { chunked -> CHUNK_SIZE; length > 0 -> LENGTH; else -> HEAD }
                left = length
                return
            }
            val status = first[1].toInt()
            if (status in 100..199 && status != 101) return
            val s = pending.poll()
            if (s != null) record.end(s, status, null)
            if (status == 101) { lost = "upgraded to another protocol"; return }
            mode = when {
                s?.method == "HEAD" || status == 204 || status == 304 -> HEAD
                chunked -> CHUNK_SIZE
                hasLength -> if (length > 0) LENGTH else HEAD
                else -> UNTIL_CLOSE
            }
            left = length
        }
    }

    private companion object {
        const val HEAD = 0
        const val LENGTH = 1
        const val CHUNK_SIZE = 2
        const val CHUNK_DATA = 3
        const val TRAILER = 4
        const val UNTIL_CLOSE = 5
        const val CRLF = 0x0D0A
        const val CRLFCRLF = 0x0D0A0D0A
    }
}
