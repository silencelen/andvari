package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Save with new files is kept on the device before anything is sent: each file set aside, then the kept-save record
 * written. When the device refuses either write (a full disk, a read-only store), the Save fails with
 * [ContentCopy.FILE_NOT_SET_ASIDE], nothing is sent, and the editor keeps its work: the same editor, Saved again once the
 * device writes, lands the item with its file. Each test ends with that second Save, so the first failure is the
 * refusal's alone.
 */
class KeptSaveWriteRefusedKeepsTheEditorTest {
    /** The kept-save record, whose writes the device refuses while [refusing]. */
    private class RefusingRecord : FillSnapshotStore {
        val inner = InMemoryFillSnapshots()
        var refusing = false
        override fun write(bytes: ByteArray): Boolean = if (refusing) false else inner.write(bytes)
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

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /** The refused Save: it fails as FILE_NOT_SET_ASIDE, the editor still holds its file, and nothing went anywhere. */
    private fun refusedSaveKeepsTheEditor(r: ItemRig, s: Stores, a: EngineVaultContent, refused: ActionResult) {
        assertEquals(ContentCopy.FILE_NOT_SET_ASIDE, assertIs<ActionResult.Failed>(refused).message)
        val draft = assertNotNull(a.state.attachmentDraft, "the editor is still open")
        assertEquals(listOf("scan.pdf"), draft.added.map { it.name }, "and still holds the file added to it")
        assertTrue(r.server.uploadsTried.isEmpty(), "no file was sent")
        assertTrue(r.server.pushes.isEmpty(), "no item was sent")
        assertTrue(a.state.items.isEmpty(), "no item landed")
        assertTrue(r.cache.pending().isEmpty(), "no change waits in the queue")
        assertTrue(s.queue.entries().isEmpty())
        assertNull(s.keptSaves.bytes, "no kept-save record was written")
    }

    /** The control: the same editor, Saved again with the same typed values and no file added again, lands. */
    private suspend fun theSameEditorSavedAgainLands(r: ItemRig, a: EngineVaultContent) {
        assertEquals(ActionResult.Ok, a.saveLogin(null, login("Passport"), null), "the device writes again: the same Save lands")
        assertTrue(r.server.uploadsTried.isNotEmpty(), "the landing Save sent its file")
        assertTrue(r.server.pushes.isNotEmpty(), "the landing Save sent its item")
        a.syncQuietly()
        val item = a.state.items.single()
        assertEquals("Passport", item.name)
        assertEquals(listOf("scan.pdf"), a.itemDetail(item.itemId)!!.attachments.map { it.name })
        val read = a.readAttachment(item.itemId, r.server.attachments.keys.single())
        assertNotNull(read.bytes, "the file reads back (its error: ${read.error})")
        assertEquals("page one", read.bytes.decodeToString(), "the bytes the editor kept")
    }

    @Test
    fun aKeptSaveRecordWriteRefused_failsTheSaveWithFileNotSetAside_andTheEditorKeepsTheWork() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val a = content(r, s)
        a.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, a.addAttachment("scan.pdf", "page one".encodeToByteArray()))
        s.keptSaves.refusing = true
        refusedSaveKeepsTheEditor(r, s, a, a.saveLogin(null, login("Passport"), null))

        s.keptSaves.refusing = false
        theSameEditorSavedAgainLands(r, a)
    }

    @Test
    fun aSetAsideFileWriteRefused_failsTheSaveWithFileNotSetAside_andTheEditorKeepsTheWork() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val a = content(r, s)
        a.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, a.addAttachment("scan.pdf", "page one".encodeToByteArray()))
        s.files.refusing = true
        refusedSaveKeepsTheEditor(r, s, a, a.saveLogin(null, login("Passport"), null))
        assertTrue(s.files.inner.ids().isEmpty(), "no file was set aside")

        s.files.refusing = false
        theSameEditorSavedAgainLands(r, a)
    }
}
