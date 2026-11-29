package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The phone's sign-out question over a copy that cannot be opened, on the first screen's kept account (signed out by
 * its server, the copy kept) and on the lock screen: the first answer's three results, a refresh while it is on its
 * way, the second answer where the sign-out cannot confirm that everything was sent, and a late answer that finds the
 * question opened again. The engine's own try and a lock that overtakes it run over the real stores
 * ([RestoredStopSavesEngineTest]).
 */
class SignOutUnopenableAnswersTest {
    private class Bed(val fake: FakeAppApi, val api: RecordingSignOutApi, val m: TrustModel)

    private fun model(fake: FakeAppApi): Bed {
        val api = RecordingSignOutApi(fake)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(fake.snapshot)
        return Bed(fake, api, m)
    }

    /** The lock screen over a copy whose opening fails. */
    private fun lockBed(): Bed {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        fake.script.jumpStopsTheCopy()
        fake.lock()
        fake.script.openingFails(true)
        return model(fake)
    }

    /** The first screen's kept account: its server signed it out, the copy kept, and its opening fails. */
    private fun keptBed(stops: Boolean = true): Bed {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        if (stops) fake.script.jumpStopsTheCopy()
        fake.script.sessionEndedByServer()
        fake.signInAgain(assertNotNull(fake.snapshot.locked))
        assertNotNull(fake.snapshot.keptSignedOut)
        fake.script.openingFails(true)
        return model(fake)
    }

    private fun keys(lines: List<io.silencelen.andvari.core.app.CopyLine>) = lines.map { it.key }

    private fun openedAsk(b: Bed, unlockTries: Boolean): Pair<SignOutAsk, SignOutCheck> {
        val ask = b.m.signOutAsk()
        ask.open()
        val c = assertNotNull(ask.check)
        assertTrue(c.unopenableCopy)
        assertEquals(unlockTries, c.unlockTriesAgain)
        assertEquals(listOf(CopyKey.SIGN_OUT_COPY_UNOPENABLE), keys(unopenableLines(c)))
        assertEquals(listOf(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, CopyKey.SIGN_OUT_UNOPENABLE_DELETE), keys(unopenableAnswers(c)))
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        return ask to c
    }

    // ---- the kept account: the three answers of the first answer, and the second ----

    @Test
    fun keptAccountTheQuestionSaysTheCopyCannotBeOpenedOverTheEntryScreen() {
        val b = keptBed()
        openedAsk(b, unlockTries = false)
        assertEquals(AppPhase.ENTRY, b.fake.snapshot.phase)
    }

    @Test
    fun keptAccountFirstAnswerFailedKeepsTheSameQuestionSaysNothingAndDeletesNothing() {
        val b = keptBed()
        val (ask, c) = openedAsk(b, unlockTries = false)
        b.api.answer = { b.fake.tryOpeningAgain(c) }
        val reads = b.api.reads
        ask.tryAgain()
        assertEquals(1, b.api.tries)
        assertSame(c, b.api.triedWith)
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertSame(c, ask.check)
        assertEquals(reads, b.api.reads, "the check is not read again")
        assertNull(b.m.saidOn(b.fake.snapshot))
        assertFalse(ask.trying)
        assertEquals(0, b.api.deletes)
        assertNotNull(b.fake.snapshot.keptSignedOut, "the copy is kept")
    }

    @Test
    fun keptAccountFirstAnswerDoneClosesTheQuestionAndDeletesNothing() {
        val b = keptBed(stops = false)
        val (ask, c) = openedAsk(b, unlockTries = false)
        b.fake.script.openingFails(false)
        b.api.answer = { b.fake.tryOpeningAgain(c) }
        ask.tryAgain()
        assertEquals(1, b.api.tries)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertFalse(ask.trying)
        assertEquals(0, b.api.deletes)
        assertEquals(AppPhase.UNLOCKED, b.fake.snapshot.phase, "the vault is open")
        assertNotNull(b.fake.content, "the copy opened, it was not deleted")
    }

    @Test
    fun keptAccountFirstAnswerStaleOpensTheQuestionAgainWithTheCheckHandedNow() {
        val b = keptBed(stops = false)
        val (ask, old) = openedAsk(b, unlockTries = false)
        b.api.answer = { PlainResult.STALE }
        val reads = b.api.reads
        ask.tryAgain()
        assertEquals(reads + 1, b.api.reads, "the check is read again")
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertNotNull(ask.check)
        assertSame(b.fake.signOutCheck(), ask.check)
        assertTrue(old.unopenableCopy)
        assertFalse(ask.trying)
        assertEquals(0, b.api.deletes)
    }

    @Test
    fun keptAccountSecondAnswerDeletesTheCopyOnceWithTheCheckOnShowAndOpensNoSecondStep() {
        val b = keptBed()
        val (ask, c) = openedAsk(b, unlockTries = false)
        ask.deleteCopy()
        assertEquals(1, b.api.deletes)
        assertSame(c, b.api.deletedWith)
        assertEquals(0, b.api.tries)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertNull(b.fake.snapshot.keptSignedOut, "the copy is deleted")
    }

    // ---- a refresh while the first answer is on its way ----

    @Test
    fun aRefreshAndASnapshotWhileTheTryIsHeldKeepTheQuestionStartNoSecondTryAndDeleteNothing() {
        val b = keptBed()
        val (ask, c) = openedAsk(b, unlockTries = false)
        val gate = CompletableDeferred<PlainResult>()
        b.api.answer = { gate.await() }
        ask.tryAgain()
        assertTrue(ask.trying)
        val reads = b.api.reads
        ask.refresh()
        b.m.onSnapshot(b.fake.snapshot)
        ask.refresh()
        assertEquals(reads, b.api.reads, "a refresh reads nothing while the try is held")
        assertSame(c, ask.check)
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertEquals(1, b.api.tries, "no second try started")
        assertEquals(0, b.api.deletes)
        assertNotNull(b.fake.snapshot.keptSignedOut)
        gate.complete(PlainResult.FAILED)
        assertFalse(ask.trying)
        ask.refresh()
        assertEquals(reads + 1, b.api.reads, "once the answer is in, a refresh reads again")
    }

    // ---- the second answer where the sign-out cannot confirm that everything was sent ----

    @Test
    fun theSecondAnswerThatCannotConfirmEverythingWasSentDeletesNothingAndAsksAgainOnBothRoads() {
        for (kept in listOf(true, false)) {
            val b = if (kept) keptBed() else lockBed()
            val (ask, _) = openedAsk(b, unlockTries = !kept)
            b.api.deleteAnswer = { PlainResult.UNSENT_NOT_CONFIRMED }
            val reads = b.api.reads
            ask.deleteCopy()
            assertEquals(1, b.api.deletes, "kept=$kept")
            assertEquals(SignOutAsk.Step.FIRST, ask.step, "the question is asked again (kept=$kept)")
            assertEquals(reads + 1, b.api.reads, "the check is read again (kept=$kept)")
            assertSame(b.fake.signOutCheck(), ask.check)
            assertTrue(assertNotNull(ask.check).unopenableCopy)
            assertEquals(listOf(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, CopyKey.SIGN_OUT_UNOPENABLE_DELETE), keys(unopenableAnswers(ask.check)))
            assertNull(b.m.saidOn(b.fake.snapshot), "nothing is said in place (kept=$kept)")
            assertFalse(ask.trying)
            if (kept) assertNotNull(b.fake.snapshot.keptSignedOut, "the copy stays") else assertNotNull(b.fake.snapshot.locked, "the copy stays")
            // The question asked again is a question: only the person's next press deletes.
            b.api.deleteAnswer = null
            ask.deleteCopy()
            assertEquals(2, b.api.deletes, "the person's second press signs out (kept=$kept)")
            assertEquals(AppPhase.ENTRY, b.fake.snapshot.phase)
        }
    }

    // ---- what a late answer does to a question opened again ----

    @Test
    fun aLateDoneClosesAQuestionTheSamePersonOpenedAgainMeanwhileAndDeletesNothing() {
        val b = keptBed()
        val (ask, first) = openedAsk(b, unlockTries = false)
        val gate = CompletableDeferred<PlainResult>()
        b.api.answer = { gate.await() }
        ask.tryAgain()
        ask.close()
        ask.open()
        assertEquals(SignOutAsk.Step.FIRST, ask.step, "the question stands again")
        assertTrue(assertNotNull(ask.check).unopenableCopy)
        assertTrue(first.unopenableCopy)
        gate.complete(PlainResult.DONE)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step, "today the answer of the first try closes the question opened afterwards")
        assertFalse(ask.trying)
        assertEquals(0, b.api.deletes)
        assertNotNull(b.fake.snapshot.keptSignedOut, "nothing is deleted")
    }
}
