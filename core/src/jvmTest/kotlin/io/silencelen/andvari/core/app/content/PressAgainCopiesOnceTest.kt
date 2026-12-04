package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.items.HeldPick
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultDeparture
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A copy of several items cut short part way, then the same press again, on the real engine: every item ends up in the
 * target exactly once. A copy confirmed by the first press is never made a second time; the copies the first press did
 * not confirm are made by the second.
 */
class PressAgainCopiesOnceTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** A shared vault this device can write, holding one item per name; answers the content and the item ids. */
    private fun sharedWith(names: List<String>): Triple<ItemRig, ContentController, List<String>> {
        val r = ItemRig()
        val ids = names.map { r.id() }
        val rows = names.indices.map { r.itemRow(ids[it], r.shared, r.sharedKey, r.doc.copy(name = names[it])) }
        rows.forEach { r.server.itemRows[it.itemId] = it }
        r.openShared(items = rows)
        r.server.echo = true
        r.server.journal = true
        val c = ContentController(EngineContentSource(r.engine), r.crypto, Host(r), null)
        runBlocking { c.refresh() }
        return Triple(r, c, ids)
    }

    /** The items the server holds in the personal vault now, by the name each carries (one entry per item). */
    private fun inPersonal(r: ItemRig): List<String> {
        val live = r.server.itemRows.values.filter { it.vaultId == r.personal && !it.deleted }.map { it.itemId }.toSet()
        return r.server.pushes.flatten()
            .filter { it.vaultId == r.personal && it.op == MutationOp.PUT && it.itemId in live }
            .distinctBy { it.itemId }
            .map { r.pushedDoc(it).name }
            .sorted()
    }

    /** From the [n]th push on, pushes into the personal vault are answered with no result at all. */
    private fun emptyAnswerFrom(r: ItemRig, n: Int) {
        var pushes = 0
        r.server.hold = { route -> if (route == "push" && ++pushes == n) r.server.emptyResultsVaults.add(r.personal) }
    }

    /** The [n]th push gets no answer: the device is offline from there. */
    private fun offlineAt(r: ItemRig, n: Int) {
        var pushes = 0
        r.server.hold = { route -> if (route == "push" && ++pushes == n) r.server.offline = true }
    }

    private fun answerAgain(r: ItemRig) {
        r.server.hold = null
        r.server.emptyResultsVaults.clear()
        r.server.offline = false
    }

    @Test
    fun twoItems_theSecondGetsAnEmptyAnswer_pressAgain_eachIsInPersonalOnce() = runBlocking<Unit> {
        val (r, c, _) = sharedWith(listOf("A", "B"))
        emptyAnswerFrom(r, 2)
        assertTrue(c.saveVaultItemsToPersonal(r.shared) is ActionResult.Failed)
        assertEquals(listOf("A"), inPersonal(r), "the first copy is confirmed, the second is not")
        answerAgain(r)
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(listOf("A", "B"), inPersonal(r), "each item once")
    }

    @Test
    fun twoItems_offlineAtTheSecond_pressAgain_eachIsInPersonalOnce() = runBlocking<Unit> {
        val (r, c, _) = sharedWith(listOf("A", "B"))
        offlineAt(r, 2)
        assertTrue(c.saveVaultItemsToPersonal(r.shared) is ActionResult.Failed)
        assertEquals(listOf("A"), inPersonal(r))
        answerAgain(r)
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(listOf("A", "B"), inPersonal(r), "each item once")
    }

    @Test
    fun fiveItems_threeConfirmed_pressAgain_eachIsInPersonalOnce() = runBlocking<Unit> {
        val names = listOf("A", "B", "C", "D", "E")
        val (r, c, _) = sharedWith(names)
        emptyAnswerFrom(r, 4)
        assertTrue(c.saveVaultItemsToPersonal(r.shared) is ActionResult.Failed)
        assertEquals(3, inPersonal(r).size, "three copies confirmed")
        answerAgain(r)
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(names, inPersonal(r), "each item once")
    }

    @Test
    fun aCopyConfirmedThenDeletedByThePerson_isMadeAgainOnTheNextPress() = runBlocking<Unit> {
        val (r, c, _) = sharedWith(listOf("A", "B"))
        emptyAnswerFrom(r, 2)
        assertTrue(c.saveVaultItemsToPersonal(r.shared) is ActionResult.Failed)
        answerAgain(r)
        val copyOfA = r.server.itemRows.values.single { it.vaultId == r.personal && !it.deleted }.itemId
        assertTrue(r.engine.remove(copyOfA) is io.silencelen.andvari.core.client.items.ItemResult.Ok)
        r.engine.sync()
        assertEquals(emptyList(), inPersonal(r))
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(listOf("A", "B"), inPersonal(r), "the deleted copy is not counted as saved")
    }

    /** The shared vault with [names] is held: the person was removed, and the device keeps its copy and its key. */
    private fun heldWith(names: List<String>): Triple<ItemRig, ContentController, List<String>> {
        val (r, c, ids) = sharedWith(names)
        r.server.echo = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        runBlocking { r.engine.sync() }
        r.server.echo = true
        runBlocking { c.refresh() }
        return Triple(r, c, ids)
    }

    @Test
    fun heldItemsBroughtIn_theSecondGetsAnEmptyAnswer_pressAgain_eachIsThereOnce() = runBlocking<Unit> {
        val (r, c, ids) = heldWith(listOf("A", "B"))
        val picks = ids.map { HeldPick(it, null) }
        emptyAnswerFrom(r, 2)
        assertTrue(c.bringHeldItemsInto(r.shared, r.personal, picks).result is ActionResult.Failed)
        answerAgain(r)
        c.bringHeldItemsInto(r.shared, r.personal, picks)
        assertEquals(listOf("A", "B"), inPersonal(r), "each item once")
    }

    @Test
    fun heldItemsBroughtIn_offlineAtTheSecond_pressAgain_eachIsThereOnce() = runBlocking<Unit> {
        val (r, c, ids) = heldWith(listOf("A", "B"))
        val picks = ids.map { HeldPick(it, null) }
        offlineAt(r, 2)
        assertTrue(c.bringHeldItemsInto(r.shared, r.personal, picks).result is ActionResult.Failed)
        answerAgain(r)
        c.bringHeldItemsInto(r.shared, r.personal, picks)
        assertEquals(listOf("A", "B"), inPersonal(r), "each item once")
    }
}
