package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" over a copy stopped at a jump of the server's change counter, over the fake: the question draws
 * the shared code's check in its order, only the person's confirmation of that check forgets, and a check that no longer
 * holds forgets nothing and is read anew.
 */
class RestoredStopForgetQuestionTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        val instance: InstanceSnapshot get() = assertNotNull(api.snapshot.instance)
    }

    private fun unlocked(): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m)
    }

    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty())
    }

    /** A login saved while the server does not answer: it waits on this computer. */
    private fun At.savedOffline(name: String) {
        val c = assertNotNull(api.fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun At.lock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    private fun At.checked(): ForgetServerCheck = assertNotNull(m.forgetCheck(instance), "the check")

    private fun partsOf(check: ForgetServerCheck, contentOpen: Boolean): List<Any> =
        forgetParts(check, contentOpen).map { if (it is ForgetPart.Said) it.line.key else it }

    private fun shownAs(key: CopyKey): String = UiText.of(key).shown()

    private val backupLabel get() = UiText.ph(Placeholder.EXPORT_BACKUP).shown()

    private fun At.question(): List<String> {
        val d = RestoreTestKit.Drawn { ForgetServerQuestion(m, instance) {} }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** What the question draws of the check, in the order drawn. */
    private fun At.drawnOfTheCheck(): List<String> {
        val check = checked()
        val said = listOfNotNull(check.restoredLine, check.countLine).map { UiText.of(it).shown() }
        val all = said + backupLabel
        return question().filter { it in all }
    }

    @Test
    fun openWithChangesWaitingDrawsTheLineThenTheBackupThenTheCountLast() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val check = a.checked()
        assertTrue(check.needsConfirmation)
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_SAVES_FORGET, ForgetPart.Backup, CopyKey.RESTORED_UNSENT_ONE), partsOf(check, contentOpen = true))
        assertEquals(
            listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET), backupLabel, UiText.of(assertNotNull(check.countLine)).shown()),
            a.drawnOfTheCheck(),
        )
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
    }

    /**
     * Another account's copy held at this server is stopped and this account's is not, its vault open with changes
     * waiting: the line over the backup, the backup, then that the count cannot be told; with the content shut the line
     * that points at the backup is not drawn. Locked: the stop's own line and no backup, as before.
     */
    @Test
    fun anotherAccountsStoppedCopyBesideTheOpenVaultDrawsTheBackupUnderItsOwnLine() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.savedOffline("Mail")
        a.api.script.anotherAccountStoppedAtServer = true
        val check = a.checked()
        assertTrue(check.restoredStop, "the other account's copy is stopped")
        assertNull(check.unsentChanges, "cannot be told")
        assertTrue(check.backupOffered)
        assertEquals(
            listOf<Any>(CopyKey.FORGET_UNSENT_KEEP_BACKUP, ForgetPart.Backup, CopyKey.FORGET_SERVER_UNSENT_UNKNOWN),
            partsOf(check, contentOpen = true),
        )
        assertEquals(listOf<Any>(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN), partsOf(check, contentOpen = false), "no line over a way that is not drawn")
        assertEquals(
            listOf(shownAs(CopyKey.FORGET_UNSENT_KEEP_BACKUP), backupLabel, shownAs(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN)),
            a.drawnOfTheCheck(),
        )
        a.lock()
        val locked = a.checked()
        assertFalse(locked.backupOffered)
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.FORGET_SERVER_UNSENT_UNKNOWN), partsOf(locked, contentOpen = true))
    }

    @Test
    fun openWithNothingWaitingDrawsTheLineAndTheBackupAndNoCount() {
        val a = unlocked()
        a.stop()
        val check = a.checked()
        assertNull(check.countLine)
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_SAVES_FORGET, ForgetPart.Backup), partsOf(check, contentOpen = true))
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET), backupLabel), a.drawnOfTheCheck())
    }

    @Test
    fun lockedDrawsTheLineThenThatItCannotBeCountedAndNoBackup() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        a.lock()
        val check = a.checked()
        assertTrue(check.needsConfirmation)
        val expected = listOf<Any>(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_UNKNOWN)
        assertEquals(expected, partsOf(check, contentOpen = true), "whatever the content")
        assertEquals(expected, partsOf(check, contentOpen = false))
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET), shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN)), a.drawnOfTheCheck())
        assertFalse(backupLabel in a.question())
    }

    @Test
    fun theQuestionLeftUnansweredForgetsNothing() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val check = a.checked()
        a.question()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertTrue(assertNotNull(a.api.instance.forgetServerCheck(a.instance)).needsConfirmation, "still stopped, still asked")
        assertEquals(check, a.api.instance.forgetServerCheck(a.instance))
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isNotEmpty())
    }

    @Test
    fun theConfirmationOfTheCheckForgetsAndIsAPersonsOwnEnd() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val check = a.checked()
        var answered: PlainResult? = null
        a.m.forgetServerConfirmed(check) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.DONE, answered)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertNull(a.m.said.value, "nothing said")
    }

    @Test
    fun aLockBetweenTheCheckAndTheConfirmationAnswersStaleForgetsNothingAndShowsTheNewCheck() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.stop()
        val old = a.checked()
        a.lock()
        var answered: PlainResult? = null
        a.m.forgetServerConfirmed(old) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.STALE, answered)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase, "nothing is forgotten")
        assertNull(a.m.said.value, "nothing said")
        val now = a.checked()
        assertNotSame(old, now)
        assertTrue(now.needsConfirmation, "the copy is still there and still stopped")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, now.countLine?.key, "the question shows the new check")
        assertEquals(listOf(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET), shownAs(CopyKey.RESTORED_UNSENT_UNKNOWN)), a.drawnOfTheCheck())
        // And the new check, confirmed, does forget.
        a.m.forgetServerConfirmed(now)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    @Test
    fun theTwinNotStoppedOffersTheBackupUnderItsOwnLineAndItsConfirmationForgets() {
        val a = unlocked()
        a.savedOffline("Bank")
        val check = a.checked()
        assertTrue(check.needsConfirmation, "a change waits")
        assertFalse(check.restoredStop)
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check.restoredLine?.key?.name)
        assertTrue(check.backupOffered, "open: the way to the backup file")
        fun names(contentOpen: Boolean) = partsOf(check, contentOpen).map { if (it is CopyKey) it.name else it }
        assertEquals(listOf<Any>("FORGET_UNSENT_KEEP_BACKUP", ForgetPart.Backup, "RESTORED_UNSENT_ONE"), names(contentOpen = true))
        assertEquals(listOf<Any>("RESTORED_UNSENT_ONE"), names(contentOpen = false), "its line goes only with the way to the file")
        val lines = a.question()
        assertFalse(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET) in lines, "not the stopped copy's line")
        assertEquals(
            listOf(UiText.of(assertNotNull(check.restoredLine)).shown(), backupLabel, UiText.of(assertNotNull(check.countLine)).shown()),
            a.drawnOfTheCheck(),
        )
        var answered: PlainResult? = null
        a.m.forgetServerConfirmed(check) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.DONE, answered)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    @Test
    fun theCopyStoppingAfterTheCheckWasReadSaysNothingForgetsNothingAndAnswersNotConfirmed() {
        val a = unlocked()
        val before = a.m.forgetCheck(a.instance)
        assertTrue(before == null || !before.needsConfirmation, "not stopped when read")
        a.stop()
        var answered: PlainResult? = null
        a.m.forgetServer(a.instance) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, answered)
        assertNull(a.m.said.value, "nothing said")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing forgotten")
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isNotEmpty(), "the copy is kept, still stopped")
        val now = a.checked()
        assertTrue(now.needsConfirmation, "read anew, the check asks")
        assertEquals(shownAs(CopyKey.RESTORED_KEEP_SAVES_FORGET), a.drawnOfTheCheck().first(), "the question draws the check's lines")
    }

    @Test
    fun theTwinNotStoppedForgetsAtOnceAndAnswersDone() {
        val a = unlocked()
        var answered: PlainResult? = null
        a.m.forgetServer(a.instance) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.DONE, answered)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertNull(a.m.said.value, "what was said before: nothing")
    }

    @Test
    fun aFailingAnswerThatIsNotTheQuestionsIsStillSaid() {
        val a = unlocked()
        a.api.script.forceNext(PlainResult.FAILED)
        var answered: PlainResult? = null
        a.m.forgetServer(a.instance) { answered = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.FAILED, answered)
        assertNotNull(a.m.said.value, "a real failure is said")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
    }

    @Test
    fun bothFormsOfTheQuestionStayUpUntilTheAnswerAndThePlainFormReadsTheCheckAnewOnNotConfirmed() {
        val entry = File("src/main/kotlin").walkTopDown().first { it.name == "EntryScreens.kt" }.readText()
        val question = entry.substringAfter("fun ForgetServerQuestion(").substringBefore("\n}\n")
        val plain = question.substringBefore("return\n")
        val withCheck = question.substringAfter("return\n")
        assertTrue(plain.contains("confirmFirst = true"), "plain form stays up")
        assertTrue(withCheck.contains("confirmFirst = true"), "form with the check stays up")
        assertTrue(plain.contains("model.forgetServer(instance) {"), "plain form takes the answer")
        assertTrue(plain.contains("PlainResult.UNSENT_NOT_CONFIRMED) reread++ else close()"), "plain form reads the check anew")
    }

    @Test
    fun theSignOutSentenceIsNeverSaidForAForgettingThatNeededItsConfirmation() {
        val a = unlocked()
        a.stop()
        a.m.forgetServer(a.instance)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "the plain call forgets nothing over a stopped copy")
        val said = a.m.said.value?.text?.shown()
        assertNotEquals(shownAs(CopyKey.UNSENT_NOT_CONFIRMED), said)
        assertNotEquals(UiText.ph(Placeholder.SWITCH_UNSENT_NOT_CONFIRMED).shown(), said)
    }
}
