package io.silencelen.andvari.app.trust

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' passkeys card: none at all while the build's passkey switch is off (it is off unless the build is given the
 * passkeys testing property); with it on, on Android 14 and later the title, the quiet line that passkeys are on for
 * testing, the line and the press that opens Android's own setting (a line under it when the phone can't open it), and on
 * Android 10 to 13 the title and the line for those versions, with no press. The words of the item row and the card are
 * the approved ones, byte for byte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeysCardInSettingsTest {
    private fun ph(t: UiText?): Placeholder = assertIs<UiText.Ph>(t).placeholder

    @Test
    fun noCardAtAllWhileTheSwitchIsOff() {
        for (sdk in listOf(29, 33, 34, 35)) assertNull(passkeysCard(sdk, switchOn = false, openFailed = false), "sdk $sdk")
        // The unit tests run without the app's resources, so the switch is read where the build sets it.
        val gradle = File("build.gradle.kts").readText()
        assertTrue(
            gradle.contains(
                "\nval passkeysForTestingGiven: String = gradle.startParameter.projectProperties[\"andvari.passkeysForTesting\"] ?: \"\"\n" +
                    "val PASSKEYS_ENABLED = when (passkeysForTestingGiven) {\n" +
                    "    \"\", \"false\" -> false\n" +
                    "    \"true\" -> true\n",
            ),
            "the build's passkey switch is off unless the build's own command line gives the testing property",
        )
        assertEquals(1, gradle.split("\"andvari.passkeysForTesting\"").size - 1, "the property is read in one place only")
        assertTrue(gradle.contains("resValue(\"bool\", \"passkeys_switch\", PASSKEYS_ENABLED.toString())"))
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
        assertTrue(screens.substringAfter("internal fun passkeysSwitchOn(").substringBefore("\n\n").contains("getBoolean(com.silencelen.andvari.R.bool.passkeys_switch)"))
        assertTrue(screens.substringAfter("internal fun PasskeysCard(").substringBefore("\n}\n").contains("passkeysCard(android.os.Build.VERSION.SDK_INT, passkeysSwitchOn(context), failed) ?: return"))
    }

    /**
     * Any value of the testing property other than none, false or true stops the build: the when-block has those two
     * branches and an else that throws, and nothing after it, so a mistyped value never passes as off or as on.
     */
    @Test
    fun anyOtherValueOfTheTestingPropertyStopsTheBuild() {
        val gradle = File("build.gradle.kts").readText()
        val start = "val PASSKEYS_ENABLED = when (passkeysForTestingGiven) {\n"
        assertEquals(1, gradle.split(start).size - 1, "one when-block decides the switch")
        val block = gradle.substringAfter(start).substringBefore("\n}\n").lines()
        assertEquals(3, block.size, "two branches and the else: $block")
        assertEquals("    \"\", \"false\" -> false", block[0])
        assertEquals("    \"true\" -> true", block[1])
        assertTrue(block[2].startsWith("    else -> throw GradleException(\"") && block[2].endsWith("\")"), "the else stops the build: ${block[2]}")
    }

    @Test
    fun withTheSwitchOn_android14AndLaterShowTheTitleTheLineAndThePress() {
        for (sdk in listOf(34, 35, 36)) {
            val card = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_TITLE, ph(card.title))
            assertEquals(Placeholder.PASSKEYS_LINE, ph(card.line))
            assertEquals(Placeholder.PASSKEYS_OPEN, ph(card.press))
            assertNull(card.noSetting)
            val failed = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = true))
            assertEquals(Placeholder.PASSKEYS_LINE, ph(failed.line), "the line stays")
            assertEquals(Placeholder.PASSKEYS_NO_SETTING, ph(failed.noSetting))
        }
    }

    @Test
    fun withTheSwitchOn_android10To13ShowTheTitleAndTheirLine_andNoPress() {
        for (sdk in listOf(29, 30, 33)) {
            val card = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_TITLE, ph(card.title))
            assertEquals(Placeholder.PASSKEYS_BELOW_14, ph(card.line))
            assertNull(card.press)
            assertNull(card.noSetting)
        }
    }

    /**
     * The switch is on only in a build given the passkeys testing property, so the card says so: a quiet line under its
     * title on Android 14 and later, where the provider can run. Below 14 the provider stays off whatever the switch
     * says and the card's own line already says what is needed, so no such line; with the switch off, no card at all.
     */
    @Test
    fun theTestingLineShowsOnlyWithTheSwitchOn_onAndroid14AndLater() {
        for (sdk in listOf(34, 35, 36)) for (failed in listOf(false, true)) {
            val card = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = failed), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_TESTING, ph(card.testing), "sdk $sdk")
        }
        for (sdk in listOf(29, 30, 33)) {
            assertNull(assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false)).testing, "sdk $sdk")
        }
        for (sdk in listOf(29, 33, 34, 35, 36)) assertNull(passkeysCard(sdk, switchOn = false, openFailed = false), "sdk $sdk")
    }

    @Test
    fun theTestingLineSitsUnderTheTitleAndAboveTheCardsLine_quiet() {
        val card = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
            .substringAfter("internal fun PasskeysCard(").substringBefore("\n}\n")
        val at = listOf(
            "Say(card.title, style = sectionTitleStyle())",
            "card.testing?.let { Say(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }",
            "Say(card.line, ",
        ).map { card.indexOf(it) }
        assertTrue(at.all { it >= 0 }, "$at")
        assertEquals(at.sorted(), at)
    }

    @Test
    fun thePressOpensAndroidsPasskeySetting_withTheWayBackArmed() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        ExternalExcursion.clear()
        assertTrue(openPasskeySetting(activity))
        val sent = assertNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("android.settings.CREDENTIAL_PROVIDER", sent.action)
        assertEquals("package:" + activity.packageName, sent.dataString)
        assertTrue(ExternalExcursion.consume(), "leaving for the setting does not lock the vault")
    }

    @Test
    fun aPhoneThatCantOpenTheSetting_saysSo_andDropsTheArm() {
        val refusing = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("no such screen")
        }
        ExternalExcursion.clear()
        assertFalse(openPasskeySetting(refusing))
        assertFalse(ExternalExcursion.consume(), "no arm is left for a later backgrounding")
    }

    @Test
    fun theCardSitsAfterTheAutofillCardAndBeforeQuickUnlock() {
        val settings = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
            .substringAfter("internal fun SettingsSections(").substringBefore("\n}\n")
        val at = listOf("SettingsCard { AutofillTrustSection() }", "PasskeysCard()", "SettingsCard { QuickUnlockSection(").map { settings.indexOf(it) }
        assertTrue(at.all { it >= 0 }, "$at")
        assertEquals(at.sorted(), at)
    }

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val approved = listOf(
            Placeholder.ITEM_PASSKEY to "Passkey",
            Placeholder.ITEM_PASSKEY_CREATED to "Created {0}",
            Placeholder.ITEM_PASSKEY_REMOVE to "Remove passkey",
            Placeholder.ITEM_PASSKEY_REMOVE_CONFIRM to "Remove this passkey?",
            Placeholder.PASSKEYS_TITLE to "Passkeys",
            Placeholder.PASSKEYS_LINE to "andvari can save passkeys in your personal vault and sign you in with them. If you haven't yet, choose andvari for passkeys in Android's settings.",
            Placeholder.PASSKEYS_OPEN to "Use andvari for passkeys",
            Placeholder.PASSKEYS_NO_SETTING to "Couldn't open the setting. Open Android's settings and choose andvari for passkeys.",
            Placeholder.PASSKEYS_BELOW_14 to "Passkeys you saved on other devices show on their logins here, and you can remove them. To sign in with a passkey from andvari, this phone needs Android 14 or later.",
            Placeholder.ITEM_PASSKEY_NOT_USABLE to "You can't sign in with this passkey.",
            Placeholder.PASSKEYS_TESTING to "Passkeys: on for testing",
        )
        for ((p, words) in approved) assertEquals(words, p.words, p.name)
    }
}
