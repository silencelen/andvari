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
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A double refusal on a later Save, the same full disk: the device refuses Save 2's new file, and then the put-back of
 * Save 1's record too. Save 2's record stays, with file A set aside and file B missing. After the next unlock the item
 * is named, B's absence told as the missing-file end, and nothing reads as saved for Save 2 (nor for Save 1, which does
 * not finish alone here). A pin of today's road.
 */
class KeptSaveDoubleRefusalNamedAtTheNextUnlockTest {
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
    }

    /** The files set aside, whose writes the device refuses while [refusing]; [onRefused] runs at each refusal. */
    private class RefusingBlobs : BlobStore {
        val inner = InMemoryBlobs()
        var refusing = false
        var onRefused: () -> Unit = {}
        override fun put(id: String, bytes: ByteArray): Boolean {
            if (refusing) {
                onRefused()
                return false
            }
            return inner.put(id, bytes)
        }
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

        init {
            // The same full disk: once a file is refused, the record is refused too.
            files.onRefused = { keptSaves.refusing = true }
        }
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
    fun aSecondSaveWhoseFileAndPutBackTheDeviceBothRefuse_isNamedWithItsMissingFileAtTheNextUnlock_andNothingReadsAsSaved() = runBlocking<Unit> {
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

        // Save 2 of the same editor adds file B. The device refuses B, and from then on the record too: the put-back of
        // Save 1's record is refused as well.
        assertEquals(ActionResult.Ok, a.addAttachment("b.txt", "file b".encodeToByteArray()))
        val fileB = assertNotNull(a.state.attachmentDraft).added.single { it.id != fileA }.id
        s.files.refusing = true
        val second = a.saveLogin(id, login("Bank kept again"), null)
        s.files.refusing = false
        s.keptSaves.refusing = false
        assertTrue(s.keptSaves.refusedWrites > 0, "presence: the put-back of Save 1's record was asked and refused (then: $second)")
        assertEquals(ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE), second, "Save 2's refused file fails it")
        assertEquals(1, a.keptSavesWaiting(), "one record stays kept: Save 2's")
        assertTrue(fileA in s.files.inner.ids(), "file A stays set aside")
        assertFalse(fileB in s.files.inner.ids(), "file B was never set aside")

        // The editor is lost (the app closed), and the next unlock is online.
        a = reopened(r, s, a)
        r.server.offline = false
        assertEquals(1, a.keptSavesWaiting(), "the next unlock finds the kept record")
        val atOpening = a.state.notice
        assertEquals(ActionResult.Ok, a.syncQuietly())
        val afterFirst = a.state.notice
        assertEquals(ActionResult.Ok, a.syncQuietly())
        val notices = listOf(atOpening, afterFirst, a.state.notice)
        val named = ContentCopy.keptSaveGivenUp("Bank kept again", newItem = false, files = 2, why = ContentCopy.KEPT_FILE_NOT_ON_DEVICE)
        assertTrue(notices.any { it?.contains(named) == true }, "the item is named, with its missing file: $notices")
        assertTrue(notices.none { it == ContentCopy.KEPT_SAVE_DONE }, "no line says a kept save is done: $notices")
        assertEquals(0, a.keptSavesWaiting(), "the record named as given up is let go")

        // Nothing reads as saved for Save 2.
        val row = r.server.itemRows.values.single { !it.deleted && it.itemId == id }
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals("Bank", doc.name, "the server's item is as it was before both Saves")
        assertTrue(row.attachmentIds.isEmpty(), "no file is on the server's item: ${row.attachmentIds}")
        assertFalse(r.server.attachments.containsKey(fileB), "the server never got file B")
        assertEquals("Bank", a.state.items.single { it.itemId == id }.name, "the device shows the item as it was")
    }
}
