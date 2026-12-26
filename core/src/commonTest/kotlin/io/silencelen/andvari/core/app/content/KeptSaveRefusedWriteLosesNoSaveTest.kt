package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A kept-save write the device refuses with the account open (a full disk) loses no save.
 *
 * A plain Save (no new files) keeps its record at the press. When the device refuses that record, the Save fails before
 * anything moves, with the line that says nothing was saved: nothing is queued or sent, and the editor keeps its draft.
 * The same Save lands once the device writes again.
 *
 * A second Save of the same editor reuses the first Save's kept record. When the device refuses the second Save's new
 * file, the first Save's record and its file stay as they were, and are finished after the next unlock.
 */
class KeptSaveRefusedWriteLosesNoSaveTest {
    /** The kept-save record, whose writes the device refuses while [refusing]. */
    private class RefusingRecord : FillSnapshotStore {
        val inner = InMemoryFillSnapshots()
        var refusing = false
        var refusedWrites = 0
        override fun write(bytes: ByteArray): Boolean {
            if (refusing) {
                refusedWrites++
                return false
            }
            return inner.write(bytes)
        }
        override fun read(): ByteArray? = inner.read()
        override fun delete() = inner.delete()
        val bytes: ByteArray? get() = inner.bytes
    }

    /** The files set aside, whose writes the device refuses while [refusing]. */
    private class RefusingBlobs : BlobStore {
        val inner = InMemoryBlobs()
        var refusing = false
        override fun put(id: String, bytes: ByteArray): Boolean = if (refusing) false else inner.put(id, bytes)
        override fun get(id: String): ByteArray? = inner.get(id)
        override fun delete(id: String) = inner.delete(id)
        override fun ids(): List<String> = inner.ids()
        override fun clear() = inner.clear()
    }

    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = RefusingRecord()
        val files = RefusingBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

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
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun content(r: ItemRig, s: Stores): EngineVaultContent {
        r.server.echo = true
        r.server.journal = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    /** The app opened again over the same copy and stores: the editor is gone. */
    private fun reopened(r: ItemRig, s: Stores, old: EngineVaultContent): EngineVaultContent {
        old.close()
        return EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    @Test
    fun aPlainSaveWhoseRecordTheDeviceRefuses_failsBeforeAnythingMoves_andTheSameSaveLandsOnceTheDeviceWrites() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val a = content(r, s)
        a.openAttachmentDraft(null)
        val draft = assertNotNull(a.state.attachmentDraft, "bed: the editor is open")
        s.keptSaves.refusing = true
        val refused = a.saveLogin(null, login("Passport"), null)
        assertTrue(s.keptSaves.refusedWrites > 0, "presence: the Save asked the device to keep its record (then: $refused)")
        assertEquals(ContentCopy.PLAIN_SAVE_NOT_KEPT, assertIs<ActionResult.Failed>(refused, "the refused record fails the Save: $refused").message)
        assertEquals(draft, a.state.attachmentDraft, "the editor is still open, its draft as it was")
        assertTrue(r.server.pushes.isEmpty(), "no item was sent")
        assertTrue(a.state.items.isEmpty(), "no item landed")
        assertTrue(r.cache.pending().isEmpty(), "no change waits in the queue")
        assertTrue(s.queue.entries().isEmpty(), "no put was queued")
        assertNull(s.keptSaves.bytes, "no kept-save record was written")

        // Space is freed: the same Save, from the same editor, lands.
        s.keptSaves.refusing = false
        assertEquals(ActionResult.Ok, a.saveLogin(null, login("Passport"), null), "the device writes again: the same Save lands")
        assertTrue(r.server.pushes.isNotEmpty(), "the landing Save sent its item")
        a.syncQuietly()
        assertEquals("Passport", a.state.items.single().name)
    }

    @Test
    fun aSecondSaveWhoseNewFileTheDeviceRefuses_leavesTheFirstSavesRecordAndFile_finishedAfterTheNextUnlock() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val s = Stores()
        var a = content(r, s)
        assertEquals(ActionResult.Ok, a.saveLogin(null, login("Bank"), null), "bed: Bank is saved")
        val id = a.state.items.single { it.name == "Bank" }.itemId
        // Save 1, with file A: kept, and unfinished (the server cannot be reached).
        r.server.offline = true
        a.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, a.addAttachment("a.txt", "file a".encodeToByteArray()))
        val fileA = assertNotNull(a.state.attachmentDraft).added.single().id
        assertNotEquals(ActionResult.Ok, a.saveLogin(id, login("Bank kept"), null), "bed: Save 1 cannot reach the server")
        assertEquals(1, a.keptSavesWaiting(), "bed: Save 1 is kept to finish")
        assertTrue(fileA in s.files.inner.ids(), "bed: with its file A set aside")
        // Save 2 of the same editor adds file B, which the device refuses to set aside.
        assertEquals(ActionResult.Ok, a.addAttachment("b.txt", "file b".encodeToByteArray()))
        s.files.refusing = true
        val second = a.saveLogin(id, login("Bank kept again"), null)
        s.files.refusing = false
        assertEquals(ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE), second, "Save 2's refused file fails it")
        assertEquals(1, a.keptSavesWaiting(), "Save 1's kept record stays")
        assertTrue(fileA in s.files.inner.ids(), "and Save 1's file A stays set aside")

        // The editor is lost (the app closed), and the next unlock is online.
        a = reopened(r, s, a)
        r.server.offline = false
        assertEquals(1, a.keptSavesWaiting(), "the next unlock finds Save 1 kept")
        assertEquals(ActionResult.Ok, a.syncQuietly())
        assertEquals(ActionResult.Ok, a.syncQuietly())
        val row = r.server.itemRows.values.single { !it.deleted && it.itemId == id }
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals("Bank kept", doc.name, "Save 1 is finished")
        assertEquals(listOf(fileA), row.attachmentIds, "with its file A on the item")
        assertTrue(r.server.attachments.containsKey(fileA), "and the server holds A")
        assertEquals(0, a.keptSavesWaiting(), "nothing stays kept")
    }
}
