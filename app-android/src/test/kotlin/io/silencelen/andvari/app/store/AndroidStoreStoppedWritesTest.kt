package io.silencelen.andvari.app.store

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.SqlBox
import io.silencelen.andvari.core.client.SqliteVaultCache
import io.silencelen.andvari.core.client.openSqlBox
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertTrue

/**
 * The phone's store (Android's own SQLite): a write of several statements that stops part way, inside a caller's
 * transaction whose caller catches the failure and commits (as the older sync engine does when a vault cannot be moved
 * into the holding area), leaves none of its statements behind. What was there before it stands whole, and what the
 * caller wrote around it is committed. A stop is tried at every statement of the write.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@ConscryptMode(ConscryptMode.Mode.OFF) // as AndroidCursorWindowTest says
class AndroidStoreStoppedWritesTest {
    private val user = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val vault = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    /** A box that throws at its [stopAt]th statement that writes, counted from the last reset of [writes]. */
    private class StoppingBox(private val inner: SqlBox) : SqlBox by inner {
        var writes = 0
        var stopAt = -1
        override fun exec(sql: String, vararg args: Any?) {
            writes++
            if (writes == stopAt) throw IllegalStateException("stopped at write $writes")
            inner.exec(sql, *args)
        }
    }

    private fun item(n: Int) = WireItem("11111111-1111-4111-8111-" + n.toString().padStart(12, '0'), vault, 7, 0, 1, false, false, 1, emptyList(), "blob-$n")
    private fun parked(id: String, of: WireItem) = Mutation(id, "put", of.itemId, vault, 7, ItemUpload(1, emptyList(), "up-$id"))
    private fun held(items: List<WireItem>, parked: List<Mutation>) =
        HeldVaultRecord(WireVault(vault, "shared", 3, "meta", 0), null, items, "removed", true, null, null, parked, 1_800_000_000_000L)

    /**
     * For each statement of [write] in turn: a fresh store set up by [setUp], the write stopped at that statement inside
     * a transaction that catches it and commits. Answers what went wrong, one line per stop; empty when nothing did.
     */
    private fun <S> stoppedAtEveryStatement(
        setUp: (SqliteVaultCache) -> Unit,
        write: (SqliteVaultCache) -> Unit,
        state: (SqliteVaultCache) -> S,
    ): List<String> {
        val bad = ArrayList<String>()
        var k = 1
        while (true) {
            val box = StoppingBox(openSqlBox(File(createTempDirectory("andvari-stopped").toFile(), "vault.db").absolutePath))
            val cache = SqliteVaultCache(box, user)
            setUp(cache)
            val before = state(cache)
            box.writes = 0
            box.stopAt = k
            var threw = false
            cache.atomically {
                threw = runCatching { write(cache) }.isFailure
                box.stopAt = -1
                cache.setClientState("committed", "yes")
            }
            box.stopAt = -1
            val after = state(cache)
            val committed = cache.clientState("committed")
            cache.close()
            if (!threw) break
            if (after != before || committed != "yes") bad += "stop at statement $k: committed=$committed, now $after"
            k++
        }
        assertTrue(k > 2, "the write was stopped at no statement")
        return bad
    }

    @Test
    fun aHeldVaultWrittenAgainAndStoppedKeepsItsEarlierItemsAndParkedWrites() {
        val i = (1..3).map { item(it) }
        val earlier = held(i, listOf(parked("p1", i[0]), parked("p2", i[1])))
        val j = (11..14).map { item(it) }
        val later = held(j, earlier.parked + parked("p3", j[0]))
        val bad = stoppedAtEveryStatement({ it.putHeld(earlier) }, { it.putHeld(later) }, { it.getHeld(vault) })
        assertTrue(bad.isEmpty(), "the earlier held vault did not stand whole:\n" + bad.joinToString("\n"))
    }

    @Test
    fun aQuarantinedRowAddedAndStoppedKeepsTheRowsBeforeIt() {
        val bad = stoppedAtEveryStatement(
            { c -> (21..23).forEach { c.quarantine(item(it)) } },
            { it.quarantine(item(24)) },
            { it.quarantined() },
        )
        assertTrue(bad.isEmpty(), "the earlier quarantined rows did not stand whole:\n" + bad.joinToString("\n"))
    }
}
