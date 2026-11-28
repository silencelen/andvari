package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * This computer's own deletions of a copy at rest ([OptInCacheFiles], [DesktopHome]) over a copy whose mark of a stop
 * cannot be read (its file's header damaged after the mark was written): it may be a stopped copy, so it is held as one
 * is. "Keep me signed in" switched off stays on over it, a start with the switch off and an opening under Off delete
 * nothing. A copy whose mark reads "not stopped" goes on each road as before, one that reads "stopped" is held as before,
 * and a computer that holds no copy is not held. The shared code's own deletion, at the person's confirmed end, takes it.
 */
class UnreadableMarkCacheFilesTest {
    private companion object {
        const val USER = "0a0a0a0a-0000-4000-8000-000000000001"
        const val DAMAGED = "vault-damaged.db"
        const val STOPPED = "vault-stopped.db"
        const val PLAIN = "vault-plain.db"

        /** The item engine's key of the stop's mark in a copy (`ItemStore.RESTORED_STOP`, internal to the shared code). */
        const val RESTORED_STOP = "restore.stopped"
    }

    private fun temp(name: String): File = java.nio.file.Files.createTempDirectory("andvari-ew-$name").toFile()

    private fun home(root: File) = DesktopHome(root, NoKeyStore, log = {}, keyStorePause = {})

    /** A real copy's database [name] in [dir], with the mark of a stop where [stopped], as the item engine writes it. */
    private fun copy(dir: File, name: String, stopped: Boolean) {
        dir.mkdirs()
        val cache = SqliteVaultCacheFiles(dir.absolutePath) { true }.open(name, USER)
        try {
            if (stopped) cache.setClientState(RESTORED_STOP, "0 1000000000")
        } finally {
            cache.close()
        }
    }

    /** A stopped copy whose header is then damaged: its mark is in the file's pages, but cannot be read. */
    private fun damaged(dir: File) {
        copy(dir, DAMAGED, stopped = true)
        val f = File(dir, DAMAGED)
        assertTrue(f.length() > 16)
        RandomAccessFile(f, "rw").use { it.seek(0); it.write(ByteArray(16)) }
    }

    /** A home whose switch is on, for the account. */
    private fun onHome(root: File): DesktopHome = home(root).also { it.setKeepSignIn(true, "acct-1") }

    // ---- "Keep me signed in" switched off ----

    @Test
    fun theSwitchOffIsHeldOverACopyWhoseMarkCannotBeRead() {
        val root = temp("switch")
        val h = onHome(root)
        damaged(h.cacheDir)
        copy(h.cacheDir, PLAIN, stopped = false)
        assertNull(h.cacheFiles.stopMarked(DAMAGED, USER), "the mark cannot be read")
        assertTrue(h.stoppedCopyAtRest(), "the screens can tell why the switch stays")
        h.setKeepSignIn(false)
        assertTrue(h.prefs.keepSignIn, "the switch stays on")
        assertTrue(File(h.cacheDir, DAMAGED).exists(), "the copy stays")
        assertTrue(File(h.cacheDir, PLAIN).exists(), "and nothing else is deleted")
    }

    @Test
    fun theSwitchOffTwins() {
        // A copy whose mark reads "not stopped": the switch goes off, and the copy with it.
        val plain = onHome(temp("switch-plain"))
        copy(plain.cacheDir, PLAIN, stopped = false)
        assertFalse(plain.stoppedCopyAtRest())
        plain.setKeepSignIn(false)
        assertFalse(plain.prefs.keepSignIn, "twin: off")
        assertFalse(File(plain.cacheDir, PLAIN).exists(), "twin: the copy goes")
        // A copy whose mark reads "stopped": held, as before.
        val stopped = onHome(temp("switch-stopped"))
        copy(stopped.cacheDir, STOPPED, stopped = true)
        stopped.setKeepSignIn(false)
        assertTrue(stopped.prefs.keepSignIn, "twin: held over a stopped copy")
        assertTrue(File(stopped.cacheDir, STOPPED).exists())
        // No copy at all: not held, asked nothing.
        val none = onHome(temp("switch-none"))
        assertFalse(none.stoppedCopyAtRest(), "twin: no copy, nothing to hold")
        none.setKeepSignIn(false)
        assertFalse(none.prefs.keepSignIn, "twin: off")
    }

    // ---- a start with the switch off ----

    @Test
    fun aStartWithTheSwitchOffDeletesNoCopyWhoseMarkCannotBeRead() {
        val root = temp("start")
        val h = home(root).also { it.setKeepSignIn(false) }
        assertFalse(h.prefs.keepSignIn)
        damaged(h.cacheDir)
        copy(h.cacheDir, STOPPED, stopped = true)
        copy(h.cacheDir, PLAIN, stopped = false)
        val again = home(root)
        assertEquals(Keep.OFF, again.keepAtStart)
        assertTrue(File(again.cacheDir, DAMAGED).exists(), "the copy whose mark cannot be read stays")
        assertTrue(File(again.cacheDir, STOPPED).exists(), "twin: the stopped copy stays, as before")
        assertFalse(File(again.cacheDir, PLAIN).exists(), "twin: the copy that is not stopped goes, as before")
    }

    // ---- an opening under Off ----

    @Test
    fun anOpeningUnderOffDeletesNoCopyWhoseMarkCannotBeRead() {
        val root = temp("open-off")
        val dir = File(root, "cache")
        damaged(dir)
        copy(dir, PLAIN, stopped = false)
        val files = OptInCacheFiles(dir, root) { Keep.OFF }
        runCatching { files.open(DAMAGED, USER).close() }
        assertTrue(File(dir, DAMAGED).exists(), "the copy whose mark cannot be read stays at an opening under Off")
        files.open(PLAIN, USER).close()
        assertFalse(File(dir, PLAIN).exists(), "twin: a copy that is not stopped goes at its opening, as before")
    }

    // ---- the person's confirmed end ----

    @Test
    fun theConfirmedEndDeletesACopyWhoseMarkCannotBeReadAndTheSwitchThenGoesOff() {
        val root = temp("confirmed")
        val h = onHome(root)
        damaged(h.cacheDir)
        h.setKeepSignIn(false)
        assertTrue(h.prefs.keepSignIn, "held before the answer")
        // The shared code's deletion at the confirmed end (the keep-off question's, or "Forget this server"'s).
        assertTrue(h.cacheFiles.delete(DAMAGED), "the confirmed end deletes it")
        assertFalse(File(h.cacheDir, DAMAGED).exists())
        assertFalse(h.stoppedCopyAtRest(), "nothing holds the switch now")
        h.setKeepSignIn(false)
        assertFalse(h.prefs.keepSignIn, "the switch goes off")
    }
}
