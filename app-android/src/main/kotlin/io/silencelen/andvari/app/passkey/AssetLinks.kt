package io.silencelen.andvari.app.passkey

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit

/** One reply to a GET: its status, the URL it came from, and at most the asked number of bytes plus one of its body. */
class AssetLinksReply(val status: Int, val finalUrl: String, val body: ByteArray)

/** The network under [AssetLinks]: a GET that follows no redirect and throws on a timeout or an I/O error. */
fun interface AssetLinksTransport {
    fun get(url: String, maxBytes: Int, timeoutMs: Int): AssetLinksReply
}

/**
 * A site's word for an app, read from its Digital Asset Links file at `https://<rpId>/.well-known/assetlinks.json`.
 * The site vouches when one statement has the relation `delegate_permission/common.get_login_creds` and an
 * `android_app` target with the app's package name and its certificate's SHA-256 fingerprint (hex pairs and colons,
 * compared without regard to case).
 *
 * Fails closed: an rpId that is not a plain lower-case host, any status but 200, a redirect (never followed), a reply
 * from any other URL, a body over [MAX_BYTES], text that is not UTF-8 or not strict JSON, a timeout or any error
 * refuses. A file that was read and parsed is kept per process for [KEEP_MS] by rpId (at most [MAX_KEPT_SITES] sites);
 * a failure is never kept, so the next request asks again.
 */
class AssetLinks(
    private val transport: AssetLinksTransport,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : SiteVouching {

    private class Kept(val atMs: Long, val statements: List<Statement>)

    private class Statement(val packageName: String, val fingerprints: Set<String>)

    private val kept = LinkedHashMap<String, Kept>()

    override fun vouches(rpId: String, packageName: String, certFingerprint: String): Boolean {
        if (!PLAIN_HOST.matches(rpId) || rpId.endsWith('.') || rpId.startsWith('.') || ".." in rpId) return false
        val statements = statementsFor(rpId) ?: return false
        val wanted = certFingerprint.uppercase()
        return statements.any { it.packageName == packageName && wanted in it.fingerprints }
    }

    /** The number of sites whose file is kept now (for tests of the bound). */
    internal fun keptSites(): Int = synchronized(kept) { kept.size }

    private fun statementsFor(rpId: String): List<Statement>? {
        val now = nowMs()
        synchronized(kept) {
            val hit = kept[rpId]
            if (hit != null && now - hit.atMs <= KEEP_MS) return hit.statements
            kept.remove(rpId)
        }
        val fetched = fetch(rpId) ?: return null
        synchronized(kept) {
            kept[rpId] = Kept(now, fetched)
            while (kept.size > MAX_KEPT_SITES) kept.remove(kept.keys.first())
        }
        return fetched
    }

    private fun fetch(rpId: String): List<Statement>? = try {
        val url = "https://$rpId/.well-known/assetlinks.json"
        val reply = transport.get(url, MAX_BYTES, TIMEOUT_MS)
        if (reply.status != 200 || reply.finalUrl != url || reply.body.size > MAX_BYTES) {
            null
        } else {
            parse(strictUtf8(reply.body))
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        const val MAX_BYTES = 256 * 1024
        const val TIMEOUT_MS = 5_000
        const val KEEP_MS = 10 * 60 * 1000L
        const val MAX_KEPT_SITES = 64
        private const val RELATION = "delegate_permission/common.get_login_creds"
        private val PLAIN_HOST = Regex("^[a-z0-9.-]+$")
        private val FINGERPRINT = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){31}$")

        /** kotlinx's default reader is strict: quoted names and strings only, no trailing comma, nothing after the value. */
        private val json = Json { isLenient = false }

        /** The process's one instance, over the app's OkHttp. */
        val process: AssetLinks by lazy { AssetLinks(OkHttpAssetLinksTransport()) }

        private fun strictUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()

        /** The file's statements for apps; throws when the text is not strict JSON or not a list. */
        private fun parse(text: String): List<Statement> {
            val root = json.parseToJsonElement(text) as? JsonArray ?: throw IllegalArgumentException("not a list")
            val out = ArrayList<Statement>()
            for (element in root) {
                val statement = element as? JsonObject ?: continue
                val relations = statement["relation"] as? JsonArray ?: continue
                if (relations.none { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content == RELATION }) continue
                val target = statement["target"] as? JsonObject ?: continue
                if ((target["namespace"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "android_app") continue
                val pkg = (target["package_name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                val prints = (target["sha256_cert_fingerprints"] as? JsonArray ?: continue)
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.uppercase() }
                    .filter { FINGERPRINT.matches(it) }
                    .toSet()
                if (prints.isNotEmpty()) out += Statement(pkg, prints)
            }
            return out
        }
    }
}

/**
 * [AssetLinksTransport] over OkHttp, the client the app already ships: no redirect followed, every phase and the whole
 * call bounded by the timeout, and no more than the limit plus one byte read. The app's network security config allows
 * this: it bans cleartext everywhere but loopback and trusts the system's certificates for https.
 */
class OkHttpAssetLinksTransport : AssetLinksTransport {
    override fun get(url: String, maxBytes: Int, timeoutMs: Int): AssetLinksReply {
        val t = timeoutMs.toLong()
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(t, TimeUnit.MILLISECONDS)
            .readTimeout(t, TimeUnit.MILLISECONDS)
            .writeTimeout(t, TimeUnit.MILLISECONDS)
            .callTimeout(t, TimeUnit.MILLISECONDS)
            .build()
        client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            val input = response.body?.byteStream()
            val out = java.io.ByteArrayOutputStream()
            if (input != null) {
                val buf = ByteArray(8192)
                while (out.size() <= maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes + 1 - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return AssetLinksReply(response.code, response.request.url.toString(), out.toByteArray())
        }
    }
}
