package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * This computer's own deletions of a copy at rest ([OptInCacheFiles]), over real SQLite files: no answer of the person
 * reaches them, so a copy whose mark says it is stopped at a jump of the server's change counter stays (decided on 24
 * November 2026), while every other copy goes as before. Each case shows first, in the same bed, that the same deletion
 * takes a copy that is not stopped.
 */
class RestoredStopCacheFilesTest {
    private companion object {
        const val USER = "0a0a0a0a-0000-4000-8000-000000000001"
        const val STOPPED = "vault-stopped.db"
        const val PLAIN = "vault-plain.db"

        /** The item engine's key of the stop's mark in a copy (`ItemStore.RESTORED_STOP`, internal to the shared code). */
        const val RESTORED_STOP = "restore.stopped"
    }

    private fun temp(name: String): File = java.nio.file.Files.createTempDirectory("andvari-e3f-$name").toFile()

    /** A real copy's database [name] in [dir], with the mark of a stop where [stopped], as the item engine writes it. */
    private fun copy(dir: File, name: String, stopped: Boolean) {
        val cache = SqliteVaultCacheFiles(dir.absolutePath) { true }.open(name, USER)
        try {
            if (stopped) cache.setClientState(RESTORED_STOP, "0 1000000000")
        } finally {
            cache.close()
        }
    }

    /**
     * An opening under Off deletes the copy unless it is stopped (`DesktopStores.kt` 259, `Keep.OFF -> deleteUnlessStopped(fileName)`).
     * The copy that is not stopped goes at its opening; the stopped one stays with its mark. With the line as
     * `files.delete(fileName)`, the stopped copy would go too: red at "the stopped copy stays at its opening".
     */
    @Test
    fun anOpeningUnderOffLeavesAStoppedCopy() {
        val root = temp("open-off")
        val dir = File(root, "cache").apply { mkdirs() }
        copy(dir, STOPPED, stopped = true)
        copy(dir, PLAIN, stopped = false)
        val files = OptInCacheFiles(dir, root) { Keep.OFF }
        assertEquals(true, files.stopMarked(STOPPED, USER), "a stopped copy is at rest")
        files.open(PLAIN, USER).close()
        assertFalse(File(dir, PLAIN).exists(), "twin: a copy that is not stopped goes at its opening under Off")
        files.open(STOPPED, USER).close()
        assertTrue(File(dir, STOPPED).exists(), "the stopped copy stays at its opening")
        assertEquals(true, files.stopMarked(STOPPED, USER), "with its mark")
    }

    /**
     * The switch-off's deletion of every copy keeps a stopped one with its journal files (`DesktopStores.kt` 313,
     * `if (base !in kept)`). The copy that is not stopped goes with its journal; the stopped one and its journal stay.
     * With the line as `if (true)`, the stopped copy would go too: red at "the stopped copy stays".
     */
    @Test
    fun theDeletionOfEveryCopyLeavesAStoppedOneWithItsJournal() {
        val root = temp("delete-all")
        val dir = File(root, "cache").apply { mkdirs() }
        copy(dir, STOPPED, stopped = true)
        copy(dir, PLAIN, stopped = false)
        // A rollback journal beside each database (an empty one is no journal to SQLite).
        File(dir, "$STOPPED-journal").writeBytes(ByteArray(0))
        File(dir, "$PLAIN-journal").writeBytes(ByteArray(0))
        val files = OptInCacheFiles(dir, root) { Keep.OFF }
        files.deleteAll()
        assertFalse(File(dir, PLAIN).exists(), "twin: a copy that is not stopped goes")
        assertFalse(File(dir, "$PLAIN-journal").exists(), "twin: with its journal")
        assertTrue(File(dir, STOPPED).exists(), "the stopped copy stays")
        assertTrue(File(dir, "$STOPPED-journal").exists(), "with its journal")
        assertEquals(true, files.stopMarked(STOPPED, USER), "and its mark")
    }
}
