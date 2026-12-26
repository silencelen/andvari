package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.services
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.withCard0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A snapshot taken after a move of the server's address (a new card names the new origin) still holds the tie made
 * over the earlier origin, which card 0 of its own chain names; it is put back on the server whose `andvari.env` names
 * the new origin. `andvari admin restored` accepts it: it says that the tie moved from the earlier origin to the new
 * one, writes the move to the audit once, and the start then listens.
 */
class PutBackReTieByRestoredTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** The origin the server moves to: card 1 names it, then `andvari.env` does. */
    private val movedTo = "http://127.0.0.1:8081"

    @Test
    fun restored_afterAMove_movesATieOverAnOriginItsOwnCardNames_saysSo_auditsIt_andTheStartListens() {
        val s = server()
        val op = withCard0(s)
        val firstOrigin = config(s).canonicalOrigin
        assertNotEquals(firstOrigin, movedTo, "precondition: the move changes the origin")
        // The origin the stored tie is made over: card 0 names it.
        val tiedOrigin = firstOrigin
        val enumSecret = config(s).enumSecret
        val svc = services(s)
        try {
            svc.db.tx { c ->
                val setup = svc.instance.setupOn(c) ?: error("the instance setup row is missing")
                val head = svc.instance.head(c) ?: error("card 0 is missing")
                val fp = svc.config.recoveryFpOrNone
                val frame = op.identity.frame(
                    4,
                    TestKit.cardStatement(setup.instanceId, 1, head.hash, movedTo, setup.name, svc.config.instanceKind, op.userId, op.identity.edPub, fp, 2),
                )
                c.exec(
                    "INSERT INTO instance_cards(seq,hash,frame,operatorId,name,recoveryFp,storedAt) VALUES(1,?,?,?,?,?,2)",
                    sha256Hex(frame), Bytes.toB64(frame), op.userId, setup.name, fp,
                )
                c.exec(
                    "INSERT INTO meta(key,value) VALUES('instanceTie',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                    ServerCrypto.instanceTie(enumSecret, tiedOrigin),
                )
            }
        } finally {
            svc.close()
        }
        nightly(s)
        putBack(s)
        HostCli.editEnvFile(s.env, mapOf("ANDVARI_CANONICAL_ORIGIN" to movedTo))
        assertEquals(movedTo, config(s).canonicalOrigin, "precondition: the settings name the new origin, as card 1 does")

        val r = restored(s)
        assertEquals(0, r.code, "`andvari admin restored` must accept a tie over an origin its own card names:\n${r.out}\n${r.err}")
        assertTrue(
            r.out.lines().any { firstOrigin in it && movedTo in it && "server card 0" in it },
            "the run says that the tie moved from the earlier origin to the new one:\n${r.out}",
        )
        connect(s.db).use { c ->
            assertEquals(1L, c.count("SELECT COUNT(*) FROM audit WHERE type='instance_tie_moved'"), "the move is in the audit once")
            assertEquals(
                ServerCrypto.instanceTie(enumSecret, movedTo),
                c.queryOne("SELECT value FROM meta WHERE key='instanceTie'") { it.getString(1) },
                "the database is now tied to the new origin",
            )
        }
        val started = start(s)
        assertTrue(started.listened, "the start after the run listens:\n$started")
    }
}
