package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.autofill.AutofillSave
import io.silencelen.andvari.app.autofill.caughtWords
import io.silencelen.andvari.app.autofill.copyIsStopped
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the phone says about a login caught while filling in a form: on a stopped copy it is saved only after signing
 * out and in again, and the sign-out's question says where caught logins stand when the phone holds one.
 */
class CaughtLoginsOnAStoppedCopyTest {
    private fun keyOf(t: UiText): Placeholder = assertIs<UiText.Ph>(t).placeholder

    private fun checkOf(stopped: Boolean): SignOutCheck? {
        val api: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        if (stopped) {
            api.script.jumpStopsTheCopy()
            m.onSnapshot(api.snapshot)
        }
        return api.signOutCheck()
    }

    @Test
    fun aCaughtLoginOnAStoppedCopyHasTheStoppedCopyLine() {
        assertEquals(Placeholder.SAVE_QUEUED_COPY_STOPPED, keyOf(caughtWords(AutofillSave.Outcome.QUEUED, true)))
    }

    @Test
    fun aCaughtLoginOnACopyThatIsNotStoppedHasTheLineItAlwaysHad() {
        assertEquals(Placeholder.SAVE_QUEUED, keyOf(caughtWords(AutofillSave.Outcome.QUEUED, false)))
    }

    @Test
    fun everyOtherOutcomeHasItsOwnLineStoppedOrNot() {
        val own = mapOf(
            AutofillSave.Outcome.NOT_SIGNED_IN to Placeholder.SAVE_NOT_SIGNED_IN,
            AutofillSave.Outcome.NOT_NOW to Placeholder.SAVE_NOT_NOW,
            AutofillSave.Outcome.REFUSED to Placeholder.SAVE_REFUSED,
        )
        assertEquals(setOf(AutofillSave.Outcome.QUEUED) + own.keys, AutofillSave.Outcome.entries.toSet(), "no member was added")
        for ((o, k) in own) for (stopped in listOf(true, false)) assertEquals(k, keyOf(caughtWords(o, stopped)), "$o, stopped=$stopped")
    }

    @Test
    fun theQuestionDrawsItsLineOverAStoppedCopyWithACaughtLogin() {
        val check = checkOf(true)
        assertTrue(restoredLines(check).isNotEmpty(), "the copy is stopped")
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT), caughtLoginsLines(check, true).map { keyOf(it) })
    }

    @Test
    fun theQuestionDrawsNoLineOverAStoppedCopyWithAnEmptyQueue() {
        assertEquals(emptyList(), caughtLoginsLines(checkOf(true), false))
    }

    @Test
    fun theQuestionDrawsNoLineOverACopyThatIsNotStoppedWithACaughtLogin() {
        val check = checkOf(false)
        assertTrue(restoredLines(check).isEmpty())
        assertEquals(emptyList(), caughtLoginsLines(check, true))
        assertEquals(emptyList(), caughtLoginsLines(null, true))
    }

    @Test
    fun aCopyThatIsNotStoppedIsNotReadAsStopped() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        assertFalse(copyIsStopped(api))
    }

    @Test
    fun theTwoNewLinesHaveWordsWithNoSlotAndDifferFromEachOtherAndFromTheOldOne() {
        val a = assertNotNull(Placeholder.SAVE_QUEUED_COPY_STOPPED.words)
        val b = assertNotNull(Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT.words)
        val old = assertNotNull(Placeholder.SAVE_QUEUED.words)
        for (w in listOf(a, b)) assertFalse('{' in w, "no slot")
        assertNotEquals(a, b)
        assertNotEquals(a, old)
        assertNotEquals(b, old)
    }

    @Test
    fun theQuestionsLineStandsAfterTheBackupButtonAndBeforeTheBodyInBothPlaces() {
        fun src(f: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$f").readText()
        val first = src("SignOutConfirm.kt").substringAfter("SignOutAsk.Step.FIRST -> AlertDialog(").substringBefore("SignOutAsk.Step.SECOND ->")
        val button = first.indexOf("Second(UiText.ph(Placeholder.EXPORT_BACKUP)")
        val line = first.indexOf("caughtLoginsLines(ask.check,")
        assertTrue(button in 0 until line, "after the backup button")
        assertTrue(line < first.indexOf("body?.let { Say(it) }"), "before the body")
        val switch = src("LinksScreens.kt")
        val at = switch.indexOf("caughtLoginsLines(ask.check,")
        assertTrue(at > switch.indexOf("for (line in restoredLines(ask.check))") && at < switch.indexOf("UnsentLines(ask, s)", at - 400), "the switch's screen too")
    }
}
