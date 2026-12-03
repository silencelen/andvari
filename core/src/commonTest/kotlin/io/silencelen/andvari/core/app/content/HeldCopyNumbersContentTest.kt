package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyProgressView
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.CopySize
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.HeldRescue
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultDeparture
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * "Save items elsewhere" on a held vault ([ContentController.saveVaultItemsToPersonal]) reads its numbers from what the
 * copy makes: the held row's count, the size checked before anything is sent and the progress's total are the held items
 * with the person's waiting changes applied, less the items an earlier copy already made.
 */
class HeldCopyNumbersContentTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** The engine's own source, noting the documents sized before the copy and the progress shown as the copy starts. */
    private class Watching(val inner: ContentSource) : ContentSource by inner {
        val sized = ArrayList<List<String>>()
        val atStart = ArrayList<CopyProgressView?>()
        var content: ContentController? = null

        override fun copySize(docs: List<ItemDoc>, fileMaxBytes: Long, newVaultName: String?): CopySize {
            sized.add(docs.map { it.name }.sorted())
            return inner.copySize(docs, fileMaxBytes, newVaultName)
        }

        override suspend fun rescueHeldToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)?): ItemResult<HeldRescue> {
            atStart.add(content?.state?.copying)
            return inner.rescueHeldToPersonal(vaultId, onProgress)
        }
    }

    /**
     * A shared vault serving Router and Printer; with no answer from the server, Router is deleted and Bank and Shop are
     * made, then the person is removed and the three changes are parked with the held copy.
     */
    private fun heldWithWaitingChanges(): Pair<ItemRig, Watching> = runBlocking {
        val r = ItemRig(DurableCache())
        val router = r.id()
        r.openShared(items = listOf(r.itemRow(router, r.shared, r.sharedKey, r.doc.copy(name = "Router")), r.itemRow(r.id(), r.shared, r.sharedKey, r.doc.copy(name = "Printer"))))
        r.server.offline = true
        assertEquals(Written.QUEUED, r.engine.remove(router).ok())
        assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Bank"), vaultId = r.shared).ok().outcome)
        assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Shop"), vaultId = r.shared).ok().outcome)
        r.server.offline = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        r.engine.sync()
        r.server.echo = true
        val w = Watching(EngineContentSource(r.engine))
        r to w
    }

    private fun personalPuts(r: ItemRig, from: Int): List<String> =
        r.server.pushes.drop(from).flatten().filter { it.vaultId == r.personal && it.op == MutationOp.PUT }.map { r.pushedDoc(it).name }.sorted()

    @Test
    fun theHeldRowsCount_theSizeChecked_andTheProgressTotal_areTheItemsTheCopyMakes() = runBlocking<Unit> {
        val (r, w) = heldWithWaitingChanges()
        val c = ContentController(w, r.crypto, Host(r), null).also { w.content = it }
        c.refresh()
        assertEquals(3, c.state.held.single().itemCount, "Printer, Bank and Shop: the deleted Router is not one")
        val from = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(listOf("Bank", "Printer", "Shop"), w.sized.single(), "the size checked is the size copied")
        assertEquals(3, w.atStart.single()?.total, "the progress counts what is copied")
        assertEquals(listOf("Bank", "Printer", "Shop"), personalPuts(r, from))
        assertEquals(0, c.state.held.single().itemCount, "nothing is left to copy")
    }

    @Test
    fun aCopyCutShort_thenCopiedAgain_sizesAndCountsOnlyWhatIsLeft() = runBlocking<Unit> {
        val (r, w) = heldWithWaitingChanges()
        val c = ContentController(w, r.crypto, Host(r), null).also { w.content = it }
        c.refresh()
        val from = r.server.pushes.size
        r.server.offlineAfterNextPush = true
        assertTrue(c.saveVaultItemsToPersonal(r.shared) is ActionResult.Failed)
        r.server.offline = false
        c.refresh()
        val first = personalPuts(r, from)
        assertEquals(1, first.size)
        assertEquals(2, c.state.held.single().itemCount, "the two not copied yet")
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        val left = listOf("Bank", "Printer", "Shop") - first.toSet()
        assertEquals(left, w.sized.last(), "the second copy is sized on what is left")
        assertEquals(2, w.atStart.last()?.total)
        assertEquals(listOf("Bank", "Printer", "Shop"), personalPuts(r, from), "each item once")
    }
}
