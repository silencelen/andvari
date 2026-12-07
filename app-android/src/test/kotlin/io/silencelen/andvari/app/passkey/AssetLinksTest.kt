package io.silencelen.andvari.app.passkey

import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A site's word for an app: its Digital Asset Links file. No network: every reply comes from a fake transport, and the
 * clock is the test's own.
 */
class AssetLinksTest {

    private val pkg = "com.example.app"
    private val cert = (1..32).joinToString(":") { "%02X".format(it * 7) }
    private val otherCert = (1..32).joinToString(":") { "%02X".format(it * 5) }
    private val url = "https://example.com/.well-known/assetlinks.json"

    private fun statement(
        relation: String = "delegate_permission/common.get_login_creds",
        namespace: String = "android_app",
        packageName: String = pkg,
        fingerprint: String = cert,
    ) = """{"relation":["$relation"],"target":{"namespace":"$namespace","package_name":"$packageName","sha256_cert_fingerprints":["$fingerprint"]}}"""

    private val good = "[${statement(relation = "delegate_permission/common.handle_all_urls")},${statement()}]"

    /** Answers each GET from [replies] in turn (the last one repeats), given the URL asked for, and counts the calls. */
    private class FakeTransport(vararg replies: (String) -> AssetLinksReply) : AssetLinksTransport {
        private val queue = replies.toList()
        val urls = mutableListOf<String>()
        val limits = mutableListOf<Pair<Int, Int>>()
        override fun get(url: String, maxBytes: Int, timeoutMs: Int): AssetLinksReply {
            urls += url
            limits += maxBytes to timeoutMs
            return queue[minOf(urls.size, queue.size) - 1](url)
        }
    }

    /** A 200 with [body], from [finalUrl] or else from the URL asked for. */
    private fun ok(body: String, finalUrl: String? = null): (String) -> AssetLinksReply =
        { asked -> AssetLinksReply(200, finalUrl ?: asked, body.toByteArray()) }

    private var now = 1_000_000L
    private fun links(transport: AssetLinksTransport) = AssetLinks(transport) { now }

    @Test
    fun aMatchingStatementVouchesForTheApp() {
        val transport = FakeTransport(ok(good))
        assertTrue(links(transport).vouches("example.com", pkg, cert))
        assertEquals(listOf(url), transport.urls)
        assertEquals(listOf(256 * 1024 to 5_000), transport.limits)
    }

    @Test
    fun theFingerprintIsComparedWithoutRegardToCase() {
        assertTrue(links(FakeTransport(ok("[${statement(fingerprint = cert.lowercase())}]"))).vouches("example.com", pkg, cert))
        assertTrue(links(FakeTransport(ok(good))).vouches("example.com", pkg, cert.lowercase()))
    }

    @Test
    fun aWrongCertificateIsRefused() {
        assertFalse(links(FakeTransport(ok(good))).vouches("example.com", pkg, otherCert))
    }

    @Test
    fun aWrongPackageIsRefused() {
        assertFalse(links(FakeTransport(ok(good))).vouches("example.com", "com.example.other", cert))
        assertFalse(links(FakeTransport(ok("[${statement(packageName = "com.example.other")}]"))).vouches("example.com", pkg, cert))
    }

    @Test
    fun aWrongRelationOrTargetIsRefused() {
        for (body in listOf(
            "[${statement(relation = "delegate_permission/common.handle_all_urls")}]",
            "[${statement(namespace = "web")}]",
            "[]",
        )) {
            assertFalse(links(FakeTransport(ok(body))).vouches("example.com", pkg, cert), body)
        }
    }

    @Test
    fun aReplyFromAnythingButHttpsAtTheSiteIsRefused() {
        for (finalUrl in listOf(
            "http://example.com/.well-known/assetlinks.json",
            "https://evil.example.net/.well-known/assetlinks.json",
            "https://example.com/other.json",
            "https://example.com:8443/.well-known/assetlinks.json",
        )) {
            assertFalse(links(FakeTransport(ok(good, finalUrl))).vouches("example.com", pkg, cert), finalUrl)
        }
    }

    @Test
    fun aRedirectIsRefusedAndNotFollowed() {
        for (status in listOf(301, 302, 307, 308)) {
            val transport = FakeTransport({ AssetLinksReply(status, url, ByteArray(0)) }, ok(good))
            assertFalse(links(transport).vouches("example.com", pkg, cert), "status $status")
            assertEquals(1, transport.urls.size)
        }
    }

    @Test
    fun anythingButOkIsRefused() {
        for (status in listOf(204, 404, 500)) {
            assertFalse(links(FakeTransport({ AssetLinksReply(status, url, good.toByteArray()) })).vouches("example.com", pkg, cert))
        }
    }

    @Test
    fun aFileOverTheSizeLimitIsRefused() {
        val padded = good + " ".repeat(256 * 1024 + 1 - good.length)
        assertFalse(links(FakeTransport(ok(padded))).vouches("example.com", pkg, cert))
        val atLimit = good + " ".repeat(256 * 1024 - good.length)
        assertTrue(links(FakeTransport(ok(atLimit))).vouches("example.com", pkg, cert))
    }

    @Test
    fun aFileThatIsNotStrictJsonIsRefused() {
        for (body in listOf(
            "[${statement()},]",
            good.replace("\"", "'"),
            "$good trailing",
            "{\"statements\":$good}",
            "",
            "[${statement().replace("\"relation\"", "relation")}]",
        )) {
            assertFalse(links(FakeTransport(ok(body))).vouches("example.com", pkg, cert), body)
        }
        val badUtf8 = byteArrayOf('['.code.toByte(), 0xC3.toByte(), ']'.code.toByte())
        assertFalse(links(FakeTransport({ AssetLinksReply(200, url, badUtf8) })).vouches("example.com", pkg, cert))
    }

    @Test
    fun aTimeoutOrAnIoErrorIsRefused() {
        assertFalse(links(FakeTransport({ throw SocketTimeoutException("slow") })).vouches("example.com", pkg, cert))
        assertFalse(links(FakeTransport({ throw IOException("gone") })).vouches("example.com", pkg, cert))
        assertFalse(links(FakeTransport({ throw IllegalStateException("odd") })).vouches("example.com", pkg, cert))
    }

    @Test
    fun anRpIdThatIsNotAPlainHostIsNeverFetched() {
        val transport = FakeTransport(ok(good))
        for (rpId in listOf("", "example.com/x", "example.com:443", "user@example.com", "Example.com", "example.com.", "exa mple.com", "[::1]", "example.com#x")) {
            assertFalse(links(transport).vouches(rpId, pkg, cert), rpId)
        }
        assertTrue(transport.urls.isEmpty())
    }

    @Test
    fun aSitesFileIsKeptForTenMinutes() {
        val transport = FakeTransport(ok(good))
        val links = links(transport)
        assertTrue(links.vouches("example.com", pkg, cert))
        now += 10 * 60 * 1000L
        assertFalse(links.vouches("example.com", pkg, otherCert))
        assertEquals(1, transport.urls.size, "a second question within ten minutes reads the kept file")
        now += 1
        assertTrue(links.vouches("example.com", pkg, cert))
        assertEquals(2, transport.urls.size, "after ten minutes the file is fetched again")
    }

    @Test
    fun aFailureIsNotKept() {
        val transport = FakeTransport({ throw SocketTimeoutException("slow") }, ok(good))
        val links = links(transport)
        assertFalse(links.vouches("example.com", pkg, cert))
        assertTrue(links.vouches("example.com", pkg, cert))
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun aFileThatIsNotStrictJsonIsNotKeptEither() {
        val transport = FakeTransport(ok("[${statement()},]"), ok(good))
        val links = links(transport)
        assertFalse(links.vouches("example.com", pkg, cert))
        assertTrue(links.vouches("example.com", pkg, cert))
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun theKeptFilesAreBoundedInNumber() {
        val transport = FakeTransport(ok(good))
        val links = links(transport)
        val sites = (1..AssetLinks.MAX_KEPT_SITES + 1).map { "site$it.example.com" }
        for (site in sites) links.vouches(site, pkg, cert)
        assertTrue(links.keptSites() <= AssetLinks.MAX_KEPT_SITES)
    }
}
