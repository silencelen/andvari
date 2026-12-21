package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Turning "Keep me signed in" off never puts the older disk copy of a kept record over work the run wrote to memory
 * in the switch-off's window: after the switch reads off (from then on every record write goes to memory) and before
 * the content's records follow it. The window is reached from the test side through the listener the app already
 * offers there ([DesktopHome.consentWithdrawn], called once the switch reads off and before any file is deleted): it
 * writes newer bytes to the record, as core writes a kept save or a kept move (sealed bytes, opaque to the desktop).
 * - A kept save and a kept move written in the window are still there after the switch-off, and their files are gone.
 * - The control: with no write in the window, the record holds the disk copy after the switch-off.
 */
class KeepOffWindowWriteTest {
    private companion object {
        /** A copy's key as core names it in its records: 32 hex characters. */
        const val KEY = "0123456789abcdef0123456789abcdef"
        const val OLDER = "older bytes on disk"
        const val NEWER = "newer bytes written in the window"
    }

    private val tmp: File = Files.createTempDirectory("andvari-keepoff-window").toFile()

    @AfterTest
    fun cleanup() {
        tmp.deleteRecursively()
    }

    private fun onDisk(name: String): Boolean = tmp.walkTopDown().any { it.isFile && it.name == name }

    /** The switch on, [name] written to disk, then the switch off with [inWindow] run in the window; what the record reads after. */
    private fun switchOff(name: String, inWindow: ((FillRecord) -> Unit)?): String? {
        val home = DesktopHome(tmp, TestKeyStore(), log = {})
        home.setKeepSignIn(true)
        val record = home.content.storage.record(name)
        assertTrue(record.write(OLDER.encodeToByteArray()), "written with the switch on")
        assertTrue(onDisk(name), "the record is a file while the switch is on")
        var called = false
        home.consentWithdrawn = {
            called = true
            assertFalse(home.keepsAtRest(), "the window: the switch reads off")
            assertTrue(onDisk(name), "the window: no file is deleted yet")
            inWindow?.invoke(FillRecord { record.write(it) })
        }
        // Only the open vault's account is carried into the run, so core's answer names its copy, as the engine gives it.
        home.setKeepOff(io.silencelen.andvari.core.app.content.SwitchAsk.NONE, null, spareStopped = false) { "vault-$KEY.db" }
        assertTrue(called, "the switch-off reached the window")
        assertFalse(onDisk(name), "the switch-off deletes the file")
        return record.read()?.decodeToString()
    }

    /** A write of the run, as the window's listener makes it. */
    private fun interface FillRecord {
        fun write(bytes: ByteArray): Boolean
    }

    private fun windowWriteStays(name: String) {
        val after = switchOff(name) { r -> assertTrue(r.write(NEWER.encodeToByteArray()), "the window's write lands in memory") }
        assertEquals(NEWER, after, "the write made in the window is still there after the switch-off, not the older disk copy")
    }

    @Test
    fun aKeptSaveWrittenInTheWindowIsNotReplacedByTheDiskCopy() {
        windowWriteStays("kept-$KEY${ContentStores.KEPT_SAVES}")
    }

    @Test
    fun aKeptMoveWrittenInTheWindowIsNotReplacedByTheDiskCopy() {
        windowWriteStays("kept-$KEY${ContentStores.MOVES}")
    }

    @Test
    fun withNoWriteInTheWindowTheDiskCopyIsCarried() {
        assertEquals(OLDER, switchOff("kept-$KEY${ContentStores.KEPT_SAVES}", null), "a kept save")
        assertEquals(OLDER, switchOff("kept-$KEY${ContentStores.MOVES}", null), "a kept move")
    }
}
