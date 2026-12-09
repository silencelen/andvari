package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.NoteWords
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * The notes word index of one unlock for [ContentController] ([NoteWords]): for each item, the keyed marks of the whole
 * words of its notes, and nothing of the text. An item is opened through [ContentSource.open] once, when it is first
 * seen here or has changed since, and its text is let go at once. The key comes from [keyOf] (the host's, derived
 * from the account's UVK) and lives in memory only; [close] wipes it and drops the index.
 */
internal class ContentNoteWords(
    private val source: ContentSource,
    private val crypto: CryptoProvider,
    private val keyOf: () -> ByteArray?,
) {
    private var key: ByteArray? = null
    private var closed = false

    /** The marks of one revision of one item's notes. */
    private class Entry(val vaultId: String, val rev: Long, val updatedAt: Long, val marks: Set<String>)

    private val byId = HashMap<String, Entry>()

    /** Whether the key of the index is held. */
    val keyHeld: Boolean get() = key != null

    /** The marks the index holds, item by item. */
    val heldMarks: List<Set<String>> get() = byId.values.map { it.marks }

    /** Brings the index up to [items]: an item new here or changed since is opened once; a gone one is dropped. */
    fun refresh(items: List<VaultItem>) {
        if (closed) return
        // A key that cannot be had (the account's keys already wiped) leaves the index unmade: notes find nothing.
        val k = key ?: runCatching { keyOf() }.getOrNull()?.also { key = it } ?: return
        byId.keys.retainAll(items.mapTo(HashSet()) { it.itemId })
        for (item in items) {
            val held = byId[item.itemId]
            if (held != null && held.vaultId == item.vaultId && held.rev == item.rev && held.updatedAt == item.updatedAt) continue
            byId[item.itemId] = Entry(item.vaultId, item.rev, item.updatedAt, marksOf(k, item))
        }
    }

    private fun marksOf(k: ByteArray, item: VaultItem): Set<String> {
        if (!ItemClosed.hasNotes(item.doc)) return emptySet()
        val text = (if (ItemClosed.isClosed(item.doc)) source.open(item.itemId) else item)?.doc?.notes ?: return emptySet()
        return NoteWords.words(text).mapTo(HashSet()) { NoteWords.mark(crypto, k, it) }
    }

    /** The ids of the items whose notes hold every whole word of [query]; none for a query without a word. */
    fun hits(query: String): Set<String> {
        val k = key ?: return emptySet()
        val wanted = NoteWords.words(query).map { NoteWords.mark(crypto, k, it) }
        if (wanted.isEmpty()) return emptySet()
        return byId.filterValues { e -> wanted.all { it in e.marks } }.keys
    }

    fun close() {
        closed = true
        key?.fill(0)
        key = null
        byId.clear()
    }
}
