package io.silencelen.andvari.app

import io.silencelen.andvari.app.trust.BuildConstants
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The app carries no server address but the public instance's own. The rule names what may stand, not what
 * may not: every origin that a source, resource or build file of the app writes is one of the public
 * instance's origins from spec/public-instance.json, a loopback address, or a documentation name (the
 * reserved example names and test ranges); no file holds an address of a private range, and no file names
 * the retired first server. Where the app needs a server before the person chose one, it is the public
 * instance's origin. The one private address that may stand is the emulator's alias, and only in the debug
 * build's network configuration. These rules read origins and addresses as written: a name without a scheme,
 * or one joined from pieces at run time, is not seen by them.
 */
class OldAddressesGoneTest {
    private fun moduleFile(relative: String): File =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.exists() }
            ?: error("could not locate $relative from ${File(".").absolutePath}")

    /** The app's own sources, resources and build file, each with its text. */
    private fun appFiles(): List<Pair<File, String>> {
        val roots = listOf("src/main", "src/debug", "src/release").map { moduleFile(it) }
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() } + moduleFile("build.gradle.kts")
        assertTrue(files.size > 50, "the app's own files were found (${files.size})")
        return files.map { it to String(it.readBytes(), Charsets.ISO_8859_1) }
    }

    /** The host of every origin a text writes, without a user part or a port, in lower case. */
    private fun hostsIn(text: String): List<String> =
        ORIGIN.findAll(XML_NAMESPACE.replace(text, "")).map { m ->
            m.groupValues[1].substringAfterLast('@').substringBefore(':').trimEnd('.', ',').lowercase()
        }.toList()

    private fun isDocumentationHost(host: String): Boolean =
        host == "example" || host.endsWith(".example") ||
            listOf("example.com", "example.org", "example.net").any { host == it || host.endsWith(".$it") } ||
            TEST_RANGE.matches(host)

    /** The hosts of the public instance's origins, as the spec writes them. */
    private fun publicHosts(): Set<String> = hostsIn(moduleFile("../spec/public-instance.json").readText()).toSet()

    /** A Kotlin template that is the whole host ("\$host") names no address of its own; one with more text after it does. */
    private fun mayStand(host: String, publicHosts: Set<String>): Boolean =
        host in publicHosts || host in LOOPBACK || host in PLACEHOLDERS || TEMPLATE.matches(host) || isDocumentationHost(host)

    private fun debugConfig(): File = moduleFile("src/debug/res/xml/network_security_config.xml")

    /** The debug build's cleartext hosts, as its network configuration names them. */
    private fun debugHosts(): Set<String> =
        Regex("""<domain[^>]*>\s*([^<\s]+)\s*</domain>""").findAll(debugConfig().readText()).map { it.groupValues[1] }.toSet()

    /** The private addresses a file holds; in the debug build's network configuration, its own cleartext hosts are kept. */
    private fun privateHits(f: File, text: String, debugHosts: Set<String>): List<String> {
        val isDebugConfig = f.canonicalFile == debugConfig().canonicalFile
        return PRIVATE_RANGE.findAll(text).map { it.value }.filterNot { isDebugConfig && it in debugHosts }.map { "${f.path}: $it" }.toList()
    }

    @Test
    fun everyOriginInTheAppsFilesIsThePublicInstanceOrADocumentationName() {
        val publicHosts = publicHosts()
        assertTrue(BuildConstants.PUBLIC_ORIGIN.removePrefix("https://") in publicHosts, "the spec's origins were read ($publicHosts)")
        var seen = 0
        val refused = appFiles().flatMap { (f, text) ->
            hostsIn(text).onEach { seen++ }.filterNot { mayStand(it, publicHosts) }.map { "${f.path}: $it" }
        }
        assertTrue(seen > 10, "the app's origins were found ($seen)")
        assertEquals(emptyList(), refused, "origins that are neither the public instance's nor a documentation name")
    }

    @Test
    fun noFileOfTheAppHoldsAnAddressOfAPrivateRange() {
        // The debug build's cleartext hosts are the one exception, in that one file: NetworkSecurityConfigTest pins
        // them to the loopback and the emulator's alias for the computer it runs on, one fixed address of a private range.
        val debugHosts = debugHosts()
        assertTrue(debugHosts.count { PRIVATE_RANGE.matches(it) } == 1, "one emulator alias in the debug build ($debugHosts)")
        val hits = appFiles().flatMap { (f, text) -> privateHits(f, text, debugHosts) }
        assertEquals(emptyList(), hits)
    }

    @Test
    fun noFileOfTheAppNamesTheRetiredServer() {
        val hits = appFiles().filter { (_, text) -> text.contains(RETIRED_HOST, ignoreCase = true) }.map { it.first.path }
        assertEquals(emptyList(), hits)
    }

    @Test
    fun theRulesReadOriginsAndRefuseAnyOtherHost() {
        assertEquals(
            listOf("vault.andvaripass.com", "evil.example", "", "192.0.2.10", "andvari.home.arpa"),
            hostsIn("""a "https://vault.andvaripass.com/x" `https://real.host@evil.example` https://<host> http://192.0.2.10:8080/ HTTPS://Andvari.Home.Arpa."""),
        )
        val publicHosts = publicHosts()
        assertTrue(mayStand("old.example.com", publicHosts) && mayStand("192.0.2.7", publicHosts) && mayStand("vault.andvaripass.com", publicHosts))
        assertFalse(mayStand(hostsIn("https://$RETIRED_HOST/").single(), publicHosts), "the retired server is refused")
        assertFalse(mayStand("andvari.home.arpa", publicHosts), "a name of a home network is refused")
        assertFalse(mayStand("example.co", publicHosts) || mayStand("andvaripass.com.evil.example.co", publicHosts))
        assertTrue(mayStand("\$it", publicHosts) && mayStand("\${host}", publicHosts), "a template that is the whole host")
        assertFalse(mayStand("\$name.home.arpa", publicHosts) || mayStand("\${host}.home.arpa", publicHosts), "a template with a name after it is refused")
        // The emulator's alias is kept only in the debug build's network configuration: anywhere else, also written as a range, it is refused.
        val debugHosts = debugHosts()
        val alias = debugHosts.single { PRIVATE_RANGE.matches(it) }
        assertEquals(emptyList(), privateHits(debugConfig(), "<domain>$alias</domain>", debugHosts))
        for (elsewhere in listOf(moduleFile("src/main/res/xml/network_security_config.xml"), moduleFile("build.gradle.kts"))) {
            assertEquals(1, privateHits(elsewhere, "val a = \"$alias\"", debugHosts).size, "$elsewhere")
            assertEquals(1, privateHits(elsewhere, "// $alias/8", debugHosts).size, "$elsewhere, as a range")
        }
        assertEquals(emptyList(), PRIVATE_RANGE.findAll("v10.1.2 192.0.2.1 172.32.0.1 198.51.100.7").map { it.value }.toList())
    }

    @Test
    fun theFirstStateNamesThePublicInstance() {
        val spec = moduleFile("../spec/public-instance.json").readText()
        val origin = Regex(""""PUBLIC_INSTANCE"\s*:\s*\{\s*"origin"\s*:\s*"([^"]+)"""").find(spec)?.groupValues?.get(1)
        assertEquals(origin, BuildConstants.PUBLIC_ORIGIN, "the build's constant is the spec's origin")
        assertEquals(BuildConstants.PUBLIC_ORIGIN, UiState().baseUrl)
    }

    @Test
    fun aDeviceWithNoSavedServerDialsThePublicInstance() {
        val store = moduleFile("src/main/kotlin/io/silencelen/andvari/app/Session.kt").readText()
        assertTrue(
            store.contains("""get() = prefs.getString("baseUrl", BuildConstants.PUBLIC_ORIGIN) ?: BuildConstants.PUBLIC_ORIGIN"""),
            "the saved address, else the public instance's",
        )
    }

    private companion object {
        /** The one retired public host, by its exact name. */
        const val RETIRED_HOST = "andvari.monahanhosting.com"

        val ORIGIN = Regex("""(?i)\bhttps?://([^\s"'`<>()\\/]*)""")

        /** An XML namespace is a name, never an address the app dials. */
        val XML_NAMESPACE = Regex("""xmlns:\w+\s*=\s*"[^"]*"""")

        /** The local device: the debug build's plain-http allowance and its own words about it. */
        val LOOPBACK = setOf("localhost", "127.0.0.1")

        /** Words that stand for a host in comments and in the start of an address being typed, never a host. */
        val PLACEHOLDERS = setOf("", "host", "vault")

        /** The three test ranges reserved for documentation. */
        val TEST_RANGE = Regex("""(192\.0\.2|198\.51\.100|203\.0\.113)\.\d{1,3}""")

        /** Every private, shared and link-local range of the older form, a whole address or one ending in x or *. */
        val PRIVATE_RANGE = Regex(
            """(?<![\d.])(10(\.\d{1,3}){2}|(192\.168|169\.254|172\.(1[6-9]|2\d|3[01])|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7]))\.\d{1,3})""" +
                """\.(\d{1,3}|x\b|\*)(?!\.?\d)""" +
                """|(?i:\bf[cd][0-9a-f]{2}:[0-9a-f]*:)""",
        )

        /** A Kotlin template standing for the whole host: `$name` or `${...}`, with nothing after it. */
        val TEMPLATE = Regex("""\$(\w+|\{[^}]*\})""")
    }
}
