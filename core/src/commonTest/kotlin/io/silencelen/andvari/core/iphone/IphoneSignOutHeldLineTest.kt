package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A sign-out also removes the vaults kept under Recently removed, with any changes waiting in them. The iPhone's
 * question says so at both steps, right after the line about unsent changes, wherever it is asked: in Settings, on the
 * lock screen, and on the page of a switch to another server.
 */
class IphoneSignOutHeldLineTest {
    private val one = words(CopyKey.SIGN_OUT_HELD_LOST_ONE)
    private val three = words(CopyKey.SIGN_OUT_HELD_LOST, "3")
    private val unknown = words(CopyKey.SIGN_OUT_HELD_UNKNOWN)
    private val lockedUnsent = words(CopyKey.SIGN_OUT_UNSENT_UNKNOWN)

    private fun words(key: CopyKey, vararg values: String): String = IphoneText.of(CopyLine.of(key, *values)).shown()

    private fun check(unsent: Int?, held: Int?, stopped: Boolean = false, unopenable: Boolean = false) =
        SignOutCheck(unsent, false, "https://home.example", "u1", stopped, unopenable, false, held)

    /** What the question says at each step, for a sign-out and for a switch. */
    private fun said(check: SignOutCheck, answer: SendFirstResult? = null, sending: Boolean = false): Map<String, List<String>> =
        ASKED.associate { (step, switching) ->
            val words = assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(step, check, answer, sending, switching)))
            name(step, switching) to words.lines.map { it.shown() }
        }

    /** [lines] at each step, for a sign-out and for a switch. */
    private fun everywhere(vararg lines: String): Map<String, List<String>> =
        ASKED.associate { (step, switching) -> name(step, switching) to lines.toList() }

    private fun name(step: SignOutStep, switching: Boolean): String = "${if (switching) "switch" else "sign-out"}, $step"

    @Test
    fun oneKeptVaultIsSaidAtBothStepsWithNothingUnsent() {
        assertEquals(everywhere(one), said(check(0, 1)))
    }

    @Test
    fun keptVaultsAreCountedAtBothStepsWithNothingUnsent() {
        assertEquals(everywhere(three), said(check(0, 3)))
    }

    @Test
    fun keptVaultsThatCannotBeCountedAreSaidAtBothStepsWithNothingUnsent() {
        assertEquals(everywhere(unknown), said(check(0, null)))
    }

    @Test
    fun theKeptVaultsLineStandsRightAfterTheUnsentLine() {
        assertEquals(everywhere(words(CopyKey.SIGN_OUT_UNSENT_LOST, "2"), one), said(check(2, 1)))
        assertEquals(everywhere(lockedUnsent, unknown), said(check(null, null)), "locked")
        val stopped = everywhere(words(CopyKey.RESTORED_KEEP_SAVES), words(CopyKey.RESTORED_UNSENT_MANY, "2"), one)
        assertEquals(stopped, said(check(2, 1, stopped = true)), "a stopped copy")
    }

    @Test
    fun theAnswerOfSendingFirstAndTheWorkingMarkComeAfterTheKeptVaultsLine() {
        val answer = IphoneText.of(CopyKey.SIGN_OUT_SEND_FIRST_FAILED).shown()
        val working = IphoneText.ph(IphonePlaceholder.WORKING).shown()
        val first = said(check(2, 1), SendFirstResult.NOT_ALL_SENT, sending = true).getValue(name(SignOutStep.FIRST, false))
        assertEquals(listOf(words(CopyKey.SIGN_OUT_UNSENT_LOST, "2"), one, answer, working), first)
    }

    @Test
    fun twin_noKeptVaultAddsNoLine() {
        assertEquals(everywhere(), said(check(0, 0)))
        assertEquals(everywhere(words(CopyKey.SIGN_OUT_UNSENT_LOST, "2")), said(check(2, 0)))
    }

    @Test
    fun twin_aCopyThatCannotBeOpenedSaysOnlyItsOwnLine() {
        for (held in listOf(3, null)) assertEquals(everywhere(words(CopyKey.SIGN_OUT_COPY_UNOPENABLE)), said(check(null, held, unopenable = true)), "$held")
    }

    /** The screens drawn over the made-up engine, whose sign-out counts [held] kept vaults (null: it cannot tell). */
    private class Bed(scene: FakeScene, held: Int?) {
        val crashes = Crashes()
        val api: FakeAppApi = fake(scene).also { it.script.heldCopiesAtSignOut(held) }
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        /** The lines on show under [id], in their order. */
        fun lines(id: String): List<String> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("$id.line.") }.map { it.text.shown() }

        val step: SignOutStep get() = m.signOutAskShown.value.step
    }

    @Test
    fun settingsDrawsTheKeptVaultsLineAtBothSteps() {
        val b = Bed(FakeScene.VAULTS, held = 1)
        b.tap("vault.settings")
        b.tap("vault.settings.signOut")
        assertEquals(listOf(one), b.lines("vault.settings.signOutAsk"), "the first step")
        b.tap("vault.settings.signOutAsk.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        assertEquals(listOf(one), b.lines("vault.settings.signOutAsk"), "the second step")
        b.crashes.none()
    }

    @Test
    fun theLockScreenDrawsTheKeptVaultsLineAtBothSteps() {
        val b = Bed(FakeScene.VAULTS, held = null)
        b.screens.actions.lock()
        b.seen()
        b.tap("lock.signOut")
        assertEquals(listOf(lockedUnsent, unknown), b.lines("lock.signOutAsk"), "the first step")
        b.tap("lock.signOutAsk.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        assertEquals(listOf(lockedUnsent, unknown), b.lines("lock.signOutAsk"), "the second step")
        b.crashes.none()
    }

    @Test
    fun aSwitchDrawsTheKeptVaultsLineAtBothSteps() {
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE, held = 1)
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.UNSENT), "before any tap")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.SWITCH_ASK), "the second step")
        assertNotNull(b.api.snapshot.account, "still signed in")
        b.crashes.none()
    }

    /** With the switch's question not yet open, a first tap shows the line and goes no further. */
    @Test
    fun aSwitchWhoseQuestionIsNotOpenShowsTheKeptVaultsLineBeforeItGoesOn() {
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE, held = 1)
        b.m.signOutAskOpenNow?.close()
        b.m.signOutAsk().open()
        b.seen()
        assertEquals(emptyList(), b.lines(IphoneOpenedRows.UNSENT), "the bed: the switch's question is not open")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(SignOutStep.FIRST, b.step, "the first step stands, to be read")
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.UNSENT))
        b.crashes.none()
    }

    private companion object {
        /** Each step on show, for a sign-out and for a switch to another server. */
        val ASKED = listOf(false, true).flatMap { switching -> listOf(SignOutStep.FIRST, SignOutStep.SECOND).map { it to switching } }
    }
}
