package io.silencelen.andvari.app.passkey

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The browsers that may name a web origin for a passkey request: one asset, made by scripts/gen-passkey-browsers.py
 * from a copy of Google's published list and changed only with a release. This test pins the asset's bytes to what
 * that script wrote, and the copy it was made from by the copy's own sha256 (named in the asset's header).
 *
 * To change the list: fetch a new copy, run the script on it (`--check` re-checks an asset against a copy), and put
 * the sha256 the script prints below. This test is the only place besides the asset and the script that knows it.
 */
class PasskeyBrowserListPinTest {

    private companion object {
        const val ASSET_SHA256 = "ab10fd978ee7fb137cf432f1d032d00291dab50a8bb3ef49f5c31ff54259966c"
        const val SOURCE_SHA256 = "0891ee2507894999ead3eb4f42e17936a2e8ed8f8fd95592535c9811ef319481"
        const val SOURCE_URL = "https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json"
        const val FETCHED = "2026-12-06"
        const val PACKAGES = 66
        const val RELEASE_SIGNATURES = 78
    }

    private fun moduleFile(relative: String): File =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.exists() }
            ?: error("could not locate $relative from ${File(".").absolutePath}")

    private val asset by lazy { moduleFile("src/main/assets/${CallerOrigin.BROWSER_LIST_ASSET}") }

    @Test
    fun theAssetIsTheGeneratorsOutputByteForByte() {
        val sha = MessageDigest.getInstance("SHA-256").digest(asset.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(ASSET_SHA256, sha, "the asset changed: re-run scripts/gen-passkey-browsers.py and pin its new sha256")
    }

    @Test
    fun theHeaderNamesTheCopyItWasMadeFrom() {
        // The URL is not in the asset: the app's own files name no server but its own. The script names it.
        val source = Json.parseToJsonElement(asset.readText()).jsonObject.getValue("source").jsonObject
        assertTrue(SOURCE_URL in script().readText(), "the script names another source")
        assertEquals(FETCHED, source.getValue("fetched").jsonPrimitive.content)
        assertEquals(SOURCE_SHA256, source.getValue("sha256").jsonPrimitive.content)
    }

    @Test
    fun onlyReleaseCertificatesAreKeptAndNoPackageIsLeftWithout() {
        val apps = Json.parseToJsonElement(asset.readText()).jsonObject.getValue("apps").jsonArray.map { it.jsonObject }
        assertEquals(PACKAGES, apps.size)
        var signatures = 0
        for (app in apps) {
            assertEquals("android", app.getValue("type").jsonPrimitive.content)
            val info = app.getValue("info") as JsonObject
            val name = info.getValue("package_name").jsonPrimitive.content
            val sigs = info.getValue("signatures").jsonArray.map { it.jsonObject }
            assertTrue(sigs.isNotEmpty(), "$name has no certificate left")
            for (sig in sigs) {
                assertEquals("release", sig.getValue("build").jsonPrimitive.content, name)
                assertTrue(Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){31}$").matches(sig.getValue("cert_fingerprint_sha256").jsonPrimitive.content), name)
                signatures++
            }
        }
        assertEquals(RELEASE_SIGNATURES, signatures)
    }

    private fun script(): File =
        listOf(File("../scripts/gen-passkey-browsers.py"), File("scripts/gen-passkey-browsers.py")).firstOrNull { it.isFile }
            ?: error("scripts/gen-passkey-browsers.py is missing")

    @Test
    fun theScriptThatMakesItIsInTheRepository() {
        assertTrue("assets/${CallerOrigin.BROWSER_LIST_ASSET}" in script().readText(), "the script writes another file than the app reads")
    }
}
