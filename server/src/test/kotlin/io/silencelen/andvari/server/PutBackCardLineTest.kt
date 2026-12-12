package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.header
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.withCard0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A put-back snapshot whose newest stored card is not a frame at all: `andvari admin restored` refuses it with the
 * line that says the card can't be read, on its error output, and leaves the database in rollback mode.
 */
class PutBackCardLineTest {
    @Test
    fun restored_onANewestCardThatIsNoFrame_saysTheCardCantBeRead() {
        val s = server()
        withCard0(s)
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.exec("UPDATE instance_cards SET frame=? WHERE seq=0", "#not a frame#") }
        val r = restored(s)
        assertNotEquals(0, r.code, "${r.out} ${r.err}")
        assertTrue(
            InstanceTie.CARD_UNREADABLE in r.err,
            "the error output says the card can't be read:\n${r.err}",
        )
        assertEquals("header 1/1", header(s.db), "the database is still in rollback mode")
    }
}
