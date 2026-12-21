package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.KeptSwitch
import io.silencelen.andvari.core.app.content.SwitchAsk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * One deleter, in every phase, over every kind of work the rig reaches, readable and unreadable: with no ask or with
 * Cancel every work file stays at rest or was read into the run; with a yes exactly what its line names is gone and the
 * rest stays; every path removed is in the switch's set. The locked and the open line name the loss lines too
 * ("messages"): their yes deletes them and drops the mark, each shown by a test of its own.
 */
class KeepOffEveryPhaseEveryKindTest {
    private val both = MatrixState.values().toList()

    @Test
    fun entryDontKeepMeSignedInAsksNothingAndSparesEveryKind() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                with(SparesRig) {
                    val c = setUp(MatrixPhase.ENTRY, s)
                    val before = c.r.disk()
                    c.r.dontKeepMeSignedIn()
                    assertFalse(c.r.sessionFile().exists(), "${c.what}: the kept session is gone at once")
                    c.assertSparedUnasked(before)
                }
            }
        }
    }

    @Test
    fun lockedTheLockedQuestionCancelKeepsEveryFileYesDeletesTheNamedWork() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                val c = setUp(MatrixPhase.LOCKED, s)
                val before = c.r.disk()
                c.askThenCancel(before, "locked") { it.locked && !it.stoppedAtJump }
                c.switchOff()
                c.yes()
                c.assertYes(before, c.r.home.switchDeletes, linesAsked = true)
            }
        }
    }

    @Test
    fun lockedTheYesDeletesTheLossLinesItNamesAndDropsTheirMark() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                val c = setUp(MatrixPhase.LOCKED, s)
                c.switchOff()
                c.yes()
                assertFalse(c.r.m.keepSignIn.value, "${c.what}: yes turns the switch off")
                c.assertLinesAsked()
            }
        }
    }

    @Test
    fun openTheTickCarriesReadableWorkWithNoQuestion() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(listOf(MatrixState.READABLE)) { s ->
                val c = setUp(MatrixPhase.OPEN, s)
                val before = c.r.disk()
                c.switchOff()
                assertNull(c.r.m.keepOffAsked.value, "${c.what}: readable work is read into the run: nothing is asked")
                assertFalse(c.r.m.keepSignIn.value, "${c.what}: the switch is off")
                c.assertGoneOnlyRead(before)
                c.assertQueueSent()
            }
        }
    }

    @Test
    fun openTheOpenQuestionCancelKeepsEveryFileYesDeletesWhatCouldNotBeRead() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(listOf(MatrixState.UNREADABLE)) { s ->
                val c = setUp(MatrixPhase.OPEN, s)
                val before = c.r.disk()
                c.askThenCancel(before, "open") { !it.locked && !it.stoppedAtJump }
                assertEquals(AppPhase.UNLOCKED, c.r.api.snapshot.phase, "${c.what}: the vault stays open after Cancel")
                c.switchOff()
                c.yes()
                c.assertYes(before, c.r.home.switchDeletes, linesAsked = true)
                c.assertQueueSent()
            }
        }
    }

    @Test
    fun openTheYesDeletesTheUnreadableLossLinesAndDropsTheirMark() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(listOf(MatrixState.UNREADABLE)) { s ->
                val c = setUp(MatrixPhase.OPEN, s)
                c.switchOff()
                c.yes()
                assertFalse(c.r.m.keepSignIn.value, "${c.what}: yes turns the switch off")
                c.assertLinesAsked()
            }
        }
    }

    @Test
    fun noVaultComposedDontKeepMeSignedInAsksNothingAndSparesEveryKind() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                with(SparesRig) {
                    val c = setUp(MatrixPhase.NO_VAULT, s)
                    val before = c.r.disk()
                    c.r.dontKeepMeSignedIn()
                    assertFalse(c.r.sessionFile().exists(), "${c.what}: the kept session is gone at once")
                    c.assertSparedUnasked(before)
                }
            }
        }
    }

    @Test
    fun stoppedTheStoppedLineCancelKeepsEveryFileYesDeletesTheCopyAndItsRecordsAndSparesTheLines() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                val c = setUp(MatrixPhase.STOPPED, s)
                val before = c.r.disk()
                c.askThenCancel(before, "stopped") { it.stoppedAtJump }
                val core = KeptSwitch.mayDelete(entries(before), emptySet(), SwitchAsk.STOPPED_COPY, c.key, { true }, emptySet())
                c.switchOff()
                c.yes()
                c.assertYes(before, core + c.r.home.switchDeletes, linesAsked = false)
            }
        }
    }

    @Test
    fun removeItFromThisComputerDeletesEveryCopyAndItsRecordsAndSparesTheLines() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(both) { s ->
                val c = setUp(MatrixPhase.REMOVE_IT, s)
                val before = c.r.disk()
                c.r.m.answerKeepUnknown(false)
                c.r.m.onSnapshot(c.r.api.snapshot)
                c.assertYes(before, c.r.home.switchDeletes, linesAsked = false)
                c.r.api.close()
            }
        }
    }
}
