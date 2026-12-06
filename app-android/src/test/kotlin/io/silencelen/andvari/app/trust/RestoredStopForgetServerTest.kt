package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" over a copy stopped at a jump of the server's change counter asks as the sign-out does: the
 * question about the backup file, the way to the backup screen while the vault is open, and what goes with the copy;
 * only the person's confirmation of the check forgets, and the person's end is marked only as that call goes out.
 */
class RestoredStopForgetServerTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val (api, m) = at(FakeScene.LOCKED)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun FakeAppApi.stops(m: TrustModel) {
        script.jumpStopsTheCopy()
        m.onSnapshot(snapshot)
    }

    /** A login saved while the server does not answer: one more change waits on this phone. */
    private fun FakeAppApi.offlineSave(name: String) {
        val c = assertNotNull(fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun FakeAppApi.check(): ForgetServerCheck = assertNotNull(instance.forgetServerCheck(assertNotNull(snapshot.instance)))

    private fun FakeAppApi.stoppedHere(): Boolean = assertNotNull(snapshot.account).restoredStop.isNotEmpty()

    private fun keys(check: ForgetServerCheck): List<CopyKey> = forgetCheckLines(check).first.map { it.key }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun openWithChangesWaitingTheLineThenTheBackupThenTheCountLastAndTheBackupIsOffered() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        val check = api.check()
        assertTrue(check.needsConfirmation)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_ONE), keys(check), "the count line is last")
        assertTrue(forgetCheckLines(check).second, "the backup is offered under the first line")
    }

    @Test
    fun withSeveralChangesWaitingTheCountLineIsTheManyLineAfterTheFirst() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.offlineSave("Cafe")
        api.stops(m)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_MANY), keys(api.check()))
    }

    @Test
    fun openWithNothingWaitingThereIsNoCountLine() {
        val (api, m) = unlocked()
        api.stops(m)
        val check = api.check()
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET), keys(check))
        assertTrue(forgetCheckLines(check).second)
    }

    @Test
    fun lockedTheLineThenThatItCannotBeCountedAndNoBackup() {
        val (api, m) = unlocked()
        api.stops(m)
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val check = api.check()
        assertTrue(check.needsConfirmation)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_UNKNOWN), keys(check))
        assertFalse(forgetCheckLines(check).second, "no backup while the vault is shut")
    }

    @Test
    fun theQuestionLeftUnansweredDeletesNothingAndEndsNothing() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        val first = api.check()
        assertTrue(first === api.check(), "read again while the question is up: the same check while it holds")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertTrue(api.stoppedHere())
        assertEquals(1, first.unsentChanges, "the waiting change is still here")
        assertEquals(Placeholder.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "no end of the person's was marked")
    }

    @Test
    fun theConfirmationOfTheCheckForgetsAndMarksThePersonsEnd() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), api.check()) { notConfirmed++ }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertEquals(0, notConfirmed)
        assertEquals(Placeholder.PERSON_ENDED_OVERTOOK, m.overtookWords(api.snapshot))
    }

    @Test
    fun theWayWithNoCheckOverAStoppedCopyForgetsNothingAndLeavesNoMark() {
        val (api, m) = unlocked()
        api.stops(m)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), null) { notConfirmed++ }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing is forgotten")
        assertTrue(api.stoppedHere())
        assertEquals(1, notConfirmed, "the question is shown again")
        assertEquals(Placeholder.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the end was not marked where nothing ended")
    }

    @Test
    fun anUnlockBetweenTheCheckAndTheConfirmationAnswerStaleDeletesNothingAndShowsTheNewCheck() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        api.lock()
        m.onSnapshot(api.snapshot)
        val old = api.check()
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        var shown: ForgetServerCheck? = null
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), old) { shown = api.check() }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing is forgotten")
        assertTrue(api.stoppedHere())
        assertNotSame(old, shown)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_ONE), keys(assertNotNull(shown)))
        assertTrue(forgetCheckLines(assertNotNull(shown)).second)
        assertEquals(Placeholder.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot))
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), shown) { }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the new check, confirmed, forgets")
    }

    @Test
    fun aStaleAnswerAfterAnUnlockBetweenSaysTheOutOfDateLineAndShowsTheQuestionAgain() {
        val (api, m) = unlocked()
        api.stops(m)
        api.lock()
        m.onSnapshot(api.snapshot)
        val old = api.check()
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), old) { notConfirmed++ }
        assertEquals(1, notConfirmed, "the question is shown again")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing is forgotten")
        assertNotNull(api.snapshot.instance, "the server is still kept")
        val said = assertNotNull(m.wordsFor(io.silencelen.andvari.core.app.PlainResult.STALE))
        assertEquals(said.shown(), m.saidOn(api.snapshot)?.text?.shown())
    }

    @Test
    fun aLockBetweenTheCheckAndTheConfirmationAnswersStaleDeletesNothingAndShowsTheNewCheck() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        val old = api.check()
        assertTrue(forgetCheckLines(old).second)
        api.lock()
        m.onSnapshot(api.snapshot)
        var shown: ForgetServerCheck? = null
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), old) { shown = api.check() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "nothing is forgotten")
        assertTrue(api.check().needsConfirmation, "the stop still holds")
        assertNotSame(old, shown)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_UNKNOWN), keys(assertNotNull(shown)))
        assertFalse(forgetCheckLines(assertNotNull(shown)).second)
    }

    @Test
    fun aCopyThatIsNotStoppedForgetsAtOnceAsBeforeAndAsksNothingNew() {
        val (api, m) = unlocked()
        val check = api.check()
        assertFalse(check.needsConfirmation)
        assertEquals(emptyList(), forgetCheckLines(check).first)
        assertFalse(forgetCheckLines(check).second)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), check) { notConfirmed++ }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertEquals(0, notConfirmed)
        assertEquals(Placeholder.PERSON_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the end is marked as before")
        assertEquals(emptyList(), forgetCheckLines(null).first)
    }

    @Test
    fun aCopyThatIsNotStoppedWithAChangeWaitingOffersTheBackupUnderItsOwnLineOnlyWithTheWayToIt() {
        val (api, _) = unlocked()
        api.offlineSave("Shop")
        val check = api.check()
        assertFalse(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertEquals(listOf("FORGET_UNSENT_KEEP_BACKUP", "RESTORED_UNSENT_ONE"), keys(check).map { it.name }, "its line first, the count last")
        assertTrue(forgetCheckLines(check).second, "the backup is offered under the first line")
        val shut = forgetCheckLines(check, contentOpen = false)
        assertEquals(listOf("RESTORED_UNSENT_ONE"), shut.first.map { it.key.name }, "no line over a way that is not drawn")
        assertFalse(shut.second)
    }

    /**
     * Another account's copy held at this server is stopped and this phone's account's is not, its vault open with
     * changes waiting: the line over the backup, offered under it, then that the count cannot be told; with the content
     * shut the line that points at the backup is not drawn. Locked: the stop's own line and no backup, as before.
     */
    @Test
    fun anotherAccountsStoppedCopyBesideTheOpenVaultOffersTheBackupUnderItsOwnLine() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.offlineSave("Mail")
        api.script.anotherAccountStoppedAtServer = true
        val check = api.check()
        assertTrue(check.restoredStop, "the other account's copy is stopped")
        assertNull(check.unsentChanges, "cannot be told")
        assertEquals(listOf("FORGET_UNSENT_KEEP_BACKUP", "FORGET_SERVER_UNSENT_UNKNOWN"), keys(check).map { it.name }, "its line first, the count last")
        assertTrue(forgetCheckLines(check).second, "the backup is offered under the first line")
        val shut = forgetCheckLines(check, contentOpen = false)
        assertEquals(listOf("FORGET_SERVER_UNSENT_UNKNOWN"), shut.first.map { it.key.name }, "no line over a way that is not drawn")
        assertFalse(shut.second)
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val locked = api.check()
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.FORGET_SERVER_UNSENT_UNKNOWN), keys(locked))
        assertFalse(forgetCheckLines(locked).second)
    }

    @Test
    fun aForgettingTheQuestionTakesBackSaysNothingAndShowsTheQuestionAgain() {
        val (api, m) = unlocked()
        api.stops(m)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), null) { notConfirmed++ }
        assertNull(m.saidOn(api.snapshot), "nothing is said about a forgetting that did not go out")
        assertEquals(1, notConfirmed, "the question is shown again")
        assertNotNull(api.snapshot.instance, "the server is still kept")
        assertTrue(api.stoppedHere())
    }

    @Test
    fun aCopyThatIsNotStoppedSaysAfterTheForgettingWhatItSaidBefore() {
        val (api, m) = unlocked()
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), null) { notConfirmed++ }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertEquals(0, notConfirmed)
        assertEquals(m.wordsFor(io.silencelen.andvari.core.app.PlainResult.DONE)?.shown(), m.saidOn(api.snapshot)?.text?.shown())
        assertEquals(Placeholder.PERSON_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the end is marked as before")
    }

    @Test
    fun aRefusalThatIsNotTheQuestionsIsStillSaid() {
        val (api, m) = unlocked()
        api.script.forceNext(io.silencelen.andvari.core.app.PlainResult.FAILED)
        var notConfirmed = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), null) { notConfirmed++ }
        val expected = assertNotNull(m.wordsFor(io.silencelen.andvari.core.app.PlainResult.FAILED))
        assertEquals(expected.shown(), assertNotNull(m.saidOn(api.snapshot)).text.shown())
        assertEquals(0, notConfirmed)
    }

    @Test
    fun theButtonReadsTheCheckAnewEachTimeTheQuestionIsDrawn() {
        val button = src("EntryScreens.kt").substringAfter("internal fun ForgetServerButton(").substringBefore("\n}\n")
        val line = button.lines().single { "forgetServerCheck(instance)" in it }
        assertFalse("remember(" in line, "the check is not kept from an earlier drawing: $line")
    }

    @Test
    fun theButtonDrawsTheLinesFromTheCheckItReadsAndConfirmsThatCheck() {
        val button = src("EntryScreens.kt").substringAfter("internal fun ForgetServerButton(").substringBefore("\n}\n")
        assertTrue("forgetCheckLines(check, " in button && "model.api.instance.forgetServerCheck(instance)" in button)
        assertTrue("lines.forEachIndexed" in button && "ExportKind.BACKUP" in button)
        assertTrue("model.forgetServerRoad(instance, check)" in button)
        assertNull(Regex("""personEnds\(\)""").find(button), "the end is marked in the road, not before the question is answered")
    }
}
