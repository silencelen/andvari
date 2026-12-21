package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The record of what a lock cut short (its name ends with [ContentStores.UNSAVED]) is a plain file whatever "Keep me
 * signed in" says: written to and read from disk with the switch off too. So the switch-off never takes a copy of it
 * into memory, and the next switch-on never writes such a copy over the file. Through the real switch
 * ([DesktopHome.setKeepSignIn], in its own order: the copy to memory, the switch written, core told, the records
 * follow), over this computer's real files:
 * - the note holds A at the switch-off and is rewritten to B while the switch is off: after the switch-on the file and
 *   the record both hold B, not the older A;
 * - the note holds A at the switch-off, is rewritten to B and then deleted while the switch is off: after the
 *   switch-on no file is there and the record reads nothing.
 */
class KeepOffLockNoteNotCarriedTest {
    private companion object {
        /** A copy's key as core names it in its records: 32 hex characters. */
        const val KEY = "0123456789abcdef0123456789abcdef"
        const val A = "the note as it was at the switch-off"
        const val B = "the note as rewritten while the switch is off"
    }

    /** The note's name as core gives it: `kept-<the copy's key>-unsaved`. */
    private val note = "kept-$KEY${ContentStores.UNSAVED}"

    private val tmp: File = Files.createTempDirectory("andvari-keepoff-note").toFile()

    @AfterTest
    fun cleanup() {
        tmp.deleteRecursively()
    }

    /** What the note's file holds, read straight from disk; null when there is no such file. */
    private fun onDisk(): String? {
        val files = tmp.walkTopDown().filter { it.isFile && it.name == note }.toList()
        assertTrue(files.size <= 1, "one file at most for the note; found ${files.size}")
        return files.singleOrNull()?.readText()
    }

    /** The switch on, the note written to A, then the switch off by the real order. */
    private fun noteAThenSwitchOff(home: DesktopHome): FillRecordView {
        home.setKeepSignIn(true)
        assertTrue(home.keepsAtRest(), "the switch reads on")
        val record = home.content.storage.record(note)
        assertTrue(record.write(A.encodeToByteArray()), "A is written with the switch on")
        assertEquals(A, onDisk(), "the note is a file holding A while the switch is on")
        home.setKeepSignIn(false)
        assertFalse(home.keepsAtRest(), "the switch reads off")
        assertEquals(A, onDisk(), "the note keeps its file through the switch-off")
        return FillRecordView(
            write = { record.write(it) },
            read = { record.read() },
            delete = { record.delete() },
        )
    }

    /** The record as the test uses it. */
    private class FillRecordView(val write: (ByteArray) -> Boolean, val read: () -> ByteArray?, val delete: () -> Unit)

    @Test
    fun aNoteRewrittenWhileTheSwitchIsOffIsNotReplacedByAnOlderCopyAtTheSwitchOn() {
        val home = DesktopHome(tmp, TestKeyStore(), log = {})
        val record = noteAThenSwitchOff(home)
        assertTrue(record.write(B.encodeToByteArray()), "B is written with the switch off")
        assertEquals(B, onDisk(), "a write while the switch is off goes to the file")
        assertEquals(B, record.read()?.decodeToString(), "a read while the switch is off reads the file")
        home.setKeepSignIn(true)
        assertTrue(home.keepsAtRest(), "the switch reads on again")
        assertEquals(B, onDisk(), "after the switch-on the file holds B, not the older A")
        assertEquals(B, record.read()?.decodeToString(), "after the switch-on the record reads B, not the older A")
    }

    /**
     * A pin, not a red: this case passes without the fix too, since a delete while the switch is off clears both the
     * file and the copy in memory, so the switch-on has nothing to write back. It pins that behaviour and guards it
     * against a later change.
     */
    @Test
    fun pinANoteDeletedWhileTheSwitchIsOffIsNotWrittenBackAtTheSwitchOn() {
        val home = DesktopHome(tmp, TestKeyStore(), log = {})
        val record = noteAThenSwitchOff(home)
        assertTrue(record.write(B.encodeToByteArray()), "B is written with the switch off")
        assertEquals(B, onDisk(), "a write while the switch is off goes to the file")
        record.delete()
        assertNull(onDisk(), "the delete while the switch is off removes the file")
        home.setKeepSignIn(true)
        assertTrue(home.keepsAtRest(), "the switch reads on again")
        assertNull(onDisk(), "after the switch-on no file of the note is there")
        assertNull(record.read(), "after the switch-on the record reads nothing")
    }
}
