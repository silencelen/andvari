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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * "Keep me signed in" off on a computer: what is not sent yet is held in memory only, in the platform's own records.
 * Quitting from the lock screen asks first when anything of the account would be lost: a move into another vault kept
 * to finish counts as a save kept to finish does, though nothing else waits.
 */
class EngineLockedQuitAsksForKeptMovesTest {
    private val crypto = createCryptoProvider()

    /** Signed up with the platform's consent switched off, locked and opened again: the vault is open, held in memory. */
    private fun env(): Env = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        e.consent.on = false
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

    /** Which kept records are held, and where: in the platform's records, and in the shared code's own memory. */
    private fun Env.held(): String = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        "moves=${records.records[prefix + ContentStores.MOVES]?.read() != null} " +
            "kept=${records.records[prefix + ContentStores.KEPT_SAVES]?.read() != null} core=${app.stores.holdsKeptInMemory(o, u)}"
    }

    /** A move kept to finish and nothing else not sent; locked: the quit's count is not 0, so the quit asks. */
    @Test fun lockedWithOnlyAMoveKeptToFinishTheQuitAsks() = runBlocking<Unit> {
        val e = env()
        e.keepMove()
        val open = "open=${e.app.waitingInMemory()} kept=${assertNotNull(e.app.content).keptSavesWaiting()} atRest=${assertNotNull(e.app.vault).keptAtRest}"
        e.app.lock()
        assertEquals(
            "open=1 kept=0 atRest=false | LOCKED moves=true kept=false core=false",
            "$open | ${e.app.snapshot.phase} ${e.held()}",
            "the bed: the move alone, held in the platform's records only, kept through the lock",
        )
        assertNotEquals(0, e.app.waitingInMemory(), "locked, the move kept to finish would be lost by quitting: the quit asks")
    }

    /** The control: a save kept to finish and nothing else not sent; locked: the quit asks. */
    @Test fun lockedWithOnlyASaveKeptToFinishTheQuitAsks() = runBlocking<Unit> {
        val e = env()
        e.saveKept("Doc")
        val open = "open=${e.app.waitingInMemory()} moving=${assertNotNull(e.app.vault).content.movesWaiting()} atRest=${assertNotNull(e.app.vault).keptAtRest}"
        e.app.lock()
        assertEquals(
            "open=1 moving=0 atRest=false | LOCKED moves=false kept=true core=false",
            "$open | ${e.app.snapshot.phase} ${e.held()}",
            "the bed: the kept save alone, held in the platform's records only, kept through the lock",
        )
        assertNotEquals(0, e.app.waitingInMemory(), "locked, the save kept to finish would be lost by quitting: the quit asks")
    }
}
