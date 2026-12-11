package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What lies at rest of what a lock overtook, by its bytes, for a cut of each kind of work; the record carried onto a
 * name that is taken already; and the counts at their upper end. Every case ends with a bound of its own.
 */
class UnsavedRecordBytesTest {
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        fun unsaved(r: ItemRig, origin: String): String? =
            records[ItemCacheNames.keptPrefix(r.crypto, origin, r.userId) + ContentStores.UNSAVED]?.read()?.decodeToString()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private fun bounded(body: () -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    private fun told(h: UnsavedAtLock): List<Triple<LockCutKind, Int, Int>> = h.taken()?.cuts.orEmpty().map { Triple(it.kind, it.done, it.total) }

    private fun noNames(text: String, names: List<String>) {
        for (n in names) assertFalse(text.contains(n), "\"$n\" in: $text")
    }

    // ---- what lies at rest, by its bytes, per kind ----

    @Test fun aCutOfEachKind_leavesItsKindAndItsNumbersAtRestAndNothingElse() = bounded {
        val kinds = listOf(LockCutKind.ITEM_COPY, LockCutKind.ITEM_DELETE, LockCutKind.RESTORE, LockCutKind.VERSION, LockCutKind.VAULT_COPY, LockCutKind.PERSONAL_COPY)
        for (kind in kinds) {
            val store = InMemoryFillSnapshots()
            val name = "Secret Bank Login of ${kind.name}"
            val target = "Target Vault of ${kind.name}"
            val (done, total) = if (kind == LockCutKind.VAULT_COPY || kind == LockCutKind.PERSONAL_COPY) 3 to 9 else 0 to 0
            UnsavedAtLock(store).cut(kind, name, target, done, total)
            val text = store.read()!!.decodeToString()
            assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"${kind.name}\",$done,$total]]}", text, "$kind: the bytes at rest")
            noNames(text, listOf("Secret", "Bank", "Login", "Target", "Vault"))
            val again = UnsavedAtLock(store)
            val taken = assertNotNull(again.taken(), "$kind: a new process tells it")
            assertEquals(listOf(Triple(kind, done, total)), taken.cuts.map { Triple(it.kind, it.done, it.total) }, "$kind: kind and numbers")
            val cut = taken.cuts.single()
            assertEquals("", cut.name, "$kind: no name")
            assertEquals("", cut.target, "$kind: no target")
            assertFalse(cut.named, "$kind: told without a name")
            noNames(taken.text, listOf("Secret", "Target"))
        }
    }

    @Test fun anImportACutShort_leavesItsKeptAndLostCountsAtRestAndNoName() = bounded {
        val store = InMemoryFillSnapshots()
        UnsavedAtLock(store).import(200, 1)
        val text = store.read()!!.decodeToString()
        assertEquals("{\"saves\":0,\"importKept\":200,\"importLost\":1,\"cuts\":[]}", text)
        val taken = assertNotNull(UnsavedAtLock(store).taken())
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, 200, 201)), taken.cuts.map { Triple(it.kind, it.done, it.total) })
    }

    @Test fun savesAndEveryKindTogether_leaveOneRecordOfNumbersInTheOrderTheyWereNoted() = bounded {
        val store = InMemoryFillSnapshots()
        val h = UnsavedAtLock(store)
        h.save("Mail", "item-1")
        h.save("Mail again", "item-1")
        h.save("Bank", "item-2")
        h.import(5, 2)
        h.cut(LockCutKind.ITEM_COPY, "Mail", "Vault B")
        h.cut(LockCutKind.ITEM_DELETE, "Bank")
        h.cut(LockCutKind.RESTORE, "Old item")
        h.cut(LockCutKind.VERSION, "Old item")
        h.cut(LockCutKind.VAULT_COPY, "Vault A", "Vault B", 1, 4)
        assertEquals(
            "{\"saves\":2,\"importKept\":5,\"importLost\":2,\"cuts\":[[\"ITEM_COPY\",0,0],[\"ITEM_DELETE\",0,0],[\"RESTORE\",0,0],[\"VERSION\",0,0],[\"VAULT_COPY\",1,4]]}",
            store.read()!!.decodeToString(),
        )
    }

    // ---- the record carried onto a name that is taken already ----

    /** Pinned as it is today: the carried record's counts are let go, the taken name keeps its own record as it was. */
    @Test fun aRecordCarriedOntoANameThatHoldsOne_isLetGo_andTheTakenNameKeepsItsOwn() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val from = "https://vault.example.com"
        val to = "https://other.example.com"
        val fromName = ItemCacheNames.keptPrefix(r.crypto, from, r.userId) + ContentStores.UNSAVED
        val toName = ItemCacheNames.keptPrefix(r.crypto, to, r.userId) + ContentStores.UNSAVED
        disk.record(fromName).write(UnsavedAtLock.encode(UnsavedAtLock.AtRest(2, 0, 0, listOf(Triple(LockCutKind.ITEM_DELETE, 0, 0)))))
        val own = UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList()))
        disk.record(toName).write(own)
        val stores = ContentStores(r.crypto, disk)
        assertTrue(stores.carry(from, to, r.userId))
        assertNull(disk.records[fromName]?.read(), "the old name holds nothing now")
        assertEquals(own.decodeToString(), disk.records[toName]!!.read()!!.decodeToString(), "the taken name's record is as it was")
        val held = assertNotNull(stores.keeping(unlock(r), to, true).unsaved.taken())
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, 1)), held.cuts.map { Triple(it.kind, it.done, it.total) }, "only the taken name's own count is told")
    }

    // ---- the counts at their upper end ----

    /** Pinned as it is today: a count of the largest number is read and told as it stands; there is no upper bound. */
    @Test fun aRecordOfTheLargestCounts_isReadAndToldAsItStands() = bounded {
        val big = Int.MAX_VALUE
        val saves = InMemoryFillSnapshots().also { it.write("{\"saves\":$big,\"importKept\":0,\"importLost\":0,\"cuts\":[]}".encodeToByteArray()) }
        assertEquals(listOf(Triple(LockCutKind.SAVE, 0, big)), told(UnsavedAtLock(saves)))
        val cuts = InMemoryFillSnapshots().also { it.write("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"PERSONAL_COPY\",$big,$big]]}".encodeToByteArray()) }
        assertEquals(listOf(Triple(LockCutKind.PERSONAL_COPY, big, big)), told(UnsavedAtLock(cuts)))
    }

    /** Pinned as it is today: an import's kept count at the largest number adds up past it, and the line says the wrapped sum. */
    @Test fun anImportKeptCountAtTheLargestNumber_wrapsItsTotal_andNothingThrows() = bounded {
        val big = Int.MAX_VALUE
        val store = InMemoryFillSnapshots().also { it.write("{\"saves\":0,\"importKept\":$big,\"importLost\":1,\"cuts\":[]}".encodeToByteArray()) }
        val taken = assertNotNull(UnsavedAtLock(store).taken())
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, big, big + 1)), taken.cuts.map { Triple(it.kind, it.done, it.total) })
        assertEquals(Int.MIN_VALUE, taken.cuts.single().total)
    }

    /**
     * Pinned as it is today: a save noted on top of the largest count writes a count that wraps below zero, which no
     * reading accepts, so a new process finds nothing of it; this process still tells the item.
     */
    @Test fun aSaveNotedOnTopOfTheLargestCount_wrapsTheRecordAtRest_andANewProcessFindsNothing() = bounded {
        val store = InMemoryFillSnapshots().also { it.write("{\"saves\":${Int.MAX_VALUE},\"importKept\":0,\"importLost\":0,\"cuts\":[]}".encodeToByteArray()) }
        val h = UnsavedAtLock(store)
        h.save("One more", "item-1")
        assertEquals("{\"saves\":${Int.MIN_VALUE},\"importKept\":0,\"importLost\":0,\"cuts\":[]}", store.read()!!.decodeToString())
        assertNull(UnsavedAtLock.decode(store.read()!!), "the record cannot be read back")
        assertNull(UnsavedAtLock(store).taken(), "a new process tells nothing")
        assertNotNull(h.taken(), "this process still tells it")
    }
}
