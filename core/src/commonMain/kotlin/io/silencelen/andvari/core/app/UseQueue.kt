package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What is inside the seal of a queued use: the item filled and when, and the account again, so an entry moved to another
 * account's queue does not open as theirs.
 */
@Serializable
data class QueuedUse(
    val magic: String = UseQueue.MAGIC,
    val origin: String,
    val userId: String,
    val itemId: String,
    /** When the item was filled (unix milliseconds), on the filling process's clock. */
    val usedAtMs: Long,
)

/**
 * The uses the AutoFill extension made of the items it filled, for the app to record ([QueuedUse]). The extension holds
 * no key that reaches the server, so each use is sealed to the account's published key ([SaveQueue.publication]) and
 * written as an entry of its own, in the same outside form as a queued save ([QueuedSave]: the account named, the seal,
 * and the time outside it, which ages only another account's entries). Anything that can write to the App Group can
 * queue an entry, so an entry is a claim the app checks: it records only an item of its working set, never later than
 * now, on the same road as a fill picked on the device.
 */
object UseQueue {
    const val MAGIC = "andvari-queued-use-v1"

    /** How many entries the queue may hold when a use is added: a full queue drops the new use. */
    const val MAX_ENTRIES = 200

    /** The largest entry written or opened. */
    const val MAX_ENTRY_BYTES = 1024

    /** The longest item id a use may name. */
    const val MAX_ID_CHARS = 128

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** A new entry id: 128 bits from the crypto provider's random source. */
    fun newId(crypto: CryptoProvider): String = "u-" + crypto.randomBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /**
     * Seal a use of [itemId] at [nowMs] to the account [published] names ([SaveQueue.decodePublication]) and add it to
     * [store] as an entry of its own, never over another. False, and nothing written, with no account published, an id
     * that is empty or too long, a queue that holds [MAX_ENTRIES] already, an entry that would be larger than
     * [MAX_ENTRY_BYTES], or a store that refuses or fails. Reads no entry and removes none. Never throws.
     */
    fun enqueue(store: SaveQueueStore, published: ByteArray?, crypto: CryptoProvider, itemId: String, nowMs: Long, mintId: () -> String = { newId(crypto) }): Boolean = runCatching {
        val key = SaveQueue.decodePublication(published) ?: return false
        if (itemId.isBlank() || itemId.length > MAX_ID_CHARS) return false
        if (store.count() >= MAX_ENTRIES) return false
        val plain = json.encodeToString(QueuedUse.serializer(), QueuedUse(origin = key.origin, userId = key.userId, itemId = itemId, usedAtMs = nowMs)).encodeToByteArray()
        val sealed = try {
            crypto.sealTo(Bytes.fromB64(key.identityPub), plain)
        } finally {
            plain.fill(0)
        }
        val bytes = json.encodeToString(QueuedSave.serializer(), QueuedSave(origin = key.origin, userId = key.userId, sealed = Bytes.toB64(sealed), caughtAtMs = nowMs)).encodeToByteArray()
        if (bytes.size > MAX_ENTRY_BYTES) return false
        repeat(SaveQueue.ID_ATTEMPTS) {
            val id = mintId()
            if (!SaveQueue.validId(id)) return false
            if (store.add(id, bytes)) return true
        }
        false
    }.getOrDefault(false)

    /**
     * The use in [plain] (an opened seal) as the account [userId] at the canonical origin [here] reads it at [nowMs];
     * null for anything else: not a use, another account's inside, an id that is empty or too long, a time before 1970,
     * or a use older than [SaveQueue.MAX_AGE_MS].
     */
    fun decode(plain: ByteArray, userId: String, here: String, nowMs: Long): QueuedUse? = runCatching {
        json.decodeFromString(QueuedUse.serializer(), plain.decodeToString())
    }.getOrNull()?.takeIf {
        it.magic == MAGIC && it.userId == userId && it.origin == here && it.itemId.isNotBlank() && it.itemId.length <= MAX_ID_CHARS &&
            it.usedAtMs >= 0 && (nowMs <= it.usedAtMs || nowMs - it.usedAtMs < SaveQueue.MAX_AGE_MS)
    }

    /** [origin] in canonical form, or null when it is none. */
    internal fun canonical(origin: String): String? = runCatching { OriginCanon.canonicalOrigin(origin) }.getOrNull()
}
