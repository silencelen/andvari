package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentMoves
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * "Keep me signed in" on, on a computer: what is not sent yet is kept at rest in the platform's own records, and
 * quitting from the lock screen loses none of it. A move into another vault kept to finish is then asked about no more
 * than a save kept to finish is: locked, the same state with either answers the same.
 */
class EngineLockedQuitAtRestAsksNoMoreTest {
    private val crypto = createCryptoProvider()

    /** Signed up with the platform's consent switched on, locked and opened again: the vault is open, kept at rest. */
    private fun env(): Env = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        e.consent.on = true
        e.signUp()
        e.app.lock()
        e.unlock()
        e
    }

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it. */
    private fun Env.keepMove() {
        val content = assertNotNull(app.vault).content
        val controller = EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
        val moves = ContentController::class.java.getDeclaredField("moves").apply { isAccessible = true }.get(controller) as ContentMoves
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>(moves.prepare("item-1", 1L, "vault-2", true, false) { plan })
        assertEquals(1, content.movesWaiting(), "the move is kept to finish")
    }

    /** Open: what is kept to finish, and whether the open copy is kept at rest. */
    private fun Env.openBed(): String = assertNotNull(app.vault).let { v ->
        "kept=${v.content.keptSavesWaiting()} moving=${v.content.movesWaiting()} atRest=${v.keptAtRest}"
    }

    /** Which kept records lie in the platform's records, and whether the shared code holds the account's in memory. */
    private fun Env.held(): String = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        "moves=${records.records[prefix + ContentStores.MOVES]?.read() != null} " +
            "kept=${records.records[prefix + ContentStores.KEPT_SAVES]?.read() != null} " +
            "core=${app.stores.holdsKeptInMemory(o, u)} memory=${app.stores.inMemory(o, u)}"
    }

    /** The control: with the switch on, a move kept at rest and nothing else answers as a save kept at rest does. */
    @Test fun lockedWithAMoveKeptAtRestTheQuitAnswersAsWithASaveKeptAtRest() = runBlocking<Unit> {
        val m = env()
        m.keepMove()
        val moveOpen = m.openBed()
        m.app.lock()
        val moveBed = "$moveOpen | ${m.app.snapshot.phase} ${m.held()}"
        val moveAnswer = m.app.waitingInMemory()

        val s = env()
        s.saveKept("Doc")
        val saveOpen = s.openBed()
        s.app.lock()
        val saveBed = "$saveOpen | ${s.app.snapshot.phase} ${s.held()}"
        val saveAnswer = s.app.waitingInMemory()

        assertEquals(
            "kept=0 moving=1 atRest=true | LOCKED moves=true kept=false core=false memory=false" +
                " / kept=1 moving=0 atRest=true | LOCKED moves=false kept=true core=false memory=false",
            "$moveBed / $saveBed",
            "the beds: the move alone and the save alone, each kept at rest through the lock (answers: move=$moveAnswer save=$saveAnswer)",
        )
        assertEquals(saveAnswer, moveAnswer, "with the switch on, the move kept at rest asks no more than the save kept at rest")
    }
}
