package io.silencelen.andvari.app.store

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.SqlBox
import io.silencelen.andvari.core.client.SqlRow
import io.silencelen.andvari.core.client.SqliteVaultCache
import io.silencelen.andvari.core.client.openSqlBox
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertTrue

/**
 * The phone's store (Android's own SQLite): the step from form 3 to form 4, stopped at each of its writes (thrown, and
 * killed with the open transaction left uncommitted), loses no held vault and no quarantined row, and the next open
 * finishes it. A leftover value of the older restore marks, of 3 MiB and of 9 MiB (past the window a cursor reads),
 * is neither read nor removed by the step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@ConscryptMode(ConscryptMode.Mode.OFF) // as AndroidCursorWindowTest says
class AndroidStoreStepToFormFourTest {
    private val user = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val v1 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val v2 = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private val oldJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * A box that stops at its [stopAt]th write (exec or user_version). Throw mode: only that statement throws. Kill mode:
     * that statement and every later call throw, and the open transaction is not committed (as a killed process).
     */
    private class StoppingBox(private val inner: SqlBox) : SqlBox by inner {
        var count = 0
        var stopAt = -1
        var kill = false
        var dead = false
        var stoppedAt: String? = null
        val seen = ArrayList<String>()

        private fun write(what: String) {
            count++
            if (dead) throw IllegalStateException("dead")
            if (count == stopAt) {
                stoppedAt = what
                if (kill) dead = true
                throw IllegalStateException("stopped at $count: $what")
            }
        }

        override fun exec(sql: String, vararg args: Any?) {
            val s = sql.trim().replace(Regex("\\s+"), " ")
            seen += "exec " + s
            write(s.take(60))
            inner.exec(sql, *args)
        }

        override fun <T> query(sql: String, vararg args: Any?, map: (SqlRow) -> T): List<T> {
            seen += "query " + sql.trim().replace(Regex("\\s+"), " ")
            if (dead) throw IllegalStateException("dead")
            return inner.query(sql, *args, map = map)
        }

        override fun tx(block: () -> Unit) {
            if (dead) throw IllegalStateException("dead")
            inner.tx {
                block()
                if (dead) throw IllegalStateException("killed before the commit")
            }
        }

        override var userVersion: Int
            get() {
                if (dead) throw IllegalStateException("dead")
                return inner.userVersion
            }
            set(v) {
                seen += "user_version=$v"
                write("user_version=$v")
                inner.userVersion = v
            }
    }

    private fun item(vault: String, n: Int) =
        WireItem("11111111-1111-4111-8111-" + n.toString().padStart(12, '0'), vault, 7, 0, 1, false, false, 1, emptyList(), "blob-$n")

    private fun parked(vault: String, id: String, of: WireItem) = Mutation(id, "put", of.itemId, vault, 7, ItemUpload(1, emptyList(), "up-$id"))

    private val rec1 = HeldVaultRecord(
        WireVault(v1, "shared", 3, "meta1", 0), null, listOf(item(v1, 1), item(v1, 2), item(v1, 3)), "removed", true, null, null,
        listOf(parked(v1, "m1", item(v1, 1)), parked(v1, "m2", item(v1, 2))), 1_800_000_000_000L,
    )
    private val rec2 = HeldVaultRecord(
        WireVault(v2, "shared", 4, "meta2", 0), null, listOf(item(v2, 11), item(v2, 12)), "revoked", true, null, null,
        emptyList(), 1_800_000_000_001L,
    )
    private val lost = listOf(item(v2, 21).copy(vaultId = v1), item(v1, 22).copy(vaultId = v2), item(v1, 23))
    private val smallLeftover = "{\"seq\":2,\"marks\":[{\"itemId\":\"x\",\"case\":\"lost\"}]}"

    /** A form 3 store at a fresh path with two held vaults, three quarantined rows and a leftover `cs:restore.marks`. */
    private fun form3Store(leftoverChars: Long?): String {
        val path = File(createTempDirectory("andvari-step").toFile(), "vault.db").absolutePath
        val old = openSqlBox(path)
        old.tx {
            for (sql in V3_SCHEMA) old.exec(sql)
            old.exec("INSERT INTO kv(key,value) VALUES('userId',?)", user)
            for (r in listOf(rec1, rec2)) {
                old.exec("INSERT INTO held(vaultId,json,expungeAt) VALUES(?,?,?)", r.vault.vaultId, oldJson.encodeToString(HeldVaultRecord.serializer(), r), r.expungeAt)
            }
            old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:item.quarantine", oldJson.encodeToString(ListSerializer(WireItem.serializer()), lost))
            if (leftoverChars == null) {
                old.exec("INSERT INTO kv(key,value) VALUES(?,?)", "cs:restore.marks", smallLeftover)
            } else {
                // Built inside SQLite: {"seq":1,"marks":[{"kept":"xxxx…"}]} of exactly leftoverChars characters.
                val pre = "{\"seq\":10,\"marks\":[{\"kept\":\""
                val post = "\"}]}"
                val fill = leftoverChars - pre.length - post.length
                require(fill > 0 && fill % 2 == 0L)
                old.exec("INSERT INTO kv(key,value) VALUES('cs:restore.marks', ? || replace(hex(zeroblob(${fill / 2})),'0','x') || ?)", pre, post)
            }
            old.exec("CREATE TABLE leftover_copy AS SELECT value FROM kv WHERE key='cs:restore.marks'")
        }
        old.userVersion = 3
        old.close()
        return path
    }

    /** What the store holds, read through the cache; and the leftover's sameness, read in SQL only. */
    private fun state(cache: SqliteVaultCache): String {
        val a = runCatching { cache.getHeld(v1) == rec1 }.getOrElse { "E:" + it.message?.take(60) }
        val b = runCatching { cache.getHeld(v2) == rec2 }.getOrElse { "E:" + it.message?.take(60) }
        val all = runCatching { cache.heldVaults().sortedBy { it.vault.vaultId } == listOf(rec1, rec2) }.getOrElse { "E:" + it.message?.take(60) }
        val q = runCatching { cache.quarantined() == lost }.getOrElse { "E:" + it.message?.take(60) }
        return "held1=$a held2=$b all=$all quarantine=$q"
    }

    private fun raw(path: String): String {
        val r = openSqlBox(path)
        try {
            val form = r.userVersion
            val same = r.query("SELECT count(*) FROM kv k JOIN leftover_copy b ON k.value=b.value WHERE k.key='cs:restore.marks'") { it.long(0) }.single()
            val keys = r.query("SELECT count(*) FROM kv WHERE key LIKE 'cs:restore.%'") { it.long(0) }.single()
            return "form=$form leftoverSame=$same restoreKeys=$keys"
        } finally {
            r.close()
        }
    }

    private val good = "held1=true held2=true all=true quarantine=true"

    private fun stopEveryWrite(kill: Boolean): List<String> {
        val bad = ArrayList<String>()
        var k = 1
        while (true) {
            val path = form3Store(null)
            val box = StoppingBox(openSqlBox(path))
            box.stopAt = k
            box.kill = kill
            val first = runCatching { SqliteVaultCache(box, user) }
            val firstState = first.getOrNull()?.let { c -> box.stopAt = -1; state(c).also { c.close() } }
            if (first.isFailure) box.close()
            val stopped = box.stoppedAt
            val rawAfterFirst = raw(path)
            val next = runCatching { SqliteVaultCache(openSqlBox(path), user) }
            val nextState = next.getOrNull()?.let { c -> state(c).also { c.close() } } ?: ("next open failed: " + next.exceptionOrNull()?.message)
            val rawAfterNext = raw(path)
            if (stopped == null) {
                if (firstState != good || rawAfterFirst != "form=4 leftoverSame=1 restoreKeys=1") bad += "clean open: $firstState $rawAfterFirst"
                break
            }
            val line = "kill=$kill stop $k at [$stopped]: first ${if (first.isSuccess) "opened, $firstState" else "threw"}, $rawAfterFirst; next $nextState, $rawAfterNext"
            if ((first.isSuccess && firstState != good) || nextState != good || rawAfterNext != "form=4 leftoverSame=1 restoreKeys=1") bad += line
            k++
        }
        if (k < 10) bad += "only ${k - 1} writes were stopped"
        return bad
    }

    @Test
    fun theStepToFormFourThrownAtEachWriteLosesNothing() {
        val bad = stopEveryWrite(kill = false)
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
    }

    @Test
    fun theStepToFormFourKilledAtEachWriteLosesNothing() {
        val bad = stopEveryWrite(kill = true)
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
    }

    private fun leftoverOfSize(chars: Long) {
        val path = form3Store(chars)
        val box = StoppingBox(openSqlBox(path))
        val opened = runCatching { SqliteVaultCache(box, user) }
        val seen = box.seen.toList()
        val cache = opened.getOrNull()
        val st = cache?.let { state(it) } ?: ("open failed: " + opened.exceptionOrNull()?.let { it::class.simpleName + " " + it.message })
        // Use the store a little: a new quarantined row, a held vault put again and removed.
        val use = cache?.let { c ->
            runCatching {
                c.quarantine(item(v1, 30).copy(vaultId = v2))
                val q = c.quarantined().size
                c.putHeld(rec1.copy(items = rec1.items.take(1)))
                val h = c.getHeld(v1)?.items?.size
                c.removeHeld(v2)
                val n = c.heldVaults().size
                "q=$q h=$h n=$n"
            }.getOrElse { "E:" + it::class.simpleName + " " + it.message?.take(80) }
        }
        cache?.close()
        val r1 = raw(path)
        val again = runCatching { SqliteVaultCache(openSqlBox(path), user) }
        val againState = again.getOrNull()?.let { c ->
            runCatching { "q=${c.quarantined().size} n=${c.heldVaults().size}" }.getOrElse { "E:" + it.message?.take(80) }.also { c.close() }
        } ?: ("second open failed: " + again.exceptionOrNull()?.message)
        val r2 = raw(path)
        val lengthNow = openSqlBox(path).let { r -> r.query("SELECT length(value) FROM kv WHERE key='cs:restore.marks'") { it.long(0) }.single().also { r.close() } }
        val wholeKv = seen.filter {
            it.contains(" kv") && (it.startsWith("query") || it.contains("DELETE") || it.contains("UPDATE")) && !it.contains("key=") && !it.contains("key>=")
        }
        assertTrue(
            st == good && use == "q=4 h=1 n=1" && r1 == "form=4 leftoverSame=1 restoreKeys=1" && againState == "q=4 n=1" &&
                r2 == "form=4 leftoverSame=1 restoreKeys=1" && lengthNow == chars && wholeKv.isEmpty(),
            "leftover of $chars chars: open $st, use $use, $r1, second open $againState, $r2, length $lengthNow, kv statements without a key $wholeKv",
        )
    }

    @Test
    fun aLeftoverValueOf3MiBIsNeitherReadNorRemoved() = leftoverOfSize(3L * 1024 * 1024)

    @Test
    fun aLeftoverValueOf9MiBPastTheWindowIsNeitherReadNorRemoved() = leftoverOfSize(9L * 1024 * 1024)

    private companion object {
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
    }
}
