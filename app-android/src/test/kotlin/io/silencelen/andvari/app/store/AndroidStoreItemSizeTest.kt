package io.silencelen.andvari.app.store

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.SqliteVaultCache
import io.silencelen.andvari.core.client.openSqlBox
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals

/**
 * How large one item's rows on the phone can be, and what the store does with them through its cursor window of 8 MiB
 * (Android's own SQLite, Robolectric). The server counts an item's limit in characters of its envelope text
 * (`blob.length`): 2 MiB by default, and an operator may set it up to 8 MiB. A push's body is capped at 8 MiB too, so
 * at that setting the largest envelope a device can send is 8 MiB less the push's own fields. Each case writes every row
 * the store keeps of one such item (its own row, a waiting put, a held item, a quarantined row, the trash's kept
 * envelope) and reads each back as the store does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@ConscryptMode(ConscryptMode.Mode.OFF) // as AndroidCursorWindowTest says
class AndroidStoreItemSizeTest {
    private val user = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val vault = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val itemId = "11111111-1111-4111-8111-111111111111"
    private val mutationId = "22222222-2222-4222-8222-222222222222"

    /** The trash keeps an item's envelope as the item store encodes it. */
    private val trashJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Every row the store keeps of one item whose envelope is [chars] characters, each read back: kind to what came of it. */
    private fun rowsOfOneItem(chars: Int): Map<String, String> {
        val blob = "x".repeat(chars)
        val cache = SqliteVaultCache(openSqlBox(File(createTempDirectory("andvari-size").toFile(), "vault.db").absolutePath), user)
        val wire = WireItem(itemId, vault, 7, 1_800_000_000_000L, 1_800_000_000_000L, false, false, 1, emptyList(), blob)
        cache.upsertItem(wire, null)
        cache.enqueue(Mutation(mutationId, "put", itemId, vault, 7, ItemUpload(1, emptyList(), blob)))
        cache.putHeld(HeldVaultRecord(WireVault(vault, "shared", 3, "meta", 0), null, listOf(wire), "removed", true, null, null, emptyList(), 1_800_000_000_000L))
        cache.quarantine(wire)
        cache.setClientState("trash.kept.$itemId", trashJson.encodeToString(WireItem.serializer(), wire))
        fun said(r: Result<Int?>) = r.exceptionOrNull()?.let { "${it::class.simpleName}: ${it.message?.take(60)}" } ?: "read ${r.getOrNull()}"
        val out = linkedMapOf(
            "own row" to said(runCatching { cache.envelopes().single().blob?.length }),
            "waiting put" to said(runCatching { cache.pending().single().item?.blob?.length }),
            "held item" to said(runCatching { cache.getHeld(vault)?.items?.single()?.blob?.length }),
            "quarantined row" to said(runCatching { cache.quarantined().single().blob?.length }),
            "trash's kept envelope" to said(runCatching { cache.clientState("trash.kept.$itemId")?.let { trashJson.decodeFromString(WireItem.serializer(), it).blob?.length } }),
        )
        cache.close()
        return out
    }

    /** The bytes of a push of one put whose envelope is empty, as a device sends it: what the body cap leaves for the envelope. */
    private fun pushFields(): Int = WireJson.json.encodeToString(
        io.silencelen.andvari.core.model.wire.PushRequest.serializer(),
        io.silencelen.andvari.core.model.wire.PushRequest(
            listOf(io.silencelen.andvari.core.model.wire.Mutation(mutationId, "put", itemId, vault, 0, io.silencelen.andvari.core.model.wire.ItemUpload(1, emptyList(), ""))),
        ),
    ).length

    /** The longest text of one column that one row can hold through the store's window: found by halving. */
    private fun longestOneColumnRow(): Int {
        val box = openSqlBox(File(createTempDirectory("andvari-size-window").toFile(), "window.db").absolutePath)
        box.exec("CREATE TABLE t(v TEXT NOT NULL)")
        fun reads(n: Int): Boolean {
            box.exec("DELETE FROM t")
            box.exec("INSERT INTO t(v) VALUES(substr(replace(hex(zeroblob(?)),'0','x'),1,?))", (n + 1) / 2 + 1, n)
            return runCatching { box.query("SELECT v FROM t") { it.string(0)!!.length }.single() == n }.getOrDefault(false)
        }
        var lo = WINDOW - 65_536
        var hi = WINDOW
        check(reads(lo) && !reads(hi))
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (reads(mid)) lo = mid else hi = mid
        }
        box.close()
        return lo
    }

    @Test
    fun anItemAtTheServersDefaultLimitReadsBackFromEveryRowTheStoreKeepsOfIt() {
        val rows = rowsOfOneItem(DEFAULT_LIMIT)
        println("an item of $DEFAULT_LIMIT characters (the default limit): $rows")
        assertEquals(List(5) { "read $DEFAULT_LIMIT" }, rows.values.toList(), "an item of $DEFAULT_LIMIT characters: $rows")
    }

    /**
     * At the largest setting, the largest envelope a push can carry: its own row (the envelope in a column of its own)
     * still reads, but every row that keeps it inside a JSON text with its fields is past the window and cannot be read
     * at all. What is so today, not mended.
     */
    @Test
    fun anItemAtTheLargestLimitAnOperatorMaySetReadsFromItsOwnRowButNotFromItsWaitingPutHeldQuarantinedOrTrashRows() {
        val fields = pushFields()
        val largest = BODY_CAP_PUSH - fields
        val window = longestOneColumnRow()
        val rows = rowsOfOneItem(largest)
        println("a push's own fields: $fields bytes; the largest envelope a push carries at the 8 MiB setting: $largest characters")
        println("the longest one-column row through the window: $window characters")
        println("an item of $largest characters (the largest setting): $rows")
        val refused = "SQLiteBlobTooBigException: Row too big to fit into CursorWindow"
        assertEquals("read $largest", rows["own row"], "an item of $largest characters: $rows")
        assertEquals(
            listOf("waiting put", "held item", "quarantined row", "trash's kept envelope"),
            rows.filterValues { it.startsWith(refused) }.keys.toList(),
            "an item of $largest characters: $rows",
        )
    }

    private companion object {
        /** The server's default limit for one item (`ANDVARI_ITEM_MAX_BYTES`), in characters of its envelope text. */
        const val DEFAULT_LIMIT = 2 * 1024 * 1024

        /** The server's cap on a push's body, in bytes (`BODY_CAP_PUSH`), and the largest item limit an operator may set. */
        const val BODY_CAP_PUSH = 8 * 1024 * 1024

        /** The store's cursor window, in bytes. */
        const val WINDOW = 8 * 1024 * 1024
    }
}
