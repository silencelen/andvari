package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.serialization.builtins.ListSerializer

/** A decrypted item held in the client (plaintext lives only in memory). */
data class VaultItem(
    val itemId: String,
    val vaultId: String,
    val rev: Long,
    val updatedAt: Long,
    val doc: ItemDoc,
)

/** Item history (feature): a decrypted archived version of an item. Plaintext lives only in memory. */
data class DecryptedItemVersion(
    val rev: Long,
    val archivedAt: Long,
    val doc: ItemDoc,
)

/**
 * Item undelete (feature): a tombstoned item paired with its last archived version decrypted for
 * display (doc=null when nothing readable remains — still restorable by identity, just unnamed).
 * Plaintext lives only in memory.
 */
data class DeletedItemView(
    val itemId: String,
    val vaultId: String,
    val deletedAt: Long,
    val doc: ItemDoc?,
    /** Not read yet: this device never held the item and has not fetched its last version; [doc] is null until it does. */
    val notRead: Boolean = false,
)

/**
 * One soft-hidden removed vault in the holding area (spec 03 §11 / design §6): the vault
 * row, the retained grant blob (normative — held ciphertext is dead bytes without it),
 * the ciphertext item snapshot, and the PARKED mutations replayed on restore/re-add (F21).
 * Ciphertext-only by construction (every field is server-visible wire material — the
 * decrypted name is NEVER stored here; it is re-derived via Account.peekVaultName), so the
 * durable SQLite impl may persist it without widening the spec 02 §8 at-rest surface.
 * [expungeAt]: purgeAt for verified deletes (the server erases then), else +30 days.
 */
@kotlinx.serialization.Serializable
data class HeldVaultRecord(
    val vault: WireVault,
    val grant: WireGrant?,
    val items: List<WireItem>,
    val reason: String, // removed | left | deleted | transferred
    val verified: Boolean,
    val purgeAt: Long?,
    val deleteId: String?,
    val parked: List<Mutation>,
    val expungeAt: Long,
    /**
     * Sharing review 2026-11 (item 6): how the removal's proof checked on this device, so "Recently removed" can say it:
     * a [io.silencelen.andvari.core.crypto.RemovalProof.Verdict] name for a removal or a leave, `VALID` or `ANOMALY` for
     * a delete. Null on an entry kept before this was recorded.
     */
    val proof: String? = null,
)

/**
 * Offline persistence port for the client (spec 02 §8). The durable impl is
 * [SqliteVaultCache] (commonMain, every native client): it stores item envelopes,
 * grant/vault rows, the sync cursor, and the outbound queue — all ciphertext or
 * server-visible metadata (⊆ the spec 02 §5 table); the decrypted working set stays
 * in memory in every impl. [InMemoryVaultCache] remains for tests and web parity.
 *
 * Grants/vaults/items are pull DELTAS over one global rev (spec 03 §4): a client
 * that persists its cursor MUST persist them too, or discard the cursor.
 */
interface VaultCache {
    /**
     * Whether the outbound queue survives the process (audit 2026-09-13 H17/H18 — the web
     * store's `cache.durable` twin). The SQLite impl answers true; the in-memory impl —
     * desktop's consent-unanswered default and the org-forbid mode on both natives —
     * answers false, and there a queued row is process memory that lock, quit or Android's
     * lock-on-background frees. [SyncEngine.saveWithUploads] reads this to decide whether an
     * offline save may honestly be reported as QUEUED: the "your save is queued and will
     * finish when you're connected" sentence must NEVER be rendered over a queue that dies
     * with the session, and a non-durable engine therefore surfaces the transport failure
     * instead (the editor stays open; the user knows nothing was saved).
     */
    val durable: Boolean get() = false

    fun cursor(): Long

    /**
     * The cursor as kept, for a test that must tell a cursor it cannot read from none: 0 where none is kept, null where
     * what is kept is not a whole number of at least 0 ([cursor] reads such a value as 0). Needs no key.
     */
    fun cursorRead(): Long? = cursor()

    fun setCursor(rev: Long)

    /**
     * [wire] = the server envelope persisted at rest; [item] = the decrypted in-memory
     * view (null when decryption failed or the vault key is unavailable — the envelope
     * is still persisted and retried on the next hydrate, e.g. after an app upgrade or
     * a later-opened shared grant).
     */
    fun upsertItem(wire: WireItem, item: VaultItem?)
    fun deleteItem(itemId: String)
    fun allItems(): List<VaultItem>
    fun getItem(itemId: String): VaultItem?

    /** All persisted ciphertext envelopes — cold-start rehydration input. */
    fun envelopes(): List<WireItem>

    fun upsertGrant(grant: WireGrant)
    fun grants(): List<WireGrant>
    fun upsertVault(vault: WireVault)
    fun vaults(): List<WireVault>

    /** removedGrants (spec 03 §4): purge the grant, the vault row, and all its items. */
    fun dropVault(vaultId: String)

    /**
     * Wipes items/envelopes/grants/vaults and resets the cursor to 0. PRESERVES the
     * queue (spec 03 §4: the offline queue survives a 410 resync and replays on top).
     */
    fun clear()

    /** Runs [block] atomically where the impl can (single SQLite tx); default = plain call. */
    fun atomically(block: () -> Unit) = block()

    /**
     * Drop the in-memory decrypted working set WITHOUT touching the durable rows —
     * used to reconcile the live view back to disk after a rolled-back [atomically]
     * (the DB is consistent; the caller re-decrypts from [envelopes]).
     */
    fun evictDecrypted() {}

    fun close() {}

    /** Durable outbound queue — mutations survive restart until the server confirms. */
    fun enqueue(mutation: Mutation)

    /** Enqueue (FIFO) order, EXCLUDING staged-denied rows — flushQueue must never re-push
     *  a mutation the server already definitively denied. */
    fun pending(): List<Mutation>

    /** Remove a queue row (any state — pending or staged-denied). */
    fun dequeue(mutationId: String)

    /** Drop queued mutations targeting [vaultId], staged or not (revoked-membership purge,
     *  spec 03 §4 — the lifecycle path first folds them into HeldVaultRecord.parked). */
    fun dropPending(vaultId: String)

    /**
     * Durably mark a queue row as STAGED-DENIED (spec 03 §11 / F21): the server denied it,
     * so it must never be re-pushed as-is, but its fate — parked into the holding area
     * (vault went in-grace) vs. genuinely dropped (real permission denial) — is decided
     * only by a later fresh pull. The durable state closes the crash window between the
     * denial and that pull: process death must not destroy a parkable edit.
     */
    fun markStagedDenied(mutationId: String)

    /** All staged-denied rows (FIFO) — reloaded into the engine's staging map on hydrate. */
    fun stagedDenied(): List<Mutation>

    /**
     * Every queue row, pending and staged-denied together, in enqueue order; the flag is true for a staged-denied row.
     * The one order across both, which [pending] and [stagedDenied] each give only for their own rows.
     */
    fun queueInOrder(): List<Pair<Mutation, Boolean>>

    // ---- vault lifecycle (spec 03 §11): holding area + replay-protection state ----
    // Durable impls persist all of this (the holding area must survive a process restart
    // to keep its ≤7d/30d retention promise; the seq/deleteId sets are replay defenses
    // that lose their meaning if forgotten). None of it is wiped by [clear] — like the
    // queue, it is safety state that must survive a 410 resync.

    /** Insert or replace one held (soft-hidden) vault. */
    fun putHeld(held: HeldVaultRecord)
    fun getHeld(vaultId: String): HeldVaultRecord?
    fun heldVaults(): List<HeldVaultRecord>
    fun removeHeld(vaultId: String)

    /** deleteIds consumed by a verified restore — a later tombstone bearing one is stale. */
    fun addConsumedDeleteId(deleteId: String)
    fun isConsumedDeleteId(deleteId: String): Boolean

    /** Highest transfer seq VERIFIED for a vault (offer/accept replay floor, design §3). */
    /**
     * Small per-account client state that must survive a restart and a resync [clear] (security review
     * 2026-10, root cause A, A5): the account-state high-water seq and local copy (the copy is the
     * UVK-sealed blob, never plaintext), and the personal vault id this device last used (§8.5).
     * Defaults keep an implementation that persists nothing working: it then behaves like a new device.
     */
    fun clientState(key: String): String? = null
    fun setClientState(key: String, value: String?) {}

    /**
     * A family of client-state entries, one per thing, so that no one value grows with the number of things (a record
     * of many items is kept one entry per item): every entry whose key starts with [prefix], ordered by key, with its
     * value. An implementation that keeps [clientState] keeps these with it, in the same transaction ([atomically]).
     */
    fun clientStates(prefix: String): List<Pair<String, String>>

    /** Remove every client-state entry whose key starts with [prefix] (the family [clientStates] reads). */
    fun clearClientStates(prefix: String)

    fun lastVerifiedTransferSeq(vaultId: String): Long
    fun setLastVerifiedTransferSeq(vaultId: String, seq: Long)

    // ---- removal proofs v2 (security review 2026-10, root cause A §6.2/§6.3; branch A7) ----
    // Both ride [clientState], so they share the cache's transaction ([atomically]: the consumed record lands in the
    // SAME transaction that moves the vault to the holding area), survive a restart, and survive a resync [clear].
    // Neither is ever written from a server value.

    /** This device's consumed removal nonces, by vaultId (never shrinks; only a namespace purge removes it). A
     *  [TrustRecords.ConsumedNonce] JSON record (A10); the pre-A10 line record migrates on first read. */
    fun consumedNonces(): Map<String, List<ConsumedNonce>> {
        val out = LinkedHashMap<String, MutableList<ConsumedNonce>>()
        for (n in consumedNonceRows()) out.getOrPut(n.vaultId) { mutableListOf() }.add(ConsumedNonce(n.nonce, n.issuedAt))
        return out
    }

    private fun consumedNonceRows(): List<TrustRecords.ConsumedNonce> =
        TrustRecords.load(CONSUMED_NONCES_KEY, ::clientState, ::setClientState, TrustRecords::decodeConsumedNonces, TrustRecords::encodeConsumedNonces)

    /** Record one consumed `(vaultId, nonce, issuedAt)`. Idempotent. */
    fun addConsumedNonce(vaultId: String, nonce: String, issuedAt: Long) {
        val rows = consumedNonceRows()
        if (rows.any { it.vaultId == vaultId && it.nonce == nonce }) return
        setClientState(CONSUMED_NONCES_KEY, TrustRecords.encodeConsumedNonces(rows + TrustRecords.ConsumedNonce(vaultId, nonce, issuedAt)))
    }

    /** The device-local wall-clock time this device last saw [vaultId] go from not-live to live (§6.3 step 6). */
    fun liveSince(vaultId: String): Long? = clientState(LIVE_SINCE_PREFIX + vaultId)?.toLongOrNull()

    fun setLiveSince(vaultId: String, at: Long?) = setClientState(LIVE_SINCE_PREFIX + vaultId, at?.toString())

    // ---- item home (security review 2026-10, root cause A §5.1 INV-HOME; branch A1b) ----
    // Both ride [clientState]: they share the pull's transaction ([atomically]), survive a restart, and survive a resync
    // [clear] (a server-triggered 410 wipes the row stores, never the homes). A home is written from the FIRST envelope
    // this device applied for an itemId, or by this device's own first seal of a new itemId; never overwritten after.

    /** The vaultId of the first envelope this device applied for [itemId] (null: none yet). */
    fun itemHome(itemId: String): String? = clientState(ITEM_HOME_PREFIX + itemId)

    /** Record [itemId]'s home. Callers only ever write a home that is absent ([ItemHome.admit] / [ItemHome.seal]). */
    fun setItemHome(itemId: String, vaultId: String) = setClientState(ITEM_HOME_PREFIX + itemId, vaultId)

    /** Served rows refused by INV-HOME (newest last, at most [QUARANTINE_CAP]): ciphertext, never applied, never listed,
     *  searched, exported or filled. Kept for diagnosis only. Each row is an entry of its own ([QUARANTINE_PREFIX]), so
     *  that no stored value grows with the number of rows; rows the older single list ([QUARANTINE_KEY]) still holds
     *  come first. A row that does not read is left out. */
    fun quarantined(): List<WireItem> {
        val listed = clientState(QUARANTINE_KEY)?.let {
            runCatching { quarantineJson.decodeFromString(ListSerializer(WireItem.serializer()), it) }.getOrNull()
        }.orEmpty()
        return listed + clientStates(QUARANTINE_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }
    }

    /** Quarantine one refused row (the newest copy per (itemId, vaultId, rev) wins; the list is capped). */
    fun quarantine(wire: WireItem) {
        val rows = (quarantined().filterNot { it.itemId == wire.itemId && it.vaultId == wire.vaultId && it.rev == wire.rev } + wire).takeLast(QUARANTINE_CAP)
        atomically {
            clearClientStates(QUARANTINE_PREFIX)
            setClientState(QUARANTINE_KEY, null)
            rows.forEachIndexed { n, w -> setClientState(quarantineKey(n), quarantineJson.encodeToString(WireItem.serializer(), w)) }
        }
    }

    companion object {
        const val CONSUMED_NONCES_KEY = "lifecycle.consumed"
        const val LIVE_SINCE_PREFIX = "lifecycle.liveSince."
        const val ITEM_HOME_PREFIX = "item.home."
        const val QUARANTINE_KEY = "item.quarantine"

        /** The keys of the quarantined rows, one each ([quarantineKey]); no other key starts with it. */
        const val QUARANTINE_PREFIX = "item.quarantine."

        /** The key of the [n]th quarantined row, numbered so that the keys' order is the rows' order. */
        fun quarantineKey(n: Int): String = QUARANTINE_PREFIX + n.toString().padStart(9, '0')
        const val QUARANTINE_CAP = 256
        private val quarantineJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

/** In-memory cache — no persistence across process death. */
class InMemoryVaultCache : VaultCache {
    private var cursor = 0L
    private val items = LinkedHashMap<String, VaultItem>()
    private val wire = LinkedHashMap<String, WireItem>()
    private val grantRows = LinkedHashMap<String, WireGrant>()
    private val vaultRows = LinkedHashMap<String, WireVault>()
    private val queue = LinkedHashMap<String, Mutation>()

    override fun cursor(): Long = cursor
    override fun setCursor(rev: Long) { cursor = rev }

    override fun upsertItem(wire: WireItem, item: VaultItem?) {
        this.wire[wire.itemId] = wire
        if (item != null) items[wire.itemId] = item else items.remove(wire.itemId)
    }

    override fun deleteItem(itemId: String) { items.remove(itemId); wire.remove(itemId) }
    override fun allItems(): List<VaultItem> = items.values.toList()
    override fun getItem(itemId: String): VaultItem? = items[itemId]
    override fun envelopes(): List<WireItem> = wire.values.toList()

    override fun upsertGrant(grant: WireGrant) { grantRows[grant.vaultId] = grant }
    override fun grants(): List<WireGrant> = grantRows.values.toList()
    override fun upsertVault(vault: WireVault) { vaultRows[vault.vaultId] = vault }
    override fun vaults(): List<WireVault> = vaultRows.values.toList()

    override fun dropVault(vaultId: String) {
        grantRows.remove(vaultId)
        vaultRows.remove(vaultId)
        items.values.filter { it.vaultId == vaultId }.map { it.itemId }.forEach { items.remove(it) }
        wire.values.filter { it.vaultId == vaultId }.map { it.itemId }.forEach { wire.remove(it) }
    }

    override fun clear() {
        items.clear(); wire.clear(); grantRows.clear(); vaultRows.clear(); cursor = 0
    }

    private val clientStateMap = HashMap<String, String>()
    override fun clientState(key: String): String? = clientStateMap[key]
    override fun setClientState(key: String, value: String?) {
        if (value == null) clientStateMap.remove(key) else clientStateMap[key] = value
    }

    override fun clientStates(prefix: String): List<Pair<String, String>> =
        clientStateMap.entries.filter { it.key.startsWith(prefix) }.map { it.key to it.value }.sortedBy { it.first }

    override fun clearClientStates(prefix: String) {
        clientStateMap.keys.removeAll { it.startsWith(prefix) }
    }

    override fun evictDecrypted() { items.clear() } // envelopes (wire) retained for re-decrypt

    override fun enqueue(mutation: Mutation) {
        queue[mutation.mutationId] = mutation
        stagedIds.remove(mutation.mutationId) // re-enqueue returns a row to the pushable state
    }
    override fun pending(): List<Mutation> = queue.values.filter { it.mutationId !in stagedIds }
    override fun dequeue(mutationId: String) { queue.remove(mutationId); stagedIds.remove(mutationId) }
    override fun dropPending(vaultId: String) {
        queue.values.filter { it.vaultId == vaultId }.map { it.mutationId }.forEach { queue.remove(it); stagedIds.remove(it) }
    }
    override fun markStagedDenied(mutationId: String) { if (mutationId in queue) stagedIds.add(mutationId) }
    override fun stagedDenied(): List<Mutation> = queue.values.filter { it.mutationId in stagedIds }
    override fun queueInOrder(): List<Pair<Mutation, Boolean>> = queue.values.map { it to (it.mutationId in stagedIds) }

    // ---- vault lifecycle (spec 03 §11) — session-scoped here (no persistence), which is
    // acceptable ONLY where this impl is used: tests, and the policy-forbids-durable-cache
    // mode where NOTHING may persist anyway (spec 02 §8). The SQLite impl is durable.
    private val held = LinkedHashMap<String, HeldVaultRecord>()
    private val consumedDeleteIds = HashSet<String>()
    private val transferSeq = HashMap<String, Long>()
    private val stagedIds = HashSet<String>()

    override fun putHeld(held: HeldVaultRecord) { this.held[held.vault.vaultId] = held }
    override fun getHeld(vaultId: String): HeldVaultRecord? = held[vaultId]
    override fun heldVaults(): List<HeldVaultRecord> = held.values.toList()
    override fun removeHeld(vaultId: String) { held.remove(vaultId) }
    override fun addConsumedDeleteId(deleteId: String) { consumedDeleteIds.add(deleteId) }
    override fun isConsumedDeleteId(deleteId: String): Boolean = deleteId in consumedDeleteIds
    override fun lastVerifiedTransferSeq(vaultId: String): Long = transferSeq[vaultId] ?: 0L
    override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long) { transferSeq[vaultId] = seq }
}
