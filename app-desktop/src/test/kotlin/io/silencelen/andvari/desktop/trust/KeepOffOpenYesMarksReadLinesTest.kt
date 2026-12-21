package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The open yes over a vault open on its copy, whose loss lines' record reads: the run carries the lines into memory,
 * so they are still there to be shown, and the lock note's mark counts them. Only lines the run did not read go with
 * the yes and leave the mark.
 */
class KeepOffOpenYesMarksReadLinesTest {
    @Test
    fun theOpenYesKeepsTheMarkOfTheLinesTheRunHolds() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = fresh("k2-open-read-lines")
                r.copyAtRest()
                val key = r.key()
                r.placeUnreadable(key)
                r.sayALossLine()
                assertTrue(rec(key, ContentStores.UNSHOWN_LINES) in entries(r.disk()), "bed: the lines' record is at rest")
                val c = MatrixCase(r, key, r.server.items.size, MatrixPhase.OPEN, MatrixState.UNREADABLE)
                c.switchOff()
                c.yes()
                assertFalse(r.m.keepSignIn.value, "bed: yes turns the switch off")
                assertTrue(LOSS_LINE in r.carried(), "bed: the line is held in memory; carried: ${r.carried()}")
                assertEquals(1, r.markOnDisk(key), "the lock note's mark counts the line the run holds in memory")
            }
        }
    }
}
