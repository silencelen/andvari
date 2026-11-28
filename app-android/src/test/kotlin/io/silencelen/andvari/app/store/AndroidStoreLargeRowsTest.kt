package io.silencelen.andvari.app.store

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.SqliteVaultCache
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultDeparture
import io.silencelen.andvari.core.client.openSqlBox
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertTrue

/**
 * The app's own store on Android, read through the platform's SQLite and cursor window (Robolectric): the real
 * [openSqlBox] of the Android build under the real [SqliteVaultCache], with the item engine above it. Each test is a
 * record of the size a server may send, or a holding of several such records, and names what a person would lose if
 * the phone could not read it back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@ConscryptMode(ConscryptMode.Mode.OFF) // as AndroidCursorWindowTest says
class AndroidStoreLargeRowsTest {
    private val user = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"

    private fun phoneCache(): SqliteVaultCache =
        SqliteVaultCache(openSqlBox(File(createTempDirectory("andvari-store").toFile(), "vault.db").absolutePath), user)

    /** The engine over the phone's store, past its first pull. */
    private fun rig() = ItemRig(phoneCache())

    /** [ItemRig.doc] named [name], with notes long enough that its sealed blob is the longest the server takes (2 MiB). */
    private fun docAtTheLimit(r: ItemRig, name: String): ItemDoc {
        fun doc(n: Int) = r.doc.copy(name = name, notes = "x".repeat(n))
        var n = (SERVER_ITEM_MAX * 3 / 4).toInt()
        while (r.codec.sealedLength(doc(n)) > SERVER_ITEM_MAX) n -= 1 + ((r.codec.sealedLength(doc(n)) - SERVER_ITEM_MAX) * 3 / 4).toInt()
        while (r.codec.sealedLength(doc(n + 1)) <= SERVER_ITEM_MAX) n++
        return doc(n)
    }

    private fun Result<*>.say(): String = exceptionOrNull()?.let { "${it::class.simpleName}: ${it.message?.take(120)}" } ?: getOrNull().toString().take(120)

    /** (i) A shared vault removed from this account whose copy on the phone is larger than the platform's window. */
    @Test
    fun aRemovedSharedVaultOfThreeLargeItemsStopsNoSyncAndCanBeRemovedFromThePhone() = runBlocking<Unit> {
        val r = rig()
        removedVaultStaysReadableAndRemovable(r, (1..3).map { r.itemRow(r.id(), r.shared, r.sharedKey, r.doc.copy(name = "note $it", notes = Bytes.toB64(r.crypto.randomBytes(600_000))), 6L + it) })
    }

    /** The same, for a vault whose copy is larger than any one window: five items at the server's limit. */
    @Test
    fun aRemovedSharedVaultOfFiveItemsAtTheServersLimitStopsNoSyncAndCanBeRemovedFromThePhone() = runBlocking<Unit> {
        val r = rig()
        removedVaultStaysReadableAndRemovable(r, (1..5).map { r.itemRow(r.id(), r.shared, r.sharedKey, docAtTheLimit(r, "note $it"), 6L + it) })
    }

    private suspend fun removedVaultStaysReadableAndRemovable(r: ItemRig, rows: List<io.silencelen.andvari.core.model.wire.SyncItem>) {
        r.openShared(items = rows)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED) }
        // The server answers the same while this device's cursor stays where it was: a sync that does not take the
        // removal is answered with it again.
        val removal = r.response(r.server.rev + 5, removed = listOf(r.shared))
        repeat(3) { r.server.queue.add(removal) }
        val departed = runCatching { r.engine.sync() }
        val held = runCatching { r.engine.heldVaults().map { it.itemCount } }
        val next = runCatching { r.engine.sync() }
        val heldNext = runCatching { r.engine.heldVaults().map { it.itemCount } }
        val readable = runCatching { r.engine.heldItems(r.shared).map { it.doc.name }.sorted() }
        val removed = runCatching { r.engine.removeFromDevice(r.shared) }
        val after = runCatching { r.engine.heldVaults().size }
        val n = rows.size
        assertTrue(
            departed.getOrNull() is ItemResult.Ok && held.getOrNull() == listOf(n) && next.getOrNull() is ItemResult.Ok &&
                heldNext.getOrNull() == listOf(n) && readable.getOrNull() == (1..n).map { "note $it" } &&
                removed.getOrNull() is ItemResult.Ok && after.getOrNull() == 0,
            "a set-aside vault of $n items of ${rows.map { it.blob!!.length }} characters: departure ${departed.say()}, held ${held.say()}, " +
                "next sync ${next.say()}, held then ${heldNext.say()}, its items ${readable.say()}, remove from device ${removed.say()}, held after ${after.say()}",
        )
    }

    /** (ii) One item at the server's limit, kept on the phone and read back from it after the app starts again. */
    @Test
    fun anItemAtTheServersLimitIsStillThereAfterTheAppStartsAgain() = runBlocking<Unit> {
        val r = rig()
        val id = r.id()
        val row = r.itemRow(id, r.personal, r.personalKey, docAtTheLimit(r, "large note"), 6)
        r.serve(row)
        val pulled = runCatching { r.engine.sync() }
        r.cache.evictDecrypted()
        val again = r.restarted()
        val started = runCatching { again.sync() }
        val name = runCatching { again.item(id)?.doc?.name }
        assertTrue(
            pulled.getOrNull() is ItemResult.Ok && started.getOrNull() is ItemResult.Ok && name.getOrNull() == "large note",
            "an item of ${row.blob!!.length} characters (the server takes ${SERVER_ITEM_MAX}): pull ${pulled.say()}, sync after the start ${started.say()}, " +
                "item ${name.say()}",
        )
    }

    /** (iii) A save of an item at the server's limit made while the server cannot be reached: the queue's row. */
    @Test
    fun aSaveOfAnItemAtTheServersLimitMadeOfflineReachesTheServerOnceItCanBeReached() = runBlocking<Unit> {
        val r = rig()
        val doc = docAtTheLimit(r, "written offline")
        r.server.offline = true
        val saved = runCatching { r.engine.save(null, doc, r.personal) }
        r.server.offline = false
        val pushesBefore = r.server.pushes.size
        val next = runCatching { r.engine.sync() }
        val sent = r.server.pushes.drop(pushesBefore).flatten().mapNotNull { it.item?.blob?.length }
        assertTrue(
            saved.getOrNull() is ItemResult.Ok && next.getOrNull() is ItemResult.Ok && sent == listOf(r.codec.sealedLength(doc).toInt()),
            "a save of ${r.codec.sealedLength(doc)} characters made offline: save ${saved.say()}, next sync ${next.say()}, sent ${sent}",
        )
    }

    /** (iv) The trash's kept envelope of an item at the server's limit, deleted on another device. */
    @Test
    fun anItemAtTheServersLimitDeletedOnAnotherDeviceStillOpensFromTheTrash() = runBlocking<Unit> {
        val r = rig()
        val id = r.id()
        val row = r.itemRow(id, r.personal, r.personalKey, docAtTheLimit(r, "deleted elsewhere"), 6)
        r.serve(row)
        val pulled = runCatching { r.engine.sync() }
        r.serve(r.tombstone(id, r.personal, 7))
        val deleted = runCatching { r.engine.sync() }
        r.server.offline = true
        val opened = runCatching { (r.engine.deletedItemDoc(id, r.personal, 7) as? ItemResult.Ok)?.value?.name }
        assertTrue(
            pulled.getOrNull() is ItemResult.Ok && deleted.getOrNull() is ItemResult.Ok && opened.getOrNull() == "deleted elsewhere",
            "an item of ${row.blob!!.length} characters deleted elsewhere: pull ${pulled.say()}, deletion's pull ${deleted.say()}, opened from the trash ${opened.say()}",
        )
    }

    /**
     * A server that serves five items at its limit under a vault they never lived in (each is set aside unread, as
     * the item's home says): the rows set aside are more than any window holds together, and the phone still syncs.
     */
    @Test
    fun itemsServedUnderTheWrongVaultAreSetAsideAndThePhoneStillSyncs() = runBlocking<Unit> {
        val r = rig()
        val docs = (1..5).map { docAtTheLimit(r, "note $it") }
        val ids = docs.map { r.id() }
        r.server.queue.add(r.response(12, items = ids.mapIndexed { i, id -> r.itemRow(id, r.personal, r.personalKey, docs[i], 6L + i) }))
        val pulled = runCatching { r.engine.sync() }
        r.openShared()
        val wrong = r.response(r.server.rev + 10, items = ids.mapIndexed { i, id -> r.itemRow(id, r.shared, r.sharedKey, docs[i], 20L + i) })
        repeat(2) { r.server.queue.add(wrong) }
        val served = runCatching { r.engine.sync() }
        val setAside = runCatching { r.engine.quarantinedItems().size }
        val next = runCatching { r.engine.sync() }
        assertTrue(
            pulled.getOrNull() is ItemResult.Ok && served.getOrNull() is ItemResult.Ok && setAside.getOrNull() == 5 && next.getOrNull() is ItemResult.Ok,
            "five items at the server's limit served under the wrong vault: pull ${pulled.say()}, the wrong rows' sync ${served.say()}, set aside ${setAside.say()}, " +
                "next sync ${next.say()}",
        )
    }

    /**
     * A store in the form before each held item and each quarantined row had a row of its own (written with that form's
     * own SQL): a held vault of five items at the server's limit and two parked writes in its one row, and five such
     * items quarantined in one value, each larger than any window. At its first start with this code every item, every
     * parked write and every quarantined row is still there, field for field, and the phone reads them.
     */
    @Test
    fun aHeldVaultAndQuarantinedRowsKeptInTheOlderFormAreAllThereAfterTheFirstStart() = runBlocking<Unit> {
        val path = File(createTempDirectory("andvari-store-v3").toFile(), "vault.db").absolutePath
        val r0 = ItemRig()
        val held = (1..5).map { wire(r0.itemRow(r0.id(), r0.shared, r0.sharedKey, docAtTheLimit(r0, "held $it"), 6L + it)) }
        val parked = (1..2).map { i ->
            io.silencelen.andvari.core.model.Mutation(r0.id(), "put", held[i].itemId, r0.shared, held[i].rev, io.silencelen.andvari.core.model.ItemUpload(1, emptyList(), held[i].blob!!))
        }
        val record = HeldVaultRecord(
            WireVault(r0.shared, "shared", 3, r0.vaultRow(r0.shared, r0.sharedKey, "shared", "Family").metaBlob, 0), null, held, "removed",
            verified = true, purgeAt = null, deleteId = null, parked = parked, expungeAt = r0.now + 30L * 86_400_000L,
        )
        val lost = (1..5).map { wire(r0.itemRow(r0.id(), r0.personal, r0.personalKey, docAtTheLimit(r0, "lost $it"), 6L + it)) }
        val old = openSqlBox(path)
        old.tx {
            for (sql in V3_SCHEMA) old.exec(sql)
            old.exec("INSERT INTO kv(key,value) VALUES('userId',?)", user)
            old.exec("INSERT INTO held(vaultId,json,expungeAt) VALUES(?,?,?)", r0.shared, oldJson.encodeToString(HeldVaultRecord.serializer(), record), record.expungeAt)
            old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:item.quarantine", oldJson.encodeToString(ListSerializer(WireItem.serializer()), lost))
        }
        old.userVersion = 3
        old.close()

        val cache = SqliteVaultCache(openSqlBox(path), user)
        val after = runCatching { cache.getHeld(r0.shared) }
        val all = runCatching { cache.heldVaults() }
        val quarantined = runCatching { cache.quarantined() }
        assertTrue(
            after.getOrNull() == record && all.getOrNull() == listOf(record) && quarantined.getOrNull() == lost,
            "a held row of ${oldJson.encodeToString(HeldVaultRecord.serializer(), record).length} characters: " +
                "held ${after.exceptionOrNull()?.message ?: (after.getOrNull() == record)}, all held ${all.exceptionOrNull()?.message ?: all.getOrNull()?.map { it.items.size to it.parked.size }}, " +
                "quarantined ${quarantined.exceptionOrNull()?.message ?: (quarantined.getOrNull() == lost)}",
        )
    }

    /**
     * A store in the older form whose largest held vault (16 items of 2 MiB, 32 MiB in one row) cannot be moved at the
     * first start because the memory runs out (the test fills the heap until only a little is free, then opens the
     * store). The store still opens; the other held vault and the quarantined rows move; the large
     * value is left byte for byte as it was, and the form stays the older one. What its person meets meanwhile: the
     * holding area cannot be read on the phone (the row is larger than the cursor window), so the list and every sync
     * stop there, as before the carry-over existed. The next start, with memory to spare, moves it.
     */
    @Test
    fun aHeldVaultTooLargeToMoveIsLeftAsItWasTheStoreOpensAndTheNextStartMovesIt() = runBlocking<Unit> {
        val path = File(createTempDirectory("andvari-store-v3-large").toFile(), "vault.db").absolutePath
        val r0 = ItemRig()
        val small = (1..2).map { wire(r0.itemRow(r0.id(), r0.shared, r0.sharedKey, r0.doc.copy(name = "small $it"), 6L + it)) }
        val smallRecord = HeldVaultRecord(
            WireVault(SMALL, "shared", 3, "meta", 0), null, small.map { it.copy(vaultId = SMALL) }, "removed",
            verified = true, purgeAt = null, deleteId = null,
            parked = listOf(io.silencelen.andvari.core.model.Mutation(r0.id(), "put", small[0].itemId, SMALL, 7, io.silencelen.andvari.core.model.ItemUpload(1, emptyList(), "u"))),
            expungeAt = 1_800_000_000_000L,
        )
        val lost = wire(r0.itemRow(r0.id(), r0.personal, r0.personalKey, r0.doc.copy(name = "lost"), 7))
        val old = openSqlBox(path)
        old.tx {
            for (sql in V3_SCHEMA) old.exec(sql)
            old.exec("INSERT INTO kv(key,value) VALUES('userId',?)", user)
            old.exec("INSERT INTO held(vaultId,json,expungeAt) VALUES(?,?,?)", SMALL, oldJson.encodeToString(HeldVaultRecord.serializer(), smallRecord), smallRecord.expungeAt)
            // The large row is built inside SQLite, so that the test's own heap holds none of it.
            old.exec(
                "INSERT INTO held(vaultId,json,expungeAt) SELECT ?, ? || (WITH RECURSIVE c(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM c WHERE i<16) " +
                    "SELECT group_concat(? || printf('%012d', i) || ? || replace(hex(zeroblob(1048576)),'0','x') || ?, ',') FROM c) || ?, 1800000000000",
                LARGE, LARGE_PRE, "{\"itemId\":\"33333333-3333-4333-8333-", "\",\"vaultId\":\"$LARGE\",\"rev\":7,\"createdAt\":0,\"updatedAt\":1,\"deleted\":false," +
                    "\"conflict\":false,\"formatVersion\":1,\"attachmentIds\":[],\"blob\":\"", "\"}", LARGE_POST,
            )
            old.exec("CREATE TABLE large_before AS SELECT vaultId, json FROM held WHERE vaultId=?", LARGE)
            old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:item.quarantine", oldJson.encodeToString(ListSerializer(WireItem.serializer()), listOf(lost)))
        }
        old.userVersion = 3
        old.close()

        // The first start, with little memory to spare.
        val rt = Runtime.getRuntime()
        System.gc()
        val ballast = ArrayList<ByteArray>()
        while (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()) > 16L * 1024 * 1024) ballast += ByteArray(1024 * 1024)
        val first = runCatching { SqliteVaultCache(openSqlBox(path), user) }
        ballast.clear()
        System.gc()
        val cache = first.getOrNull()
        val raw = openSqlBox(path)
        val form = raw.userVersion
        val sameBytes = raw.query("SELECT count(*) FROM held h JOIN large_before b ON h.vaultId=b.vaultId AND h.json=b.json") { it.long(0) }.single()
        val largeRows = raw.query("SELECT count(*) FROM held_rows WHERE vaultId=?", LARGE) { it.long(0) }.single()
        raw.close()
        val smallAfter = cache?.let { c -> runCatching { c.getHeld(SMALL) } }
        val quarantined = cache?.let { c -> runCatching { c.quarantined() } }
        val listed = cache?.let { c -> runCatching { c.heldVaults().size } }
        val removable = cache?.let { c -> runCatching { c.getHeld(LARGE) } }
        cache?.close()
        assertTrue(
            first.isSuccess && form == 3 && sameBytes == 1L && largeRows == 0L && smallAfter?.getOrNull() == smallRecord &&
                quarantined?.getOrNull() == listOf(lost) &&
                listed?.exceptionOrNull()?.message.orEmpty().contains("Row too big to fit into CursorWindow") &&
                removable?.exceptionOrNull()?.message.orEmpty().contains("Row too big to fit into CursorWindow"),
            "the first start with little memory: open ${first.exceptionOrNull()?.let { it::class.simpleName + " " + it.message } ?: "ok"}, form $form, " +
                "large row unchanged $sameBytes, its rows $largeRows, small held ${smallAfter?.exceptionOrNull()?.message ?: (smallAfter?.getOrNull() == smallRecord)}, " +
                "quarantine ${quarantined?.let { it.exceptionOrNull()?.message ?: it.getOrNull()?.size }}, " +
                "held list ${listed?.let { it.exceptionOrNull()?.message?.take(80) ?: it.getOrNull() }}, the large one ${removable?.let { it.exceptionOrNull()?.message?.take(80) ?: "read" }}",
        )

        // The next start, with memory to spare, tries again and moves it.
        val again = SqliteVaultCache(openSqlBox(path), user)
        val large = runCatching { again.getHeld(LARGE)?.items?.map { it.blob?.length } }
        val all = runCatching { again.heldVaults().map { it.vault.vaultId }.sorted() }
        again.close()
        val raw2 = openSqlBox(path)
        val form2 = raw2.userVersion
        raw2.close()
        assertTrue(
            form2 == 4 && large.getOrNull() == List(16) { 2 * 1024 * 1024 } && all.getOrNull() == listOf(SMALL, LARGE).sorted(),
            "the next start: form $form2, the large held vault's items ${large.exceptionOrNull()?.message ?: large.getOrNull()?.size}, held ${all.exceptionOrNull()?.message ?: all.getOrNull()}",
        )
    }

    /**
     * A store of form 3 that a test build left holding a value of a record no build writes any more
     * (`cs:restore.marks`): the store opens as form 4, the held vault and the quarantined rows move, and that value is
     * neither read nor removed by the move: it is there byte for byte as it was, and nothing is made of it.
     */
    @Test
    fun aForm3StoreHoldingALeftoverRestoreMarksValueOpensAsForm4MovesHeldAndQuarantineAndLeavesThatValueAsItWas() = runBlocking<Unit> {
        val path = File(createTempDirectory("andvari-store-v3-leftover").toFile(), "vault.db").absolutePath
        val r0 = ItemRig()
        val held = (1..2).map { wire(r0.itemRow(r0.id(), r0.shared, r0.sharedKey, r0.doc.copy(name = "held $it"), 6L + it)) }
        val record = HeldVaultRecord(
            WireVault(r0.shared, "shared", 3, "meta", 0), null, held, "removed", verified = true, purgeAt = null, deleteId = null,
            parked = listOf(io.silencelen.andvari.core.model.Mutation(r0.id(), "put", held[0].itemId, r0.shared, 7, io.silencelen.andvari.core.model.ItemUpload(1, emptyList(), "u"))),
            expungeAt = 1_800_000_000_000L,
        )
        val quarantinedBefore = listOf(wire(r0.itemRow(r0.id(), r0.personal, r0.personalKey, r0.doc.copy(name = "set aside"), 7)))
        val leftover = "{\"seq\":2,\"marks\":[{\"itemId\":\"${held[1].itemId}\",\"vaultId\":\"${r0.shared}\",\"case\":\"lost\",\"rev\":7,\"seenAt\":5," +
            "\"kept\":${oldJson.encodeToString(WireItem.serializer(), held[1])}}]}"
        val old = openSqlBox(path)
        old.tx {
            for (sql in V3_SCHEMA) old.exec(sql)
            old.exec("INSERT INTO kv(key,value) VALUES('userId',?)", user)
            old.exec("INSERT INTO held(vaultId,json,expungeAt) VALUES(?,?,?)", r0.shared, oldJson.encodeToString(HeldVaultRecord.serializer(), record), record.expungeAt)
            old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:item.quarantine", oldJson.encodeToString(ListSerializer(WireItem.serializer()), quarantinedBefore))
            old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:restore.marks", leftover)
        }
        old.userVersion = 3
        old.close()

        val cache = SqliteVaultCache(openSqlBox(path), user)
        val heldAfter = runCatching { cache.getHeld(r0.shared) }
        val quarantined = runCatching { cache.quarantined() }
        val value = cache.clientState("restore.marks")
        cache.close()
        val raw = openSqlBox(path)
        val form = raw.userVersion
        val heldRows = raw.query("SELECT count(*) FROM held_rows WHERE vaultId=?", r0.shared) { it.long(0) }.single()
        val sameValue = raw.query("SELECT count(*) FROM kv WHERE key='cs:restore.marks' AND value=?", leftover) { it.long(0) }.single()
        val restoreKeys = raw.query("SELECT key FROM kv WHERE key LIKE 'cs:restore.%' ORDER BY key") { it.string(0)!! }
        raw.close()
        assertTrue(
            form == 4 && heldAfter.getOrNull() == record && heldRows == 3L && quarantined.getOrNull() == quarantinedBefore &&
                value == leftover && sameValue == 1L && restoreKeys == listOf("cs:restore.marks"),
            "a form 3 store with a leftover value: form $form, held ${heldAfter.exceptionOrNull()?.message ?: (heldAfter.getOrNull() == record)}, " +
                "its rows $heldRows, quarantined ${quarantined.exceptionOrNull()?.message ?: (quarantined.getOrNull() == quarantinedBefore)}, " +
                "the value the same ${value == leftover} ($sameValue), keys of that family $restoreKeys",
        )
    }

    private fun wire(s: io.silencelen.andvari.core.model.wire.SyncItem) =
        WireItem(s.itemId, s.vaultId, s.rev, s.createdAt, s.updatedAt, s.deleted, s.conflict, s.formatVersion, s.attachmentIds, s.blob)

    private companion object {
        const val SMALL = "44444444-4444-4444-8444-444444444444"
        const val LARGE = "55555555-5555-4555-8555-555555555555"
        const val LARGE_PRE = "{\"vault\":{\"vaultId\":\"$LARGE\",\"type\":\"shared\",\"rev\":3,\"metaBlob\":\"m\",\"createdAt\":0},\"grant\":null,\"items\":["
        const val LARGE_POST = "],\"reason\":\"removed\",\"verified\":true,\"purgeAt\":null,\"deleteId\":null,\"parked\":[],\"expungeAt\":1800000000000}"

        val oldJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** The store's tables as its form 3 made them (form 1, then the steps to 2 and to 3). */
        val V3_SCHEMA = listOf(
            "CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            """CREATE TABLE items(itemId TEXT PRIMARY KEY, vaultId TEXT NOT NULL,
               rev INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
               deleted INTEGER NOT NULL, conflict INTEGER NOT NULL, formatVersion INTEGER NOT NULL,
               attachmentIds TEXT NOT NULL, blob TEXT)""",
            "CREATE INDEX items_vault ON items(vaultId)",
            "CREATE TABLE grants(vaultId TEXT PRIMARY KEY, userId TEXT NOT NULL, role TEXT NOT NULL, wrappedVk TEXT NOT NULL, rev INTEGER NOT NULL, sealedVk TEXT)",
            "CREATE TABLE vaults(vaultId TEXT PRIMARY KEY, type TEXT NOT NULL, rev INTEGER NOT NULL, metaBlob TEXT NOT NULL, createdAt INTEGER NOT NULL)",
            "CREATE TABLE queue(seq INTEGER PRIMARY KEY AUTOINCREMENT, mutationId TEXT NOT NULL UNIQUE, vaultId TEXT NOT NULL, json TEXT NOT NULL)",
            "CREATE TABLE held(vaultId TEXT PRIMARY KEY, json TEXT NOT NULL, expungeAt INTEGER NOT NULL)",
            "CREATE TABLE consumed_delete_ids(deleteId TEXT PRIMARY KEY)",
            "CREATE TABLE transfer_seq(vaultId TEXT PRIMARY KEY, seq INTEGER NOT NULL)",
            "ALTER TABLE queue ADD COLUMN staged INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE vaults ADD COLUMN wireJson TEXT",
        )

        /** The server's limit for one item's blob, in characters (its `ANDVARI_ITEM_MAX_BYTES` default). */
        const val SERVER_ITEM_MAX = 2L * 1024 * 1024
    }
}
