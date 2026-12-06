package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An app interface that counts the two calls a sign-out over a copy that cannot be opened can make, and answers the
 * first as the case sets; everything else is [inner]'s own.
 */
internal class RecordingSignOutApi(private val inner: AppApi) : AppApi by inner {
    var tries = 0
    var deletes = 0
    var triedWith: SignOutCheck? = null
    var deletedWith: SignOutCheck? = null

    /** What [tryOpeningAgain] does; the case sets it. */
    var answer: suspend () -> PlainResult = { PlainResult.FAILED }

    /** What [signOutConfirmed] answers instead of the inner one's own, where the case sets it. */
    var deleteAnswer: (suspend () -> PlainResult)? = null

    /** How many times the check was read. */
    var reads = 0

    override fun signOutCheck(): SignOutCheck? {
        reads++
        return inner.signOutCheck()
    }

    override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
        tries++
        triedWith = check
        return answer()
    }

    override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
        deletes++
        deletedWith = check
        return deleteAnswer?.invoke() ?: inner.signOutConfirmed(check)
    }
}

/**
 * The phone's sign-out question over a copy of the vault that cannot be opened: the shared code's line and its two
 * answers, the first one trying again (or leading to the unlock where the phone is locked), the second one deleting
 * the copy; and the ordinary question over any other copy unchanged. Here the stand-in's locked road and the ordinary
 * twins; the roads where the first answer calls the engine run over the real stores
 * ([RestoredStopSavesEngineTest]).
 */
class SignOutUnopenableCopyTest {
    private class Bed(val fake: FakeAppApi, val api: RecordingSignOutApi, val m: TrustModel)

    private fun bed(opening: Boolean, stops: Boolean = true): Bed {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.OPENED_OTHER_INSTANCE)
        if (stops) fake.script.jumpStopsTheCopy()
        fake.lock()
        fake.script.openingFails(opening)
        val api = RecordingSignOutApi(fake)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(fake.snapshot)
        return Bed(fake, api, m)
    }

    private fun keys(lines: List<io.silencelen.andvari.core.app.CopyLine>) = lines.map { it.key }

    // ---- 1. locked: the first answer is the unlock ----

    @Test
    fun lockedTheQuestionSaysTheCopyCannotBeOpenedAndTheFirstAnswerClosesItWithNoCall() {
        val b = bed(opening = true)
        val ask = b.m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertTrue(check.unlockTriesAgain)
        assertEquals(listOf(CopyKey.SIGN_OUT_COPY_UNOPENABLE), keys(unopenableLines(check)))
        assertEquals(listOf(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, CopyKey.SIGN_OUT_UNOPENABLE_DELETE), keys(unopenableAnswers(check)))
        assertEquals(emptyList(), restoredLines(check))
        assertEquals(emptyList(), caughtLoginsLines(check, true, 0))
        assertFalse(ask.offersBackup)
        ask.tryAgain()
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertEquals(AppPhase.LOCKED, b.fake.snapshot.phase)
        assertEquals(0, b.api.tries, "the unlock is the try")
        assertEquals(0, b.api.deletes)
        assertFalse(ask.trying)
    }

    // ---- 3. the second answer ----

    @Test
    fun theSecondAnswerSignsOutOnceWithTheCheckOnShowAndOpensNoSecondStep() {
        val b = bed(opening = true)
        val ask = b.m.signOutAsk()
        ask.open()
        val shown = assertNotNull(ask.check)
        ask.deleteCopy()
        assertEquals(1, b.api.deletes)
        assertSame(shown, b.api.deletedWith)
        assertNotSame(SignOutAsk.Step.SECOND, ask.step)
        assertEquals(AppPhase.ENTRY, b.fake.snapshot.phase)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
    }

    // ---- 7. the switch's double press ----

    @Test
    fun aPressOfConfirmOverTheUnopenableCheckDoesNothingAndASecondOneToo() {
        val b = bed(opening = true)
        val ask = b.m.signOutAsk()
        ask.open()
        repeat(2) {
            ask.confirm()
            assertEquals(SignOutAsk.Step.FIRST, ask.step)
        }
        assertEquals(0, b.api.deletes)
        assertEquals(0, b.api.tries)
        assertEquals(AppPhase.LOCKED, b.fake.snapshot.phase)
    }

    // ---- 8. the ordinary question is unchanged ----

    @Test
    fun overAStoppedCopyThatOpensTheQuestionIsTheOrdinaryOneAndTheTwoAnswersCallNothing() {
        val b = bed(opening = false)
        val ask = b.m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertFalse(check.unopenableCopy)
        assertEquals(listOf(UiText.of(CopyKey.RESTORED_KEEP_SAVES).shown()), restoredLines(check).map { it.shown() })
        assertEquals(emptyList(), unopenableLines(check))
        assertEquals(emptyList(), unopenableAnswers(check))
        ask.tryAgain()
        ask.deleteCopy()
        assertEquals(0, b.api.tries)
        assertEquals(0, b.api.deletes)
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertFalse(ask.trying)
        ask.confirm()
        assertEquals(SignOutAsk.Step.SECOND, ask.step, "locked, it cannot count what waits: the second step, as before")
        ask.confirm()
        assertEquals(1, b.api.deletes, "the second step signs out as before")
        assertEquals(AppPhase.ENTRY, b.fake.snapshot.phase)
    }

    @Test
    fun overACopyThatIsNotStoppedAndOpensTheQuestionIsThePlainSignOutAndTheTwoAnswersCallNothing() {
        val b = bed(opening = false, stops = false)
        val ask = b.m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertFalse(check.unopenableCopy)
        assertEquals(emptyList(), restoredLines(check))
        assertEquals(emptyList(), unopenableLines(check))
        assertEquals(emptyList(), unopenableAnswers(check))
        ask.tryAgain()
        ask.deleteCopy()
        assertEquals(0, b.api.tries)
        assertEquals(0, b.api.deletes)
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertNull(b.m.saidOn(b.fake.snapshot))
    }

    @Test
    fun noCheckAtAllHasNoLinesAndNoAnswers() {
        assertEquals(emptyList(), unopenableLines(null))
        assertEquals(emptyList(), unopenableAnswers(null))
    }

    // ---- 9. the drawing, read as text ----

    @Test
    fun theUnopenableQuestionDrawsItsLineAndItsTwoAnswersAndNothingOfTheOrdinaryQuestion() {
        val src = File("src/main/kotlin/io/silencelen/andvari/app/trust/SignOutConfirm.kt").readText()
        val drawn = src.substringAfter("internal fun UnopenableSignOutConfirm(").substringBefore("\n}\n")
        assertTrue(drawn.isNotBlank() && "unopenableLines(" in drawn && "unopenableAnswers(" in drawn, "it draws the two helpers")
        for (other in listOf("restoredLines", "caughtLoginsLines", "UnsentLines", "body", "warning", "Placeholder.SIGN_OUT)", "EXPORT_BACKUP")) {
            assertFalse(other in drawn, "it draws nothing of the ordinary question: $other")
        }
        assertTrue("ask.tryAgain()" in drawn && "ask.deleteCopy()" in drawn && "!ask.trying" in drawn && "ask.close()" in drawn)
        assertTrue("UnopenableSignOutConfirm(" in src.substringAfter("internal fun SignOutConfirm(").substringBefore("\n}\n"), "the first step draws it")
    }
}
