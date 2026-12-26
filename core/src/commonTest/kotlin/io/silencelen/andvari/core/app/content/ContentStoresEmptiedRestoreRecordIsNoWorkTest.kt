package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore record counts as unsent work only while it names a restore. The removal of the last restore leaves the
 * record as an empty object; the checks before "Keep me signed in" goes off while locked ([ContentStores.workAtRest]) and
 * the quit's question ([ContentStores.workInMemory]) find no work in it, at rest or in memory. Made on the real road of
 * the restore records ([ContentStores.restoreRecords]): one restore written, then removed. The control: while the restore
 * is named, both checks find work.
 */
class ContentStoresEmptiedRestoreRecordIsNoWorkTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"
    private val restore = "restore-1"
    private val text = "a restore half way"

    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    @Test
    fun aRestoreRecordAtRestEmptiedByTheLastRemovalIsNoWorkLockedOrAtTheQuit() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk)
        val records = stores.restoreRecords(origin, alice, offlineCacheAllowed = true)
        records.replace(restore, text)
        val file = assertNotNull(disk.records.entries.singleOrNull { it.key.endsWith(ContentStores.RESTORES) }?.value, "bed: the restore record is a record of the storage")
        assertEquals(text, records.read(restore), "bed: the restore is named")

        assertTrue(stores.workAtRest(origin, alice), "control: a restore record at rest that names a restore is work")
        assertTrue(stores.workInMemory(origin, alice, platformInMemory = true), "control: the quit counts a restore record that names a restore")

        records.remove(restore)
        assertNull(records.read(restore), "bed: the restore is removed")
        assertEquals("{}", file.bytes?.decodeToString(), "bed: the last restore's removal leaves an empty object")

        assertFalse(stores.workAtRest(origin, alice), "an emptied restore record at rest is no work")
        assertFalse(stores.workInMemory(origin, alice, platformInMemory = true), "the quit counts no emptied restore record")
    }

    @Test
    fun aRestoreRecordInMemoryEmptiedByTheLastRemovalIsNoWorkAtTheQuit() {
        val stores = ContentStores(crypto, Disk())
        val records = stores.restoreRecords(origin, alice, offlineCacheAllowed = false)
        records.replace(restore, text)
        assertEquals(text, records.read(restore), "bed: the restore is named")

        assertTrue(stores.workInMemory(origin, alice, platformInMemory = false), "control: the quit counts a restore record in memory that names a restore")

        records.remove(restore)
        assertNull(records.read(restore), "bed: the restore is removed")
        assertFalse(stores.workInMemory(origin, alice, platformInMemory = false), "the quit counts no emptied restore record in memory")
    }
}
