package io.silencelen.andvari.app.passkey

import android.app.PendingIntent
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.ProviderCreateCredentialRequest
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.FillLog
import io.silencelen.andvari.app.autofill.OneUseTokens
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.AndroidKeyWrap
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyAuthenticator
import io.silencelen.andvari.core.client.passkey.PasskeyCreateOutcome
import io.silencelen.andvari.core.client.passkey.PasskeyCreateRequest
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.lang.reflect.Proxy
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Creating a passkey through Android's Credential Manager: what the first query answers (one place to create while
 * the vault is open, the unlock row while it is locked, nothing for a request without ES256 or a malformed one, never a
 * network call), and what the press on that entry does (the one-use value spent first, the caller checked only after
 * the pick, the exclude list honoured, the person checked for this request, one save, and the site answered only
 * after the save held). Runs on the real androidx provider classes (Robolectric at [ROBOLECTRIC_SDK]); the system's
 * own sheet and a real phone's prompt are not reached here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeyCreateTest {

    @After
    fun reset() = PasskeySeams.reset()

    // ---- fakes ----

    private class CountingSite(private val answer: Boolean) : SiteVouching {
        val calls = AtomicInteger()
        override fun vouches(rpId: String, packageName: String, certFingerprint: String): Boolean {
            calls.incrementAndGet()
            return answer
        }
    }

    /**
     * The vault as the creation sees it: the vault list, the exclude ids and the one save answer from the given values;
     * every other member is counted in [otherCalls] and refused.
     */
    private class CountingVault(
        val vaults: List<VaultChoiceView> = listOf(VaultChoiceView("v-team", "Team", false), VaultChoiceView("v-own", "Mine", true)),
        val excludes: List<String> = emptyList(),
        val saveAnswer: ActionResult = ActionResult.Ok,
        /** The save throws instead of answering. */
        val saveThrows: Boolean = false,
        /** Shared with the other counting seams of a test: "save" is added at each save. */
        val events: MutableList<String> = mutableListOf(),
    ) {
        val otherCalls = mutableListOf<String>()
        val reads = mutableListOf<String>()
        val saved = mutableListOf<Pair<PasskeyRecord, String?>>()
        /** The must-reach-server mode each save was asked in (null: the save took no such mode). */
        val mustReach = mutableListOf<Boolean?>()
        val content: VaultContent = Proxy.newProxyInstance(
            VaultContent::class.java.classLoader,
            arrayOf(VaultContent::class.java),
        ) { _, method, args ->
            when (method.name) {
                "vaultsForNewItems" -> {
                    reads += method.name
                    vaults
                }
                "passkeyExcludes" -> {
                    reads += method.name
                    excludes
                }
                // A suspend member through a proxy: the answer is returned at once, with the continuation unused.
                "savePasskey" -> {
                    saved += (args!![0] as PasskeyRecord) to (args[1] as String?)
                    mustReach += args[2] as? Boolean
                    events += "save"
                    if (saveThrows) throw IllegalStateException("the vault's own fault")
                    saveAnswer
                }
                "toString" -> "CountingVault"
                "hashCode" -> 11
                "equals" -> false
                else -> {
                    otherCalls += method.name
                    throw UnsupportedOperationException(method.name)
                }
            }
        } as VaultContent
    }

    private class Answer<R, E : Throwable> : OutcomeReceiver<R, E> {
        val results = mutableListOf<R>()
        val errors = mutableListOf<E>()
        override fun onResult(result: R) { results += result }
        override fun onError(error: E) { errors += error }
    }

    // ---- data ----

    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val challenge = ByteArray(16) { (it + 3).toByte() }
    private val handle = byteArrayOf(9, 8, 7)
    private val credA = ByteArray(16) { 1 }
    private val browserHash = ByteArray(32) { 0x42 }
    private val crypto = createCryptoProvider()

    private fun createJson(
        rpId: String = "example.com",
        userId: ByteArray = handle,
        algs: List<Int> = listOf(-7),
        exclude: List<ByteArray> = emptyList(),
        uv: String? = null,
    ): String {
        val params = algs.joinToString(",") { """{"type":"public-key","alg":$it}""" }
        val excl = exclude.joinToString(",") { """{"type":"public-key","id":"${b64.encodeToString(it)}"}""" }
        val sel = if (uv == null) "" else ""","authenticatorSelection":{"residentKey":"required","userVerification":"$uv"}"""
        return """{"challenge":"${b64.encodeToString(challenge)}","rp":{"id":"$rpId","name":"Example"},""" +
            """"user":{"id":"${b64.encodeToString(userId)}","name":"pat","displayName":"Pat"},""" +
            """"pubKeyCredParams":[$params],"excludeCredentials":[$excl]$sel}"""
    }

    private fun signing(signers: List<Signature>): SigningInfo = SigningInfo().also {
        val shadow = Shadow.extract<ShadowSigningInfo>(it)
        shadow.setSignatures(signers.toTypedArray())
        shadow.setPastSigningCertificates(signers.toTypedArray())
    }

    private val appCert = Signature(byteArrayOf(5, 6, 7, 8))
    private val signedApp = CallingAppInfo("com.example.app", signing(listOf(appCert)))

    private fun beginRequest(json: String, caller: CallingAppInfo = signedApp) = BeginCreatePublicKeyCredentialRequest(json, caller, Bundle())

    private fun begin(request: BeginCreatePublicKeyCredentialRequest): BeginCreateCredentialResponse {
        val service = Robolectric.buildService(AndvariPasskeyService::class.java).create().get()
        val answer = Answer<BeginCreateCredentialResponse, CreateCredentialException>()
        service.onBeginCreateCredentialRequest(request, CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors, "the first query is never answered with an error")
        return answer.results.single()
    }

    private fun provider(json: String, caller: CallingAppInfo = signedApp, hash: ByteArray? = null) =
        ProviderCreateCredentialRequest(CreatePublicKeyCredentialRequest(json, hash), caller)

    private fun tokens() = OneUseTokens(8) { "t" + System.nanoTime() }

    private val browser: (CallingAppInfo, String) -> CallerVerdict = { _, _ -> CallerVerdict.Browser("https://example.com", "com.android.chrome") }

    /** Spends a fresh value and vets the pick with [check], counting how often the caller is checked. */
    private fun vetted(vault: CountingVault, request: ProviderCreateCredentialRequest, check: (CallingAppInfo, String) -> CallerVerdict): Pair<CreateStep, Int> {
        val t = tokens()
        val picked = assertIs<CreateStep.Picked>(PasskeyCreation.open(t.mint(), t, request))
        val n = AtomicInteger()
        return PasskeyCreation.vet(picked, vault.content) { c, rp -> n.incrementAndGet(); check(c, rp) } to n.get()
    }

    private fun ready(vault: CountingVault, request: ProviderCreateCredentialRequest, check: (CallingAppInfo, String) -> CallerVerdict = browser) =
        assertIs<CreateStep.Ready>(vetted(vault, request, check).first)

    /** Makes the passkey with counting seams: how many responses were built, and the outcome the authenticator gave. */
    private class Made(val step: CreateStep, val responses: Int, val outcome: PasskeyCreateOutcome?, val asked: PasskeyCreateRequest?)

    /** A verified person, or one whose check could not run (presence only). */
    private fun make(ready: CreateStep.Ready, vault: CountingVault, verified: Boolean): Made =
        make(ready, vault, if (verified) PersonCheck.VERIFIED else PersonCheck.UNAVAILABLE)

    private fun make(ready: CreateStep.Ready, vault: CountingVault, person: PersonCheck?): Made {
        val responses = AtomicInteger()
        var outcome: PasskeyCreateOutcome? = null
        var asked: PasskeyCreateRequest? = null
        val step = runBlocking {
            PasskeyCreation.make(
                ready, vault.content, person, 1_700_000_000_000L, crypto,
                authenticator = { r -> asked = r; PasskeyAuthenticator.create(crypto, r, emptyList()).also { outcome = it } },
                respond = { c, cd -> responses.incrementAndGet(); io.silencelen.andvari.core.client.passkey.PasskeyResponseJson.registration(c, cd) },
            )
        }
        return Made(step, responses.get(), outcome, asked)
    }

    private fun responseOf(step: CreateStep): JsonObject = Json.parseToJsonElement(assertIs<CreateStep.Answer>(step).responseJson).jsonObject

    private fun bytes(o: JsonObject, name: String): ByteArray = Base64.getUrlDecoder().decode(o[name]!!.jsonPrimitive.content)

    // ---- the first query ----

    @Test
    fun lockedTheFirstQueryAnswersOneUnlockEntryAndAsksNoSite() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        PasskeySeams.access = { ContentFillSession.Access.Locked }
        val r = begin(beginRequest(createJson()))
        val entry = r.createEntries.single()
        assertEquals(AndroidKeyWrap.UNLOCK_TITLE, entry.accountName.toString(), "the fill window's own unlock line")
        val shadow = shadowOf(entry.pendingIntent)
        assertEquals(PasskeyCreateActivity::class.java.name, shadow.savedIntent.component?.className)
        assertTrue(shadow.flags and PendingIntent.FLAG_MUTABLE != 0, "the system fills the request into it")
        assertEquals(0, shadow.flags and PendingIntent.FLAG_ONE_SHOT, "never one-shot")
        assertTrue(PasskeyTokens.creates.isLive(PasskeyTokens.of(shadow.savedIntent)), "a live one-use value is baked in")
        assertEquals(0, site.calls.get(), "no site is asked while locked")
    }

    @Test
    fun openTheFirstQueryAnswersOneEntryForThePersonalVaultAndAsksNoSite() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        val vault = CountingVault()
        PasskeySeams.access = { ContentFillSession.Access.Open(vault.content) }
        val first = begin(beginRequest(createJson()))
        val second = begin(beginRequest(createJson()))
        val entry = first.createEntries.single()
        assertEquals("Mine", entry.accountName.toString(), "the personal vault, by the name the app shows for it")
        val shadows = listOf(entry, second.createEntries.single()).map { shadowOf(it.pendingIntent) }
        shadows.forEach {
            assertEquals(PasskeyCreateActivity::class.java.name, it.savedIntent.component?.className)
            assertTrue(it.flags and PendingIntent.FLAG_MUTABLE != 0)
            assertEquals(0, it.flags and PendingIntent.FLAG_ONE_SHOT)
            assertTrue(PasskeyTokens.creates.isLive(PasskeyTokens.of(it.savedIntent)))
        }
        assertTrue(shadows[0].requestCode != shadows[1].requestCode, "each entry its own request code")
        assertEquals(listOf("vaultsForNewItems", "vaultsForNewItems"), vault.reads, "only the vault list is read")
        assertEquals(emptyList(), vault.otherCalls, "nothing else is read, nothing written")
        assertEquals(emptyList(), vault.saved)
        assertEquals(0, site.calls.get(), "no site is asked while open")
    }

    @Test
    fun withNoPersonalVaultTheFirstQueryOffersNothing() {
        val vault = CountingVault(vaults = listOf(VaultChoiceView("v-team", "Team", false)))
        PasskeySeams.access = { ContentFillSession.Access.Open(vault.content) }
        assertTrue(begin(beginRequest(createJson())).createEntries.isEmpty(), "never a shared vault")
    }

    @Test
    fun aRequestWithoutEs256OrMalformedGetsNothingLockedOrOpen() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        val c = b64.encodeToString(challenge)
        val bad = listOf(
            createJson(algs = listOf(-257, -8)), createJson(algs = emptyList()),
            createJson(userId = ByteArray(65) { 1 }),
            """{"challenge":"$c","rp":{"name":"x"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
            """{"challenge":"$c","rp":{"id":"Example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"AQID","name":7},"pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
            """{"challenge":"A A","rp":{"id":"example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}]}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":{}}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":"-7"}]}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}],"excludeCredentials":[{"type":"public-key","id":"**"}]}""",
            """{"challenge":"$c","rp":{"id":"example.com"},"user":{"id":"AQID","name":"pat"},"pubKeyCredParams":[{"type":"public-key","alg":-7}],"authenticatorSelection":{"userVerification":3}}""",
        )
        for (text in listOf(null, "", "not json", "[]")) assertEquals(null, PasskeyCreateJson.parse(text), text)
        val vault = CountingVault()
        for (access in listOf(ContentFillSession.Access.Locked, ContentFillSession.Access.Open(vault.content))) {
            PasskeySeams.access = { access }
            for (json in bad) assertTrue(begin(beginRequest(json)).createEntries.isEmpty(), json)
        }
        assertEquals(emptyList(), vault.reads, "a request andvari would not answer never reaches the vault")
        assertEquals(0, site.calls.get())
    }

    // ---- the pick ----

    @Test
    fun aReusedOrForgedOneUseValueIsRefusedBeforeAnythingElse() {
        val t = tokens()
        val live = t.mint()
        assertIs<CreateStep.Picked>(PasskeyCreation.open(live, t, provider(createJson(), hash = browserHash)))
        for (value in listOf(live, "forged", null)) {
            val again = PasskeyCreation.open(value, t, provider(createJson(), hash = browserHash))
            assertEquals(CreateRefusal.NOT_ALLOWED, assertIs<CreateStep.Refused>(again).error)
        }
        val spent = t.mint()
        PasskeyCreation.open(spent, t, null)
        assertTrue(!t.isLive(spent), "the value is spent even when the request cannot be read")
    }

    @Test
    fun aRefusedCallerCreatesNothingAndSavesNothing() {
        val vault = CountingVault(excludes = listOf(b64.encodeToString(credA)))
        val (step, checks) = vetted(vault, provider(createJson(exclude = listOf(credA)), hash = browserHash)) { _, _ -> CallerVerdict.Refused(Refusal.NOT_VOUCHED_FOR) }
        assertEquals(CreateRefusal.SECURITY, assertIs<CreateStep.Refused>(step).error)
        assertEquals(1, checks)
        assertEquals(emptyList(), vault.reads, "the exclude list is not read for a caller that may not speak for the site")
        assertEquals(emptyList(), vault.saved)
        assertEquals(emptyList(), vault.otherCalls)
    }

    @Test
    fun eachRefusedCallerIsLoggedOnceByItsReasonAndPackageOnly() {
        val lines = mutableListOf<String>()
        val kept = FillLog.sink
        FillLog.sink = { lines += it }
        try {
            val browserCaller = CallingAppInfo("com.android.chrome", signing(listOf(appCert)), "https://login.example.com")
            for (reason in Refusal.entries) {
                lines.clear()
                val (step, _) = vetted(CountingVault(), provider(createJson(), browserCaller, browserHash)) { _, _ -> CallerVerdict.Refused(reason) }
                assertEquals(CreateRefusal.SECURITY, assertIs<CreateStep.Refused>(step).error)
                assertEquals(listOf("passkey create refused reason=${reason.name} pkg=com.android.chrome"), lines, "$reason")
            }
            lines.clear()
            vetted(CountingVault(), provider(createJson(), browserCaller, browserHash), browser)
            assertEquals(emptyList(), lines, "a caller that may speak for the site is not logged as refused")
        } finally {
            FillLog.sink = kept
        }
    }

    @Test
    fun anAppTheSiteDoesNotVouchForIsRefusedAfterThePickOnly() {
        val site = CountingSite(false)
        val vault = CountingVault()
        val (step, _) = vetted(vault, provider(createJson()), CallerOrigin(null, site)::check)
        assertEquals(CreateRefusal.SECURITY, assertIs<CreateStep.Refused>(step).error)
        assertEquals(1, site.calls.get(), "the site is asked once, at the pick")
        assertEquals(emptyList(), vault.saved)
    }

    @Test
    fun anExcludedPasskeyGivesInvalidStateAndNothingIsSaved() {
        val vault = CountingVault(excludes = listOf(b64.encodeToString(credA)))
        val (step, _) = vetted(vault, provider(createJson(exclude = listOf(ByteArray(16) { 5 }, credA)), hash = browserHash), browser)
        assertEquals(CreateRefusal.INVALID_STATE, assertIs<CreateStep.Refused>(step).error)
        assertEquals(emptyList(), vault.saved)
        assertEquals(emptyList(), vault.otherCalls)
        val other = CountingVault(excludes = listOf(b64.encodeToString(ByteArray(16) { 6 })))
        assertIs<CreateStep.Ready>(vetted(other, provider(createJson(exclude = listOf(credA)), hash = browserHash), browser).first)
    }

    @Test
    fun withoutEs256ThePickIsNotSupportedAndABrowserWithoutAHashIsRefused() {
        val t = tokens()
        val noEs = PasskeyCreation.open(t.mint(), t, provider(createJson(algs = listOf(-257)), hash = browserHash))
        assertEquals(CreateRefusal.NOT_SUPPORTED, assertIs<CreateStep.Refused>(noEs).error)
        val vault = CountingVault()
        val (step, _) = vetted(vault, provider(createJson()), browser)
        assertEquals(CreateRefusal.NOT_ALLOWED, assertIs<CreateStep.Refused>(step).error)
        assertEquals(emptyList(), vault.saved)
    }

    @Test
    fun aRequestThatRequiresVerificationIsRefusedWhenThePersonWasNotVerifiedNow() {
        val vault = CountingVault()
        val r = ready(vault, provider(createJson(uv = "required"), hash = browserHash))
        val made = make(r, vault, verified = false)
        assertEquals(CreateRefusal.NOT_ALLOWED, assertIs<CreateStep.Refused>(made.step).error)
        assertEquals(null, made.outcome, "no key is made")
        assertEquals(emptyList(), vault.saved)
    }

    @Test
    fun thePersonIsAskedOnceUnlessTheRequestDiscouragesIt() {
        for ((uv, expected) in listOf("discouraged" to 0, "preferred" to 1, null to 1, "required" to 1, "sometimes" to 1)) {
            val r = ready(CountingVault(), provider(createJson(uv = uv), hash = browserHash))
            val asked = AtomicInteger()
            val answer = runBlocking { PasskeyCreation.personCheck(r) { asked.incrementAndGet(); PersonCheck.VERIFIED } }
            assertEquals(expected, asked.get(), "userVerification $uv")
            assertEquals(if (expected == 1) PersonCheck.VERIFIED else null, answer)
        }
        val r = ready(CountingVault(), provider(createJson(uv = "required"), hash = browserHash))
        assertEquals(
            PersonCheck.CANCELLED,
            runBlocking { PasskeyCreation.personCheck(r) { throw IllegalStateException("prompt failed") } },
            "a check that fails after it was asked counts as a cancel",
        )
    }

    @Test
    fun aCancelledCheckEndsTheCreationAsCancelledWithNoKeyMadeAndNothingSaved() {
        for (uv in listOf("preferred", null, "sometimes", "required")) {
            val vault = CountingVault()
            val r = ready(vault, provider(createJson(uv = uv), hash = browserHash))
            val asked = AtomicInteger()
            val answer = runBlocking { PasskeyCreation.personCheck(r) { asked.incrementAndGet(); PersonCheck.CANCELLED } }
            assertEquals(1, asked.get(), "userVerification $uv")
            assertEquals(PersonCheck.CANCELLED, answer)
            val made = make(r, vault, answer)
            assertEquals(CreateRefusal.CANCELLED, assertIs<CreateStep.Refused>(made.step).error, "userVerification $uv")
            assertEquals(null, made.outcome, "no key is made, userVerification $uv")
            assertEquals(null, made.asked, "the authenticator is never asked, userVerification $uv")
            assertEquals(0, made.responses)
            assertEquals(0, vault.saved.size, "savePasskey is called 0 times, userVerification $uv")
            assertEquals(emptyList(), vault.otherCalls)
        }
    }

    @Test
    fun aCheckThatCannotRunCreatesWithoutVerificationForPreferredAndIsRefusedForRequired() {
        for (uv in listOf("preferred", null, "sometimes")) {
            val vault = CountingVault()
            val made = make(ready(vault, provider(createJson(uv = uv), hash = browserHash)), vault, PersonCheck.UNAVAILABLE)
            val authData = bytes(responseOf(made.step)["response"]!!.jsonObject, "authenticatorData")
            assertEquals(0x01, authData[32].toInt() and 0x01, "UP, userVerification $uv")
            assertEquals(0, authData[32].toInt() and 0x04, "no UV flag, userVerification $uv")
            assertEquals(false, made.asked!!.userVerified)
            assertEquals(1, vault.saved.size, "saved once, userVerification $uv")
            assertEquals(1, made.responses)
        }
        val vault = CountingVault()
        val made = make(ready(vault, provider(createJson(uv = "required"), hash = browserHash)), vault, PersonCheck.UNAVAILABLE)
        assertEquals(CreateRefusal.NOT_ALLOWED, assertIs<CreateStep.Refused>(made.step).error)
        assertEquals(null, made.outcome, "no key is made")
        assertEquals(0, made.responses)
        assertEquals(0, vault.saved.size, "nothing is saved")
    }

    @Test
    fun aDiscouragedRequestAsksNobodyAndCreatesWithoutVerification() {
        val vault = CountingVault()
        val r = ready(vault, provider(createJson(uv = "discouraged"), hash = browserHash))
        val asked = AtomicInteger()
        val answer = runBlocking { PasskeyCreation.personCheck(r) { asked.incrementAndGet(); PersonCheck.CANCELLED } }
        assertEquals(0, asked.get(), "0 checks")
        assertEquals(null, answer)
        val made = make(r, vault, answer)
        assertEquals(0, bytes(responseOf(made.step)["response"]!!.jsonObject, "authenticatorData")[32].toInt() and 0x04)
        assertEquals(1, vault.saved.size)
    }

    @Test
    fun theCreatePromptsTitleIsTheApprovedLine() {
        assertEquals("Confirm it's you to create a passkey", PasskeyPersonCheck.CREATE_PROMPT_TITLE)
    }

    @Test
    fun aCreationAsksTheCreateCheckAndNeverTheSignInOne() {
        assertTrue(PasskeySeams.createPersonCheck === PasskeyPersonCheck.forCreate, "the create seam starts at the create prompt")
        val create = AtomicInteger()
        val signIn = AtomicInteger()
        PasskeySeams.createPersonCheck = PasskeyPersonCheck { create.incrementAndGet(); PersonCheck.VERIFIED }
        PasskeySeams.personCheck = PasskeyPersonCheck { signIn.incrementAndGet(); PersonCheck.VERIFIED }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).get()
        val r = ready(CountingVault(), provider(createJson(uv = "required"), hash = browserHash))
        assertEquals(PersonCheck.VERIFIED, runBlocking { PasskeyCreation.personCheck(r, activity) })
        assertEquals(1, create.get(), "the create check is asked once")
        assertEquals(0, signIn.get(), "the sign-in check is never asked")
    }

    @Test
    fun aSaveThatDoesNotHoldAnswersTheSiteWithAnErrorAndBuildsNoResponse() {
        for (answer in listOf<ActionResult>(ActionResult.NotDone(null), ActionResult.NotDone("locked"))) {
            val vault = CountingVault(saveAnswer = answer)
            val made = make(ready(vault, provider(createJson(), hash = browserHash)), vault, verified = true)
            assertIs<CreateStep.Refused>(made.step)
            assertEquals(1, vault.saved.size, "the one save was tried")
            assertEquals(0, made.responses, "no response is built after a failed save")
            val created = assertIs<PasskeyCreateOutcome.Created>(made.outcome)
            assertTrue(created.record.privateKeyPkcs8().all { it == 0.toByte() }, "the key is wiped all the same")
        }
    }

    @Test
    fun theSaveIsAskedToReachTheServer() {
        val vault = CountingVault()
        val made = make(ready(vault, provider(createJson(), hash = browserHash)), vault, verified = true)
        assertIs<CreateStep.Answer>(made.step)
        assertEquals(listOf<Boolean?>(true), vault.mustReach, "one save, in the must-reach-server mode")
    }

    @Test
    fun aSaveThatFailsOrThrowsAnswersTheSiteWithAnErrorAndBuildsNoResponse() {
        for (vault in listOf(CountingVault(saveAnswer = ActionResult.Failed("not taken")), CountingVault(saveThrows = true))) {
            val made = make(ready(vault, provider(createJson(), hash = browserHash)), vault, verified = true)
            val refused = assertIs<CreateStep.Refused>(made.step)
            assertEquals(CreateRefusal.NOT_KEPT, refused.error)
            assertEquals(1, vault.saved.size, "the one save was tried")
            assertEquals(0, made.responses, "no response is built")
            val created = assertIs<PasskeyCreateOutcome.Created>(made.outcome)
            assertTrue(created.record.privateKeyPkcs8().all { it == 0.toByte() }, "the key is wiped all the same")
        }
    }

    @Test
    fun theStepsGoCallerPersonCreateSaveAndOnlyThenTheAnswer() {
        for (answer in listOf<ActionResult>(ActionResult.Ok, ActionResult.Failed("not taken"), ActionResult.NotDone(null))) {
            val events = mutableListOf<String>()
            val vault = CountingVault(saveAnswer = answer, events = events)
            val t = tokens()
            val picked = assertIs<CreateStep.Picked>(PasskeyCreation.open(t.mint(), t, provider(createJson(), hash = browserHash)))
            val step = runBlocking {
                PasskeyCreation.proceed(
                    picked,
                    vet = { p -> PasskeyCreation.vet(p, vault.content) { c, rp -> events += "caller"; browser(c, rp) } },
                    check = { ready -> PasskeyCreation.personCheck(ready) { events += "person"; PersonCheck.VERIFIED } },
                    make = { ready, person ->
                        PasskeyCreation.make(
                            ready, vault.content, person, 1_700_000_000_000L, crypto,
                            authenticator = { r -> events += "create"; PasskeyAuthenticator.create(crypto, r, emptyList()) },
                            respond = { c, cd -> events += "answer"; io.silencelen.andvari.core.client.passkey.PasskeyResponseJson.registration(c, cd) },
                        )
                    },
                )
            }
            if (answer == ActionResult.Ok) {
                assertIs<CreateStep.Answer>(step)
                assertEquals(listOf("caller", "person", "create", "save", "answer"), events)
            } else {
                assertIs<CreateStep.Refused>(step, "$answer")
                assertEquals(listOf("caller", "person", "create", "save"), events, "nothing answers before Ok: $answer")
            }
        }
    }

    @Test
    fun aCallerRefusedOrACancelledPersonEndsTheStepsBeforeAnyKeyOrSave() {
        val events = mutableListOf<String>()
        val vault = CountingVault(events = events)
        val t = tokens()
        val picked = assertIs<CreateStep.Picked>(PasskeyCreation.open(t.mint(), t, provider(createJson(), hash = browserHash)))
        val step = runBlocking {
            PasskeyCreation.proceed(
                picked,
                vet = { p -> PasskeyCreation.vet(p, vault.content) { c, rp -> events += "caller"; browser(c, rp) } },
                check = { ready -> PasskeyCreation.personCheck(ready) { events += "person"; PersonCheck.CANCELLED } },
                make = { ready, person ->
                    PasskeyCreation.make(
                        ready, vault.content, person, 1_700_000_000_000L, crypto,
                        authenticator = { r -> events += "create"; PasskeyAuthenticator.create(crypto, r, emptyList()) },
                    )
                },
            )
        }
        assertEquals(CreateRefusal.CANCELLED, assertIs<CreateStep.Refused>(step).error)
        assertEquals(listOf("caller", "person"), events)
        val refusedEvents = mutableListOf<String>()
        val refusedVault = CountingVault(events = refusedEvents)
        val t2 = tokens()
        val picked2 = assertIs<CreateStep.Picked>(PasskeyCreation.open(t2.mint(), t2, provider(createJson(), hash = browserHash)))
        val refused = runBlocking {
            PasskeyCreation.proceed(
                picked2,
                vet = { p -> PasskeyCreation.vet(p, refusedVault.content) { _, _ -> refusedEvents += "caller"; CallerVerdict.Refused(Refusal.NOT_VOUCHED_FOR) } },
                check = { refusedEvents += "person"; PersonCheck.VERIFIED },
                make = { _, _ -> refusedEvents += "make"; CreateStep.Answer("{}") },
            )
        }
        assertIs<CreateStep.Refused>(refused)
        assertEquals(listOf("caller"), refusedEvents)
    }

    @Test
    fun aSavedPasskeyIsAnsweredWithAttestationNoneTheAaguidAndTheSavedId() {
        for (verified in listOf(false, true)) {
            val vault = CountingVault()
            val made = make(ready(vault, provider(createJson(), hash = browserHash)), vault, verified)
            assertEquals(1, made.responses)
            val json = responseOf(made.step)
            val resp = json["response"]!!.jsonObject
            val authData = bytes(resp, "authenticatorData")
            val flags = authData[32].toInt()
            assertEquals(0x01, flags and 0x01, "UP always")
            assertEquals(if (verified) 0x04 else 0, flags and 0x04, "UV only when verified for this request")
            assertEquals(0x18, flags and 0x18, "BE and BS set")
            assertEquals(0x40, flags and 0x40, "AT at creation")
            assertContentEquals(PasskeyAuthenticator.AAGUID, authData.copyOfRange(37, 53))
            val att = bytes(resp, "attestationObject")
            val none = byteArrayOf(0x63, 'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), 0x64, 'n'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 'e'.code.toByte())
            assertTrue(att.toList().windowed(none.size).any { it == none.toList() }, "attestation none")
            val (record, siteUrl) = vault.saved.single()
            assertEquals(record.credentialId, json["id"]!!.jsonPrimitive.content, "the saved credential id is the one answered")
            assertEquals("https://example.com", siteUrl, "the browser's origin")
            assertEquals("example.com", record.rpId)
            assertEquals(b64.encodeToString(handle), record.userHandle)
            assertEquals("pat", record.userName)
            assertEquals("Pat", record.userDisplayName)
            assertEquals(-7L, record.alg)
            assertEquals(1_700_000_000_000L, record.createdAt)
            assertEquals(verified, made.asked!!.userVerified)
            // The saved key belongs to the answered public key.
            val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getUrlDecoder().decode(record.privateKey)))
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes(resp, "publicKey")))
            val sig = java.security.Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(challenge); sign() }
            assertTrue(java.security.Signature.getInstance("SHA256withECDSA").run { initVerify(pub); update(challenge); verify(sig) })
            assertEquals(emptyList(), vault.otherCalls, "nothing written but the one save")
        }
    }

    @Test
    fun aBrowsersHashIsUsedAndAnAppGetsABuiltClientDataWithItsApkKeyHashOrigin() {
        val forBrowser = ready(CountingVault(), provider(createJson(), hash = browserHash))
        val (browserJson, browserUsed) = PasskeyCreation.clientData(forBrowser)
        assertContentEquals(browserHash, browserUsed, "the browser's own hash")
        val vault = CountingVault()
        val site = CountingSite(true)
        val forApp = ready(vault, provider(createJson()), CallerOrigin(null, site)::check)
        val (appJson, appHash) = PasskeyCreation.clientData(forApp)
        val cd = Json.parseToJsonElement(appJson.decodeToString()).jsonObject
        assertEquals("webauthn.create", cd["type"]!!.jsonPrimitive.content)
        assertEquals(b64.encodeToString(challenge), cd["challenge"]!!.jsonPrimitive.content)
        assertEquals(CallerOrigin.appOrigin(appCert.toByteArray()), cd["origin"]!!.jsonPrimitive.content)
        assertContentEquals(MessageDigest.getInstance("SHA-256").digest(appJson), appHash)
        val made = make(forApp, vault, verified = false)
        val resp = responseOf(made.step)["response"]!!.jsonObject
        assertContentEquals(appJson, bytes(resp, "clientDataJSON"), "the app's answer carries the built client data")
        assertEquals(null, vault.saved.single().second, "an app gives no site address")
        assertTrue(browserJson.isNotEmpty())
    }

    @Test
    fun theKeyBytesAreZeroAfterUse() {
        val vault = CountingVault()
        val made = make(ready(vault, provider(createJson(), hash = browserHash)), vault, verified = false)
        assertIs<CreateStep.Answer>(made.step)
        val created = assertIs<PasskeyCreateOutcome.Created>(made.outcome)
        assertTrue(created.record.privateKeyPkcs8().all { it == 0.toByte() }, "the key's bytes are zero after the save")
    }

    @Test
    fun theFirstQueryRuleAnswersTheSameOnTheServicesContext() {
        val vault = CountingVault()
        val context = RuntimeEnvironment.getApplication()
        val r = PasskeyCreateEntries.answer(context, beginRequest(createJson()), ContentFillSession.Access.Open(vault.content))
        assertEquals("Mine", r.createEntries.single().accountName.toString())
        assertTrue(PasskeyCreateEntries.answer(context, beginRequest(createJson()), ContentFillSession.Access.SignedOut).createEntries.isEmpty())
    }
}
