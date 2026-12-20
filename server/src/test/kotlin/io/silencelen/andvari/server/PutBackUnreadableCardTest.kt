package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import io.silencelen.andvari.server.PutBackWorld.withCard0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A database whose newest stored card is not a frame at all (its text is not the encoding a frame is stored in) is
 * refused by the start the way every other database it refuses is: one line, then exit status 1, with no exception and
 * no trace of one in what it prints, and no byte of the data folder changed.
 */
class PutBackUnreadableCardTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    @Test
    fun theStart_onANewestCardThatIsNoFrame_refusesInOneLine_withoutATrace() {
        val s = server()
        withCard0(s)
        connect(s.db).use { c -> c.exec("UPDATE instance_cards SET frame=? WHERE seq=0", "#not a frame#") }
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse a database whose newest card cannot be read; it served it:\n$started")
        assertEquals(1, started.code, "$started")
        assertEquals(1, started.lines.count { "refusing to start" in it }, "one refusal line:\n$started")
        assertTrue(
            started.lines.none { "Exception" in it || it.trimStart().startsWith("at ") },
            "no exception and no trace of one:\n$started",
        )
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }
}
