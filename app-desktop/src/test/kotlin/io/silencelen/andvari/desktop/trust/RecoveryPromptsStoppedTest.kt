package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The recovery prompts and the alert over a request that could not be read, on a copy stopped at a jump of the server's
 * change counter and on one that is not: what each offers (by key), and that the screen draws what the function says.
 */
class RecoveryPromptsStoppedTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel)

    private fun at(scene: FakeScene, stopped: Boolean): At {
        val api = FakeScenes.desktopAt(scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        if (stopped) {
            api.script.jumpStopsTheCopy()
            m.onSnapshot(api.snapshot)
        }
        return At(api, m)
    }

    private inline fun <reified P : AccountPrompt> At.prompt(): P =
        assertNotNull(api.snapshot.account).prompts.filterIsInstance<P>().single()

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private fun shown(key: CopyKey) = UiText.of(key).shown()
    private val field get() = UiText.ph(Placeholder.PASSWORD_FIELD).shown()

    private fun src() = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/PeopleScreens.kt").readText()

    private val keyChangedAll = listOf(CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF, CopyKey.RECOVERY_KEY_CHANGED_KEEP, CopyKey.RECOVERY_KEY_CHANGED_LATER)
    private val keepOperatorAll = listOf(CopyKey.KEEP_OPERATOR_NOT_NOW, CopyKey.KEEP_OPERATOR_KEEP, CopyKey.KEEP_OPERATOR_TURN_OFF)

    private fun At.view(p: AccountPrompt) = drawn { PromptView(m, api.snapshot, p, {}, {}) }

    @Test
    fun theKeyChangedPromptNotStoppedOffersThreeButtonsAndTheField() {
        val a = at(FakeScene.PROMPT_RECOVERY_KEY_CHANGED, stopped = false)
        val p = a.prompt<AccountPrompt.RecoveryKeyChanged>()
        assertNull(p.stoppedLine)
        val offer = recoveryKeyChangedOffer(p)
        assertEquals(keyChangedAll, offer.buttons)
        assertTrue(offer.passwordField)
        assertNull(offer.stoppedLine)
        val lines = a.view(p)
        for (k in keyChangedAll) assertTrue(shown(k) in lines, "$k in $lines")
        assertTrue(field in lines, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN) in lines, lines.toString())
    }

    @Test
    fun theKeyChangedPromptStoppedOffersOnlyLaterUnderTheLineWithNoField() {
        val a = at(FakeScene.PROMPT_RECOVERY_KEY_CHANGED, stopped = true)
        val p = a.prompt<AccountPrompt.RecoveryKeyChanged>()
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, p.stoppedLine)
        val offer = recoveryKeyChangedOffer(p)
        assertEquals(listOf(CopyKey.RECOVERY_KEY_CHANGED_LATER), offer.buttons)
        assertFalse(offer.passwordField)
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, offer.stoppedLine)
        val lines = a.view(p)
        val body = lines.indexOf(shown(p.body))
        val line = lines.indexOf(shown(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN))
        val later = lines.indexOf(shown(CopyKey.RECOVERY_KEY_CHANGED_LATER))
        assertTrue(body in 0 until line && line < later, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF) in lines, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_KEY_CHANGED_KEEP) in lines, lines.toString())
        assertFalse(field in lines, "no password field: $lines")
    }

    @Test
    fun theKeepOperatorPromptNotStoppedOffersThreeButtonsAndTheField() {
        val a = at(FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY, stopped = false)
        val p = a.prompt<AccountPrompt.KeepOperatorRecovery>()
        assertNull(p.stoppedLine)
        val offer = keepOperatorRecoveryOffer(p)
        assertEquals(keepOperatorAll, offer.buttons)
        assertTrue(offer.passwordField)
        assertNull(offer.stoppedLine)
        val lines = a.view(p)
        for (k in keepOperatorAll) assertTrue(shown(k) in lines, "$k in $lines")
        assertTrue(field in lines, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN) in lines, lines.toString())
        assertTrue(lines.indexOf(shown(CopyKey.KEEP_OPERATOR_NOT_NOW)) < lines.indexOf(shown(CopyKey.KEEP_OPERATOR_KEEP)), lines.toString())
    }

    @Test
    fun theKeepOperatorPromptStoppedOffersOnlyNotNowUnderTheLineWithNoField() {
        val a = at(FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY, stopped = true)
        val p = a.prompt<AccountPrompt.KeepOperatorRecovery>()
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, p.stoppedLine)
        val offer = keepOperatorRecoveryOffer(p)
        assertEquals(listOf(CopyKey.KEEP_OPERATOR_NOT_NOW), offer.buttons)
        assertFalse(offer.passwordField)
        assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, offer.stoppedLine)
        val lines = a.view(p)
        val line = lines.indexOf(shown(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN))
        val notNow = lines.indexOf(shown(CopyKey.KEEP_OPERATOR_NOT_NOW))
        assertTrue(line in 0 until notNow, lines.toString())
        assertFalse(shown(CopyKey.KEEP_OPERATOR_KEEP) in lines, lines.toString())
        assertFalse(shown(CopyKey.KEEP_OPERATOR_TURN_OFF) in lines, lines.toString())
        assertFalse(field in lines, "no password field: $lines")
    }

    /** The prompts' scenes plus a request that could not be read, [withRow] and a request that could. */
    private fun alertAt(stopped: Boolean, withRow: Boolean): Pair<At, AccountPrompt.RecoveryRequest> {
        val a = at(FakeScene.PROMPT_RECOVERY_KEY_CHANGED, stopped)
        if (withRow) a.api.script.someoneAsksOperator(AppPlatform.ANDROID)
        a.api.script.requestListServed(unreadable = true)
        a.m.onSnapshot(a.api.snapshot)
        return a to a.prompt<AccountPrompt.RecoveryRequest>()
    }

    private fun At.alert(p: AccountPrompt.RecoveryRequest) = drawn { RecoveryRequestAlert(m, api.snapshot, p) {} }

    private val settings get() = UiText.ph(Placeholder.RECOVERY_SETTINGS).shown()

    @Test
    fun theUnreadableAlertNotStoppedSaysItsLineAndOffersRecoverySettings() {
        val (a, p) = alertAt(stopped = false, withRow = false)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, p.unreadableLine)
        assertTrue(p.offersRecoverySettings)
        val offer = recoveryRequestAlertOffer(p)
        assertNull(offer.stoppedLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, offer.unreadableLine)
        assertTrue(offer.recoverySettings)
        val lines = a.alert(p)
        assertTrue(shown(CopyKey.RECOVERY_REQUEST_UNREADABLE) in lines, lines.toString())
        assertTrue(settings in lines, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED) in lines, lines.toString())
    }

    @Test
    fun theUnreadableAlertStoppedSaysTheStoppedLineWithNoButtonUnderIt() {
        val (a, p) = alertAt(stopped = true, withRow = false)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, p.unreadableLine)
        assertFalse(p.offersRecoverySettings)
        val offer = recoveryRequestAlertOffer(p)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, offer.unreadableLine)
        assertFalse(offer.recoverySettings)
        val lines = a.alert(p)
        assertTrue(shown(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED) in lines, lines.toString())
        assertFalse(shown(CopyKey.RECOVERY_REQUEST_UNREADABLE) in lines, lines.toString())
        assertFalse(settings in lines, lines.toString())
    }

    @Test
    fun aRequestThatCouldBeReadKeepsItsCancelAndItsLineOnAStoppedCopy() {
        val twin = alertAt(stopped = false, withRow = true)
        val twinLines = twin.first.alert(twin.second)
        assertNull(twin.second.stoppedLine)
        assertTrue(shown(CopyKey.CANCEL) in twinLines, twinLines.toString())
        assertTrue(settings in twinLines, twinLines.toString())

        val (a, p) = alertAt(stopped = true, withRow = true)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, p.stoppedLine)
        val offer = recoveryRequestAlertOffer(p)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, offer.stoppedLine)
        val lines = a.alert(p)
        assertTrue(shown(CopyKey.CANCEL) in lines, "the Cancel stays: $lines")
        assertTrue(shown(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP) in lines, lines.toString())
        assertTrue(shown(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE) in lines, lines.toString())
        assertFalse(settings in lines, lines.toString())
    }

    @Test
    fun theScreensDrawWhatTheFunctionsSay() {
        val all = src()
        val alert = all.substringAfter("fun RecoveryRequestAlert(").substringBefore("\n}\n")
        assertTrue("recoveryRequestAlertOffer(p)" in alert, alert)
        assertTrue("offer.unreadableLine" in alert && "offer.recoverySettings" in alert && "offer.stoppedLine" in alert, alert)
        assertFalse("CopyKey.RECOVERY_REQUEST_UNREADABLE" in alert, "the line is the prompt's: $alert")
        assertTrue("CopyKey.CANCEL" in alert, alert)

        val keyChanged = all.substringAfter("is AccountPrompt.RecoveryKeyChanged ->").substringBefore("is AccountPrompt.KeepOperatorRecovery ->")
        assertTrue("recoveryKeyChangedOffer(p)" in keyChanged, keyChanged)
        assertTrue("offer.passwordField" in keyChanged && "offer.stoppedLine" in keyChanged, keyChanged)
        for (k in keyChangedAll) assertTrue("offer.buttons" in keyChanged && k.name in keyChanged, "$k: $keyChanged")

        val keep = all.substringAfter("is AccountPrompt.KeepOperatorRecovery ->").substringBefore("is AccountPrompt.ConnectionNotMade ->")
        assertTrue("keepOperatorRecoveryOffer(p)" in keep, keep)
        assertTrue("offer.passwordField" in keep && "offer.stoppedLine" in keep, keep)
        for (k in keepOperatorAll) assertTrue("offer.buttons" in keep && k.name in keep, "$k: $keep")
    }
}
