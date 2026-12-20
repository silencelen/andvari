package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A save with files whose upload the process ends midway (no lock, no close, nothing after the stop runs) is finished
 * by the next opening over the same stores: the item lands once, with both files under the ids they were given.
 */
class KeptSaveUploadKilledMidwayFinishedTest {
    /** The content's stores, which outlive a process. */
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    /** One opening of the same account: the same UVK and identity, a new object. */
    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private fun content(r: ItemRig, account: OpenedAccount, s: Stores, restarted: Boolean): EngineVaultContent {
        r.server.echo = true
        r.server.journal = true
        val engine = if (restarted) r.restarted() else r.engine
        return EngineVaultContent(engine, r.crypto, TestHost(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    @Test
    fun aSaveWithTwoFilesKilledAfterTheFirstUpload_isFinishedAtTheNextOpening_underTheSameIds_once() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val a = content(r, unlock(r), s, restarted = false)
        a.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, a.addAttachment("one.pdf", "page one".encodeToByteArray()))
        assertEquals(ActionResult.Ok, a.addAttachment("two.pdf", "page two".encodeToByteArray()))

        // The process ends as the second file's upload goes out: that call never returns, and nothing after it runs.
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var uploads = 0
        r.server.hold = { route ->
            if (route == "upload" && ++uploads == 2) {
                entered.complete(Unit)
                never.await()
            }
        }
        CoroutineScope(Job()).launch(Dispatchers.Unconfined) { a.saveLogin(null, login("Passport"), null) }
        entered.await()
        r.server.hold = null

        // Control: at the stop the server holds the first file and no item, and the save is kept with both files.
        val firstFile = r.server.uploads.single()
        assertEquals(setOf(firstFile), r.server.attachments.keys, "the first file landed")
        assertTrue(r.server.pushes.isEmpty(), "no item was sent")
        assertTrue(r.server.itemRows.isEmpty(), "the server holds no item")
        val kept = assertNotNull(s.keptSaves.bytes, "the save is kept")
        assertEquals(2, s.files.ids().size, "both files are set aside")
        assertContentEquals(kept, s.keptSaves.bytes, "nothing ran after the stop")

        // The next opening, over the same stores.
        val b = content(r, unlock(r), s, restarted = true)
        assertEquals(ActionResult.Ok, b.syncQuietly())
        assertEquals(ContentCopy.KEPT_SAVE_DONE, b.state.notice)
        val item = b.state.items.single()
        assertEquals("Passport", item.name)
        assertEquals(listOf("one.pdf", "two.pdf"), b.itemDetail(item.itemId)!!.attachments.map { it.name }.sorted())
        assertTrue(firstFile in r.server.attachments, "the first file keeps its id")
        assertEquals(2, r.server.attachments.size, "two files on the server, no third id")
        val read = r.server.attachments.keys.map { b.readAttachment(item.itemId, it) }
        assertEquals(setOf("page one", "page two"), read.map { assertNotNull(it.bytes, "error: ${it.error}").decodeToString() }.toSet())

        // Absence: one put of the item, no second item, and the record and its set-aside files go.
        assertEquals(1, r.server.pushes.flatten().count { it.itemId == item.itemId && it.op == MutationOp.PUT }, "the item is sent once")
        assertEquals(1, r.server.itemRows.size, "no second item")
        assertNull(s.keptSaves.bytes, "done: the record goes")
        assertTrue(s.files.ids().isEmpty(), "and the files set aside for it")
    }
}
