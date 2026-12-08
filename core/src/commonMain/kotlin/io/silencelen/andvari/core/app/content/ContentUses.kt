package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.UseQueue
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.coroutines.CancellationException

/**
 * The content's reader of the uses the iPhone's AutoFill extension queued ([UseQueue]), called where the queue of saves
 * is read (after a completed sync, at a return to the foreground) while the content is open. Each entry of this account
 * that opens with its key is handed to [read]'s recorder, oldest first, and then removed, whether it recorded or not. As
 * the queue of saves does: another account's entry waits for that account and goes by its outside time
 * ([SaveQueue.ageOthers]); an entry of this account that does not open, or is not a use, or is older than
 * [SaveQueue.MAX_AGE_MS], is removed; while locked, or when the queue or a seal cannot be read for a reason that says
 * nothing about it, nothing is removed. At most [UseQueue.MAX_ENTRIES] entries of this account are taken in one read.
 */
internal class ContentUses(private val queue: SaveQueueStore, private val records: LocalRecords, private val crypto: CryptoProvider) {
    /**
     * Read the queue as this account at [origin] at [now]. [alive] says whether the content is still open; [record]
     * records one use (the item, the time of the fill) and says whether it did. An entry whose use was not recorded
     * because the content closed meanwhile stays for the next read. Never throws but for a cancellation.
     */
    fun read(origin: String, now: Long, alive: () -> Boolean, record: (String, Long) -> Boolean) {
        if (!alive()) return
        val here = UseQueue.canonical(origin) ?: return
        val entries = try {
            queue.entriesStrict()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            return
        }
        runCatching { SaveQueue.ageOthers(queue, crypto, entries, origin, records.userId, now) }
        val opened = ArrayList<Pair<String, io.silencelen.andvari.core.app.QueuedUse>>()
        val unread = ArrayList<String>()
        var taken = 0
        for ((id, bytes) in entries) {
            if (taken >= UseQueue.MAX_ENTRIES) break
            // An entry of another form waits, sealed, for an andvari that reads it: neither removed nor counted here.
            if (QueueEntries.otherForm(bytes)) continue
            val outside = if (bytes.size > UseQueue.MAX_ENTRY_BYTES) null else QueueEntries.decode(bytes)
            // Another account's entry (another id, or this id at another server) waits for it, sealed.
            if (outside != null && (outside.userId != records.userId || outside.origin != here)) continue
            taken++
            val sealed = outside?.takeIf { it.carriedFrom == null }?.let { runCatching { Bytes.fromB64(it.sealed) }.getOrNull() }
            if (sealed == null) {
                unread += id
                continue
            }
            when (val o = records.openQueued(sealed)) {
                // Locked: nothing is judged and nothing removed.
                Unsealed.Locked -> return
                // A failure that says nothing about the entry: it stays as it is.
                Unsealed.Failed -> Unit
                Unsealed.NotOurs -> unread += id
                is Unsealed.Plain -> {
                    val use = try {
                        UseQueue.decode(o.bytes, records.userId, here, now)
                    } finally {
                        o.bytes.fill(0)
                    }
                    if (use == null) unread += id else opened += id to use
                }
            }
        }
        for (id in unread) runCatching { queue.remove(id) }
        // Oldest first: a second use of an item within the window is the same use, and the earlier one stands.
        opened.sortBy { it.second.usedAtMs }
        for ((id, use) in opened) {
            if (!alive()) return
            val recorded = record(use.itemId, use.usedAtMs)
            if (!recorded && !alive()) return
            runCatching { queue.remove(id) }
        }
    }
}
