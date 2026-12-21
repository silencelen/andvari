package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptSwitch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cancel changes nothing, at each ask (locked, open, stopped): the files by path and sha256, the switch (on, as the
 * settings hold it) and the set the run carries stay as they were. A later opening runs nothing unasked: a lock and an
 * unlock after the Cancel ask nothing, leave the switch on and delete no work.
 */
class KeepOffCancelChangesNothingTest {
    private val both = MatrixState.values().toList()

    private fun cancelChangesNothing(phase: MatrixPhase, states: List<MatrixState>, which: String, expect: (KeepOffCheck) -> Boolean) = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(states) { s ->
                with(SparesRig) {
                    val c = setUp(phase, s)
                    val m = c.r.m
                    val files = c.r.disk()
                    val held = c.r.held()
                    c.switchOff()
                    val ask = assertNotNull(m.keepOffAsked.value, "${c.what}: the switch-off asks")
                    assertTrue(expect(ask), "${c.what}: the question is the $which one (locked ${ask.locked}, stopped ${ask.stoppedAtJump})")
                    m.keepOffStay()
                    m.onSnapshot(c.r.api.snapshot)
                    assertNull(m.keepOffAsked.value, "${c.what}: Cancel puts the question away")
                    assertTrue(m.keepSignIn.value, "${c.what}: Cancel leaves the switch on")
                    assertTrue(c.r.home.keepsAtRest(), "${c.what}: Cancel leaves the switch on as the settings hold it")
                    assertEquals(files, c.r.disk(), "${c.what}: Cancel changes no file, by path and sha256")
                    assertEquals(held, c.r.held(), "${c.what}: Cancel leaves the set the run carries as it was")
                    if (c.r.api.snapshot.phase == AppPhase.LOCKED) c.r.unlock()
                    c.r.lock()
                    c.r.unlock()
                    assertNull(m.keepOffAsked.value, "${c.what}: the opening after Cancel asks nothing")
                    assertTrue(m.keepSignIn.value, "${c.what}: the switch stays on after the opening")
                    val gone = removed(files, c.r.disk()).filter { KeptSwitch.keyOf(it) != null && !isJournal(it) && !it.endsWith(ContentStores.UNSAVED) }
                    assertEquals(emptyList(), gone, "${c.what}: a lock and an unlock after Cancel delete no work")
                }
            }
        }
    }

    @Test
    fun cancelAtTheLockedQuestionChangesNothingAndTheNextOpeningRunsNothing() =
        cancelChangesNothing(MatrixPhase.LOCKED, both, "locked") { it.locked && !it.stoppedAtJump }

    @Test
    fun cancelAtTheOpenQuestionChangesNothingAndTheNextOpeningRunsNothing() =
        cancelChangesNothing(MatrixPhase.OPEN, listOf(MatrixState.UNREADABLE), "open") { !it.locked && !it.stoppedAtJump }

    @Test
    fun cancelAtTheStoppedLineChangesNothingAndTheNextOpeningRunsNothing() =
        cancelChangesNothing(MatrixPhase.STOPPED, both, "stopped") { it.stoppedAtJump }
}
