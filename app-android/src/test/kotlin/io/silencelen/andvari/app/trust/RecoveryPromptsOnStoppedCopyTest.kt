package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The two operator-recovery questions and the alert over a request this device could not read, on a copy stopped at a
 * jump of the server's change counter and on a copy that is not: what each offers is the function's result, and the
 * screen draws that result.
 */
class RecoveryPromptsOnStoppedCopyTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun FakeAppApi.keyChanged() = assertNotNull(snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryKeyChanged>()?.firstOrNull())

    private fun FakeAppApi.keepOperator() = assertNotNull(snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeepOperatorRecovery>()?.firstOrNull())

    private fun FakeAppApi.alert() = assertNotNull(snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull())

    @Test
    fun theKeyChangedQuestionOnACopyNotStoppedOffersEverythingAsBefore() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.PROMPT_RECOVERY_KEY_CHANGED)
        val offer = recoveryKeyChangedOffer(api.keyChanged())
        assertEquals(
            listOf(CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF, CopyKey.RECOVERY_KEY_CHANGED_KEEP, CopyKey.RECOVERY_KEY_CHANGED_LATER),
            offer.buttons,
        )
        assertTrue(offer.passwordField)
        assertNull(offer.line)
    }

    @Test
    fun theKeyChangedQuestionOnAStoppedCopyOffersOnlyLaterUnderTheStoppedLineAndNoPasswordField() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.PROMPT_RECOVERY_KEY_CHANGED)
        api.script.jumpStopsTheCopy()
        val p = api.keyChanged()
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, p.stoppedLine)
        val offer = recoveryKeyChangedOffer(p)
        assertEquals(listOf(CopyKey.RECOVERY_KEY_CHANGED_LATER), offer.buttons)
        assertFalse(offer.passwordField)
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, offer.line)
    }

    @Test
    fun theKeepQuestionOnACopyNotStoppedOffersEverythingAsBefore() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY)
        val offer = keepOperatorOffer(api.keepOperator())
        assertEquals(
            listOf(CopyKey.KEEP_OPERATOR_NOT_NOW, CopyKey.KEEP_OPERATOR_KEEP, CopyKey.KEEP_OPERATOR_TURN_OFF),
            offer.buttons,
        )
        assertTrue(offer.passwordField)
        assertNull(offer.line)
    }

    @Test
    fun theKeepQuestionOnAStoppedCopyOffersOnlyNotNowUnderTheStoppedLineAndNoPasswordField() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY)
        api.script.jumpStopsTheCopy()
        val p = api.keepOperator()
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, p.stoppedLine)
        val offer = keepOperatorOffer(p)
        assertEquals(listOf(CopyKey.KEEP_OPERATOR_NOT_NOW), offer.buttons)
        assertFalse(offer.passwordField)
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, offer.line)
    }

    @Test
    fun theUnreadableAlertOnACopyNotStoppedSaysTheOpenLineAndOffersRecoverySettings() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.RECOVERY)
        api.script.requestListServed(unreadable = true)
        val p = api.alert()
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, p.unreadableLine)
        assertEquals(listOf(CopyKey.RECOVERY_REQUEST_ALERT, CopyKey.RECOVERY_REQUEST_UNREADABLE).map { UiText.of(it).shown() }, alertLines(p).map { it.shown() })
        assertTrue(p.offersRecoverySettings)
    }

    @Test
    fun theUnreadableAlertOnAStoppedCopySaysItCannotBeCancelledHereAndOffersNoButton() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.RECOVERY)
        api.script.requestListServed(unreadable = true)
        api.script.jumpStopsTheCopy()
        val p = api.alert()
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, p.unreadableLine)
        assertEquals(
            listOf(CopyKey.RECOVERY_REQUEST_ALERT, CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED).map { UiText.of(it).shown() },
            alertLines(p).map { it.shown() },
        )
        assertFalse(p.offersRecoverySettings)
    }

    @Test
    fun aRequestThatCouldBeReadKeepsItsCancelAndItsStoppedLineBesideTheUnreadableOnesOnAStoppedCopy() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.RECOVERY)
        api.script.requestListServed(unreadable = true)
        api.script.jumpStopsTheCopy()
        assertNotNull(api.script.someoneAsksOperator(AppPlatform.IOS))
        val p = api.alert()
        assertEquals(1, p.requests.size)
        assertEquals(
            listOf(CopyKey.RECOVERY_REQUEST_ALERT, CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE).map { UiText.of(it).shown() },
            alertLines(p).map { it.shown() },
            "every line as the prompt hands it",
        )
        assertFalse(p.offersRecoverySettings)
        val view = src("RecoverySettingsScreens.kt").substringAfter("fun RecoveryRequestAlert(").substringBefore("\n}\n")
        assertTrue("Second(UiText.of(CopyKey.CANCEL), enabled = !s.busy) { model.run({ recovery.cancelRecoveryRequest(r) }) }" in view, "the Cancel stays")
    }

    @Test
    fun theAlertDrawsTheLineThePromptHandsAndTheButtonOnlyWhereThePromptOffersIt() {
        val view = src("RecoverySettingsScreens.kt").substringAfter("fun RecoveryRequestAlert(").substringBefore("\n}\n")
        assertTrue("if (p.unreadableLine != null) {" in view, "the line, as the prompt hands it")
        assertTrue("if (p.offersRecoverySettings) Second(UiText.ph(Placeholder.RECOVERY_SETTINGS)" in view, "the button, where offered")
        assertFalse("if (p.unreadable)" in view, "no condition of the plain flag")
        assertTrue(
            "alertLines(p.line, p.unreadableLine, p.stoppedLine)" in src("RecoverySettingsScreens.kt"),
            "the lines take the prompt's own line, not a fixed key",
        )
        assertFalse("RECOVERY_REQUEST_UNREADABLE)" in src("RecoverySettingsScreens.kt").substringAfter("internal fun alertLines(p:").substringBefore("/**"), "no fixed key")
    }

    @Test
    fun theKeyChangedQuestionDrawsWhatItsFunctionOffers() {
        val view = src("PeopleScreens.kt").substringAfter("is AccountPrompt.RecoveryKeyChanged -> {").substringBefore("is AccountPrompt.KeepOperatorRecovery -> {")
        assertTrue("val offer = recoveryKeyChangedOffer(p)" in view)
        val body = view.indexOf("Say(p.body)")
        val line = view.indexOf("offer.line?.let { Say(it) }")
        val field = view.indexOf("if (offer.passwordField) MasterPasswordField(s, password) { password = it }")
        assertTrue(body in 0 until line && line < field, "the question, its stopped line, then the field")
        for (button in listOf("RECOVERY_KEY_CHANGED_TURN_OFF", "RECOVERY_KEY_CHANGED_KEEP", "RECOVERY_KEY_CHANGED_LATER")) {
            assertTrue("if (CopyKey.$button in offer.buttons)" in view, "$button is drawn only where offered")
        }
    }

    @Test
    fun theKeepQuestionDrawsWhatItsFunctionOffers() {
        val view = src("PeopleScreens.kt").substringAfter("is AccountPrompt.KeepOperatorRecovery -> {").substringBefore("is AccountPrompt.ConnectionNotMade -> {")
        assertTrue("val offer = keepOperatorOffer(p)" in view)
        val line = view.indexOf("offer.line?.let { Say(it) }")
        val notNow = view.indexOf("if (CopyKey.KEEP_OPERATOR_NOT_NOW in offer.buttons)")
        val field = view.indexOf("if (offer.passwordField) MasterPasswordField(s, password) { password = it }")
        assertTrue(line in 0 until notNow && notNow < field, "the stopped line, the button that sends nothing, then the field")
        for (button in listOf("KEEP_OPERATOR_KEEP", "KEEP_OPERATOR_TURN_OFF")) {
            assertTrue("if (CopyKey.$button in offer.buttons)" in view, "$button is drawn only where offered")
        }
    }
}
