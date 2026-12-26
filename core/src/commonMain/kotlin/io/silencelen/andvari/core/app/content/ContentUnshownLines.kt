package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The account's record of what the content said and the person has not yet seen, at one server
 * ([ContentStores.UNSHOWN_LINES] after the account's kept prefix), sealed to the account for its own purpose
 * ([LocalRecords.UNSHOWN_LINES]), so only this account opens or writes it. It holds:
 *  - the lines of loss said and not yet covered by a report or a dismiss of the notice that said them, as said, in the
 *    order said, with the kind of the last saying that added one;
 *  - the conflict copies' notices said once and not put away that the lock's road carried ([ItemNotice], field by field).
 *
 * It is there so that the next opening of the account says them once, in this process or after the app's process
 * ended, whether that end came after a lock or with the vault open. The open content writes it at each change of its
 * carried lines, and with the notices on the lock's road while the account's keys are still there; nothing is written
 * while the account is locked. It goes when nothing is left in it (a report or a dismiss, and the notices handed back to
 * the engine by the next opening), and with the account's other kept records at a sign-out, a policy's removal, a
 * forgotten server and a deleted account ([ContentStores.drop], [ContentKeeping.dropAll]). It moves with them at a
 * change of the server's address. Nothing of it is written anywhere else, unsealed.
 */
internal class ContentUnshownLines(private val store: FillSnapshotStore, private val records: LocalRecords) {
    /** What reading the record came to. */
    sealed interface Read {
        /** This account's record: its [lines] in the order said, under [kind] (null when it holds no line), and its [notices]. */
        class Lines(val lines: List<String>, val kind: ContentNoticeKind?, val notices: List<ItemNotice>) : Read

        /**
         * A record that is not this account's for this purpose (another account's, another purpose's, a forgery, damaged
         * bytes, or one that does not decode strictly): never read as lines.
         */
        object NotOurs : Read

        /**
         * The account is locked, or the record could not be read for a reason that says nothing about it (the host's
         * storage failed): nothing can be told about it now, and it stays as it is.
         */
        object Locked : Read

        /** No record. */
        object None : Read
    }

    /** The record, opened and decoded strictly. Nothing throws. */
    fun read(): Read {
        val sealed = when (val r = store.readKept()) {
            is KeptRead.Read -> r.value ?: return Read.None
            KeptRead.Locked, KeptRead.Unreadable -> return Read.Locked
        }
        return when (val o = records.open(LocalRecords.UNSHOWN_LINES, sealed)) {
            is Unsealed.Plain -> try {
                decode(o.bytes.decodeToString()) ?: Read.NotOurs
            } finally {
                o.bytes.fill(0)
            }
            Unsealed.NotOurs -> Read.NotOurs
            Unsealed.Locked, Unsealed.Failed -> Read.Locked
        }
    }

    /**
     * The record rewritten to hold [lines] under [kind] and [notices], sealed first; when neither holds anything, the
     * record is removed. False when nothing could be written: the account is locked (nothing is sealed then) or the
     * host's storage refused, and the record stays as it was.
     */
    fun write(lines: List<String>, kind: ContentNoticeKind?, notices: List<ItemNotice>): Boolean {
        if (lines.isEmpty() && notices.isEmpty()) return remove()
        val sealed = records.sealed(LocalRecords.UNSHOWN_LINES, encode(lines, kind, notices)) ?: return false
        return runCatching { store.write(sealed) }.getOrDefault(false)
    }

    /**
     * The record removed; needs no key. True only when it is gone after the removal: the host's storage never throws, so
     * a removal it refused is told by the record still being there. The bytes read back are sealed, and may be the
     * store's own, so they are left as they are.
     */
    fun remove(): Boolean = runCatching {
        store.delete()
        store.read() == null
    }.getOrDefault(false)

    /** The record's plain form, before it is sealed: its lines, the kind they are told under, and each notice's own fields. */
    @Serializable
    private class Rest(val lines: List<String>, val kind: String?, val notices: List<Notice>)

    /** One [ItemNotice] in the record, every field of it, each one required. */
    @Serializable
    private class Notice(
        val id: String,
        val vaultId: String,
        val vaultName: String,
        val kind: String,
        val count: Int?,
        val reason: String?,
        val itemName: String?,
        val fileNames: List<String>?,
        val unopenableNames: List<String>?,
        val road: String?,
        val copyId: String?,
        val memoryOnly: Boolean,
        val sourceName: String?,
        val spaceYours: Boolean,
        val setAside: Boolean,
    )

    companion object {
        /** Strict: every field present, no field it does not know, no lenient form. */
        private val json = Json { encodeDefaults = true }

        internal fun encode(lines: List<String>, kind: ContentNoticeKind?, notices: List<ItemNotice>): String =
            json.encodeToString(
                Rest.serializer(),
                Rest(
                    lines,
                    kind?.takeIf { lines.isNotEmpty() }?.name,
                    notices.map {
                        Notice(
                            it.id, it.vaultId, it.vaultName, it.kind, it.count, it.reason, it.itemName, it.fileNames,
                            it.unopenableNames, it.road, it.copyId, it.memoryOnly, it.sourceName, it.spaceYours, it.setAside,
                        )
                    },
                ),
            )

        /**
         * [text] read strictly: null for anything else. Lines need a kind the content carries (never the lock's), and no
         * kind stands without a line; no line and no notice id is blank, and the record holds something.
         */
        internal fun decode(text: String): Read.Lines? {
            val rest = runCatching { json.decodeFromString(Rest.serializer(), text) }.getOrNull() ?: return null
            if (rest.lines.isEmpty() && rest.notices.isEmpty()) return null
            if (rest.lines.any { it.isBlank() } || rest.notices.any { it.id.isBlank() || it.kind.isBlank() }) return null
            val kind = when (val k = rest.kind) {
                null -> if (rest.lines.isEmpty()) null else return null
                else -> enumValues<ContentNoticeKind>().firstOrNull { it.name == k && it != ContentNoticeKind.LOCK } ?: return null
            }
            if (kind != null && rest.lines.isEmpty()) return null
            val notices = rest.notices.map {
                ItemNotice(
                    it.id, it.vaultId, it.vaultName, it.kind, it.count, it.reason, it.itemName, it.fileNames,
                    it.unopenableNames, it.road, it.copyId, it.memoryOnly, it.sourceName, it.spaceYours, it.setAside,
                )
            }
            return Read.Lines(rest.lines, kind, notices)
        }
    }
}
