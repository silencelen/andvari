package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.placeStopped
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The start decides whether a database belongs to this server by reading it only, before the start-up step brings an
 * older database of this baseline up to it. A database of another server that lacks a table the start-up step would add
 * is refused with the file exactly as it was: the step never ran on it, so nothing was written to it.
 */
class PutBackRefusedBeforeCatchUpTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** The table the start-up step adds where it is missing; nothing that decides whose database it is reads it. */
    private val addedTable = "attachment_released"

    private fun hasTable(f: java.io.File): Boolean =
        connect(f).use { c -> c.count("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='$addedTable'") > 0 }

    @Test
    fun theStart_refusesAnotherServersDatabaseThatLacksATable_beforeTheStartUpStep_andChangesNoByte() {
        val s = server()
        val other = PutBackSeam.anotherInstance()
        connect(other.db).use { c -> c.createStatement().use { it.executeUpdate("DROP TABLE $addedTable") } }
        assertFalse(hasTable(other.db), "precondition: the other server's database lacks the table")
        assertEquals("header 2/2", header(other.db), "precondition: the other server's database is in write-ahead mode")
        placeStopped(s, other.db)
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse another server's database; it served it:\n$started")
        assertEquals(1, started.code, "$started")
        assertTrue(PutBackSeam.namesTheTie(started.refusal), "the refusal names the tie: $started")
        assertTrue(started.lines.none { "brought up" in it }, "the start-up step did not run on the database:\n$started")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
        assertFalse(hasTable(s.db), "the table was not added")
    }
}
