package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out over this phone's copy that cannot be opened (an opening of it failed and no vault has opened since): the
 * confirmation says the shared code's one line and offers two answers. The first tries the opening again, or, where the
 * phone is locked and holds no keys, leads back to the lock screen, whose unlock is the try; the second deletes the copy
 * at once. The stand-in plays the locked road and the ordinary question; the real engine plays the dead end of a sign-in,
 * where the keys are held and the engine itself tries the opening again.
 */
class IphoneUnopenableAskTest {
    private val crypto = createCryptoProvider()
    private val working = IphoneText.ph(IphonePlaceholder.WORKING).shown()

    /**
     * Any app interface counted as [Ends] counts the stand-in: the two answers and the check's reads, held ([hold]) or
     * thrown into ([throwNext]). [tryAnswer] and [confirmAnswer], where set, are handed in place of the engine's answer
     * (the engine is not called); [checkNow], where set, is the check handed in place of the engine's.
     */
    private class Counted(val inner: AppApi) : AppApi by inner {
        private val calls = HashMap<String, Int>()
        var hold: CompletableDeferred<Unit>? = null
        var throwNext: Throwable? = null
        var tryAnswer: PlainResult? = null
        var confirmAnswer: PlainResult? = null
        var checkNow: SignOutCheck? = null

        fun count(name: String): Int = calls[name] ?: 0

        fun release() {
            val h = hold
            hold = null
            h?.complete(Unit)
        }

        private suspend fun pass(name: String) {
            calls[name] = count(name) + 1
            throwNext?.let {
                throwNext = null
                throw it
            }
            hold?.await()
        }

        override fun signOutCheck(): SignOutCheck? {
            calls["check"] = count("check") + 1
            return checkNow ?: inner.signOutCheck()
        }

        override suspend fun signOut(): PlainResult {
            pass("signOut")
            return inner.signOut()
        }

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            pass("signOut")
            return confirmAnswer ?: inner.signOutConfirmed(check)
        }

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            pass("tryOpening")
            return tryAnswer ?: inner.tryOpeningAgain(check)
        }
    }

    // ---- the stand-in ----

    /** The stand-in, its copy stopped at a jump of the server's counter where [stopped], a change unsent where [unsent], locked, and its copy cannot be opened where [unopenable]. */
    private fun standIn(stopped: Boolean, unsent: Boolean, unopenable: Boolean = true, crashes: Crashes = Crashes()): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(FakeScene.VAULTS))
        if (unsent) api.fake.offlineSave("Bank")
        if (stopped) api.fake.script.jumpStopsTheCopy()
        api.fake.lock()
        api.fake.script.openingFails(unopenable)
        return api to model(api, crashes)
    }

    private val shapes = listOf(false to false, true to false, false to true, true to true)

    // ---- the real engine ----

    /** The engine's dead end, the copy's file name, and [heal], which lets the file open again. */
    private class DeadEnd(val e: Env, val name: String, val heal: () -> Unit)

    /** A sign-in whose opening of the stopped copy fails (its mark cannot be read): signed in, keys held, no vault. */
    private fun signInDeadEnd(): DeadEnd = runBlocking {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(first.app.content).saveLogin(null, login("Unsent"), null))
        first.app.lock()
        first.writeMark()
        first.server.down = false
        val name = first.cacheName()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        e.files.deleted.clear()
        e.files.unreadable += name
        runCatching { e.signInAgain() }
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the bed: signed in")
        assertNull(e.app.content, "the bed: no vault opens")
        assertFalse(assertNotNull(e.app.signOutCheck()).unlockTriesAgain, "the bed: the keys are held")
        DeadEnd(e, name) { e.files.unreadable -= name }
    }

    /** An unlock whose opening of the stopped copy fails (its file cannot be opened): locked, no keys. */
    private fun unlockDeadEnd(): DeadEnd = runBlocking {
        val before = RestoredStopRig.env(crypto)
        before.stoppedThroughCourse()
        before.app.lock()
        before.app.close()
        before.consent.on = false
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val name = e.cacheName()
        e.files.openFails = true
        assertTrue(runCatching { e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG) }.isFailure, "the bed: the unlock fails")
        assertTrue(assertNotNull(e.app.signOutCheck()).unlockTriesAgain, "the bed: locked, no keys")
        DeadEnd(e, name) { e.files.openFails = false }
    }

    // ---- what the confirmation says ----

    private fun SignOutAsk.words(): IphoneAskWords? = IphoneSentences.signOutAsk(state.value)

    private fun SignOutAsk.said(): List<String?> = words().let { w ->
        if (w == null) emptyList() else listOf(w.title?.shown(), w.confirm?.shown(), w.tryAgain?.shown()) + w.lines.map { it.shown() }
    }

    /** One line, the shared code's, and its two answers: the try first, the deletion the confirming one. Nothing of the ordinary question. */
    private fun assertUnopenableWords(ask: SignOutAsk, what: String) {
        val check = assertNotNull(ask.check, what)
        assertTrue(check.unopenableCopy, "$what: the check says the copy cannot be opened")
        assertEquals(SignOutStep.FIRST, ask.step, what)
        val w = assertNotNull(ask.words(), what)
        assertNull(w.title, "$what: the place's own title")
        assertEquals(listOf(IphoneText.of(assertNotNull(check.unopenableLine)).shown()), w.lines.map { it.shown() }, "$what: the one line, nothing else")
        val tryAgain = assertNotNull(w.tryAgain, "$what: the first answer").shown()
        val delete = assertNotNull(w.confirm, "$what: the second answer").shown()
        assertEquals(IphoneText.of(assertNotNull(check.tryAgainLabel)).shown(), tryAgain, "$what: the first answer tries again")
        assertEquals(IphoneText.of(assertNotNull(check.deleteCopyLabel)).shown(), delete, "$what: the confirming answer deletes the copy")
        assertNotEquals(tryAgain, delete, "$what: two answers, told apart")
    }

    /** Attack: over a copy that cannot be opened the ordinary question is said, its two answers missing or swapped. */
    @Test
    fun overACopyThatCannotBeOpenedTheQuestionSaysOneLineAndItsTwoAnswers() {
        for ((stopped, unsent) in shapes) {
            val what = "stopped $stopped, unsent $unsent"
            val (_, m) = standIn(stopped, unsent)
            val ask = m.signOutAsk().also { it.open() }
            assertUnopenableWords(ask, what)
            assertNull(ask.check?.restoredLine, "$what: no backup line")
            assertNull(ask.check?.line, "$what: no count")

            // The twin: the ordinary question, the same copy opening as ever.
            val (_, mo) = standIn(stopped, unsent, unopenable = false)
            val ordinary = mo.signOutAsk().also { it.open() }
            assertFalse(assertNotNull(ordinary.check).unopenableCopy, "$what, ordinary: the bed")
            assertNull(ordinary.words()?.tryAgain, "$what, ordinary: one answer")
        }
        for ((what, d) in listOf("the sign-in's dead end" to signInDeadEnd(), "the unlock's dead end" to unlockDeadEnd())) {
            val m = model(d.e.app)
            val ask = m.signOutAsk().also { it.open() }
            assertUnopenableWords(ask, what)
        }
    }

    // ---- the first answer ----

    /** Attack: locked, the first answer calls the engine, which holds no keys, or deletes the copy. It leads to the lock screen. */
    @Test
    fun lockedTheFirstAnswerClosesTheAskAndLeavesTheLockScreen() {
        for ((stopped, unsent) in shapes) {
            val what = "stopped $stopped, unsent $unsent"
            val (api, m) = standIn(stopped, unsent)
            val ask = m.signOutAsk().also { it.open() }
            val check = assertNotNull(ask.check)
            assertTrue(check.unlockTriesAgain, "$what: the bed")
            ask.tryAgain()
            assertEquals(SignOutStep.CLOSED, ask.step, "$what: the ask closes")
            assertEquals(0, api.count("tryOpening"), "$what: the engine is not asked")
            assertEquals(0, api.count("signOut"), "$what: nothing is signed out")
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "$what: the lock screen")
            ask.open()
            assertSame(check, ask.check, "$what: the copy stays, the same question")
        }
        val d = unlockDeadEnd()
        val api = Counted(d.e.app)
        val m = model(api)
        val ask = m.signOutAsk().also { it.open() }
        val check = assertNotNull(ask.check)
        ask.tryAgain()
        assertEquals(SignOutStep.CLOSED, ask.step, "the engine: the ask closes")
        assertEquals(0, api.count("tryOpening"), "the engine: not asked")
        assertEquals(0, api.count("signOut"))
        assertEquals(AppPhase.LOCKED, d.e.app.snapshot.phase)
        assertFalse(d.name in d.e.files.deleted, "the engine: the copy stays")
        ask.open()
        assertSame(check, ask.check, "the engine: the same question")

        // A lock over the sign-in's dead end: no keys any more, the same road.
        val s = signInDeadEnd()
        val sa = Counted(s.e.app)
        val sm = model(sa)
        sm.act { lock() }
        sm.onSnapshot(sa.snapshot)
        assertEquals(AppPhase.LOCKED, sa.snapshot.phase)
        val locked = sm.signOutAsk().also { it.open() }
        assertTrue(assertNotNull(locked.check).unlockTriesAgain, "the bed: locked over the dead end")
        locked.tryAgain()
        assertEquals(SignOutStep.CLOSED, locked.step)
        assertEquals(0, sa.count("tryOpening"))
        assertFalse(s.name in s.e.files.deleted)
    }

    /** Attack: the copy opens at the first answer and the question stays, or something is deleted. The ask closes. */
    @Test
    fun theFirstAnswerThatOpensTheCopyClosesTheAskAndDeletesNothing() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val crashes = Crashes()
        val m = model(api, crashes)
        val ask = m.signOutAsk().also { it.open() }
        d.heal()
        ask.tryAgain()
        assertEquals(1, api.count("tryOpening"), "the engine tries once")
        assertEquals(SignOutStep.CLOSED, ask.step, "the question is over")
        assertNotNull(d.e.app.content, "the vault is open")
        assertEquals(0, api.count("signOut"))
        assertFalse(d.name in d.e.files.deleted, "nothing is deleted")
        assertFalse(ask.state.value.trying)
        crashes.none()

        // The answer itself closes the ask, also where nothing else of the app changes with it.
        val s = signInDeadEnd()
        val sa = Counted(s.e.app)
        val sm = model(sa)
        val sAsk = sm.signOutAsk().also { it.open() }
        sa.tryAnswer = PlainResult.DONE
        sAsk.tryAgain()
        assertEquals(1, sa.count("tryOpening"))
        assertEquals(SignOutStep.CLOSED, sAsk.step, "DONE closes the ask")
        assertFalse(s.name in s.e.files.deleted)
    }

    /** Attack: a try that fails again adds a line, reads the check again, or deletes; or cannot be made a second time. */
    @Test
    fun aTryThatFailsAgainLeavesTheQuestionAsItWas() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val m = model(api)
        val ask = m.signOutAsk().also { it.open() }
        val before = ask.said()
        val reads = api.count("check")
        ask.tryAgain()
        assertEquals(1, api.count("tryOpening"))
        assertEquals(SignOutStep.FIRST, ask.step, "the first step stays")
        assertSame(d.e.app.signOutCheck(), ask.check, "the engine's check now, the same")
        assertEquals(reads, api.count("check"), "nothing read again")
        assertEquals(before, ask.said(), "the same words: the line once, no working mark, nothing added")
        assertFalse(ask.state.value.trying)
        assertFalse(d.name in d.e.files.deleted)
        assertNull(d.e.app.content)
        ask.tryAgain()
        assertEquals(2, api.count("tryOpening"), "a second try calls the engine again")
        assertUnopenableWords(ask, "after two tries")
    }

    /** Attack: the check changed between the drawing and the answer, and the old check stays on show. The check now is shown. */
    @Test
    fun aTryOverACheckThatChangedShowsTheCheckNow() {
        // The engine's own road to a changed check: the copy is opened by another road while the try is held. The
        // engine answers the try over the old check as stale, and the ask shows the check the engine hands now.
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val m = model(api)
        val ask = m.signOutAsk().also { it.open() }
        val check = assertNotNull(ask.check)
        api.hold = CompletableDeferred()
        ask.tryAgain()
        d.heal()
        assertEquals(PlainResult.DONE, runBlocking { d.e.app.tryOpeningAgain(check) }, "the bed: opened by another road")
        api.release()
        assertEquals(1, api.count("tryOpening"))
        assertEquals(SignOutStep.FIRST, ask.step, "the first step, over the check now")
        assertSame(d.e.app.signOutCheck(), ask.check, "the engine's check now")
        assertNotEquals(check, ask.check, "not the check the try was made over")
        assertFalse(ask.state.value.trying, "no try is under way")
        assertEquals(0, api.count("signOut"), "nobody was signed out")
        assertFalse(d.name in d.e.files.deleted)

        // A changed check with the ask still on show, as the engine answers STALE for it.
        val s = signInDeadEnd()
        val sa = Counted(s.e.app)
        val sm = model(sa)
        val sAsk = sm.signOutAsk().also { it.open() }
        val old = assertNotNull(sAsk.check)
        val now = SignOutCheck(null, false, old.origin, old.userId)
        sa.hold = CompletableDeferred()
        sAsk.tryAgain()
        sa.checkNow = now
        sa.tryAnswer = PlainResult.STALE
        sa.release()
        assertEquals(1, sa.count("tryOpening"))
        assertEquals(SignOutStep.FIRST, sAsk.step, "the first step")
        assertSame(now, sAsk.check, "the check now")
        assertEquals(0, sa.count("signOut"))
        assertFalse(s.name in s.e.files.deleted, "nothing deleted")
    }

    /** Attack: a second press while the try is on its way runs a second try or a deletion beside it. */
    @Test
    fun aSecondPressWhileATryIsOnItsWayDoesNothing() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val m = model(api)
        val ask = m.signOutAsk().also { it.open() }
        api.hold = CompletableDeferred()
        ask.tryAgain()
        assertTrue(ask.state.value.trying, "the bed: the try is on its way")
        assertTrue(working in ask.said(), "the working mark is said meanwhile")
        val reads = api.count("check")
        ask.tryAgain()
        ask.confirm()
        ask.refresh()
        assertEquals(1, api.count("tryOpening"), "no second try")
        assertEquals(0, api.count("signOut"), "no deletion beside it")
        assertEquals(reads, api.count("check"), "nothing read meanwhile")
        api.release()
        assertFalse(ask.state.value.trying)
        assertFalse(working in ask.said(), "the mark is gone")
        assertEquals(SignOutStep.FIRST, ask.step)

        // A deletion under way: no try beside it, and no second end.
        api.hold = CompletableDeferred()
        ask.confirm()
        assertEquals(1, api.count("signOut"), "the bed: the deletion is under way")
        ask.tryAgain()
        ask.confirm()
        ask.open()
        ask.tryAgain()
        assertEquals(1, api.count("tryOpening"), "no try beside the deletion")
        assertEquals(1, api.count("signOut"), "no second end")
        api.release()
        assertTrue(d.name in d.e.files.deleted, "the one deletion")
    }

    // ---- the second answer ----

    /** Attack: the deletion asks a second step, or deletes over another check than the one on show. */
    @Test
    fun theSecondAnswerDeletesTheCopyAtOnce() {
        for ((stopped, unsent) in shapes) {
            val what = "stopped $stopped, unsent $unsent"
            val (api, m) = standIn(stopped, unsent)
            val ask = m.signOutAsk().also { it.open() }
            ask.confirm()
            assertEquals(1, api.count("signOut"), "$what: one answer signs out")
            assertEquals(SignOutStep.CLOSED, ask.step, what)
            assertEquals(AppPhase.ENTRY, api.snapshot.phase, "$what: the first screen")
        }
        for ((what, d) in listOf("the sign-in's dead end" to signInDeadEnd(), "the unlock's dead end" to unlockDeadEnd())) {
            val api = Counted(d.e.app)
            val m = model(api)
            val ask = m.signOutAsk().also { it.open() }
            ask.confirm()
            assertEquals(1, api.count("signOut"), "$what: one answer signs out")
            assertTrue(d.name in d.e.files.deleted, "$what: the copy is deleted")
            assertEquals(AppPhase.ENTRY, d.e.app.snapshot.phase, "$what: the first screen")
        }
    }

    /** Attack: a check that changed since it was drawn is confirmed: nothing is deleted, the check now is shown. */
    @Test
    fun theSecondAnswerOverACheckThatChangedDeletesNothing() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val m = model(api)
        val ask = m.signOutAsk().also { it.open() }
        val now = SignOutCheck(null, false, assertNotNull(ask.check).origin, assertNotNull(ask.check).userId)
        api.checkNow = now
        ask.confirm()
        assertEquals(0, api.count("signOut"), "nothing signed out")
        assertSame(now, ask.check, "the check now")
        assertEquals(SignOutStep.FIRST, ask.step)
        assertFalse(d.name in d.e.files.deleted)

        // The engine's answer: the check no longer confirmed: nothing deleted, and the ask opens again.
        val (fakeApi, fm) = standIn(stopped = true, unsent = true).let { (e, _) -> Counted(e).let { it to model(it) } }
        val fAsk = fm.signOutAsk().also { it.open() }
        val check = assertNotNull(fAsk.check)
        fakeApi.confirmAnswer = PlainResult.UNSENT_NOT_CONFIRMED
        fAsk.confirm()
        assertEquals(1, fakeApi.count("signOut"))
        assertEquals(SignOutStep.FIRST, fAsk.step, "asked again")
        assertSame(check, fAsk.check)
        assertEquals(AppPhase.LOCKED, fakeApi.snapshot.phase, "nothing deleted")
    }

    // ---- answers after the ask closed, throws, cancellations ----

    /** Attack: a try answered after its ask closed shows the ask again. It stays closed. */
    @Test
    fun aTryAnsweredAfterTheAskClosedLeavesItClosed() {
        for (closer in listOf("the person", "a lock", "another ask")) {
            val d = signInDeadEnd()
            val api = Counted(d.e.app)
            val m = model(api)
            val ask = m.signOutAsk().also { it.open() }
            val check = assertNotNull(ask.check)
            api.hold = CompletableDeferred()
            ask.tryAgain()
            assertEquals(1, api.count("tryOpening"), "$closer: the bed")
            when (closer) {
                "the person" -> ask.close()
                "a lock" -> m.act { lock() }
                else -> m.signOutAsk().open()
            }
            assertEquals(SignOutStep.CLOSED, ask.step, "$closer: closed")
            if (closer != "a lock") {
                d.heal()
                assertEquals(PlainResult.DONE, runBlocking { d.e.app.tryOpeningAgain(check) }, "$closer: the check changes meanwhile")
            }
            api.release()
            assertEquals(SignOutStep.CLOSED, ask.step, "$closer: the answer does not show it again")
            assertFalse(d.name in d.e.files.deleted, closer)
        }
    }

    /** Attack: a try that throws crashes the app or leaves a try on its way for ever. It is said as a fault and can be made again. */
    @Test
    fun aTryThatThrowsIsSaidAsAFaultAndCanBeMadeAgain() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val crashes = Crashes()
        val m = model(api, crashes)
        val ask = m.signOutAsk().also { it.open() }
        api.throwNext = IllegalStateException("the try failed")
        ask.tryAgain()
        assertEquals(1, api.count("tryOpening"))
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said as a fault")
        assertFalse(ask.state.value.trying, "no try left on its way")
        ask.tryAgain()
        assertEquals(2, api.count("tryOpening"), "the next tap tries again")
        assertFalse(d.name in d.e.files.deleted)
    }

    /** Attack: a try cancelled with the model escapes, deletes, or leaves its mark set. */
    @Test
    fun aTryCancelledWithTheModelLeavesNothingBehind() {
        val d = signInDeadEnd()
        val api = Counted(d.e.app)
        val crashes = Crashes()
        val m = model(api, crashes)
        val ask = m.signOutAsk().also { it.open() }
        api.hold = CompletableDeferred()
        ask.tryAgain()
        assertTrue(ask.state.value.trying, "the bed")
        crashes.scope.cancel()
        crashes.none()
        assertFalse(ask.state.value.trying, "no mark left set")
        assertEquals(0, api.count("signOut"))
        assertFalse(d.name in d.e.files.deleted)
    }

    // ---- the ordinary question ----

    /** Attack: the first answer acts on a question that does not offer it. It does nothing there. */
    @Test
    fun theFirstAnswerOnTheOrdinaryQuestionDoesNothing() {
        val asks = ArrayList<Triple<String, Ends, SignOutAsk>>()
        for ((stopped, unsent) in shapes) {
            val api = Ends(fake(FakeScene.VAULTS))
            if (unsent) api.fake.offlineSave("Bank")
            if (stopped) api.fake.script.jumpStopsTheCopy()
            val m = model(api)
            asks += Triple("Settings, stopped $stopped, unsent $unsent", api, m.signOutAsk().also { it.open() })
            val (la, lm) = standIn(stopped, unsent, unopenable = false)
            asks += Triple("the lock screen, stopped $stopped, unsent $unsent", la, lm.signOutAsk().also { it.open() })
        }
        val kept = Ends(fake(FakeScene.VAULTS))
        kept.fake.offlineSave("Bank")
        kept.fake.script.sessionEndedByServer()
        kept.fake.signInAgain(assertNotNull(kept.fake.snapshot.locked))
        val km = model(kept)
        assertNotNull(kept.snapshot.keptSignedOut, "the bed: the kept account")
        asks += Triple("the kept account", kept, km.signOutAsk().also { it.open() })
        val sw = Ends(fake(FakeScene.OPENED_OTHER_INSTANCE))
        sw.fake.offlineSave("Bank")
        val sm = model(sw)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(sw.snapshot.account).opened)
        asks += Triple("the switch", sw, sm.switchAsk(opened).also { it.open() })
        for ((what, api, ask) in asks) {
            assertFalse(assertNotNull(ask.check, what).unopenableCopy, "$what: the bed")
            assertNull(ask.words()?.tryAgain, "$what: one answer")
            val step = ask.step
            val said = ask.said()
            ask.tryAgain()
            assertEquals(0, api.count("tryOpening"), "$what: nothing tried")
            assertEquals(0, api.count("signOut"), what)
            assertEquals(step, ask.step, "$what: the step stays")
            assertEquals(said, ask.said(), "$what: the words stay")
        }
    }
}
