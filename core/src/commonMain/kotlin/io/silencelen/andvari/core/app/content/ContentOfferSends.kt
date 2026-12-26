package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.client.items.FirstSendWatch
import io.silencelen.andvari.core.model.wire.ItemUpload
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * One first send of the put of the login [itemId] that the weak-password offer's save makes
 * ([io.silencelen.andvari.core.app.LoginInput.sendsFirst]), from the moment its record is written: the account
 * ([origin], [userId]), the vault, the put's change id [changeId] and the revision [baseRev] it goes from. It is the
 * [FirstSendWatch] of that one send ([ContentSource.saveSentFirst]).
 */
internal class OfferSend(
    private val sends: ContentOfferSends,
    val origin: String,
    val userId: String,
    val itemId: String,
    val vaultId: String,
    val changeId: String,
    val baseRev: Long,
) : FirstSendWatch {
    /** True once the record holds the put as it went: from then on the end is the server's answer. */
    var sent = false
        private set

    /** True once the push got no answer and no request of it left this device. */
    var stayedHere = false
        private set

    override fun sending(put: ItemUpload?, deviceId: String?): Boolean = sends.sent(this, put, deviceId).also { if (it) sent = true }

    override fun stayedHere() {
        stayedHere = true
    }
}

/**
 * The kept record of an [OfferSend]: ids, the base revision, the state (`NOT_SENT` or `SENT`) and, once sent, the put
 * as it went (format version, file ids and envelope, which is ciphertext) and the id of the device that sent it. It
 * holds no plaintext, no name and no hash of the content.
 */
@Serializable
internal class OfferSendRecord(
    val origin: String,
    val userId: String,
    val itemId: String,
    val vaultId: String,
    val changeId: String,
    val baseRev: Long,
    val state: String,
    val formatVersion: Int? = null,
    val attachmentIds: List<String>? = null,
    val blob: String? = null,
    val deviceId: String? = null,
)

/**
 * The records of one account's offer sends, by change id, in [store]: a record of the host's storage where the copy may
 * be kept on this device, sealed through [records] for [LocalRecords.OFFER_SENDS]; the account's memory held by
 * [ContentStores] otherwise, which outlives a lock and never touches the disk. With no [records] (a host with no
 * storage) they are kept unsealed in this instance's memory only.
 *
 * A record is written before the put goes ([open], then [sent] as it goes), and removed at an end known at the call
 * ([ended]). One sent whose answer was lost stays until the settle ends it ([records], then [settled]). A record that
 * cannot be read or written is never replaced: the send it was for stops before the put goes.
 */
internal class ContentOfferSends(
    private val store: FillSnapshotStore = InMemoryFillSnapshots(),
    private val records: LocalRecords? = null,
) {
    private val lock = SynchronizedObject()

    /** The record of [s] before anything of it is sent; false where it could not be written. */
    fun open(s: OfferSend): Boolean = change { it[s.changeId] = record(s, NOT_SENT, null, null) }

    /** [s]'s put [put] goes now from [deviceId]: its record holds it; false where it could not be written. */
    fun sent(s: OfferSend, put: ItemUpload?, deviceId: String?): Boolean = change { it[s.changeId] = record(s, SENT, put, deviceId) }

    /**
     * [s] ended at its call: its record goes. False where the record could not be written: the account is locked (its
     * keys wiped, the seal answers null and the sealed record does not open), or the store failed. The record then stays
     * as it was, and the caller marks the end ([OfferEndMarks.mark]).
     */
    fun ended(s: OfferSend): Boolean = change { it.remove(s.changeId) }

    /** The change ids held now; empty where the record cannot be read. */
    fun held(): Set<String> = synchronized(lock) { read()?.keys.orEmpty() }

    /** Every record held now, for the settle; null where the record cannot be read. */
    fun records(): List<OfferSendRecord>? = synchronized(lock) { read()?.values?.toList() }

    /**
     * The settle ended the record of [changeId]: it goes. True only where this call removed it; false where it was not
     * held (something else ended it), or could not be read or removed. Only a true tells the end, so none is told twice.
     */
    fun settled(changeId: String): Boolean = synchronized(lock) {
        val all = read()?.toMutableMap() ?: return@synchronized false
        if (all.remove(changeId) == null) return@synchronized false
        write(all)
    }

    /** The change id of the put kept as it went, of a sent record of the login [itemId]; null where none is held. */
    fun keptChangeId(itemId: String): String? = synchronized(lock) {
        read()?.values?.firstOrNull { it.itemId == itemId && it.state == SENT && it.blob != null }?.changeId
    }

    /**
     * The next opening's removal, with the keys back, of the records of [changeIds], whose ends were marked at their call
     * ([OfferEndMarks]): the records go before their marks do, so a record is never left unmarked. True where none of
     * them is held any more: removed now, or not held at all. Bytes that do not open for this account
     * ([Unsealed.NotOurs]: damaged, or not this account's) can never be read, so nothing in them is ever sent: they go
     * whole. False where the records cannot be told about now (the account locked again, a store that fails, a record
     * that opens and does not read): they stay unsent, with their marks, for the next opening.
     */
    fun dropMarked(changeIds: Set<String>): Boolean = synchronized(lock) {
        val bytes = runCatching { store.read() }.getOrElse { return@synchronized false } ?: return@synchronized true
        if (records != null && records.open(LocalRecords.OFFER_SENDS, bytes) is Unsealed.NotOurs) {
            return@synchronized runCatching { store.delete() }.isSuccess
        }
        val all = read()?.toMutableMap() ?: return@synchronized false
        if (!all.keys.removeAll(changeIds)) return@synchronized true
        write(all)
    }

    private fun record(s: OfferSend, state: String, put: ItemUpload?, deviceId: String?) = OfferSendRecord(
        s.origin, s.userId, s.itemId, s.vaultId, s.changeId, s.baseRev, state,
        put?.formatVersion, put?.attachmentIds, put?.blob, deviceId,
    )

    private fun change(edit: (MutableMap<String, OfferSendRecord>) -> Unit): Boolean = synchronized(lock) {
        val all = read()?.toMutableMap() ?: return@synchronized false
        edit(all)
        write(all)
    }

    /** Every record by change id; null where the record is there and cannot be read or opened. */
    private fun read(): Map<String, OfferSendRecord>? {
        val bytes = runCatching { store.read() }.getOrElse { return null } ?: return emptyMap()
        val text = if (records == null) bytes.decodeToString() else records.opened(LocalRecords.OFFER_SENDS, bytes) { it } ?: return null
        return runCatching { JSON.decodeFromString(SERIALIZER, text) }.getOrNull()
    }

    private fun write(all: Map<String, OfferSendRecord>): Boolean {
        if (all.isEmpty()) return runCatching { store.delete() }.isSuccess
        val text = JSON.encodeToString(SERIALIZER, all)
        val bytes = if (records == null) text.encodeToByteArray() else records.sealed(LocalRecords.OFFER_SENDS, text) ?: return false
        return runCatching { store.write(bytes) }.getOrDefault(false)
    }

    companion object {
        /** [OfferSendRecord.state] before the put went. */
        const val NOT_SENT = "NOT_SENT"

        /** [OfferSendRecord.state] once the put went: the record holds it as it went. */
        const val SENT = "SENT"
        private val JSON = Json { ignoreUnknownKeys = false }
        private val SERIALIZER = MapSerializer(String.serializer(), OfferSendRecord.serializer())
    }
}

/**
 * The marks of the weak-password offer's ends known at the call after a lock, for one account: each a change id with its
 * end's kind ([LockCutKind.OFFER_SAVED], [LockCutKind.OFFER_NOT_SAVED], [LockCutKind.OFFER_UNKNOWN]).
 *
 * Why: such an end (the put never left, a refusal, a lock before the send, the server's answer after the lock) is known
 * when the account's keys are already wiped, so the sealed record of its send ([ContentOfferSends]) can be neither
 * removed nor marked told. Left so, the settle would send its put again, or tell its end a second time. The mark says,
 * with no key, that this change id has ended.
 *
 * What a mark never holds: no login name, no item id, no vault id, no put, no ciphertext, nothing of the item; only a
 * change id (a random id, made for the one send) and a kind. So it is kept unsealed, and is written with no key, while
 * locked. It lies with the account's records ([ContentKeeping.offerMarks]): a file of the host's storage where the copy
 * may be kept on this device, the account's memory held by [ContentStores] otherwise.
 * - Written at the call, before the end is returned, where the record could not be written ([mark]).
 * - Read first by the settle: a marked change id is never sent again and never told again, whatever its record holds
 *   (SENT or NOT_SENT).
 * - The next opening removes each mark with its record once the keys are back ([ContentOfferSends.dropMarked], then
 *   [unmark]).
 * - Sign-out and the policy wipe remove the marks with the records ([ContentStores.drop], [ContentKeeping.dropAll]).
 */
internal class OfferEndMarks(private val store: FillSnapshotStore = InMemoryFillSnapshots()) {
    private val lock = SynchronizedObject()

    /** The end of [changeId] is [kind], one of the offer's ends: marked. False where the marks could not be read or written. */
    fun mark(changeId: String, kind: LockCutKind): Boolean = synchronized(lock) {
        if (kind.name !in KINDS) return@synchronized false
        val all = read()?.toMutableMap() ?: return@synchronized false
        all[changeId] = kind.name
        write(all)
    }

    /** The marked change ids, each with its end's kind; null where marks are there and cannot be read. */
    fun marked(): Map<String, LockCutKind>? = synchronized(lock) {
        read()?.mapValues { (_, kind) -> LockCutKind.valueOf(kind) }
    }

    /** The marks of [changeIds] go. True where none of them is held any more; false where the marks could not be written. */
    fun unmark(changeIds: Set<String>): Boolean = synchronized(lock) {
        val all = read()?.toMutableMap() ?: return@synchronized false
        if (!all.keys.removeAll(changeIds)) return@synchronized true
        write(all)
    }

    /** Every mark, change id to kind; null where the store holds bytes that are not marks. */
    private fun read(): Map<String, String>? {
        val bytes = runCatching { store.read() }.getOrElse { return null } ?: return emptyMap()
        return runCatching { JSON.decodeFromString(SERIALIZER, bytes.decodeToString()) }.getOrNull()
            ?.takeIf { all -> all.values.all { it in KINDS } }
    }

    private fun write(all: Map<String, String>): Boolean {
        if (all.isEmpty()) return runCatching { store.delete() }.isSuccess
        return runCatching { store.write(JSON.encodeToString(SERIALIZER, all).encodeToByteArray()) }.getOrDefault(false)
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = false }
        val SERIALIZER = MapSerializer(String.serializer(), String.serializer())

        /** The kinds a mark may hold, by name: the offer's ends. */
        val KINDS = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN).map { it.name }.toSet()
    }
}
