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
        // Over a stopped copy every caught login stays, whoever's it is: the count of the account's own does not matter.
        for (own in listOf(0, 1, 3, null)) {
            assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT), caughtLoginsLines(check, true, own).map { keyOf(it) }, "own: $own")
        }
    }

    @Test
    fun theQuestionDrawsNoLineOverAStoppedCopyWithAnEmptyQueue() {
        assertEquals(emptyList(), caughtLoginsLines(checkOf(true), false, 0))
    }

    /**
     * Over a copy that is not stopped the sign-out deletes the account's own caught logins, so the question says how
     * many are lost: one, more, or that the phone can't tell. None of its own: nothing is said. No check: nothing.
     */
    @Test
    fun theQuestionSaysWhatIsLostOverACopyThatIsNotStoppedWithACaughtLogin() {
        val check = checkOf(false)
        assertTrue(restoredLines(check).isEmpty())
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE), caughtLoginsLines(check, true, 1).map { keyOf(it) })
        val many = caughtLoginsLines(check, true, 3)
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY), many.map { keyOf(it) })
        assertEquals(listOf("3"), assertIs<UiText.Ph>(many.single()).args)
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_UNKNOWN), caughtLoginsLines(check, true, null).map { keyOf(it) })
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_UNKNOWN), caughtLoginsLines(check, false, null).map { keyOf(it) }, "can't tell, whatever the plain read gave")
        assertEquals(emptyList(), caughtLoginsLines(check, true, 0), "another account's only: they stay, nothing to say")
        assertEquals(emptyList(), caughtLoginsLines(null, true, 2))
    }

    /** What the question reads of this account's caught logins: null where the queue can't be read, so it says it can't tell. */
    @Test
    fun aQueueThatCannotBeReadIsCountedAsCantTell() {
        val check = assertNotNull(checkOf(false))
        val base = kotlin.io.path.createTempDirectory("andvari-cant-tell").toFile()
        File(base, "save-queue").mkdirs()
        File(base, "save-queue/entries").writeText("not a directory")
        assertEquals(null, caughtLoginsWaiting(AndroidSaveQueue(File(base, "save-queue")), check))
        val empty = kotlin.io.path.createTempDirectory("andvari-none-waiting").toFile()
        assertEquals(0, caughtLoginsWaiting(AndroidSaveQueue(File(empty, "save-queue")), check))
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
