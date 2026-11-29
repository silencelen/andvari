package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.trust.RestoreTestKit.Drawn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out question over a copy that cannot be opened, over the stand-in: it says so, offers the way out, "try again"
 * and the deletion, and deletes only at the second answer. Lines are named by their keys. The first answer's roads
 * that call the engine are scripted through a wrapper that counts every call.
 */
class SignOutUnopenableCopyTest {
    /** Counts the calls this question may make, and answers the first answer as scripted (the stand-in's own answer otherwise). */
    private class Spy(val fake: FakeDesktopAppApi) : DesktopAppApi by fake {
        var tries = 0
        var signOuts = 0
        var confirmed = 0
        var checks = 0
        var tryAnswer: PlainResult? = null
        var tryGate: CompletableDeferred<PlainResult>? = null
        var confirmedAnswer: PlainResult? = null
        var signOutGate: Boolean = false

        override fun signOutCheck(): SignOutCheck? = fake.signOutCheck().also { checks++ }

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            tries++
            tryGate?.let { return it.await() }
            return tryAnswer ?: fake.tryOpeningAgain(check)
        }

        override suspend fun signOut(): PlainResult {
            signOuts++
            return fake.signOut()
        }

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            confirmed++
            confirmedAnswer?.let { return it }
            return fake.signOutConfirmed(check)
        }
    }

    private class At(val fake: FakeDesktopAppApi, val spy: Spy, val m: TrustModel, val job: Job) {
        var closed = 0
        fun ask(): SignOutAsk = SignOutAsk(m, SignOutAct.SignOut) { closed++ }
        fun refresh() = m.onSnapshot(spy.snapshot)
        fun drawn() = Drawn { SignOutQuestion(m, null, spy.snapshot) { closed++ } }
        fun cancelRunning() = job.children.forEach { it.cancel() }
    }

    private fun at(scene: FakeScene): At {
        val fake = FakeScenes.desktopAt(scene)
        val spy = Spy(fake)
        val job = Job()
        val m = TrustModel(spy, CoroutineScope(job + Dispatchers.Unconfined), { 0L })
        m.onSnapshot(spy.snapshot)
        return At(fake, spy, m, job)
    }

    /** The lock screen over a copy that cannot be opened. */
    private fun locked(): At = at(FakeScene.VAULTS).also {
        it.fake.lock()
        it.fake.script.openingFails(true)
        it.refresh()
        assertEquals(AppPhase.LOCKED, it.spy.snapshot.phase)
    }

    /** The first screen's kept account (its session ended by the server), its copy unopenable. */
    private fun kept(): At = at(FakeScene.VAULTS).also {
        it.fake.script.sessionEndedByServer()
        it.m.signInAgain()
        it.fake.script.openingFails(true)
        it.refresh()
        assertEquals(AppPhase.ENTRY, it.spy.snapshot.phase)
        assertNotNull(it.spy.snapshot.keptSignedOut)
    }

    private fun shown(key: CopyKey) = UiText.of(key).shown()
    private fun shown(p: Placeholder) = UiText.ph(p).shown()
    private val title get() = shown(Placeholder.SIGN_OUT_CONFIRM)
    private val wayOut get() = shown(Placeholder.STAY_SIGNED_IN)
    private val unopenable get() = shown(CopyKey.SIGN_OUT_COPY_UNOPENABLE)
    private val tryAgain get() = shown(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN)
    private val delete get() = shown(CopyKey.SIGN_OUT_UNOPENABLE_DELETE)

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()
    private fun body(text: String, head: String) = text.substringAfter(head).substringBefore("\n}\n")

    private fun assertUnopenableDrawn(lines: List<String>, what: String) {
        assertTrue(title in lines, "$what: the title: $lines")
        assertEquals(1, lines.count { it == unopenable }, "$what: the line, once: $lines")
        // The three buttons share one row: the lines list cannot tell their order, the source case pins it.
        for (b in listOf(wayOut, tryAgain, delete)) assertEquals(1, lines.count { it == b }, "$what: '$b' once: $lines")
        val never = listOf(
            CopyKey.SIGN_OUT_UNSENT_LOST, CopyKey.SIGN_OUT_UNSENT_UNKNOWN, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_UNSENT_ONE,
            CopyKey.RESTORED_UNSENT_MANY, CopyKey.RESTORED_UNSENT_UNKNOWN,
        ).map { shown(it) } + listOf(shown(Placeholder.SIGN_OUT), shown(Placeholder.EXPORT_BACKUP))
        for (n in never) assertFalse(n in lines, "$what: never '$n': $lines")
    }

    // ---- 1. drawn ----

    @Test
    fun drawnOnTheLockScreenTheQuestionSaysTheCopyCannotBeOpenedAndOffersTheThreeAnswers() {
        val a = locked()
        val d = a.drawn()
        try {
            val lines = d.lines()
            assertUnopenableDrawn(lines, "lock screen")
            assertEquals(listOf(title, unopenable), lines.take(2))
            assertEquals(setOf(wayOut, tryAgain, delete), lines.drop(2).toSet())
            assertEquals(5, lines.size, lines.toString())
        } finally {
            d.close()
        }
    }

    @Test
    fun drawnAtTheFirstScreensKeptAccountAndOverAStoppedCopyTheSame() {
        val a = kept()
        val d = a.drawn()
        try {
            assertUnopenableDrawn(d.lines(), "kept account")
        } finally {
            d.close()
        }
        val b = at(FakeScene.VAULTS)
        b.fake.script.jumpStopsTheCopy()
        b.fake.lock()
        b.fake.script.openingFails(true)
        b.refresh()
        assertTrue(assertNotNull(b.spy.signOutCheck()).restoredStop)
        val e = b.drawn()
        try {
            assertUnopenableDrawn(e.lines(), "stopped copy")
        } finally {
            e.close()
        }
    }

    // ---- 2. the locked road ----

    @Test
    fun lockedTheFirstAnswerClosesTheQuestionAndCallsNothing() {
        val a = locked()
        val ask = a.ask()
        assertTrue(assertNotNull(ask.check).unlockTriesAgain)
        assertTrue(ask.unopenable)
        ask.tryAgain()
        assertEquals(1, a.closed)
        assertEquals(Triple(0, 0, 0), Triple(a.spy.tries, a.spy.signOuts, a.spy.confirmed))
        assertEquals(AppPhase.LOCKED, a.spy.snapshot.phase)
        assertNull(ask.said)
        assertNull(a.m.said.value)
    }

    @Test
    fun anUnlockWhileTheOpeningFailsLeavesTheLockScreenAndAfterItOpensTheQuestionIsTheOrdinaryOne() {
        val a = locked()
        val screen = assertNotNull(a.spy.snapshot.locked)
        a.m.run({ unlock(screen, FakeScenes.PASSWORD) })
        a.refresh()
        assertEquals(AppPhase.LOCKED, a.spy.snapshot.phase)
        assertTrue(a.ask().unopenable, "asked again, the unopenable one")
        a.fake.script.openingFails(false)
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.refresh()
        assertEquals(AppPhase.UNLOCKED, a.spy.snapshot.phase)
        assertFalse(a.ask().unopenable, "the ordinary question")
    }

    // ---- 3, 4, 5. the first answer's answers ----

    @Test
    fun doneClosesTheQuestionAndDeletesNothing() {
        val a = kept()
        a.spy.tryAnswer = PlainResult.DONE
        val ask = a.ask()
        assertFalse(assertNotNull(ask.check).unlockTriesAgain)
        ask.tryAgain()
        assertEquals(1, a.spy.tries)
        assertEquals(1, a.closed)
        assertEquals(Pair(0, 0), Pair(a.spy.signOuts, a.spy.confirmed))
        assertNotNull(a.spy.snapshot.keptSignedOut, "not signed out")
    }

    @Test
    fun failedKeepsTheQuestionAndTheSameCheckAndSaysNothing() {
        val a = kept()
        val ask = a.ask()
        val before = assertNotNull(ask.check)
        a.spy.tryAnswer = PlainResult.FAILED
        a.refresh()
        val d = Drawn { SignOutQuestion(a.m, null, a.spy.snapshot) { a.closed++ } }
        try {
            ask.tryAgain()
            assertEquals(1, a.spy.tries)
            assertEquals(0, a.closed)
            assertSame(before, ask.check, "the same check stands")
            assertNull(ask.said)
            assertNull(a.m.said.value, "nothing said on the page either")
            assertEquals(Pair(0, 0), Pair(a.spy.signOuts, a.spy.confirmed))
            assertTrue(d.disabled(tryAgain) == false && d.disabled(delete) == false, "both enabled")
            assertUnopenableDrawn(d.lines(), "after FAILED")
        } finally {
            d.close()
        }
    }

    @Test
    fun staleReadsTheCheckAgainAndDeletesNothing() {
        val a = kept()
        val ask = a.ask()
        a.spy.tryAnswer = PlainResult.STALE
        val reads = a.spy.checks
        ask.tryAgain()
        assertTrue(a.spy.checks > reads, "the check is read again")
        assertEquals(0, a.closed)
        assertEquals(Pair(0, 0), Pair(a.spy.signOuts, a.spy.confirmed))
        assertNotNull(a.spy.snapshot.keptSignedOut)
    }

    // ---- 6. the second answer ----

    @Test
    fun theSecondAnswerSignsOutOverTheCheckOnShowWithoutASecondConfirmation() {
        for (place in listOf("first screen", "lock screen")) {
            val a = if (place == "lock screen") locked() else kept()
            val ask = a.ask()
            val check = assertNotNull(ask.check)
            ask.deleteCopy()
            assertFalse(ask.second, "$place: no second confirmation")
            assertEquals(1, a.spy.confirmed, place)
            assertEquals(0, a.spy.signOuts, place)
            assertEquals(1, a.closed, place)
            assertEquals(AppPhase.ENTRY, a.spy.snapshot.phase, place)
            assertNull(a.spy.snapshot.keptSignedOut, place)
            assertIs<SignOutCheck>(check)
        }
    }

    @Test
    fun aRefusedSecondAnswerShowsTheNewCheckWithItsLine() {
        val a = kept()
        val ask = a.ask()
        a.spy.confirmedAnswer = PlainResult.UNSENT_NOT_CONFIRMED
        ask.deleteCopy()
        assertEquals(0, a.closed)
        assertFalse(ask.second)
        assertNotNull(ask.said, "the refusal's line")
        assertTrue(ask.unopenable)
    }

    // ---- 7. a second press while the first is on its way ----

    @Test
    fun whileATryIsOnItsWayBothAnswersAreDisabledAndNothingIsCalledAgain() {
        val a = kept()
        val ask = a.ask()
        val gate = CompletableDeferred<PlainResult>()
        a.spy.tryGate = gate
        val d = Drawn { SignOutQuestion(a.m, null, a.spy.snapshot) { a.closed++ } }
        try {
            d.lines()
            assertTrue(d.press(tryAgain), "the question on show takes the press")
            assertEquals(1, a.spy.tries)
            assertTrue(d.disabled(tryAgain) == true && d.disabled(delete) == true, "both disabled while it is on its way")
            d.press(tryAgain)
            d.press(delete)
            assertEquals(Triple(1, 0, 0), Triple(a.spy.tries, a.spy.signOuts, a.spy.confirmed))
            gate.complete(PlainResult.FAILED)
            assertTrue(d.disabled(tryAgain) == false && d.disabled(delete) == false, "enabled again")
        } finally {
            d.close()
        }
        assertNotNull(ask)
    }

    @Test
    fun whileTheDeletionIsOnItsWayTryAgainCallsNothing() {
        val a = kept()
        val d = Drawn { SignOutQuestion(a.m, null, a.spy.snapshot) { a.closed++ } }
        try {
            d.lines()
            a.fake.script.holdNext()
            assertTrue(d.press(delete))
            assertEquals(1, a.spy.confirmed)
            d.press(tryAgain)
            d.press(delete)
            assertEquals(Pair(0, 1), Pair(a.spy.tries, a.spy.confirmed))
            a.fake.script.releaseHold()
        } finally {
            d.close()
        }
    }

    // ---- 8. a cancellation, the way out ----

    @Test
    fun aCancelledTryDeletesNothingAndFreesBothAnswers() {
        val a = kept()
        val ask = a.ask()
        a.spy.tryGate = CompletableDeferred()
        ask.tryAgain()
        assertTrue(ask.answering)
        a.cancelRunning()
        assertFalse(ask.answering, "a cancellation frees the answers")
        assertEquals(0, a.closed)
        assertEquals(Pair(0, 0), Pair(a.spy.signOuts, a.spy.confirmed))
        assertNotNull(a.spy.snapshot.keptSignedOut)
        assertNull(ask.said)
        a.spy.tryGate = null
        a.spy.tryAnswer = PlainResult.FAILED
        ask.tryAgain()
        assertEquals(2, a.spy.tries, "the answers are enabled again")
    }

    @Test
    fun theWayOutClosesAtOnceCallsNothingAndIsNeverDisabled() {
        val a = kept()
        val d = Drawn { SignOutQuestion(a.m, null, a.spy.snapshot) { a.closed++ } }
        try {
            d.lines()
            assertEquals(false, d.disabled(wayOut))
            assertTrue(d.press(wayOut))
            assertEquals(1, a.closed)
            assertEquals(Triple(0, 0, 0), Triple(a.spy.tries, a.spy.signOuts, a.spy.confirmed))
        } finally {
            d.close()
        }
    }

    @Test
    fun theWayOutDuringATryClosesAndTheLateAnswerOpensNothing() {
        val a = kept()
        val gate = CompletableDeferred<PlainResult>()
        a.spy.tryGate = gate
        val d = Drawn { SignOutQuestion(a.m, null, a.spy.snapshot) { a.closed++ } }
        try {
            d.lines()
            d.press(tryAgain)
            assertEquals(false, d.disabled(wayOut), "never disabled")
            d.press(wayOut)
            assertEquals(1, a.closed)
            gate.complete(PlainResult.DONE)
            assertEquals(1, a.closed, "the late answer closes nothing more")
            assertEquals(Pair(0, 0), Pair(a.spy.signOuts, a.spy.confirmed))
            assertNotNull(a.spy.snapshot.keptSignedOut)
            assertEquals(AppPhase.ENTRY, a.spy.snapshot.phase)
        } finally {
            d.close()
        }
    }

    // ---- 9. twins ----

    @Test
    fun theOrdinaryQuestionIsUnchangedWhereTheCopyOpens() {
        val settings = at(FakeScene.VAULTS)
        val lock = at(FakeScene.VAULTS).also { it.fake.lock(); it.refresh() }
        for ((what, a) in listOf("settings" to settings, "lock screen" to lock)) {
            a.fake.script.openingFails(false)
            val ask = a.ask()
            assertFalse(ask.unopenable, what)
            val d = a.drawn()
            try {
                val lines = d.lines()
                assertTrue(title in lines && shown(Placeholder.STAY_SIGNED_IN) in lines && shown(Placeholder.SIGN_OUT) in lines, "$what: $lines")
                assertFalse(tryAgain in lines || delete in lines || unopenable in lines, "$what: $lines")
            } finally {
                d.close()
            }
        }
    }

    @Test
    fun theSwitchWindowOverAnOpenVaultIsTheOrdinaryOneEvenWhereOpeningsFail() {
        val a = at(FakeScene.OPENED_OTHER_INSTANCE)
        a.fake.script.openingFails(true)
        val ask = SignOutAsk(a.m, SignOutAct.Switch(assertIs<OpenedInvite.OtherInstance>(a.spy.snapshot.account?.opened))) {}
        assertFalse(ask.unopenable)
        assertFalse(assertNotNull(ask.check).unopenableCopy)
    }

    // ---- the laid-out row ----

    private fun assertRowInOrder(d: Drawn, what: String) {
        val way = assertNotNull(d.bounds(wayOut), "$what: the way out is laid out")
        val again = assertNotNull(d.bounds(tryAgain), "$what: try again is laid out")
        val del = assertNotNull(d.bounds(delete), "$what: delete is laid out")
        assertTrue(way.right <= again.left, "$what: the way out stands left of try again: $way $again")
        assertTrue(again.right <= del.left, "$what: try again stands left of delete: $again $del")
        assertTrue(way.top < again.bottom && again.top < way.bottom && again.top < del.bottom && del.top < again.bottom, "$what: one row: $way $again $del")
    }

    @Test
    fun laidOutTheRowReadsTheWayOutThenTryAgainThenDeleteAndTheWayOutIsNeverDisabled() {
        for ((what, a) in listOf("kept account" to kept(), "lock screen" to locked())) {
            val gate = CompletableDeferred<PlainResult>()
            a.spy.tryGate = gate
            val d = a.drawn()
            try {
                d.lines()
                assertRowInOrder(d, what)
                assertEquals(false, d.disabled(wayOut), "$what: the way out is enabled")
                if (what == "kept account") {
                    assertTrue(d.press(tryAgain))
                    assertEquals(1, a.spy.tries)
                    assertTrue(d.disabled(tryAgain) == true && d.disabled(delete) == true, "$what: a try is held")
                    assertRowInOrder(d, "$what, a try held")
                    assertEquals(false, d.disabled(wayOut), "$what: the way out stays enabled while a try is held")
                    gate.complete(PlainResult.FAILED)
                }
            } finally {
                d.close()
            }
        }
    }

    // ---- 11. the source ----

    @Test
    fun theNewWindowDrawsTheSharedLinesWithTheWayOutFirstAndNoSecondButtonSlot() {
        val unsent = src("SignOutOverUnsent.kt")
        val window = body(unsent, "internal fun UnopenableCopyQuestion(")
        assertTrue(window.contains("tryAgainLabel") && window.contains("deleteCopyLabel"), window)
        assertFalse(window.contains("Placeholder.TRY_AGAIN"), window)
        assertFalse(window.contains("dismissButton"), window)
        assertTrue(window.contains("UiText.ph(Placeholder.STAY_SIGNED_IN)") && window.contains("onDismissRequest = ask::leave"), window)
        assertTrue(window.indexOf("STAY_SIGNED_IN") < window.indexOf("tryAgainLabel") && window.indexOf("tryAgainLabel") < window.indexOf("deleteCopyLabel"), window)
        val question = body(src("KeptAccountRefusal.kt"), "internal fun SignOutQuestion(")
        assertTrue(question.indexOf("ask.reread() }") < question.indexOf("if (ask.unopenable) return UnopenableCopyQuestion(") &&
            question.indexOf("if (ask.unopenable) return UnopenableCopyQuestion(") < question.indexOf("if (ask.second)"), question)
        assertTrue(question.contains("ConfirmationButtons(UiText.ph(Placeholder.STAY_SIGNED_IN), close, ask, s, UiText.ph(Placeholder.SIGN_OUT))"))
    }
}
