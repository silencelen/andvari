package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.services
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import io.silencelen.andvari.server.PutBackWorld.withCard0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * After a move of the server's address (a new card names the new origin, then `andvari.env` does), the start moves the
 * database's tie to the new origin only when the tie it holds is the one of an origin a card of the database's own
 * chain names. A database whose tie was made over an origin that no card of its chain names is not this server's, even
 * when its newest card matches the settings: the start refuses it, names the tie, and changes no byte.
 */
class PutBackTieUnnamedOriginTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    /** The origin the server moves to: card 1 names it, then `andvari.env` does. */
    private val movedTo = "http://127.0.0.1:8081"

    /** An origin no card of the database names. */
    private val unnamed = "http://127.0.0.1:8082"

    @Test
    fun theStart_afterAMove_refusesATieOverAnOriginNoCardNames_andChangesNoByte() {
        val s = server()
        val op = withCard0(s)
        val firstOrigin = config(s).canonicalOrigin
        assertNotEquals(firstOrigin, movedTo, "precondition: the move changes the origin")
        assertNotEquals(firstOrigin, unnamed, "precondition: card 0 does not name the tied origin")
        val tiedOrigin = unnamed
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
                    ServerCrypto.instanceTie(svc.config.enumSecret, tiedOrigin),
                )
            }
        } finally {
            svc.close()
        }
        HostCli.editEnvFile(s.env, mapOf("ANDVARI_CANONICAL_ORIGIN" to movedTo))
        assertEquals(movedTo, config(s).canonicalOrigin, "precondition: the settings name the new origin, as card 1 does")
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse a tie over an origin no card names; it served the database:\n$started")
        assertEquals(1, started.code, "$started")
        assertTrue(PutBackSeam.namesTheTie(started.refusal), "the refusal names the tie: $started")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }
}
