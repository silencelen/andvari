package io.silencelen.andvari.app.passkey

import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.credentials.provider.CallingAppInfo
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Who may ask andvari's passkey provider, and for which origin. Runs under Robolectric at [ROBOLECTRIC_SDK] with
 * androidx.credentials' own CallingAppInfo and getOrigin, so a caller's certificates reach the check through the same
 * SigningInfo the platform hands over (its signers and rotation history set on Robolectric's shadow of it).
 *
 * Every certificate here is a made-up byte string: the checks only ever hash a certificate, and the browser lists
 * below are written for the test in the shape of the shipped one. No site is fetched: the site's word is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CallerOriginTest {

    private val chromeRelease = Signature("chrome release certificate".toByteArray())
    private val chromeTest = Signature("chrome test certificate".toByteArray())
    private val appCert = Signature("an app's certificate".toByteArray())
    private val oldAppCert = Signature("an app's first certificate".toByteArray())

    private fun fingerprint(sig: Signature): String =
        MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString(":") { "%02X".format(it) }

    private fun browserList(vararg apps: Pair<String, List<Pair<String, Signature>>>): String = buildString {
        append("{\"apps\":[")
        append(apps.joinToString(",") { (pkg, sigs) ->
            "{\"type\":\"android\",\"info\":{\"package_name\":\"$pkg\",\"signatures\":[" +
                sigs.joinToString(",") { (build, sig) -> "{\"build\":\"$build\",\"cert_fingerprint_sha256\":\"${fingerprint(sig)}\"}" } +
                "]}}"
        })
        append("]}")
    }

    private val chromeList = browserList("com.android.chrome" to listOf("release" to chromeRelease, "userdebug" to chromeTest))

    /**
     * A SigningInfo as the platform hands it over: [signers] sign the APK now, [history] is its rotation history
     * (oldest first). Robolectric's SigningInfo answers from its shadow, so the values are set there.
     */
    private fun signing(signers: List<Signature>, history: List<Signature>? = null): SigningInfo = SigningInfo().also {
        val shadow = Shadow.extract<ShadowSigningInfo>(it)
        shadow.setSignatures(signers.toTypedArray())
        if (history != null) shadow.setPastSigningCertificates(history.toTypedArray())
    }

    private fun signedBy(sig: Signature) = signing(listOf(sig))

    private fun caller(pkg: String, signing: SigningInfo, origin: String? = null) = CallingAppInfo(pkg, signing, origin)

    /** The site's word, faked: records each question and answers [answer] (or throws [error]). */
    private class FakeSite(val answer: Boolean = true, val error: Exception? = null) : SiteVouching {
        val asked = mutableListOf<Triple<String, String, String>>()
        override fun vouches(rpId: String, packageName: String, certFingerprint: String): Boolean {
            asked += Triple(rpId, packageName, certFingerprint)
            error?.let { throw it }
            return answer
        }
    }

    @Test
    fun aListedBrowserWithItsReleaseCertificateGetsItsWebOrigin() {
        val site = FakeSite()
        val verdict = CallerOrigin(chromeList, site)
            .check(caller("com.android.chrome", signedBy(chromeRelease), "https://www.example.com"), "example.com")
        val browser = assertIs<CallerVerdict.Browser>(verdict)
        assertEquals("https://www.example.com", browser.origin)
        assertEquals("com.android.chrome", browser.packageName)
        assertTrue(browser.usesCallersClientDataHash)
        assertTrue(site.asked.isEmpty(), "a listed browser's origin needs no word from the site")
    }

    @Test
    fun aListedBrowserWithItsTestCertificateIsRefused() {
        val verdict = CallerOrigin(chromeList, FakeSite())
            .check(caller("com.android.chrome", signedBy(chromeTest), "https://www.example.com"), "example.com")
        assertIs<CallerVerdict.Refused>(verdict)
    }

    @Test
    fun aPackageNotOnTheListIsCheckedAsAnAppAgainstTheSite() {
        val site = FakeSite(answer = true)
        val verdict = CallerOrigin(chromeList, site).check(caller("com.example.app", signedBy(appCert)), "example.com")
        val app = assertIs<CallerVerdict.App>(verdict)
        assertEquals(CallerOrigin.appOrigin(appCert.toByteArray()), app.origin)
        assertEquals("com.example.app", app.packageName)
        assertFalse(app.usesCallersClientDataHash)
        assertEquals(listOf(Triple("example.com", "com.example.app", fingerprint(appCert))), site.asked)
    }

    @Test
    fun anAppTheSiteDoesNotVouchForIsRefused() {
        val verdict = CallerOrigin(chromeList, FakeSite(answer = false)).check(caller("com.example.app", signedBy(appCert)), "example.com")
        assertIs<CallerVerdict.Refused>(verdict)
    }

    @Test
    fun aBrowserOurOwnPinsOrApprovalWouldTrustIsNotABrowserHere() {
        // A browser that claims a web origin but is not on the list is refused outright: it is not taken as a browser,
        // and not as an app either, even when the site would vouch for it.
        val site = FakeSite(answer = true)
        val verdict = CallerOrigin(chromeList, site)
            .check(caller("org.example.approvedbrowser", signedBy(appCert), "https://example.com"), "example.com")
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), verdict)
        assertTrue(site.asked.isEmpty())
    }

    @Test
    fun withNoBrowserListEveryBrowserIsRefusedAndAppsStillWork() {
        for (list in listOf(null, "", "   ", "{}", "{\"apps\":[]}", "not json")) {
            val origin = CallerOrigin(list, FakeSite(answer = true))
            assertEquals(
                CallerVerdict.Refused(Refusal.NO_BROWSER_LIST),
                origin.check(caller("com.android.chrome", signedBy(chromeRelease), "https://example.com"), "example.com"),
                "list: $list",
            )
            assertIs<CallerVerdict.App>(origin.check(caller("com.example.app", signedBy(appCert)), "example.com"), "list: $list")
        }
    }

    @Test
    fun aMissingListFileReadsAsNoList() {
        assertNull(CallerOrigin.readBrowserList { throw FileNotFoundException(CallerOrigin.BROWSER_LIST_ASSET) })
        assertEquals("{\"apps\":[]}", CallerOrigin.readBrowserList { ByteArrayInputStream("{\"apps\":[]}".toByteArray()) })
    }

    @Test
    fun theAppOriginIsTheUnpaddedBase64UrlOfTheCertificatesSha256() {
        assertEquals("android:apk-key-hash:ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0", CallerOrigin.appOrigin("abc".toByteArray()))
    }

    @Test
    fun aBrowsersOriginMustBelongToTheRpId() {
        val origin = CallerOrigin(chromeList, FakeSite())
        fun check(claimed: String, rpId: String) = origin.check(caller("com.android.chrome", signedBy(chromeRelease), claimed), rpId)
        assertIs<CallerVerdict.Browser>(check("https://example.com", "example.com"))
        assertIs<CallerVerdict.Browser>(check("https://login.example.com:8443", "example.com"))
        assertIs<CallerVerdict.Browser>(check("https://login.example.co.uk", "example.co.uk"))
        for ((claimed, rpId) in listOf(
            "https://evil.com" to "example.com",
            "http://example.com" to "example.com",
            "https://example.com.evil.com" to "example.com",
            "https://badexample.com" to "example.com",
            "https://example.com" to "login.example.com",
            "https://example.com" to "com",
            "https://example.co.uk" to "co.uk",
            "https://192.0.2.1" to "192.0.2.1",
            "https://[2001:db8::1]" to "2001:db8::1",
            "https://user@example.com" to "example.com",
            "https://example.com/path" to "example.com",
            "https://example.com?q" to "example.com",
            "https://Example.com" to "Example.com",
            "https://example.com" to "",
            "android:apk-key-hash:abc" to "example.com",
        )) {
            assertIs<CallerVerdict.Refused>(check(claimed, rpId), "$claimed for $rpId")
        }
    }

    @Test
    fun anAppIsNeverCheckedForAnRpIdThatIsNotASiteOfItsOwn() {
        val site = FakeSite(answer = true)
        val origin = CallerOrigin(chromeList, site)
        for (rpId in listOf("com", "co.uk", "192.0.2.1", "localhost", "", "example.com/x", "user@example.com", "example.com:443", "EXAMPLE.com")) {
            assertEquals(CallerVerdict.Refused(Refusal.BAD_RP_ID), origin.check(caller("com.example.app", signedBy(appCert)), rpId), rpId)
        }
        assertTrue(site.asked.isEmpty())
    }

    @Test
    fun anAppWithARotatedKeyIsKnownByItsCurrentCertificate() {
        val site = FakeSite(answer = true)
        val rotated = signing(listOf(appCert), history = listOf(oldAppCert, appCert))
        val app = assertIs<CallerVerdict.App>(CallerOrigin(chromeList, site).check(caller("com.example.app", rotated), "example.com"))
        assertEquals(CallerOrigin.appOrigin(appCert.toByteArray()), app.origin)
        assertEquals(fingerprint(appCert), site.asked.single().third)
    }

    @Test
    fun anAppWithSeveralSignersIsRefused() {
        val two = signing(listOf(appCert, oldAppCert))
        assertEquals(
            CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT),
            CallerOrigin(chromeList, FakeSite(answer = true)).check(caller("com.example.app", two), "example.com"),
        )
    }

    @Test
    fun aBrowserWhoseFirstCertificateIsListedIsAcceptedAfterItRotatedToAnother() {
        // The list names only the browser's FIRST certificate; it now signs with another one, which the first one
        // signed over to it in the lineage the platform verified at install.
        val list = browserList("com.android.chrome" to listOf("release" to chromeRelease))
        val rotated = signing(listOf(chromeTest), history = listOf(chromeRelease, chromeTest))
        val browser = assertIs<CallerVerdict.Browser>(
            CallerOrigin(list, FakeSite()).check(caller("com.android.chrome", rotated, "https://example.com"), "example.com"),
        )
        assertEquals("https://example.com", browser.origin)
    }

    private val edgeOriginal = Signature("a browser's original release certificate".toByteArray())
    private val edgeCurrent = Signature("the same browser's rotated release certificate".toByteArray())
    private val edgeMiddle = Signature("a certificate between the two".toByteArray())
    private val edgePkg = "com.microsoft.emmx"

    private fun edgeList(vararg certs: Signature) = browserList(edgePkg to certs.map { "release" to it })

    private fun asEdge(list: String, signing: SigningInfo, pkg: String = edgePkg) =
        CallerOrigin(list, FakeSite()).check(caller(pkg, signing, "https://webauthn.io"), "webauthn.io")

    @Test
    fun aRotatedBrowserWhoseOriginalCertificateIsListedGetsItsOrigin() {
        val rotated = signing(listOf(edgeCurrent), history = listOf(edgeOriginal, edgeCurrent))
        val browser = assertIs<CallerVerdict.Browser>(asEdge(edgeList(edgeOriginal), rotated))
        assertEquals("https://webauthn.io", browser.origin)
        assertEquals(edgePkg, browser.packageName)
    }

    @Test
    fun aRotatedBrowserWhoseOnlyListedCertificateIsItsCurrentOneIsRefused() {
        val rotated = signing(listOf(edgeCurrent), history = listOf(edgeOriginal, edgeCurrent))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(edgeList(edgeCurrent), rotated))
    }

    @Test
    fun aBrowserWhoseApkSignerIsNotTheLastCertificateOfItsLineageIsInDoubt() {
        val list = edgeList(edgeOriginal, edgeCurrent)
        // Signs with the original although the lineage says it rotated away from it.
        val stale = signing(listOf(edgeOriginal), history = listOf(edgeOriginal, edgeCurrent))
        assertEquals(CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT), asEdge(list, stale))
        // Signs with a certificate the lineage does not hold at all.
        val foreign = signing(listOf(appCert), history = listOf(edgeOriginal, edgeCurrent))
        assertEquals(CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT), asEdge(list, foreign))
    }

    @Test
    fun aBrowserWhoseCurrentCertificateIsUnlistedAndWhoseLineageReachesNoListedOneIsRefused() {
        val list = edgeList(edgeOriginal)
        // No rotation: its one certificate is the start of its lineage, and it is not listed.
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(list, signedBy(appCert)))
        // Rotated, but from a certificate the list does not name either.
        val rotated = signing(listOf(appCert), history = listOf(oldAppCert, appCert))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(list, rotated))
    }

    @Test
    fun aBrowserWhoseOnlyListedCertificateIsInTheMiddleOfItsLineageIsRefused() {
        val lineage = signing(listOf(edgeCurrent), history = listOf(edgeOriginal, edgeMiddle, edgeCurrent))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(edgeList(edgeMiddle), lineage))
        assertIs<CallerVerdict.Browser>(asEdge(edgeList(edgeOriginal), lineage))
    }

    @Test
    fun aListedOriginalCertificateCountsOnlyForThePackageItIsListedFor() {
        // The original certificate is listed, but for another package: the caller's own package has no entry.
        val rotated = signing(listOf(edgeCurrent), history = listOf(edgeOriginal, edgeCurrent))
        assertEquals(
            CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER),
            asEdge(edgeList(edgeOriginal), rotated, pkg = "org.example.unlistedbrowser"),
        )
        // The caller's package is listed, with only another package's certificate under it.
        val twoApps = browserList(edgePkg to listOf("release" to appCert), "com.android.chrome" to listOf("release" to edgeOriginal))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(twoApps, rotated))
    }

    @Test
    fun aBrowserWithSeveralSignersNeedsEveryOneOfThemListed() {
        val two = signing(listOf(edgeOriginal, edgeCurrent))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(edgeList(edgeOriginal), two))
        assertEquals(CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER), asEdge(edgeList(edgeCurrent), two))
        assertIs<CallerVerdict.Browser>(asEdge(edgeList(edgeOriginal, edgeCurrent), two))
    }

    @Test
    fun aBrowserWithNoCertificateAtAllIsInDoubt() {
        assertEquals(CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT), asEdge(edgeList(edgeOriginal), SigningInfo()))
    }

    @Test
    fun aCallerWithNoCertificateIsRefused() {
        val site = FakeSite(answer = true)
        val origin = CallerOrigin(chromeList, site)
        assertIs<CallerVerdict.Refused>(origin.check(caller("com.example.app", SigningInfo()), "example.com"))
        assertIs<CallerVerdict.Refused>(origin.check(caller("com.android.chrome", SigningInfo(), "https://example.com"), "example.com"))
        assertTrue(site.asked.isEmpty())
    }

    @Test
    fun anErrorWhileAskingTheSiteRefusesTheCaller() {
        val verdict = CallerOrigin(chromeList, FakeSite(error = IllegalStateException("boom")))
            .check(caller("com.example.app", signedBy(appCert)), "example.com")
        assertIs<CallerVerdict.Refused>(verdict)
    }
}
