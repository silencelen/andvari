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
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * "Keep me signed in" off on a computer, the vault open: for each kind of unsent work the quit counts
 * ([ContentStores.QUIT_WORK], read from the list itself), a readable record of that kind alone gives the quit a number,
 * never null. A null with the vault open would show the locked quit line, which is untrue while open. A kind added to
 * the list without a bed here fails, naming the kind: give it a bed and an open count.
 */
class EngineOpenQuitCountsEachQuitKindTest {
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
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it. */
    private fun Env.keepMove() {
        val moves = controller().field("moves") as ContentMoves
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>(moves.prepare("item-1", 1L, "vault-2", true, false) { plan })
        assertEquals(1, assertNotNull(app.vault).content.movesWaiting(), "the move is kept to finish")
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

    /** A restore under way: its record says a vault was started whose batches were not all acknowledged. */
    private fun Env.restoreUnderWay() {
        val (o, u) = account()
        app.stores.restoreRecords(o, u, true).replace("restore-1", PLAN)
        assertTrue(BackupRestore.unfinished(PLAN), "the record says a restore that has not finished")
    }

    private fun bed(make: suspend Env.() -> Unit): suspend Env.() -> Unit = make

    /** One bed per kind the quit counts: a readable record of that kind alone, made as the app makes it. */
    private val beds: Map<String, suspend Env.() -> Unit> = mapOf(
        ContentStores.KEPT_SAVES to bed { saveKept() },
        ContentStores.MOVES to bed { keepMove() },
        ContentStores.OFFER_SENDS to bed { offerSentAnswerLost() },
        ContentStores.RESTORES to bed { restoreUnderWay() },
    )

    /** The bed for [kind]; a kind with none fails here, naming it. */
    private fun bedFor(kind: String): suspend Env.() -> Unit = beds[kind] ?: fail("$kind: $NO_BED")

    /**
     * The kinds of unsent work held readable now: each record in the platform's records that reads with bytes, restores
     * aside, and the restores when one of the restore records (all of them readable) is not finished.
     */
    private fun Env.held(): List<String> = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        val at = (ContentStores.WORK_RECORDS - ContentStores.RESTORES).filter { records.records[prefix + it]?.read() != null }
        val restores = assertNotNull(app.stores.restoreRecordTexts(o, u), "every restore record can be read")
        at + listOfNotNull(ContentStores.RESTORES.takeIf { restores.any { BackupRestore.unfinished(it) } })
    }

    @Test fun openEachKindTheQuitCountsGivesTheQuitANumber() = runBlocking<Unit> {
        assertTrue(ContentStores.QUIT_WORK.isNotEmpty(), "the quit counts some kind")
        val counted = ContentStores.QUIT_WORK.map { kind ->
            val make = bedFor(kind)
            val e = env()
            e.make()
            val vault = assertNotNull(e.app.vault, "$kind: the vault is open")
            assertEquals(
                "held=[$kind] atRest=false",
                "held=${e.held().joinToString(",", "[", "]")} atRest=${vault.keptAtRest}",
                "$kind: the bed is a readable record of this kind alone, held in memory",
            )
            val n = e.app.waitingInMemory()
            assertNotNull(n, "$kind: open, a readable record of this kind alone gives the quit no number: the locked line would show")
            "$kind=$n"
        }
        println("open quit counts: ${counted.joinToString(" ")}")
    }

    @Test fun aKindWithNoBedFailsNamingTheKind() {
        val e = assertFailsWith<AssertionError> { bedFor("-a-new-kind") }
        assertEquals("-a-new-kind: $NO_BED", e.message)
    }

    private companion object {
        const val NO_BED = "no open-count check for this kind: give it a bed and an open count"

        /** A restore's record that its own check reads as not finished. */
        const val PLAN = """{"fileId":"file-1","started":["vault-1"],"restored":{},"refused":{}}"""
    }
}
