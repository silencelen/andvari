package io.silencelen.andvari.app.trust

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AutofillServiceState
import io.silencelen.andvari.app.AutofillSetUp
import io.silencelen.andvari.app.autofillStateLine
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Chrome's one setting on the autofill set-up page, drawn as a person meets it. While a Chrome is installed, the page
 * says how to point Chrome at the phone's autofill service: under the state line when andvari is the service, after the
 * one main press when it isn't, and never on a phone with no autofill. The line is found and refused by its whole
 * words, each absence is read in a draw that shows the state line, and the line is never red.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutofillChromeSetUpDrawnTest {
    private val use = "Use andvari for autofill"
    private val screen = "src/main/kotlin/io/silencelen/andvari/app/AutofillStatusScreen.kt"
    private val openQuote = Char(0x201C)
    private val closeQuote = Char(0x201D)

    /** The Chrome line's key, looked up by its name so this class compiles before the key exists. */
    private fun chromeKey(): Placeholder = Placeholder.valueOf("AUTOFILL_CHROME_SETUP")

    /** The Chrome line, whole, as the key says it. */
    private fun chromeLine(): String = UiText.ph(chromeKey()).shown()

    /** A package of this id is on the phone, as the phone's package manager reports it. */
    private fun installed(pkg: String) {
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        }
        shadowOf(RuntimeEnvironment.getApplication().packageManager).installPackage(info)
    }

    /** Every stop drawn, in order. */
    private fun stops(d: DrawnForReading): List<String> = d.nodes(merged = true).mapNotNull { DrawnForReading.textOf(it) }

    private fun presses(d: DrawnForReading): List<String> =
        d.nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.mapNotNull { DrawnForReading.textOf(it) }

    @Test
    fun onWithChromeTheLineIsUnderTheStateLine() {
        installed("com.android.chrome")
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.ON, pickerFailed = false) {} }
        val state = autofillStateLine(AutofillServiceState.ON).shown()
        d.node(state)
        d.node(chromeLine())
        assertEquals(listOf(state, chromeLine()), stops(d), "the state line, then the Chrome line under it")
        assertEquals(emptyList(), presses(d), "the Chrome line is no press")
    }

    @Test
    fun offWithChromeTheLineComesAfterTheMainPress() {
        installed("com.android.chrome")
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.OFF, pickerFailed = false) {} }
        val state = autofillStateLine(AutofillServiceState.OFF).shown()
        d.node(state)
        d.node(chromeLine())
        assertEquals(listOf(state, use, chromeLine()), stops(d), "the state line, the one main press, then the Chrome line")
        assertEquals(listOf(use), presses(d), "still one main press")
    }

    @Test
    fun aPhoneWithoutAutofillGetsNoChromeLine() {
        installed("com.android.chrome")
        val d = DrawnForReading(1f) { AutofillSetUp(AutofillServiceState.NOT_SUPPORTED, pickerFailed = false) {} }
        val state = autofillStateLine(AutofillServiceState.NOT_SUPPORTED).shown()
        d.node(state)
        assertFalse(chromeLine() in stops(d), "no Chrome line on a phone without autofill: ${stops(d)}")
        assertEquals(listOf(state), stops(d), "the state line alone")
    }

    @Test
    fun noChromeNoLine() {
        for (s in listOf(AutofillServiceState.ON, AutofillServiceState.OFF)) {
            val d = DrawnForReading(1f) { AutofillSetUp(s, pickerFailed = false) {} }
            d.node(autofillStateLine(s).shown())
            assertFalse(chromeLine() in stops(d), "no Chrome installed, no Chrome line ($s): ${stops(d)}")
        }
    }

    @Test
    fun theChromeLineIsTheApprovedWordsByteForByte() {
        val words = "Chrome uses its own autofill until you change one setting. In Chrome, open Settings, then Autofill and " +
            "passwords, then Autofill settings. Choose ${openQuote}Autofill using another service$closeQuote, then restart Chrome when it asks."
        val key = chromeKey()
        assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(assertNotNull(key.words, key.name).toByteArray(Charsets.UTF_8)), "${key.name}: ${key.words}")
        assertEquals(words, chromeLine())
    }

    @Test
    fun theChromeTroubleshootingRowIsTheApprovedWordsByteForByte() {
        val words = "Needs one Chrome setting, once: in Chrome, open Settings, then Autofill and passwords, then Autofill " +
            "settings. Choose ${openQuote}Autofill using another service$closeQuote, then restart Chrome when it asks."
        val key = Placeholder.AUTOFILL_DIAG_CHROME
        assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(assertNotNull(key.words, key.name).toByteArray(Charsets.UTF_8)), "${key.name}: ${key.words}")
        assertEquals(words, UiText.ph(key).shown())
    }

    @Test
    fun theChromeLineIsNeverRed() {
        val text = File(screen).readText()
        val block = text.substringAfter("fun AutofillChromeSetUp(", missingDelimiterValue = "").substringBefore("\n}\n")
        assertTrue("Placeholder.AUTOFILL_CHROME_SETUP" in block, "the Chrome line is drawn by its own block: $block")
        assertFalse("error" in block.lowercase(), "the Chrome line is in plain ink: $block")
    }

    @Test
    fun theStateLineAndTheMainPressComeBeforeThePickerFailedLine() {
        val text = File(screen).readText()
        val start = text.indexOf("internal fun AutofillSetUp(")
        val stateLine = text.indexOf("Text(autofillStateLine(state).shown()", start)
        val press = text.indexOf("Button(onClick = onUse", start)
        val firstPickerFailed = text.indexOf("    if (pickerFailed)")
        assertTrue(
            start >= 0 && stateLine > start && press > stateLine && firstPickerFailed > press,
            "set-up $start, state line $stateLine, main press $press, first picker-failed line $firstPickerFailed",
        )
    }
}
