package io.silencelen.andvari.app.autofill

import android.Manifest
import android.content.Context
import android.content.Intent
import android.view.autofill.AutofillId
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.FieldKind
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The autofill service says in the system log, under one tag at level I, when it is asked and how it answered:
 * the requesting package, enums, counts and times only. Each line's exact form is pinned here, and a hostile form
 * whose page, hints and saved item carry a user name, a password, an address and an item name shows that none of
 * them, nor the host, reaches any line. The lines are caught through [FillLog.sink], the helper's one seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FillLogLinesTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val lines = mutableListOf<String>()
    private lateinit var keptSink: (String) -> Unit
    private var nextId = 4000

    private fun id(): AutofillId =
        AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    @Before
    fun catchLines() {
        keptSink = FillLog.sink
        FillLog.sink = { lines += it }
        // The fill windows hide other apps' overlays, which the manifest's permission allows.
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @After
    fun putBack() {
        FillLog.sink = keptSink
    }

    @Test
    fun theTagIsOneAndPlain() {
        assertEquals("AndvariFill", FillLog.TAG)
    }

    @Test
    fun anAskSaysThePackageTheFlagsAndWhetherInlineWasAsked() {
        FillLog.ask("com.example.shop", 3, true)
        FillLog.ask(null, 0, false)
        assertEquals(listOf("ask pkg=com.example.shop flags=3 inline=true", "ask pkg=- flags=0 inline=false"), lines)
    }

    @Test
    fun anAnswerFromTheServiceSaysReasonTrustCountsAndTime() {
        var now = 1_000L
        val trace = AutofillDebugLog.FillTrace(origin = "service", clock = { now })
        val form = ParsedForm(listOf(FieldOf(id(), FieldKind.USERNAME, null), FieldOf(id(), FieldKind.PASSWORD, null)), "com.example.shop")
        trace.pkg = form.appPackage
        trace.setForm(form)
        trace.setTrust(ctx, form)
        trace.loginItemCount = 4
        trace.datasetCount = 1
        now = 1_042L
        trace.finishFromBuild(ctx)
        trace.finish(ctx, AutofillDebugLog.FillReason.EXCEPTION, "IllegalStateException")
        assertEquals(
            listOf("answer origin=service reason=DATASETS pkg=com.example.shop trust=NATIVE_APP fields=2 datasets=1 ms=42"),
            lines,
            "one line per request, at its first finish",
        )
    }

    @Test
    fun anEarlyAnswerFromTheUnlockSaysWhatIsUnknownPlainly() {
        val trace = AutofillDebugLog.FillTrace(origin = "unlock", clock = { 7L })
        trace.finish(ctx, AutofillDebugLog.FillReason.SIGNED_OUT)
        assertEquals(listOf("answer origin=unlock reason=SIGNED_OUT pkg=- trust=- fields=-1 datasets=-1 ms=0"), lines)
    }

    @Test
    fun everyUnlockResultHasItsLineTheCancelIncluded() {
        FillLog.UnlockResult.entries.forEach { FillLog.unlock(it) }
        assertEquals(FillLog.UnlockResult.entries.map { "unlock result=${it.name}" }, lines)
        val names = FillLog.UnlockResult.entries.map { it.name }
        listOf("OK", "CANCELED", "NONCE_SPENT", "BINDING_REFUSED", "SIGNED_OUT", "NO_MATCH").forEach {
            assertTrue(it in names, "an unlock can end $it")
        }
    }

    @Test
    fun everyTrustExitHasItsLine() {
        FillLog.TrustResult.entries.forEach { FillLog.trust(it) }
        assertEquals(FillLog.TrustResult.entries.map { "trust result=${it.name}" }, lines)
        val names = FillLog.TrustResult.entries.map { it.name }
        listOf("TRUSTED_FILLED", "TRUSTED_NO_FILL", "CANCELED", "SIGNER_CHANGED", "NO_DIGEST", "NO_PACKAGE").forEach {
            assertTrue(it in names, "a trust step can end $it")
        }
    }

    @Test
    fun theServiceSaysWhenTheSystemConnectsAndLeaves() {
        val service = Robolectric.buildService(AndvariAutofillService::class.java).create().get()
        service.onConnected()
        service.onDisconnected()
        assertEquals(listOf("service connected", "service disconnected"), lines)
    }

    @Test
    fun anUnlockWithNoBakedFormSaysItWasRefusedOnce() {
        val controller = Robolectric.buildActivity(AutofillUnlockActivity::class.java, Intent(ctx, AutofillUnlockActivity::class.java)).create()
        controller.destroy()
        assertEquals(2, lines.size, "the answer and the end, and no cancel after them: $lines")
        assertTrue(lines[0].startsWith("answer origin=unlock reason=BINDING_REFUSED pkg=- trust=- fields=-1 datasets=-1 ms="), lines[0])
        assertEquals("unlock result=BINDING_REFUSED", lines[1])
    }

    @Test
    fun anUnlockWhoseSenderIsSpentSaysSo() {
        val form = ParsedForm(listOf(FieldOf(id(), FieldKind.PASSWORD, null)), "com.example.shop")
        val intent = FillBinding.bake(Intent(ctx, AutofillUnlockActivity::class.java), form)
        Robolectric.buildActivity(AutofillUnlockActivity::class.java, intent).create().destroy()
        assertEquals(2, lines.size, "the answer and the end, and no cancel after them: $lines")
        assertTrue(lines[0].startsWith("answer origin=unlock reason=BINDING_REFUSED "), lines[0])
        assertEquals("unlock result=NONCE_SPENT", lines[1])
    }

    @Test
    fun aTrustStepWithNoPackageSaysSoOnce() {
        Robolectric.buildActivity(TrustBrowserActivity::class.java, Intent(ctx, TrustBrowserActivity::class.java)).create().destroy()
        assertEquals(listOf("trust result=NO_PACKAGE"), lines)
    }

    @Test
    fun aThrowingSinkNeverReachesTheFill() {
        FillLog.sink = { throw IllegalStateException("log is down") }
        FillLog.ask("com.example.shop", 1, false)
        FillLog.unlock(FillLog.UnlockResult.OK)
        FillLog.trust(FillLog.TrustResult.CANCELED)
        FillLog.connected()
        AutofillDebugLog.FillTrace(origin = "service").finish(ctx, AutofillDebugLog.FillReason.NO_FIELDS)
    }

    @Test
    fun aHostileFormAndItemReachNoLine() {
        val user = "zed.sample.user@example.com"
        val sampleWord = "Plum-77-Quartz"
        val address = "https://login.bank-sample.example/account?ref=zz91"
        val host = "login.bank-sample.example"
        val itemName = "Grandma Pension Login"
        // The page names its fields with the values themselves, and its frame is the saved login's host.
        val form = ParsedForm(
            listOf(
                FieldOf(id(), FieldKind.USERNAME, host, signal = "hint:$user $itemName", autofillType = 1),
                FieldOf(id(), FieldKind.PASSWORD, host, signal = "hint:$sampleWord $address", autofillType = 1),
            ),
            "com.example.shop",
        )
        val item = VaultItem("item-1", "", 0L, 0L, ItemDoc(type = "login", name = itemName, login = LoginData(username = user, password = sampleWord, uris = listOf(address))))
        FillLog.ask(form.appPackage, 0, false)
        // A requesting package is a package name; anything else is never written out.
        FillLog.ask("com.example.shop $user $host", 0, false)
        val trace = AutofillDebugLog.FillTrace(origin = "service")
        trace.pkg = form.appPackage
        trace.setForm(form)
        trace.setTrust(ctx, form)
        runCatching {
            DatasetBuilder.buildUnlockedResponse(ctx, listOf(item), form, false, null, trace, throughApp = false) { if (it == item.itemId) item else null }
        }
        trace.finishFromBuild(ctx)
        val unlock = AutofillDebugLog.FillTrace(origin = "unlock")
        runCatching { DatasetBuilder.responseForUnlocked(ctx, form, listOf(item), null, unlock) { if (it == item.itemId) item else null } }
        unlock.finishFromBuild(ctx)
        FillLog.unlock(FillLog.UnlockResult.OK)
        FillLog.trust(FillLog.TrustResult.TRUSTED_FILLED)

        println("LINES:\n" + lines.joinToString("\n"))
        assertTrue(lines.size >= 6, "every step wrote its line")
        assertTrue(lines.any { it.startsWith("answer origin=service ") }, "the service's answer is there")
        assertTrue(lines.any { it.startsWith("answer origin=unlock ") }, "the unlock's answer is there")
        assertTrue("ask pkg=? flags=0 inline=false" in lines, "a package that is not a package name is written as ?")
        val naming = listOf(user, "zed.sample", sampleWord, "Plum", address, host, "bank-sample", itemName, "Grandma", "item-1", "hint:")
        lines.forEach { line ->
            naming.forEach { assertFalse(line.contains(it), "a line names nothing of the form or the item: '$line' holds '$it'") }
        }
    }
}
