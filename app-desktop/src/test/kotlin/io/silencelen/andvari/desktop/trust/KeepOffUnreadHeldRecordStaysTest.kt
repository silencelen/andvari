package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentStores
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A record this run holds whose file cannot be read is not carried into memory at the switch-off, so it is not READ:
 * with no question asked, it stays at rest as it is, for its account's next opening.
 */
class KeepOffUnreadHeldRecordStaysTest {
    @Test
    fun aHeldRecordWhoseFileCannotBeReadStaysAtRest() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = fresh("k3-held-unreadable")
                r.copyAtRest()
                val key = r.key()
                val name = rec(key, ContentStores.OFFER_MARKS)
                assertTrue(r.home.content.storage.record(name).write(byteArrayOf(1, 2, 3)), "bed: the record is written")
                val f = assertNotNull(r.dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the record's file is on disk")
                assertTrue(f.delete(), "bed: the file is removed")
                assertTrue(f.mkdir(), "bed: a folder stands in its place, so its read fails")

                r.m.setKeepSignIn(false)?.join()
                r.m.onSnapshot(r.api.snapshot)

                assertNull(r.m.keepOffAsked.value, "bed: nothing is asked")
                assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
                assertNotNull(r.api.content, "bed: the vault goes on")
                assertTrue(f.exists(), "the record whose file could not be read stays at rest; at rest: ${entries(r.disk())}")
            }
        }
    }

    /**
     * Kept is not kept silent: unsent work whose file cannot be read is not spared without a word. The switch-off asks
     * first, naming work it could not read; until the person answers, the switch stays on and the file stays, and the
     * way out changes nothing. The control, the same save read whole, is carried with no question.
     */
    @Test
    fun aKeptSaveWhoseFileCannotBeReadIsAskedAboutNotSparedSilently() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val control = fresh("held-readable-save")
                control.copyAtRest()
                control.keepASave()
                control.m.setKeepSignIn(false)?.join()
                control.m.onSnapshot(control.api.snapshot)
                assertNull(control.m.keepOffAsked.value, "control: a save read whole raises no question")
                assertFalse(control.m.keepSignIn.value, "control: the switch is off")

                val r = fresh("held-unreadable-save")
                r.copyAtRest()
                r.keepASave()
                val f = assertNotNull(r.keptSaves(), "bed: the kept save's file is on disk")
                assertTrue(f.delete(), "bed: the file is removed")
                assertTrue(f.mkdir(), "bed: a folder stands in its place, so its read fails")

                r.m.setKeepSignIn(false)?.join()
                r.m.onSnapshot(r.api.snapshot)

                val asked = assertNotNull(r.m.keepOffAsked.value, "the switch-off asks before it goes")
                assertTrue(asked.workUnread, "the question is about work it could not read")
                assertEquals(CopyKey.KEEP_OFF_WORK_UNREAD_OPEN, asked.line.key, "in the open line about unread work")
                assertTrue(r.m.keepSignIn.value, "the switch stays on while the question is up")
                assertTrue(f.exists(), "the kept save whose file could not be read stays at rest; at rest: ${entries(r.disk())}")

                r.m.keepOffStay()
                r.m.onSnapshot(r.api.snapshot)
                assertNull(r.m.keepOffAsked.value, "the way out takes the question down")
                assertTrue(r.m.keepSignIn.value, "and the switch stays on")
                assertTrue(f.exists(), "and the file stays; at rest: ${entries(r.disk())}")
            }
        }
    }
}
