package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * One entry of the extensions' save queue as the content reads it: the outside of [io.silencelen.andvari.core.app.QueuedSave]
 * (who it is for, and the login sealed to that account's key), plus [carriedFrom] on an entry a followed move carried.
 *
 * An extension seals a capture at the origin the app published, and the inside names that origin too. After a followed
 * move (design §4.4) the content reads the queue at the new origin, so [QueueEntries.carry] re-files each entry of the
 * account under the new [origin] with its seal untouched (no key is needed) and records in [carriedFrom] the origin its
 * inside names: the address the namespace moved from, as the move's own records give it to the carry. A second move
 * keeps the first [carriedFrom], since the inside never changes.
 */
@Serializable
internal class QueueEntry(
    val v: Int = SaveQueue.VERSION,
    val origin: String,
    val userId: String,
    val sealed: String,
    val carriedFrom: String? = null,
    /** When it was caught, outside the seal ([io.silencelen.andvari.core.app.QueuedSave.caughtAtMs]); null on an entry written before entries carried one. */
    val caughtAtMs: Long? = null,
)

internal object QueueEntries {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private const val CAUGHT_AT = "caughtAtMs"

    /**
     * The entry in [bytes], or null for anything that is not one (oversized, malformed, another version, no account
     * named). A time outside that is no whole number is read as no time: the entry is still its account's.
     */
    fun decode(bytes: ByteArray): QueueEntry? {
        if (bytes.size > SaveQueue.MAX_ENTRY_BYTES) return null
        return runCatching {
            val obj = json.parseToJsonElement(bytes.decodeToString()).jsonObject
            val t = obj[CAUGHT_AT]
            val number = t == null || t is JsonNull || (t is JsonPrimitive && !t.isString && t.longOrNull != null)
            json.decodeFromJsonElement(QueueEntry.serializer(), if (number) obj else JsonObject(obj - CAUGHT_AT))
        }.getOrNull()?.takeIf { it.v == SaveQueue.VERSION }
    }

    /**
     * True when [bytes] is an object whose `v` is a whole number other than [SaveQueue.VERSION]: an entry of another
     * form (an older writer's, or a newer andvari's). A reader neither opens nor removes it; it waits, sealed, for an
     * andvari that reads its form.
     */
    fun otherForm(bytes: ByteArray): Boolean {
        if (bytes.size > SaveQueue.MAX_ENTRY_BYTES) return false
        val v = runCatching {
            (json.parseToJsonElement(bytes.decodeToString()).jsonObject["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        }.getOrNull() ?: return false
        return v != SaveQueue.VERSION.toLong()
    }

    fun encode(entry: QueueEntry): ByteArray = json.encodeToString(QueueEntry.serializer(), entry).encodeToByteArray()

    /** How the queue's entries went across a move. */
    enum class Carried {
        /** Every entry of the account at the old origin is now filed at the new one (or there were none). */
        DONE,

        /** The queue could not be read, or an entry could not be written again: what was not carried stays where it was. */
        NOT_ALL,
    }

    /**
     * A followed move from [from] to [to]: each entry [userId] has at [from] is written again as a new entry at [to]
     * (a new id: an entry is never replaced), and the old one is removed only once its copy is written. A queue that
     * cannot be read stops the carry with every entry kept. An entry that is not a save, or another account's or
     * another origin's, is left as it is; the next read judges it.
     */
    fun carry(queue: SaveQueueStore, crypto: CryptoProvider, from: String, to: String, userId: String): Carried {
        val old = OriginCanon.canonicalOrigin(from)
        val new = OriginCanon.canonicalOrigin(to)
        if (old == new) return Carried.DONE
        val entries = try {
            queue.entriesStrict()
        } catch (e: Exception) {
            return Carried.NOT_ALL
        }
        var all = true
        for ((id, bytes) in entries) {
            val e = decode(bytes) ?: continue
            if (e.userId != userId || e.origin != old) continue
            val copy = encode(QueueEntry(origin = new, userId = userId, sealed = e.sealed, carriedFrom = e.carriedFrom ?: old, caughtAtMs = e.caughtAtMs))
            if (copy.size > SaveQueue.MAX_ENTRY_BYTES || !addNew(queue, crypto, copy)) {
                all = false
                continue
            }
            runCatching { queue.remove(id) }
        }
        return if (all) Carried.DONE else Carried.NOT_ALL
    }

    /** [bytes] added as a new entry under a new id, at most [SaveQueue.ID_ATTEMPTS] tries; true once written. */
    fun addNew(queue: SaveQueueStore, crypto: CryptoProvider, bytes: ByteArray): Boolean {
        repeat(SaveQueue.ID_ATTEMPTS) {
            if (runCatching { queue.add(SaveQueue.newId(crypto), bytes) }.getOrDefault(false)) return true
        }
        return false
    }
}
