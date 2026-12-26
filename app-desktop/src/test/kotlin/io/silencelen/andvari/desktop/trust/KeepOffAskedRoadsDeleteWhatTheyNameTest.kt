package io.silencelen.andvari.desktop.trust

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A yes deletes only what its line names, and the loss lines the content said stay:
 * - "Remove it from this computer": every copy kept here and every record kept by its key;
 * - the stopped line's yes: the copy and every record kept by its key.
 */
class KeepOffAskedRoadsDeleteWhatTheyNameTest {
    @Test
    fun removeItFromThisComputerDeletesTheCopyAndItsRecordsAndSparesTheLossLines() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("removeit")
            r.copyAtRest()
            r.keepASave()
            r.sayALossLine()
            val name = r.copyName()
            val s = r.restartWithDamagedSettings()
            assertTrue(s.m.keepUnknown.value, "bed: the settings cannot be read")
            assertTrue(File(s.home.cacheDir, name).exists(), "bed: the copy is at rest")
            val lines = assertNotNull(s.linesFile(), "bed: the loss lines are at rest")
            s.m.answerKeepUnknown(false)
            assertFalse(File(s.home.cacheDir, name).exists(), "the copy is deleted")
            assertNull(s.keptSaves(), "the kept save goes with its copy")
            assertTrue(lines.exists(), "the loss lines stay at rest")
            s.api.close()
        }
    }

    @Test
    fun theStoppedLinesYesDeletesTheCopyAndItsRecordsAndSparesTheLossLines() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("stoppedyes")
            r.copyAtRest()
            r.keepASave()
            val (name, user) = assertNotNull(r.files.last)
            r.lock()
            r.markStopped(name, user)
            r.unlock()
            r.sayALossLine()
            val lines = assertNotNull(r.linesFile(), "bed: the loss lines are at rest")
            r.m.setKeepSignIn(false)
            r.m.onSnapshot(r.api.snapshot)
            assertNotNull(r.m.keepOffAsked.value, "bed: the stopped line is asked")
            r.m.keepOffConfirmed()?.join()
            r.m.onSnapshot(r.api.snapshot)
            assertFalse(File(r.home.cacheDir, name).exists(), "the copy is deleted")
            assertNull(r.keptSaves(), "the kept save goes with its copy")
            assertTrue(lines.exists(), "the loss lines stay at rest")
        }
    }
}
