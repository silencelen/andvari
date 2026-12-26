package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentMoves
import io.silencelen.andvari.core.app.content.ContentOfferSends
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.OfferSend
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The three ends that delete what waits on this device, signing out, deleting the account and forgetting the server,
 * share one count of unsent work. Each kind of unsent work alone must be in it: as a number where it can be counted,
 * as "cannot tell" (null) where it cannot, and never as none, since a count of none lets the end go without asking.
 *
 * With the vault open, a save kept to finish and a move kept to finish are each one change (they always were), and a
 * save from the weak-password offer whose answer was lost is one change too. With the vault locked none of them can be
 * read, so the ends cannot tell: within a run, and after the app was ended and started again over the same device.
 * An unfinished restore is left out of this count on purpose: its backup file stays.
 *
 * Each open case runs on a phone, whose records lie at rest, and on a computer with "Keep me signed in" off, whose
 * records are held in memory.
 */
class EngineEndsCountEachKindTest {
    private val crypto = createCryptoProvider()

    /** Where the records lie: at rest on a phone, in memory on a computer with the switch off. */
    private enum class Device { PHONE, COMPUTER_SWITCH_OFF }

    /** Signed up and opened again: the vault is open. */
    private fun env(device: Device): Env = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = device == Device.COMPUTER_SWITCH_OFF).also { it.server.fileMaxBytes = 1_000_000 }
        if (device == Device.COMPUTER_SWITCH_OFF) e.consent.on = false
        e.signUp()
        e.app.lock()
        e.unlock()
        e
    }

    private fun Env.controller(): ContentController {
        val content = assertNotNull(app.vault).content
        return EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
    }

    private fun ContentController.field(name: String): Any? =
        ContentController::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept() {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("Doc.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login("Doc"), null))
        assertEquals(1, c.keptSavesWaiting(), "bed: the save is kept to finish")
    }

    /** A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it. */
    private fun Env.keepMove() {
        val moves = controller().field("moves") as ContentMoves
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>(moves.prepare("item-1", 1L, "vault-2", true, false) { plan })
        assertEquals(1, assertNotNull(app.vault).content.movesWaiting(), "bed: the move is kept to finish")
    }

    /** A save from the weak-password offer whose put went and whose answer was lost. */
    private fun Env.offerSentAnswerLost() {
        val sends = controller().field("offerSends") as ContentOfferSends
        val (o, u) = account()
        val send = OfferSend(sends, o, u, "item-1", "vault-1", "change-1", 1L)
        assertTrue(sends.open(send), "bed: the record is written before the put goes")
        assertTrue(send.sending(null, null), "bed: the record holds the put as it went")
        assertEquals(setOf("change-1"), sends.held(), "bed: no answer came, so the record stays until a settle ends it")
    }

    /** The three ends' counts: the sign-out's, the account deletion's and the forget's (the kept account at its server). */
    private fun Env.ends(): Triple<Int?, Int?, Int?> {
        val (o, _) = account()
        return Triple(app.signOutCheck()?.unsentChanges, app.endCounts().first, app.stopForForgetting(o).count)
    }

    private fun Env.endsSay(): String = ends().let { (s, d, f) -> "sign-out=$s delete=$d forget=$f" }

    /** The sign-out's and the forget's counts cannot tell, never none, and the sign-out asks. */
    private fun Env.lockedEndsCannotTell(what: String) {
        val (signOut, _, forget) = ends()
        assertEquals("sign-out=null forget=null", "sign-out=$signOut forget=$forget", "$what: the ends cannot tell, never none")
        assertTrue(assertNotNull(app.signOutCheck(), "$what: the sign-out has its check").needsConfirmation, "$what: the sign-out asks")
    }

    /** [make] alone, the vault open: each end's count must be [expected]. */
    private fun openCase(what: String, expected: Int, make: suspend Env.() -> Unit) = runBlocking<Unit> {
        for (device in Device.values()) {
            val e = env(device)
            assertEquals("sign-out=0 delete=0 forget=0", e.endsSay(), "$what, $device: bed: nothing waits before the bed")
            e.make()
            assertNotNull(e.app.vault, "$what, $device: the vault is open")
            assertEquals("sign-out=$expected delete=$expected forget=$expected", e.endsSay(), "$what, $device, open: every end counts it")
        }
    }

    @Test fun openASaveKeptToFinishIsOneChangeForEveryEnd() = openCase("a save kept to finish", 1) { saveKept() }

    @Test fun openAMoveKeptToFinishIsOneChangeForEveryEnd() = openCase("a move kept to finish", 1) { keepMove() }

    @Test fun openAnOfferSaveWhoseAnswerWasLostIsOneChangeForEveryEnd() = openCase("an offer save whose answer was lost", 1) { offerSentAnswerLost() }

    @Test fun lockedAnOfferSaveWhoseAnswerWasLostLeavesTheEndsUnableToTell() = runBlocking<Unit> {
        for (device in Device.values()) {
            val e = env(device)
            e.offerSentAnswerLost()
            e.app.lock()
            assertNull(e.app.vault, "$device: the vault is locked")
            e.lockedEndsCannotTell("an offer save whose answer was lost, $device, locked")
        }
    }

    /**
     * The road of a phone whose app was ended while the answer was awaited: the offer save's record lies at rest, and a
     * new process over the same device starts at the lock screen, where the person signs out or forgets the server.
     */
    @Test fun afterARestartLockedAnOfferSaveWhoseAnswerWasLostLeavesTheEndsUnableToTell() = runBlocking<Unit> {
        val e = env(Device.PHONE)
        e.offerSentAnswerLost()
        val (o, u) = e.account()
        // The app ends here, unasked; a new process starts over the same state, records and files.
        val next = RestoredStopRig.env(crypto, from = e)
        assertNotNull(next.app.snapshot.locked, "the new process starts at the lock screen")
        assertNull(next.app.vault, "and no vault is open")
        assertTrue(next.app.stores.workAtRest(o, u, listOf(ContentStores.OFFER_SENDS)), "bed: the offer save's record outlived the process, at rest")
        next.lockedEndsCannotTell("an offer save whose answer was lost, after a restart, locked")
    }
}
