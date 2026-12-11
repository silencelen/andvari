package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason
import io.silencelen.andvari.core.client.restore.RestoreHost
import io.silencelen.andvari.core.client.restore.RestoreRecords
import io.silencelen.andvari.core.client.restore.RestoreResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A copy of a backup cut short or damaged and the whole file, restored into one account on one record: the end and the
 * preview give only true reasons, and an item a send never stored is not left without a file the file restored holds.
 *
 * Bed: as [BackupDamagedSectionsRestoreTest].
 */
class RestoreCutCopyTrueReasonsTest {
    private val f = DupRefsFiles
    private val personal = f.PERSONAL
    private val family = f.FAMILY
    private val ids = (1..4).map { "55555555-5555-4555-8555-5555555555e$it" }

    /** "Bank", "Mail", "Shop" (personal) and "C" (Family), each naming one file of its own, one part each in that order. */
    private fun fourWithFiles(fileId: String): ByteArray {
        val k = List(4) { f.crypto.randomBytes(32) }
        val names = listOf("Bank", "Mail", "Shop", "C")
        val items = names.mapIndexed { i, name -> f.item(i + 1, if (i == 3) family else personal, name, f.ref(ids[i], "${name.lowercase()}.pdf", 4)) }
        val entries = names.indices.map { i -> f.entry(i + 1, ids[i], i + 1, "${names[i].lowercase()}.pdf", 4, k[i]) }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "https://old.example",
            vaults = listOf(BackupVault(personal, "personal", "Personal", "owner"), BackupVault(family, "shared", "Family", "owner")),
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

    /** Each of [names] holds exactly its own file, as the whole file carries it. */
    private suspend fun holdTheirFiles(session: AccountSession, vararg names: String) {
        val got = heldItems(session).associateBy { i -> i.name }
        for (name in names) assertEquals(listOf("${name.lowercase()}.pdf" to TEXTS.getValue(name)), got.getValue(name).files, name)
    }

    /** The device stops right after the record first holds what a batch carries, before that batch is pushed. */
    private class DeviceStopped : RuntimeException("the device stopped")

    /** A restore over [w]'s account whose device stops once, right after the record first saves a batch's send. */
    private fun stopsBeforeThePush(w: Watched): BackupRestore {
        val inner = restoreHost(w.session, w.dir, w.server::now)
        var stopped = false
        return BackupRestore(object : RestoreHost by inner {
            override val records: RestoreRecords = object : RestoreRecords {
                override fun read(name: String) = inner.records.read(name)
                override fun replace(name: String, text: String) {
                    inner.records.replace(name, text)
                    val sending = Json.parseToJsonElement(text).jsonObject["sending"]?.jsonObject
                    if (!stopped && sending != null && sending.isNotEmpty()) {
                        stopped = true
                        throw DeviceStopped()
                    }
                }
                override fun remove(name: String) = inner.records.remove(name)
            }
        })
    }

    @Test fun aCutCopyAfterTheWholeFileWasTakenUnheard_countsNoFileAsMadeWithout() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee501")
            // The whole file's batch is taken by the server, and its answer is lost.
            w.loseNextPush.set(true)
            assertIs<RestoreResult.Stopped>(w.restore().restore(f.opened(whole), setOf(personal)))
            val again = w.restarted()
            // A copy cut after Bank's part: Mail's and Shop's parts are not in it.
            val cut = whole.copyOf(edges(whole)[2])
            val done = assertIs<RestoreResult.Done>(w.restore(again).restore(f.opened(cut), setOf(personal)))
            assertEquals(0, done.stripped, "the backup was made with its files: none was taken off any item")
            holdTheirFiles(again, "Bank", "Mail", "Shop")
        } }
    }

    @Test fun aCutCopyAfterItsItemsWereStoredWithTheirFiles_namesNoneOfThoseFilesMissing() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee502")
            val e = edges(whole)
            // Bank's part (the first file part) damaged: one byte of it changed. Mail and Shop are stored with their files.
            val damaged = whole.copyOf().also { b -> b[e[2] - 3] = (b[e[2] - 3].toInt() xor 0x55).toByte() }
            val first = assertIs<RestoreResult.Done>(w.restore().restore(f.opened(damaged), setOf(personal)))
            assertTrue(first.filesLeftOut.any { it.itemId == f.id(1) && it.reason == RestoreFileLeftOutReason.UNREADABLE_SECTION }, "${first.filesLeftOut}")
            holdTheirFiles(w.session, "Mail", "Shop")

            // A copy cut after Bank's part: Mail's, Shop's and C's parts are not in it.
            val cut = f.opened(whole.copyOf(e[2]))
            val held = setOf(f.id(2), f.id(3))
            val preview = w.restore().preview(cut)
            assertTrue(preview.filesLeftOut.none { it.itemId in held && it.reason == RestoreFileLeftOutReason.SECTION_MISSING }, "preview: ${preview.filesLeftOut}")
            assertTrue(preview.filesLeftOut.any { it.itemId == f.id(4) && it.reason == RestoreFileLeftOutReason.SECTION_MISSING }, "C is not stored: ${preview.filesLeftOut}")
            val done = assertIs<RestoreResult.Done>(w.restore().restore(cut, setOf(personal)))
            assertTrue(done.filesLeftOut.none { it.itemId in held && it.reason == RestoreFileLeftOutReason.SECTION_MISSING }, "end: ${done.filesLeftOut}")
            holdTheirFiles(w.session, "Mail", "Shop")
        } }
    }

    @Test fun theWholeFileAfterACutCopyStoppedBeforeItsPush_restoresEachItemWithItsFile() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee503")
            // A copy cut after Bank's part, whose run stops before its batch is pushed: nothing of it reaches the account.
            val cut = whole.copyOf(edges(whole)[2])
            assertIs<DeviceStopped>(runCatching { stopsBeforeThePush(w).restore(f.opened(cut), setOf(personal)) }.exceptionOrNull())
            val again = w.restarted()
            assertEquals(emptyList(), heldItems(again).map { i -> i.name }, "no item reached the account")

            val done = assertIs<RestoreResult.Done>(w.restore(again).restore(f.opened(whole), setOf(personal)))
            assertEquals(emptyList(), done.filesOwed, "no item was restored without a file this file holds")
            assertEquals(3, done.carried)
            holdTheirFiles(again, "Bank", "Mail", "Shop")
        } }
    }

    private companion object {
        /** What each item's own file holds. */
        val TEXTS = mapOf("Bank" to "BANK", "Mail" to "MAIL", "Shop" to "SHOP", "C" to "CCCC")
    }
}
