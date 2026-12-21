package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentOfferSends
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.OfferSend
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Keep me signed in" off on a computer: what is not sent yet is held in memory only, in the platform's own records.
 * Quitting asks first when anything of the account's unsent work would be lost: an unfinished restore while locked, and
 * an offer's save sent whose answer was lost, open and locked, count as kept saves and moves do.
 *
 * Three cases left this class when the rule changed: with the vault open an unfinished restore leaves the quit silent
 * (its plan cannot count what is left), and lines of loss not yet seen leave the quit's count, open and locked, since
 * the lock note on disk keeps their mark through a quit and the next start says the existing line.
 */
class EngineQuitAsksForRestoresOffersAndLossLinesTest {
    private val crypto = createCryptoProvider()

    /** Signed up with the platform's consent switched off, locked and opened again: the vault is open, held in memory. */
    private fun env(): Env = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.consent.on = false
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

    /**
     * A restore under way: its record says a vault was started whose batches were not all acknowledged, written to the
     * account's restore records the restore's host hands the run (the store; no rig here leaves a run half done).
     */
    private fun Env.restoreUnderWay() {
        val (o, u) = account()
        app.stores.restoreRecords(o, u, true).replace("restore-1", PLAN)
        assertTrue(BackupRestore.unfinished(PLAN), "the record says a restore that has not finished")
    }

    /** An offer's save whose put went and whose answer was lost: its record written before the put, then as it went. */
    private fun Env.offerSentAnswerLost() {
        val sends = controller().field("offerSends") as ContentOfferSends
        val (o, u) = account()
        val send = OfferSend(sends, o, u, "item-1", "vault-1", "change-1", 1L)
        assertTrue(sends.open(send), "the record is written before the put goes")
        assertTrue(send.sending(null, null), "the record holds the put as it went")
        assertEquals(setOf("change-1"), sends.held(), "no answer came: the record stays until a settle ends it")
    }

    /** Which records of unsent work are held in the platform's records, restores aside, and the restores not finished. */
    private fun Env.held(): String = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        val at = (ContentStores.WORK_RECORDS - ContentStores.RESTORES).filter { records.records[prefix + it]?.read() != null }
        val restores = app.stores.restoreRecordTexts(o, u)?.count { BackupRestore.unfinished(it) }
        "records=${at.joinToString(",", "[", "]") { it.removePrefix("-") }} unfinishedRestores=$restores core=${app.stores.holdsKeptInMemory(o, u)}"
    }

    /** Open: no save and no move kept to finish, and what [held] finds. */
    private fun Env.openBed(): String =
        "kept=${assertNotNull(app.content).keptSavesWaiting()} moving=${assertNotNull(app.vault).content.movesWaiting()} ${held()}"

    @Test fun lockedWithOnlyAnUnfinishedRestoreTheQuitAsks() = runBlocking<Unit> {
        val e = env()
        e.restoreUnderWay()
        val open = e.openBed()
        e.app.lock()
        assertEquals(
            "kept=0 moving=0 records=[] unfinishedRestores=1 core=false | LOCKED records=[] unfinishedRestores=1 core=false",
            "$open | ${e.app.snapshot.phase} ${e.held()}",
            "the bed: the restore's record alone, kept through the lock",
        )
        assertNotEquals(0, e.app.waitingInMemory(), "locked, the unfinished restore's record would be lost by quitting: the quit asks")
    }

    @Test fun openWithOnlyAnOfferSendWhoseAnswerWasLostTheQuitAsks() = runBlocking<Unit> {
        val e = env()
        e.offerSentAnswerLost()
        assertEquals("kept=0 moving=0 records=[offer-sends] unfinishedRestores=0 core=false", e.openBed(), "the bed: the offer's send alone")
        assertNotEquals(0, e.app.waitingInMemory(), "open, the offer's put whose answer was lost would be lost by quitting: the quit asks")
    }

    @Test fun lockedWithOnlyAnOfferSendWhoseAnswerWasLostTheQuitAsks() = runBlocking<Unit> {
        val e = env()
        e.offerSentAnswerLost()
        val open = e.openBed()
        e.app.lock()
        assertEquals(
            "kept=0 moving=0 records=[offer-sends] unfinishedRestores=0 core=false | LOCKED records=[offer-sends] unfinishedRestores=0 core=false",
            "$open | ${e.app.snapshot.phase} ${e.held()}",
            "the bed: the offer's send alone, kept through the lock",
        )
        assertNotEquals(0, e.app.waitingInMemory(), "locked, the offer's put whose answer was lost would be lost by quitting: the quit asks")
    }

    private companion object {
        /** A restore's record that its own check reads as not finished. */
        const val PLAN = """{"fileId":"file-1","started":["vault-1"],"restored":{},"refused":{}}"""
    }
}
