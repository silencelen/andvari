package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.Account
import io.silencelen.andvari.core.client.ItemDocShape
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One waiting passkey as it is kept: who it is for, and the passkey sealed to that account's identity key. No plaintext,
 * and no time outside the seal: nothing ages a waiting passkey.
 */
@Serializable
data class QueuedPasskey(val v: Int = PasskeyQueue.VERSION, val origin: String, val userId: String, val sealed: String)

/**
 * What is inside the seal of a waiting passkey: its account again (an entry moved to another account's store does not
 * open as theirs), the passkey in the vault's own record form, the page it was made on when the caller named one, and
 * when it was made (unix milliseconds). [PasskeyRecord.toString] leaves the key out, so this never prints it either.
 */
@Serializable
data class WaitingPasskey(
    val magic: String = PasskeyQueue.MAGIC,
    val origin: String,
    val userId: String,
    val passkey: PasskeyRecord,
    val site: String? = null,
    val madeAtMs: Long,
)

/**
 * The passkeys the AutoFill extension made and the app has not yet added to a vault. The extension holds no vault key,
 * so a new passkey is sealed (libsodium sealed box) to the account's published identity key ([SaveKeyPublication], the
 * one the save queue is sealed to) and kept as an entry of its own kind in a store of its own: never the save queue's,
 * whose readers remove what they cannot read and whose entries age out. The site already holds the public half once
 * an entry is here, so nothing ages, replaces or supersedes one: only the app's own reading may take it, once it is in
 * a vault. Its bounds are its own: [MAX_ENTRY_BYTES] an entry and [MAX_ENTRIES] waiting for one account.
 */
object PasskeyQueue {
    /** The form of an entry's outside and of its seal: 2 is a bare `crypto_box_seal` to the published key. */
    const val VERSION = 2
    const val MAGIC = "andvari-waiting-passkey-v1"

    /** How many passkeys one account (an id at a server) may have waiting: another account's never count. */
    const val MAX_ENTRIES = 50
    const val MAX_ENTRY_BYTES = 8 * 1024

    /** How many entries the store may hold in all before a new one is refused: a listing never goes past its bound. */
    const val MAX_STORED = SaveQueue.MAX_STORED
    const val MAX_SITE_CHARS = SaveQueue.MAX_SITE_CHARS

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** A new entry id: 128 bits from the crypto provider's random source. */
    fun newId(crypto: CryptoProvider): String = "p-" + crypto.randomBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /** The outside of an entry, or null for anything that is not one of this version. */
    fun outside(bytes: ByteArray): QueuedPasskey? =
        if (bytes.size > MAX_ENTRY_BYTES) null else runCatching { json.decodeFromString(QueuedPasskey.serializer(), bytes.decodeToString()) }.getOrNull()?.takeIf { it.v == VERSION }

    /**
     * Whether [record] reads back as itself in the vault's format: its JSON has the shape a login's passkey must have
     * ([ItemDocShape.passkeyProblem]), decodes to an equal record, and its credential id, user handle and key decode
     * strictly to [credentialId], [userHandle] and [pkcs8]. The decoded copies are zeroed before this returns.
     */
    internal fun readsBack(record: PasskeyRecord, credentialId: ByteArray?, userHandle: ByteArray?, pkcs8: ByteArray?): Boolean = runCatching {
        val text = json.encodeToString(PasskeyRecord.serializer(), record)
        if (ItemDocShape.passkeyProblem(json.parseToJsonElement(text)) != null) return false
        if (json.decodeFromString(PasskeyRecord.serializer(), text) != record) return false
        val id = Bytes.fromB64Canonical(record.credentialId)
        val handle = Bytes.fromB64Canonical(record.userHandle)
        val key = Bytes.fromB64Canonical(record.privateKey)
        try {
            id != null && handle != null && key != null && id.isNotEmpty() && handle.isNotEmpty() &&
                (credentialId == null || id.contentEquals(credentialId)) &&
                (userHandle == null || handle.contentEquals(userHandle)) &&
                (pkcs8 == null || Bytes.ctEquals(key, pkcs8))
        } finally {
            key?.fill(0)
        }
    }.getOrDefault(false)

    /**
     * Seal [passkey] to the account [publication] names and add it to [store] as an entry of its own, with [site] (the
     * page's address, when the caller has one) and [nowMs] as when it was made. Null once written; else why not, with
     * nothing written: no published key, a site too long or an entry over [MAX_ENTRY_BYTES] ([SaveNotQueued.NOT_TAKEN]),
     * the account's [MAX_ENTRIES] or the store's [MAX_STORED] reached ([SaveNotQueued.QUEUE_FULL]), or a seal, an id or a
     * write that failed ([SaveNotQueued.FAULT]). The store never replaces an entry: a taken id is tried again under a new
     * one from [mintId], at most [SaveQueue.ID_ATTEMPTS] times. The sealed plaintext is zeroed before this returns.
     * Throws where the store throws.
     */
    fun enqueueOrWhy(
        store: SaveQueueStore,
        publication: ByteArray?,
        crypto: CryptoProvider,
        passkey: PasskeyRecord,
        site: String?,
        nowMs: Long,
        mintId: () -> String = { newId(crypto) },
    ): SaveNotQueued? {
        val key = SaveQueue.decodePublication(publication) ?: return SaveNotQueued.NO_PUBLISHED_KEY
        if (site != null && (site.isBlank() || site.length > MAX_SITE_CHARS)) return SaveNotQueued.NOT_TAKEN
        // Counted from the listing first, so the read of the entries below never meets a store past its bound.
        if (store.count() >= MAX_STORED) return SaveNotQueued.QUEUE_FULL
        val own = store.entries().values.count { b -> outside(b)?.let { it.userId == key.userId && it.origin == key.origin } == true }
        if (own >= MAX_ENTRIES) return SaveNotQueued.QUEUE_FULL
        var plain: ByteArray? = null
        val bytes = try {
            val inside = WaitingPasskey(origin = key.origin, userId = key.userId, passkey = passkey, site = site, madeAtMs = nowMs)
            plain = json.encodeToString(WaitingPasskey.serializer(), inside).encodeToByteArray()
            val sealed = crypto.sealTo(Bytes.fromB64(key.identityPub), plain)
            json.encodeToString(QueuedPasskey.serializer(), QueuedPasskey(origin = key.origin, userId = key.userId, sealed = Bytes.toB64(sealed))).encodeToByteArray()
        } catch (e: Exception) {
            return SaveNotQueued.FAULT
        } finally {
            plain?.fill(0)
        }
        if (bytes.size > MAX_ENTRY_BYTES) return SaveNotQueued.NOT_TAKEN
        repeat(SaveQueue.ID_ATTEMPTS) {
            val id = mintId()
            if (!SaveQueue.validId(id)) return SaveNotQueued.FAULT
            if (store.add(id, bytes)) return null
        }
        return SaveNotQueued.FAULT
    }

    /**
     * Open one entry for the account [userId] at [origin] with [opener] (the account's identity key's sealed-box open);
     * null for anything that is not a passkey sealed to this account here: an oversized or malformed entry, another
     * account's, a seal that does not open, an inside of another kind or that names another account than its outside, or
     * a passkey that does not read back in the vault's format. No age is judged. The opened plaintext is zeroed.
     */
    fun open(origin: String, userId: String, bytes: ByteArray, opener: (ByteArray) -> ByteArray): WaitingPasskey? = runCatching {
        val entry = outside(bytes) ?: return null
        val here = OriginCanon.canonicalOrigin(origin)
        if (entry.userId != userId || entry.origin != here) return null
        val plain = opener(Bytes.fromB64(entry.sealed))
        try {
            inside(plain, here, userId)
        } finally {
            plain.fill(0)
        }
    }.getOrNull()

    /**
     * What an opened entry holds, read as the account [userId] at [here] (a canonical origin): null for anything that is
     * not a waiting passkey of that account there, or a passkey that does not read back in the vault's format. The
     * caller zeroes [plain].
     */
    internal fun inside(plain: ByteArray, here: String, userId: String): WaitingPasskey? = runCatching {
        json.decodeFromString(WaitingPasskey.serializer(), plain.decodeToString())
            .takeIf { it.magic == MAGIC && it.userId == userId && it.origin == here && readsBack(it.passkey, null, null, null) }
    }.getOrNull()

    /** [open] as [account], whose identity key opens the entry ([Account.openQueuedSave]). */
    fun open(account: Account, origin: String, bytes: ByteArray): WaitingPasskey? = open(origin, account.userId, bytes) { account.openQueuedSave(it) }
}
