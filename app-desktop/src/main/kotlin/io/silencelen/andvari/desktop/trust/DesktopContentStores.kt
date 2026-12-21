package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.KeptStorageChecks
import io.silencelen.andvari.core.app.content.StrictBlobStore
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File

/**
 * Where the vault's content keeps what a lock cuts short (an unfinished move or copy, a save with new files, the saves
 * applied from the queue): [AppEngine.contentStores][io.silencelen.andvari.core.app.engine.AppEngine.contentStores],
 * which the app interface asks every platform to pass: the content's own [ContentStores], made once for the
 * process over [storage]. Every record is sealed to its account by core, under its account's own names; core uses the
 * files only while the server's policy allows data at rest, and deletes them only by the person's own act (sign-out,
 * a forgotten server, account deletion, a policy that forbids an offline copy, a yes at the switch-off that names them),
 * never because the server ended a
 * session.
 *
 * The desktop's own rule sits on top (as for the sign-in and the vault cache): records are written as files in [dir]
 * only while the person keeps the sign-in on this computer, and in memory for the run otherwise. Turning the opt-in on
 * moves what memory holds to disk. Turning it off deletes only what the one may-delete set names
 * ([io.silencelen.andvari.core.app.content.KeptSwitch.mayDelete]): what the open vault's account carried into memory, and
 * what a yes asked for; every other record of unsent work stays on disk until its account's next opening reads it, and
 * so do the loss lines. A start with the switch off deletes by the same set. No extension saves on desktop, so there is
 * no save queue.
 */
class DesktopContentStores(
    private val dir: File,
    crypto: CryptoProvider = createCryptoProvider(),
    /**
     * Whether the files found now are deleted unread: by default when [keepOnDisk] is off. [DesktopHome] passes it
     * from the switch's three states, so a switch that could not be read deletes nothing.
     */
    wipeAtStart: Boolean? = null,
    /** The app's own directory: no delete here reaches outside it or follows a link ([SafeDelete], note N1). */
    private val within: File = dir.absoluteFile.parentFile,
    /** The copies at rest that stay at that start ([OptInCacheFiles.spared]): their records stay with them. */
    spareAtStart: () -> Set<String> = { emptySet() },
    /**
     * Whether an opening may carry records at rest into memory ([KeptStorage.carryIntoRun]): the switch reads as off.
     * [DesktopHome] passes it from the switch's three states, so settings that cannot be read carry nothing.
     */
    private val carryAllowed: (() -> Boolean)? = null,
    /** At a start with the switch off, the exact names that may go; null: as [spareAtStart] says. */
    deletesAtStart: (() -> Set<String>)? = null,
    private val keepOnDisk: () -> Boolean,
) {
    private val records = HashMap<String, OptInRecord>()
    private val blobSets = HashMap<String, OptInBlobs>()

    init {
        if (wipeAtStart ?: !keepOnDisk()) deletesAtStart?.let { wipeExactly(it()) } ?: wipe(spareAtStart())
    }

    /**
     * Whether the record or file set [name] stays with a copy that stays ([spared], the copies' file names): core names
     * them `kept-<the copy's key>…` beside the copy's `vault-<key>.db`. A name of another form is none of core's and
     * goes, as before.
     */
    private fun stays(name: String, spared: Set<String>): Boolean {
        if (!name.startsWith(KEPT_PREFIX) || name.length < KEPT_PREFIX.length + KEY_LENGTH) return false
        return COPY_PREFIX + name.substring(KEPT_PREFIX.length, KEPT_PREFIX.length + KEY_LENGTH) + COPY_SUFFIX in spared
    }

    /**
     * Every record and file set on disk goes but those that stay with a copy that stays, and the records of what a lock cut
     * short ([unsavedKept]).
     */
    private fun wipe(spared: Set<String>) {
        val unsaved = SafeDelete.entries(dir).filter { unsavedKept(it) }
        if (spared.isEmpty() && unsaved.isEmpty()) {
            SafeDelete.tree(dir, within)
            return
        }
        SafeDelete.entries(dir).forEach { f -> if (!stays(f.name, spared) && f !in unsaved) SafeDelete.tree(f, within) }
    }

    /**
     * A record of what a lock cut short ([ContentStores.UNSAVED]: kinds and numbers, no copy of anything in the vault), a
     * plain file: written to and read from disk whatever the switch says (an owner-only file, as every record), never
     * carried into memory, and kept through the switch-off, as a sign-out keeps it, so that the next opening still tells
     * the cut, after a quit, a crash or a kill alike.
     */
    private fun unsavedKept(f: File): Boolean =
        f.name.startsWith(KEPT_PREFIX) && f.name.endsWith(ContentStores.UNSAVED) && SafeDelete.isRealFile(f)

    /** What waits for the records of a prefix that stay on disk until done to be done ([KeptStorage.whenNoneHeld]). */
    private val whenDone = HashMap<String, MutableList<() -> Unit>>()

    /** A record kept on disk until done was done: what waited for the last of its prefix runs now, outside every lock. */
    private fun settled() {
        val due = synchronized(records) {
            val gone = whenDone.keys.filter { !keptRecordsHold(dir, it) }
            gone.flatMap { whenDone.remove(it).orEmpty() }
        }
        due.forEach { runCatching(it) }
    }

    /** A record [name] as this run makes it, held or not: the caller decides whether it enters [records]. */
    private fun recordOf(name: String): OptInRecord {
        val restores = name.endsWith(ContentStores.RESTORES)
        // What a lock cut short ([unsavedKept]) is a file whatever the switch says: an end of the app without a quit
        // still lets the next opening tell it.
        val onDisk: () -> Boolean = if (name.endsWith(ContentStores.UNSAVED)) ({ true }) else keepOnDisk
        return OptInRecord(File(dir, safe(name)), untilDone(name), { b -> restores && noRestoreLeft(b) }, { settled() }, onDisk)
    }

    /** A file set [name] as this run makes it, held or not: the caller decides whether it enters [blobSets]. */
    private fun blobsOf(name: String): OptInBlobs = OptInBlobs(File(dir, safe(name)), within, { settled() }, keepOnDisk)

    /** Whether this run took the record or file set [name] into memory ([OptInRecord.carryOnce]). */
    private fun taken(name: String): Boolean = records[name]?.carried == true || blobSets[name]?.carried == true

    /** The kept records by the names core gives ([io.silencelen.andvari.core.client.items.ItemCacheNames.keptPrefix] and a suffix). */
    val storage: KeptStorage = object : KeptStorage, KeptStorageChecks {
        override fun record(name: String): FillSnapshotStore = synchronized(records) {
            records.getOrPut(name) { recordOf(name) }
        }

        override fun blobs(name: String): BlobStore = synchronized(records) {
            blobSets.getOrPut(name) { blobsOf(name) }
        }

        /**
         * The record this run holds for [name], so that what its memory holds is seen while the switch is off; else one
         * made as [record] makes it that never enters this run's holders, so the switch-off never carries it into memory:
         * with the switch on it reads the file, with it off its memory, which is empty, as a record first made then.
         */
        override fun recordToCheck(name: String): FillSnapshotStore = synchronized(records) { records[name] ?: recordOf(name) }

        /** As [recordToCheck], for the set-aside files of [name]. */
        override fun blobsToCheck(name: String): BlobStore = synchronized(records) { blobSets[name] ?: blobsOf(name) }

        /**
         * The records and files of [prefix] that stayed on disk with their copy while the switch is off: each is copied
         * into this run's memory, as the switch-off copies them. A kept save, its files, a move or a restore record keeps
         * its file until it is done ([OptInRecord.carryOnce]): what this run adds is in memory only, the file shrinks as
         * core finishes what was taken ([heldFile]) and leaves the disk with the last, so an end of the app before then
         * loses nothing of what was taken. Any
         * other record's file is deleted at once. Each is taken once in a run, so one whose file is there again after it
         * was done is never brought back over what this run did with it. With the switch on they are read where they lie;
         * with settings that cannot be read nothing is carried and what lies there stays.
         */
        override fun carryIntoRun(prefix: String): Boolean = synchronized(records) {
            if (keepOnDisk()) return@synchronized true
            // What a lock cut short is read where it lies ([unsavedKept]): nothing of it is carried.
            val there = keptEntries(dir, prefix).filterNot { unsavedKept(it) }
            if (there.isEmpty()) return@synchronized true
            if (carryAllowed?.invoke() == false) return@synchronized false
            there.map { f ->
                when {
                    SafeDelete.isRealFile(f) -> (record(f.name) as OptInRecord).carryOnce()
                    SafeDelete.isRealDir(f) -> (blobs(f.name) as OptInBlobs).carryOnce()
                    else -> false
                }
            }.all { it }
        }

        /** The file of a record this run took and holds on disk until done ([OptInRecord.restFile]); null otherwise. */
        override fun heldFile(name: String): FillSnapshotStore? = synchronized(records) { records[name] }?.restFile()

        /** While the switch is off, whether [prefix]'s records on disk that this run did not take hold something to finish ([keptRecordsHold]). */
        override fun unreadAtRest(prefix: String): Boolean = !keepOnDisk() && synchronized(records) { keptRecordsHold(dir, prefix) { taken(it) } }

        /** While the switch is off, whether [prefix]'s records on disk hold something to finish, taken by this run or not. */
        override fun heldAtRest(prefix: String): Boolean = !keepOnDisk() && keptRecordsHold(dir, prefix)

        override fun whenNoneHeld(prefix: String, then: () -> Unit) {
            val now = synchronized(records) {
                if (heldAtRest(prefix)) whenDone.getOrPut(prefix) { ArrayList() } += then
                !heldAtRest(prefix)
            }
            if (now) {
                synchronized(records) { whenDone[prefix]?.remove(then) }
                runCatching(then)
            }
        }
    }

    val stores: ContentStores = ContentStores(crypto, storage)

    /** The names of the records and file sets at rest here. */
    fun namesAtRest(): Set<String> = SafeDelete.entries(dir).map { it.name }.toSet()

    /**
     * Before the switch goes off: the records and file sets this run holds of the account [key] names (the account whose
     * copy the open vault carries) and those of another form than core's (they go at the switch-off) are copied to memory,
     * as [carryToMemory] copies them all; no other is. Returns their names: what the switch-off READ. Null [key]: only
     * those of another form.
     */
    fun carryToMemory(key: String?): Set<String> {
        val prefix = key?.let { KEPT_PREFIX + it }
        fun carried(name: String) = (prefix != null && name.startsWith(prefix)) || io.silencelen.andvari.core.app.content.KeptSwitch.keyOf(name) == null
        // Only what was copied whole is READ: a record or file set whose file could not be read stays at rest, unread.
        return synchronized(records) {
            val mine = records.filterKeys { carried(it) && !it.endsWith(ContentStores.UNSAVED) }.filter { it.value.copyToMemory() }
            val sets = blobSets.filterKeys { carried(it) }.filter { it.value.copyToMemory() }
            mine.keys + sets.keys
        }
    }

    /**
     * The switch went off: the records [read] names follow it into memory, and exactly the names of [deletes] go from disk
     * ([io.silencelen.andvari.core.app.content.KeptSwitch.mayDelete]). Every other record stays where it lies, for its
     * account's next opening to read ([KeptStorage.carryIntoRun]). The lock note always stays.
     */
    fun keepOff(deletes: Set<String>, read: Set<String>) {
        // A file that could not be read at the switch is not carried: it stays where it lies, and is not deleted here.
        val spared = HashSet<String>()
        stores.keepOffCarry {
            synchronized(records) {
                records.forEach { (name, r) -> if (name in read && !name.endsWith(ContentStores.UNSAVED) && !r.keepChanged(false)) spared += name }
                blobSets.forEach { (name, b) -> if (name in read && !b.keepChanged(false)) spared += name }
            }
        }
        wipeExactly(deletes - spared)
    }

    /** Deletes exactly the entries [names] names here, each by its own path; never the lock note ([unsavedKept]). */
    private fun wipeExactly(names: Set<String>) {
        SafeDelete.entries(dir).forEach { f -> if (f.name in names && !unsavedKept(f)) SafeDelete.tree(f, within) }
    }

    /**
     * The opt-in is about to go off: every record and file on disk is copied to memory, and nothing is deleted yet,
     * so a reader between the switch and [keepChanged] finds what was kept. A record of what a lock cut short
     * ([unsavedKept]) is not: it is read and written on disk whatever the switch says, so a copy of it in memory would
     * only go stale and be written back over the file at the next switch-on.
     */
    fun carryToMemory() {
        synchronized(records) {
            records.forEach { (name, r) -> if (!name.endsWith(ContentStores.UNSAVED)) r.copyToMemory() }
            blobSets.values.forEach { it.copyToMemory() }
        }
    }

    /**
     * The opt-in changed: every record follows it, but the records of a copy that stays at a switch-off ([spared], the
     * copies' file names), which are left on disk as they are.
     */
    fun keepChanged(on: Boolean, spared: Set<String> = emptySet()) {
        // At the switch-off each record's compare-and-write ([OptInRecord.keepChanged]) runs under core's kept saves lock
        // and restore lock ([ContentStores.keepOffCarry]), taken before this class's monitor and the record's, in the
        // order core's own holders take them: no keep of the kept saves and no restore record's read-modify-write runs
        // between a compare and its write. Every other record's writes each hold the record's own monitor.
        if (on) follow(true, spared) else stores.keepOffCarry { follow(false, spared) }
        if (!on) wipe(spared)
    }

    private fun follow(on: Boolean, spared: Set<String>) {
        synchronized(records) {
            if (on) records.values.forEach { it.carried = false; it.atRest = false }
            if (on) blobSets.values.forEach { it.carried = false; it.atRest = false }
            // With the switch on every record is read where it lies: nothing is held for an opening in memory any more.
            if (on) whenDone.clear()
            records.forEach { (name, r) ->
                when {
                    // What a lock cut short keeps its file through the switch-off ([wipe]), read where it lies, and is
                    // never carried either way: nothing of it is in memory to write over the file at the switch-on.
                    name.endsWith(ContentStores.UNSAVED) -> Unit
                    !on && stays(name, spared) -> Unit
                    else -> r.keepChanged(on)
                }
            }
            blobSets.forEach { (name, b) -> if (on || !stays(name, spared)) b.keepChanged(on) }
        }
    }

    private companion object {
        const val KEPT_PREFIX = "kept-"
        const val COPY_PREFIX = "vault-"
        const val COPY_SUFFIX = ".db"

        /** The hex characters of a copy's key in its names ([io.silencelen.andvari.core.client.items.ItemCacheNames]). */
        const val KEY_LENGTH = 32

        val NAME = Regex("^[A-Za-z0-9._-]{1,128}$")

        /** The kinds whose file a taken record keeps until it is done: what makes a copy hold ([keptRecordsHold]). */
        fun untilDone(name: String): Boolean =
            listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.FILES, ContentStores.RESTORES).any { name.endsWith(it) }

        /** A restore record that names no restore: every restore in it settled. */
        fun noRestoreLeft(bytes: ByteArray): Boolean = runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(bytes.decodeToString()) as kotlinx.serialization.json.JsonObject).isEmpty()
        }.getOrDefault(false)

        /** Core's names are hex and dashes; anything else never names a file here. */
        fun safe(name: String): String {
            require(NAME.matches(name) && name != "." && name != "..") { "not a kept record's name" }
            return name
        }
    }
}

/** The records and file sets on disk in [dir] whose names start with [prefix] and a dash; a write's leftover is none. */
internal fun keptEntries(dir: File, prefix: String): List<File> =
    SafeDelete.entries(dir).filter { it.name.startsWith("$prefix-") && !it.name.endsWith(".tmp") }

/**
 * Whether the kept records of [prefix] on disk in [dir] hold something to finish, read without the account's key: a
 * kept move or a kept save (core deletes such a record once it holds none), a file set aside for a save, or a restore
 * record that names a restore. One that is there and cannot be read, or is not a plain file or folder, counts as
 * holding something.
 */
internal fun keptRecordsHold(dir: File, prefix: String, skip: (String) -> Boolean = { false }): Boolean {
    fun at(suffix: String) = File(dir, prefix + suffix)
    fun seen(f: File) = SafeDelete.exists(f) && !skip(f.name)
    if (seen(at(ContentStores.MOVES)) || seen(at(ContentStores.KEPT_SAVES))) return true
    val files = at(ContentStores.FILES)
    if (seen(files)) {
        val names = if (SafeDelete.isRealDir(files)) files.list() else null
        if (names == null || names.isNotEmpty()) return true
    }
    val restores = at(ContentStores.RESTORES)
    if (!seen(restores)) return false
    if (!SafeDelete.isRealFile(restores)) return true
    return runCatching {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(restores.readBytes().decodeToString()) as kotlinx.serialization.json.JsonObject
        o.isNotEmpty()
    }.getOrDefault(true)
}

/**
 * One record in an owner-only file, replaced by an atomic rename so a reader sees the old one or the new one.
 *
 * Two readers, as core's stores have them: [readOrThrow] ([StrictRecordStore], what core reads where an answer of
 * "nothing there" would delete or replace something) is null only when there is no file and throws an
 * [java.io.IOException] when the file is there and cannot be read, because a record that cannot be read is unknown,
 * never empty. The plain [read] keeps [FillSnapshotStore]'s old promise never to throw: a read error is logged and
 * answers null.
 */
internal class FileRecord(private val file: File) : FillSnapshotStore, StrictRecordStore {
    override fun write(bytes: ByteArray): Boolean = runCatching { writeOwnerOnly(file, bytes) }.getOrDefault(false)

    override fun readOrThrow(): ByteArray? = if (!SafeDelete.exists(file)) null else readOrThrow(file)

    override fun read(): ByteArray? = neverThrows("a kept record could not be read") { readOrThrow() }

    override fun delete() {
        file.delete()
        sweepTemps(file)
    }

    /** Something is at the file's place. */
    fun there(): Boolean = SafeDelete.exists(file)
}

/**
 * Files set aside for a save, one owner-only file per attachment id; only an id this app mints names a file here. The
 * strict readers ([StrictBlobStore]) tell "not there" from "could not be read"; the plain [get] and [ids] keep
 * [BlobStore]'s promise never to throw (a read error is logged and answers null or an empty list).
 */
internal class FileBlobs(private val dir: File, private val within: File = dir.absoluteFile.parentFile) : BlobStore, StrictBlobStore {
    private fun fileOf(id: String): File? = if (ID.matches(id)) File(dir, id) else null

    override fun put(id: String, bytes: ByteArray): Boolean = runCatching { fileOf(id)?.let { writeOwnerOnly(it, bytes) } ?: false }.getOrDefault(false)

    /** Null only when there is no such file (or the id is not one this app mints); an I/O error goes through. */
    override fun getOrThrow(id: String): ByteArray? {
        val f = fileOf(id) ?: return null
        return if (!SafeDelete.exists(f)) null else readOrThrow(f)
    }

    override fun get(id: String): ByteArray? = neverThrows("a kept file could not be read") { getOrThrow(id) }

    override fun delete(id: String) {
        fileOf(id)?.delete()
    }

    /** Empty only when the directory does not exist; one that is there and cannot be listed throws. */
    override fun idsOrThrow(): List<String> {
        if (!SafeDelete.exists(dir)) return emptyList()
        val names = dir.list() ?: throw java.io.IOException("${dir.name} is there but could not be listed")
        return names.filter { ID.matches(it) }
    }

    override fun ids(): List<String> = neverThrows("kept files could not be listed") { idsOrThrow() } ?: emptyList()

    /**
     * [idsOrThrow], for core's strict readers through [OptInBlobs]: it also throws where an entry named as one of the
     * set's files is not a file this process can read (a folder in its place, say), which [getOrThrow] cannot read and so
     * the switch-off cannot carry into memory ([OptInBlobs.keepChanged] skips it, and the folder stays where it lies).
     */
    fun idsReadableOrThrow(): List<String> = idsOrThrow().onEach { id ->
        val f = File(dir, id)
        if (!f.isFile || !f.canRead()) throw java.io.IOException("a file of ${dir.name} is there but cannot be read")
    }

    override fun clear() {
        SafeDelete.tree(dir, within)
    }

    /** Something is at the folder's place. */
    fun there(): Boolean = SafeDelete.exists(dir)

    private companion object {
        val ID =Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}

/** A [FileRecord] while [keepOnDisk], memory otherwise; with both readers. */
internal class OptInRecord(
    file: File,
    /** A kind whose file, once taken by this run ([carryOnce]), stays on disk until the record is done. */
    private val untilDone: Boolean = false,
    /** Whether a record written so holds nothing left to do (a restore record that names no restore). */
    private val emptied: (ByteArray) -> Boolean = { false },
    /** Told, outside this record's lock, that a record held on disk until done is done. */
    private val done: () -> Unit = {},
    private val keepOnDisk: () -> Boolean,
) : FillSnapshotStore, StrictRecordStore {
    private val disk = FileRecord(file)
    private val memory = InMemoryFillSnapshots()

    /**
     * Taken by this run while the switch is off and kept on disk until done: the run's writes go to memory only, so that
     * nothing new of this run reaches the file; the file holds what was taken from it and is changed only through
     * [restFile] (narrowed as each of its entries is done) or deleted with the record. An end of the app in between
     * leaves the file as it was last narrowed.
     */
    @Volatile
    var atRest = false

    @Synchronized
    override fun write(bytes: ByteArray): Boolean = if (keepOnDisk()) disk.write(bytes) else memory.write(bytes)

    /**
     * The file while it is held ([atRest]) and the switch is off: written only while still held, and its deletion ends the
     * hold (then what waited for it runs). Null otherwise.
     */
    fun restFile(): FillSnapshotStore? {
        if (!atRest || keepOnDisk()) return null
        val self = this
        return object : FillSnapshotStore {
            override fun write(bytes: ByteArray): Boolean = synchronized(self) { atRest && !keepOnDisk() && disk.write(bytes) }

            override fun read(): ByteArray? = synchronized(self) { if (atRest) disk.read() else null }

            override fun delete() {
                val settled = synchronized(self) {
                    if (!atRest || keepOnDisk()) return@synchronized false
                    disk.delete()
                    (!disk.there()).also { if (it) atRest = false }
                }
                if (settled) done()
            }
        }
    }

    @Synchronized
    override fun readOrThrow(): ByteArray? = if (keepOnDisk()) disk.readOrThrow() else memory.read()

    @Synchronized
    override fun read(): ByteArray? = if (keepOnDisk()) disk.read() else memory.read()

    override fun delete() {
        val settled = synchronized(this) {
            disk.delete()
            memory.delete()
            atRest.also { atRest = false }
        }
        if (settled) done()
    }

    /**
     * What memory held once [copyToMemory] was done: the switch-off's [keepChanged] puts the disk copy into memory only
     * while memory still holds exactly this. Null for nothing there, as in a record first made after [copyToMemory].
     */
    private var offBase: ByteArray? = null

    /**
     * What the file holds goes to memory as well; the file stays. One that cannot be read is logged and not carried.
     * True when the file was read (or there is none).
     */
    @Synchronized
    fun copyToMemory(): Boolean {
        val read = runCatching { disk.readOrThrow() }
            .onSuccess { b -> b?.let { memory.write(it) } }
            .onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept record could not be read before the switch-off", it) }
            .isSuccess
        offBase = memory.read()?.copyOf()
        return read
    }

    /** The file was taken into memory in this run ([carryOnce]): it is never read into memory again until the switch is on. */
    @Volatile
    var carried = false

    /**
     * The file that stayed on disk with its copy while the switch is off goes into memory, which this run reads. A kind
     * kept until done keeps its file, held ([atRest]) until the record is done; any other file is deleted then. Taken once
     * in a run: a file still there after it was done (its deletion failed) is only deleted again, never read over what
     * this run did with the record since. A file that cannot be read, or one whose bytes differ from a record memory
     * already holds (the two cannot be joined without the account's key), stays as it is. True when the file is gone or
     * held.
     */
    @Synchronized
    fun carryOnce(): Boolean {
        if (!carried) {
            val bytes = runCatching { disk.readOrThrow() }
                .onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept record could not be read for an opening", it) }
                .getOrElse { return false }
            if (bytes != null) {
                val mine = memory.read()
                if (mine != null && !mine.contentEquals(bytes)) return false
                if (mine == null && !memory.write(bytes)) return false
            }
            carried = true
            atRest = untilDone && bytes != null && !emptied(bytes)
        }
        if (atRest) return true
        disk.delete()
        return !disk.there()
    }

    /** False only at a switch-off whose read of the file failed: the file then stays on disk, spared. */
    @Synchronized
    fun keepChanged(on: Boolean): Boolean {
        if (on) {
            memory.read()?.let { if (disk.write(it)) memory.delete() }
        } else {
            // A compare-and-write: the disk copy goes into memory only while memory still holds what [copyToMemory] left
            // there ([offBase]). A write of the run made once the switch read off went to memory and is newer than the
            // file: it stays, and nothing is written; the file still goes, as the switch-off asks. A record that cannot
            // be read cannot be carried into memory: its file stays where it lies, for its account's next opening, and
            // the failed read is logged, never silent.
            val base = offBase
            offBase = null
            if (memory.read() contentEquals base) {
                val failed = runCatching { disk.readOrThrow() }
                    .onSuccess { b -> b?.let { memory.write(it) } }
                    .onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept record could not be read at the switch-off", it) }
                    .isFailure
                if (failed) return false
            }
            disk.delete()
        }
        return true
    }
}

/** [FileBlobs] while [keepOnDisk], memory otherwise; with both readers. */
internal class OptInBlobs(
    dir: File,
    within: File,
    /** Told, outside this set's lock, that files held on disk until done are all done. */
    private val done: () -> Unit = {},
    private val keepOnDisk: () -> Boolean,
) : BlobStore, StrictBlobStore {
    private val disk = FileBlobs(dir, within)
    private val memory = InMemoryBlobs()

    private fun side(): BlobStore = if (keepOnDisk()) disk else memory

    /**
     * Taken by this run while the switch is off and kept on disk until done (as [OptInRecord.atRest]): a file this run
     * puts is in memory only, a file deleted leaves the folder too, and the folder goes with its last file.
     */
    @Volatile
    var atRest = false

    @Synchronized
    override fun put(id: String, bytes: ByteArray): Boolean = side().put(id, bytes)

    @Synchronized
    override fun get(id: String): ByteArray? = side().get(id)

    @Synchronized
    override fun getOrThrow(id: String): ByteArray? = if (keepOnDisk()) disk.getOrThrow(id) else memory.get(id)

    override fun delete(id: String) {
        val settled = synchronized(this) {
            side().delete(id)
            if (keepOnDisk() || !atRest) return@synchronized false
            disk.delete(id)
            if (runCatching { disk.idsOrThrow() }.getOrNull()?.isEmpty() != true) return@synchronized false
            disk.clear()
            (!disk.there()).also { if (it) atRest = false }
        }
        if (settled) done()
    }

    @Synchronized
    override fun ids(): List<String> = side().ids()

    @Synchronized
    override fun idsOrThrow(): List<String> = if (keepOnDisk()) disk.idsReadableOrThrow() else memory.ids()

    override fun clear() {
        val settled = synchronized(this) {
            disk.clear()
            memory.clear()
            atRest.also { atRest = false }
        }
        if (settled) done()
    }

    /**
     * Every file on disk is copied to memory as well; the files stay. What cannot be read is logged and not carried.
     * True when the folder was listed and every file in it read.
     */
    @Synchronized
    fun copyToMemory(): Boolean {
        var whole = true
        val ids = runCatching { disk.idsOrThrow() }.onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("kept files could not be listed before the switch-off", it) }
            .getOrElse { return false }
        for (id in ids) {
            val bytes = runCatching { disk.getOrThrow(id) }.onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept file could not be read before the switch-off", it) }
                .getOrElse { whole = false; null } ?: continue
            memory.put(id, bytes)
            bytes.fill(0)
        }
        return whole
    }

    /** The folder was taken into memory in this run ([carryOnce]). */
    @Volatile
    var carried = false

    /**
     * As [OptInRecord.carryOnce], for the files set aside: every file goes into memory (one memory already holds under
     * the same id must be the same bytes); a folder that holds a file is then held on disk until its files are done
     * ([atRest]), an empty one is deleted. True when it is gone or held.
     */
    @Synchronized
    fun carryOnce(): Boolean {
        if (!carried) {
            val ids = runCatching { disk.idsOrThrow() }
                .onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("kept files could not be listed for an opening", it) }
                .getOrElse { return false }
            for (id in ids) {
                val bytes = runCatching { disk.getOrThrow(id) }
                    .onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept file could not be read for an opening", it) }
                    .getOrElse { return false } ?: continue
                try {
                    val mine = memory.get(id)
                    if (mine != null && !mine.contentEquals(bytes)) return false
                    if (mine == null && !memory.put(id, bytes)) return false
                } finally {
                    bytes.fill(0)
                }
            }
            carried = true
            atRest = ids.isNotEmpty()
        }
        if (atRest) return true
        disk.clear()
        return !disk.there()
    }

    /** False only at a switch-off where the folder could not be listed or a file in it read: what is left stays on disk. */
    @Synchronized
    fun keepChanged(on: Boolean): Boolean {
        val (from, to) = if (on) memory to disk else disk to memory
        // As in [OptInRecord.keepChanged]: what cannot be read is not carried, and that is logged; it is never moved
        // as if it were empty. The disk side is read with its strict readers. At a switch-off, a folder that could not be
        // listed, or holds a file that could not be read, keeps what is left in it on disk, spared.
        fun ids(): List<String> = if (from === disk) disk.idsOrThrow() else from.ids()
        fun get(id: String): ByteArray? = if (from === disk) disk.getOrThrow(id) else from.get(id)
        var whole = true
        val ids = runCatching { ids() }.onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("kept files could not be listed at the switch", it) }
            .getOrElse { whole = false; emptyList() }
        for (id in ids) {
            val bytes = runCatching { get(id) }.onFailure { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable("a kept file could not be read at the switch", it) }
                .getOrElse { whole = false; null } ?: continue
            if (to.put(id, bytes)) from.delete(id)
            bytes.fill(0)
        }
        if (on) return true
        if (!whole) return false
        disk.clear()
        return true
    }
}

/**
 * A plain reader over a strict one: core's old readers promise never to throw, so a read error is logged (redacted,
 * naming the file only) and answers null. Core reads the strict readers wherever "nothing there" would matter.
 */
private inline fun <T> neverThrows(what: String, read: () -> T?): T? =
    try {
        read()
    } catch (e: Exception) {
        runCatching { io.silencelen.andvari.desktop.DesktopDiagnostics.logThrowable(what, e) }
        null
    }

/** The bytes of [f], which is there: any failure to read them is thrown, naming the file only. */
private fun readOrThrow(f: File): ByteArray =
    try {
        f.readBytes()
    } catch (e: java.io.IOException) {
        throw java.io.IOException("${f.name} is there but could not be read", e)
    }

/** Written beside [target] as an owner-only file of its own name, then renamed over it. Returns whether it was written. */
private fun writeOwnerOnly(target: File, bytes: ByteArray): Boolean {
    replaceOwnerOnly(target, bytes)
    return true
}
