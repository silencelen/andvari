package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The checks before "Keep me signed in" goes off read the records of unsent work at rest ([ContentStores.workAtRest],
 * [ContentStores.workUnreadable]) and change none of them. The records are held in memory ([InMemoryFillSnapshots], as
 * the desktop holds them while the switch is off), and such a record hands out its own array on a read. Every kind the
 * checks read (kept saves, moves, restores, the offer's sends, unshown lines) is written with known bytes of its own,
 * none of them 0; both checks run; each record then reads exactly the bytes written, compared with a separate copy. A
 * check that zeroed what it read would zero the record itself, and this fails on any such zeroing.
 */
class ContentStoresWorkAtRestKeepsBytesTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"

    /** Every kind of record of unsent work the checks read, by its suffix. */
    private val kinds = listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.RESTORES, ContentStores.OFFER_SENDS, ContentStores.UNSHOWN_LINES)

    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    private fun account(userId: String): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = crypto.boxKeypairFromSeed(seed)
        val personal = "44444444-4444-4444-8444-444444444444"
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, personal, ByteArray(32) { 7 })
    }

    @Test
    fun theChecksAtRestLeaveEveryRecordOfUnsentWorkWithTheBytesWritten() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        // The account's own record names: the kept saves' record, written through the account's keeping, gives the prefix.
        val mark = ByteArray(16) { (it + 201).toByte() }
        stores.keeping(account(alice), origin, offlineCacheAllowed = true).keptSaves.write(mark.copyOf())
        val savesName = assertNotNull(disk.records.entries.singleOrNull { it.value.bytes?.contentEquals(mark) == true }?.key, "bed: the account's record of kept saves lies in the storage")
        assertTrue(savesName.endsWith(ContentStores.KEPT_SAVES), "bed: the record is named for kept saves: $savesName")
        val prefix = savesName.removeSuffix(ContentStores.KEPT_SAVES)

        // Each kind with bytes of its own: 1..240 over the five, none 0, none shared.
        val expected = kinds.withIndex().associate { (i, suffix) -> suffix to ByteArray(48) { (it + 1 + 48 * i).toByte() } }
        for ((suffix, bytes) in expected) {
            assertTrue(disk.record(prefix + suffix).write(bytes.copyOf()), "bed: the $suffix record is written")
        }
        val records = kinds.associateWith { suffix -> assertNotNull(disk.records[prefix + suffix], "bed: the $suffix record is held") }
        for ((suffix, record) in records) {
            assertSame(record.read(), record.read(), "bed: the $suffix record hands out its own array on a read")
            assertContentEquals(expected.getValue(suffix), record.read(), "bed: the $suffix record holds the bytes written")
        }
        val writes = records.mapValues { it.value.writes }

        assertTrue(stores.workAtRest(origin, alice), "the records are work at rest")
        assertFalse(stores.workUnreadable(origin, alice), "every record reads")

        for ((suffix, record) in records) {
            assertContentEquals(expected.getValue(suffix), record.read(), "the checks leave the $suffix record's bytes exactly as written")
        }
        assertEquals(writes, records.mapValues { it.value.writes }, "the checks write nothing")
    }
}
