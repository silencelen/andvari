package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The list of records of what a lock overtook that outlast their account's end ([EngineUnsavedKept]): forgetting one
 * server finds that server's records only, the same account id at another server keeps its own, and what lies at rest
 * names records as their own names do, with no account name, user id or address.
 */
class EngineUnsavedKeptTest {
    private val crypto = createCryptoProvider()
    private val one = "https://one.example"
    private val two = "https://two.example"
    private val u = "6f1c2a4e-0b7d-4c3e-9a51-2d8e7f60b1a3"
    private val v = "0d9e8f7a-6b5c-4d3e-8f21-a0b1c2d3e4f5"

    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = InMemoryBlobs()
    }

    private class Bed(crypto: io.silencelen.andvari.core.crypto.CryptoProvider, val state: DeviceState = MemoryDeviceState()) {
        val disk = Disk()
        val stores = ContentStores(crypto, disk)
        val kept = EngineUnsavedKept(state, crypto)

        init {
            stores.unsavedGone = kept::gone
        }
    }

    private fun name(origin: String, userId: String) = ItemCacheNames.keptPrefix(crypto, origin, userId)

    /** A record at rest of one save a lock overtook, noted as one that outlasts its account's end at [origin]. */
    private fun keptAt(b: Bed, origin: String, userId: String) {
        val n = name(origin, userId)
        b.disk.record(n + ContentStores.UNSAVED).write(UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList())))
        assertTrue(b.stores.holdsUnsaved(origin, userId), "bed: the record holds the save")
        b.kept.note(origin, n, b.stores::holdsUnsavedNamed)
    }

    private fun record(b: Bed, origin: String, userId: String): ByteArray? = b.disk.records[name(origin, userId) + ContentStores.UNSAVED]?.read()

    /** What forgetting [origin] does with these records ([EngineAppApi.dropHeldAt]). */
    private fun forget(b: Bed, origin: String) {
        for (n in b.kept.namesAt(origin)) b.stores.dropUnsaved(n)
    }

    @Test fun forgettingOneServer_takesEveryRecordOfIt_andTheSameIdAtAnotherServerKeepsItsOwn() {
        val b = Bed(crypto)
        keptAt(b, one, u)
        keptAt(b, one, v)
        keptAt(b, two, u)
        assertEquals(setOf(name(one, u), name(one, v)), b.kept.namesAt(one).toSet())
        forget(b, one)
        assertNull(record(b, one, u), "the first account's record at the forgotten server")
        assertNull(record(b, one, v), "the second account's record at the forgotten server")
        assertNotNull(record(b, two, u), "the same id at the other server keeps its record")
        assertEquals(listOf(name(two, u)), b.kept.namesAt(two), "and its line")
        assertEquals(emptyList(), b.kept.namesAt(one))
        forget(b, "https://three.example")
        assertNotNull(record(b, two, u), "forgetting a third server takes nothing")
    }

    @Test fun whatLiesAtRest_namesTheRecordsOnly_andGoesWithTheLastOfThem() {
        val b = Bed(crypto)
        keptAt(b, one, u)
        keptAt(b, two, v)
        val text = assertNotNull(b.state.get(EngineUnsavedKept.KEY))
        println("U8B3-AT-REST key=${EngineUnsavedKept.KEY} value=<$text> names=${b.disk.records.filterValues { it.read() != null }.keys.sorted()}")
        for (secret in listOf(one, two, "one.example", "two.example", u, v, u.replace("-", ""), v.replace("-", ""))) {
            assertFalse(secret in text, "no $secret at rest")
        }
        val lines = text.split('\n')
        assertEquals(2, lines.size)
        for (line in lines) assertTrue(Regex("kept-[0-9a-f]{32} [0-9a-f]{32}").matches(line), "a line is a record's name and a tag: $line")
        assertEquals(setOf(name(one, u), name(two, v)), lines.map { it.substringBefore(' ') }.toSet(), "the names are the records' own")
        // The record goes by the account's own end: its line goes with it, and the key with the last line.
        b.stores.drop(one, u, io.silencelen.andvari.core.client.items.CopyDeletion.ACCOUNT_DELETED)
        assertEquals(listOf(name(two, v)), b.state.get(EngineUnsavedKept.KEY)!!.split('\n').map { it.substringBefore(' ') })
        forget(b, two)
        assertNull(b.state.get(EngineUnsavedKept.KEY), "nothing stays once the last record is gone")
    }

    @Test fun aLineWhoseRecordHoldsNothing_goesAtTheNextNote() {
        val b = Bed(crypto)
        keptAt(b, one, u)
        b.disk.records.getValue(name(one, u) + ContentStores.UNSAVED).delete()
        keptAt(b, two, v)
        assertEquals(listOf(name(two, v)), b.state.get(EngineUnsavedKept.KEY)!!.split('\n').map { it.substringBefore(' ') })
    }

    @Test fun aStateThatCannotBeReadOrWritten_throwsNothing_andFindsNothing() {
        val broken = object : DeviceState {
            override fun get(key: String): String? = error("unreadable")
            override fun set(key: String, value: String?) = error("unwritable")
        }
        val b = Bed(crypto, broken)
        keptAt(b, one, u)
        assertEquals(emptyList(), b.kept.namesAt(one))
        b.kept.gone(name(one, u))
        forget(b, one)
        assertNotNull(record(b, one, u), "nothing is removed on a list that cannot be read")
    }

    @Test fun aLineThatIsNotARecordsName_isNeverTakenForOne() {
        val state = MemoryDeviceState()
        state.set(EngineUnsavedKept.KEY, "kept-../../x 0123456789abcdef0123456789abcdef\nnot-a-name 0123456789abcdef0123456789abcdef")
        val b = Bed(crypto, state)
        assertEquals(emptyList(), b.kept.namesAt(one))
    }

    private fun bounded(body: () -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    /** The tag the list holds for [name] at [origin]: it carries no secret, so a writer of the store can make it. */
    private fun rightTag(origin: String, name: String): String =
        Bytes.toHexLower(crypto.sha256("andvari-unsaved-kept-v1|$origin|$name".encodeToByteArray())).take(32)

    /** Lines with the right tag for [origin] are added to the list as it stands, by hand. */
    private fun forge(b: Bed, origin: String, names: List<String>) {
        val now = b.state.get(EngineUnsavedKept.KEY)
        val added = names.map { "$it ${rightTag(origin, it)}" }
        b.state.set(EngineUnsavedKept.KEY, ((if (now == null) emptyList() else listOf(now)) + added).joinToString("\n"))
    }

    private fun forgedNames(): List<String> {
        val real = name(one, u)
        return listOf(
            "kept-../../x",
            "a/b",
            "..",
            "other-file",
            "",
            real.dropLast(1) + "g",
            real + "x",
        )
    }

    @Test fun aForgedLineWithTheRightTag_neverNamesAnythingToBeRemoved() = bounded {
        for (forged in forgedNames()) {
            val b = Bed(crypto)
            b.disk.record(forged + ContentStores.UNSAVED).write(UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList())))
            forge(b, one, listOf(forged))
            assertEquals(emptyList(), b.kept.namesAt(one), "the reading gives no name for <$forged>")
            forget(b, one)
            assertNotNull(b.disk.records.getValue(forged + ContentStores.UNSAVED).read(), "forgetting removes nothing by <$forged>")
        }
    }

    @Test fun aForgedLineBesideATrueOne_doesNotStopTheTrueRecordsGoing() = bounded {
        val b = Bed(crypto)
        keptAt(b, one, u)
        val others = forgedNames()
        for (n in others) b.disk.record(n + ContentStores.UNSAVED).write(UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList())))
        forge(b, one, others)
        assertEquals(listOf(name(one, u)), b.kept.namesAt(one))
        forget(b, one)
        assertNull(record(b, one, u), "the true record goes")
        for (n in others) assertNotNull(b.disk.records.getValue(n + ContentStores.UNSAVED).read(), "<$n> stays")
    }
}
