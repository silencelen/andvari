package io.silencelen.andvari.cli.e2e

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpMethod
import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreHost
import io.silencelen.andvari.core.client.restore.RestoreResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A send the server took while its answer was lost, on a device that keeps no queue across a restart, then a run whose
 * first sync fails while the room check's own sync completes: the item is kept as that send stored it, never rebuilt
 * with what the file restored now holds. Nothing the server does not hold is counted carried, and nothing owed is
 * dropped.
 *
 * Bed: as [BackupDamagedSectionsRestoreTest].
 */
class RestoreFirstSyncFailedKeepsTest {
    private val f = DupRefsFiles
    private val personal = f.PERSONAL
    private val ids = (1..3).map { "55555555-5555-4555-8555-5555555555f$it" }

    /** "Bank", "Mail" and "Shop" (personal), each naming one file of its own, one part each in that order. */
    private fun threeWithFiles(fileId: String): ByteArray {
        val k = List(3) { f.crypto.randomBytes(32) }
        val names = listOf("Bank", "Mail", "Shop")
        val items = names.mapIndexed { i, name -> f.item(i + 1, personal, name, f.ref(ids[i], "${name.lowercase()}.pdf", 4)) }
        val entries = names.indices.map { i -> f.entry(i + 1, ids[i], i + 1, "${names[i].lowercase()}.pdf", 4, k[i]) }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "https://old.example",
            vaults = listOf(BackupVault(personal, "personal", "Personal", "owner")),
            items = items, attachments = entries,
        )
        return f.sealed(p, names.indices.map { i -> k[i] to TEXTS.getValue(names[i]) }, fileId)
    }

    /** The offsets where the parts of [b] end: the header first, then each framed part (the last is the file's end). */
    private fun edges(b: ByteArray): List<Int> {
        fun le(at: Int, n: Int) = (0 until n).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }
        var at = 12 + le(8, 4).toInt()
        val out = arrayListOf(at)
        while (at < b.size) {
            at += 8 + le(at, 8).toInt()
            out += at
        }
        return out
    }

    /** [w]'s device started again, whose sync pulls do not reach the server while [down] is set. */
    private fun restartedWithPullsDown(w: Watched, down: AtomicBoolean): AccountSession {
        val http = HttpClient(Java) {
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            expectSuccess = false
            install(createClientPlugin("pulls-down") {
                on(Send) { req ->
                    if (down.get() && req.method == HttpMethod.Get && req.url.build().encodedPath == "/api/v1/sync") {
                        throw java.io.IOException("the sync did not reach the server")
                    }
                    proceed(req)
                }
            })
        }
        val again = Host(w.state, w.secure, w.server::now, http = http, deviceName = "alice")
        again.adopt(w.host.session(w.server.origin)!!)
        return again.account(w.server.origin)!!
    }

    @Test fun aSendTakenUnheardThenARunWhoseFirstSyncFails_keepsTheItemAsStored_andNamesItsFilesOwed() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = threeWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee601")
            // A copy cut after Bank's part: Mail's and Shop's parts are not in it. Its batch is taken by the server, and
            // its answer is lost.
            val cut = whole.copyOf(edges(whole)[2])
            w.loseNextPush.set(true)
            assertIs<RestoreResult.Stopped>(w.restore().restore(f.opened(cut), setOf(personal)))

            // The device starts again with no queue; the whole file's run syncs first while no pull reaches the server,
            // then the room check's own sync completes.
            val down = AtomicBoolean(false)
            val again = restartedWithPullsDown(w, down)
            val outcomes = ArrayList<SyncOutcome>()
            val inner = restoreHost(again, w.dir, w.server::now)
            val restore = BackupRestore(object : RestoreHost by inner {
                override suspend fun sync() {
                    down.set(true)
                    try {
                        outcomes += again.sync()
                    } finally {
                        down.set(false)
                    }
                }
            })
            val done = assertIs<RestoreResult.Done>(restore.restore(f.opened(whole), setOf(personal)))
            assertTrue(outcomes.isNotEmpty() && outcomes.none { o -> o is SyncOutcome.Synced }, "the run's first sync did not complete: $outcomes")

            assertEquals(setOf(f.id(2), f.id(3)), done.filesOwed.map { o -> o.itemId }.toSet(), "Mail and Shop are stored without their files: ${done.filesOwed}")
            assertEquals(1, done.carried, "only Bank's file is in the account")
            val held = heldItems(again).associateBy { i -> i.name }
            assertEquals(listOf("bank.pdf" to "BANK"), held.getValue("Bank").files)
            assertEquals(emptyList(), held.getValue("Mail").files)
            assertEquals(emptyList(), held.getValue("Shop").files)
        } }
    }

    private companion object {
        /** What each item's own file holds. */
        val TEXTS = mapOf("Bank" to "BANK", "Mail" to "MAIL", "Shop" to "SHOP")
    }
}
