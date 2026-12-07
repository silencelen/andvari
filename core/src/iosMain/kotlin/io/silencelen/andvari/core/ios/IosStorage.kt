@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FillUnlockStore
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.content.StrictBlobStore
import io.silencelen.andvari.core.app.content.StrictReads
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.fileDeviceState
import io.silencelen.andvari.core.client.session.KeyValuePrefs
import io.silencelen.andvari.core.client.session.NamespaceStorage
import io.silencelen.andvari.core.client.session.SecretStore
import io.silencelen.andvari.core.client.sqliteVaultCache
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUnlessOpen
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSDate
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.timeIntervalSinceDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSMutableData
import platform.Foundation.appendBytes
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.F_FULLFSYNC
import platform.posix.O_RDONLY
import platform.posix.RENAME_EXCL
import platform.posix.close
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.memcpy
import platform.posix.open
import platform.posix.rename
import platform.posix.renamex_np

/** Non-secret state in NSUserDefaults: the app's standard defaults, or the [suite] (an App Group, later). */
internal class UserDefaultsPrefs(suite: String?) : KeyValuePrefs {
    private val defaults: NSUserDefaults = if (suite == null) NSUserDefaults.standardUserDefaults else NSUserDefaults(suiteName = suite)

    override fun getString(key: String): String? = defaults.stringForKey(key)

    override fun putString(key: String, value: String?) {
        if (value == null) defaults.removeObjectForKey(key) else defaults.setObject(value, forKey = key)
    }
}

/**
 * Secrets in the Keychain: generic passwords under [service] (and [accessGroup], when shared), readable after the
 * first unlock since boot, on this device only (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`): they never
 * reach a backup or another device.
 */
internal class KeychainSecrets(private val service: String, private val accessGroup: String?) : SecretStore {
    override fun read(name: String): String? = memScoped {
        val owned = CfOwned()
        val query = owned.dictionary(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to owned.retain(service),
            kSecAttrAccount to owned.retain(name),
            kSecReturnData to kCFBooleanTrue,
            kSecMatchLimit to kSecMatchLimitOne,
            *owned.group(accessGroup),
        )
        val out = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query, out.ptr)
        owned.release()
        if (status != errSecSuccess) return@memScoped null
        val data = CFBridgingRelease(out.value) as? NSData ?: return@memScoped null
        NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
    }

    override fun write(name: String, value: String?): Boolean {
        val owned = CfOwned()
        try {
            val match = owned.dictionary(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to owned.retain(service),
                kSecAttrAccount to owned.retain(name),
                *owned.group(accessGroup),
            )
            if (value == null) {
                val status = SecItemDelete(match)
                return status == errSecSuccess || status == errSecItemNotFound
            }
            val data = NSString.create(string = value).dataUsingEncoding(NSUTF8StringEncoding) ?: return false
            // Update in place when the item exists, so a crash never leaves the name without a value.
            val changes = owned.dictionary(kSecValueData to owned.retain(data))
            val updated = SecItemUpdate(match, changes)
            if (updated == errSecSuccess) return true
            if (updated != errSecItemNotFound) return false
            val add = owned.dictionary(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to owned.retain(service),
                kSecAttrAccount to owned.retain(name),
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                kSecValueData to owned.retain(data),
                *owned.group(accessGroup),
            )
            return SecItemAdd(add, null) == errSecSuccess
        } finally {
            owned.release()
        }
    }

    /** Every secret under [service] (and [accessGroup]) goes, whatever its name. */
    fun deleteAll(): Boolean {
        val owned = CfOwned()
        try {
            val status = SecItemDelete(owned.dictionary(kSecClass to kSecClassGenericPassword, kSecAttrService to owned.retain(service), *owned.group(accessGroup)))
            return status == errSecSuccess || status == errSecItemNotFound
        } finally {
            owned.release()
        }
    }
}

/**
 * The Core Foundation objects one Keychain call builds, released together. Values are retained into the
 * dictionaries ([kCFTypeDictionaryValueCallBacks]), so the bridged copies made here are released after the call.
 */
internal class CfOwned {
    private val objects = mutableListOf<CFTypeRef>()

    /** A bridged, retained copy of [value] (a String, NSData, NSNumber or an Objective-C object). */
    fun retain(value: Any): CFTypeRef? = CFBridgingRetain(value)?.also { objects += it }

    /** The access-group entry, when there is a group. */
    fun group(accessGroup: String?): Array<Pair<CFStringRef?, CFTypeRef?>> =
        if (accessGroup == null) emptyArray() else arrayOf(kSecAttrAccessGroup to retain(accessGroup))

    fun dictionary(vararg pairs: Pair<CFStringRef?, CFTypeRef?>): CFMutableDictionaryRef? {
        val dict = CFDictionaryCreateMutable(kCFAllocatorDefault, pairs.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        for ((key, value) in pairs) CFDictionaryAddValue(dict, key, value)
        if (dict != null) objects += dict
        return dict
    }

    fun release() {
        objects.forEach { CFRelease(it) }
        objects.clear()
    }
}

/**
 * How each file of the app's own is protected (owner decision 2026-11-14: the app and its extensions default to
 * `NSFileProtectionComplete`, readable only while the device is unlocked). A file that must be read or written while
 * the device may be locked says so here, and why: the person can lock the phone during the upload grace (a save with
 * new files gets 30 seconds to finish after the app leaves the screen), and a save, a sync or a list update then still
 * writes. Every one of these files is ciphertext, sealed to the account or under a key of its own.
 */
internal object FileClasses {
    /**
     * Opened while the device is unlocked and kept open, or written whole into a new file: both keep working while it
     * is locked. For the vault cache (its database stays open from the unlock; SQLite creates its journals while it
     * writes) and the App Group's AutoFill snapshot and save queue (written whole; read only while someone uses them).
     */
    val OPEN_OR_NEW: Any? = NSFileProtectionCompleteUnlessOpen

    /**
     * Read again while the device may be locked, after the first unlock since it started. For the files set aside for an
     * upload (read during the upload grace) and the lists read whole and rewritten after a save (kept saves, the saved
     * list, unfinished moves) and the device state: under the other classes a closed file cannot be read while locked,
     * would read as empty, and the write after it would replace every record it held.
     */
    val AFTER_FIRST_UNLOCK: Any? = NSFileProtectionCompleteUntilFirstUserAuthentication
}

/**
 * The namespace directories (design 2026-07-15 §4.2) under Application Support/andvari: one per (origin, user),
 * excluded from backup and created with file protection that keeps an open database writable while the device
 * locks ([FileClasses.OPEN_OR_NEW]; SqlBox.ios.kt opens it with the same class). The files are ciphertext either way;
 * the device state in it sets its own class (DeviceState.ios.kt).
 */
internal class IosNamespaceStorage(private val root: String = defaultRoot()) : NamespaceStorage {
    private fun dir(originKey: String, userId: String) = "$root/${OriginCanon.pathSafe(originKey)}/${OriginCanon.pathSafe(userId)}"

    private fun cachePath(originKey: String, userId: String) = "${dir(originKey, userId)}/vault-${OriginCanon.pathSafe(userId)}.db"

    private fun ensure(path: String): String {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = mapOf<Any?, Any?>(NSFileProtectionKey to FileClasses.OPEN_OR_NEW), error = null)
        // Excluding the root excludes everything under it; set once more here in case the root was made elsewhere.
        NSURL.fileURLWithPath(root).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        return path
    }

    override fun openVaultCache(originKey: String, userId: String): VaultCache {
        ensure(dir(originKey, userId))
        return sqliteVaultCache(cachePath(originKey, userId), userId)
    }

    override fun deviceState(originKey: String, userId: String): DeviceState = fileDeviceState(ensure(dir(originKey, userId)))

    override fun deleteDeviceState(originKey: String, userId: String) {
        runCatching { NSFileManager.defaultManager.removeItemAtPath("${dir(originKey, userId)}/${JsonDeviceState.FILE_NAME}", error = null) }
    }

    override fun deleteVaultCache(originKey: String, userId: String) {
        val path = cachePath(originKey, userId)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            runCatching { NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null) }
        }
    }

    companion object {
        fun defaultRoot(): String {
            val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
                ?: error("no Application Support directory")
            return "$support/andvari"
        }
    }
}

/** Bytes for the Security framework. */
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

/** Bytes the app zeroes once it has used them (a plaintext export): a copy it can write over. */
internal fun ByteArray.toNSMutableData(): NSMutableData {
    val data = NSMutableData()
    if (isNotEmpty()) usePinned { data.appendBytes(it.addressOf(0), size.convert()) }
    return data
}

/** Bytes out of the Security framework. */
internal fun NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    if (n == 0) return ByteArray(0)
    val out = ByteArray(n)
    out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

/**
 * One sealed record in a file (the AutoFill snapshot, the saved list, unfinished moves, kept saves), replaced by a
 * rename so a reader sees the old one or the new one, never a torn one. Ciphertext, excluded from backup, with the
 * protection class [protection] ([FileClasses]).
 */
internal class FileFillSnapshots(private val path: String, private val protection: Any?) : FillSnapshotStore, StrictRecordStore {
    override fun write(bytes: ByteArray): Boolean = runCatching {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(path.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null)
        val tmp = "$path.tmp"
        val attributes = mapOf<Any?, Any?>(NSFileProtectionKey to protection)
        if (!fm.createFileAtPath(tmp, contents = bytes.toNSData(), attributes = attributes)) return@runCatching false
        if (rename(tmp, path) != 0) {
            fm.removeItemAtPath(tmp, error = null)
            return@runCatching false
        }
        NSURL.fileURLWithPath(path).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        true
    }.getOrDefault(false)

    override fun read(): ByteArray? = runCatching { NSFileManager.defaultManager.contentsAtPath(path)?.toByteArray() }.getOrNull()

    /** The vault's content's reader: null only when there is no file (the extensions keep [read]). */
    override fun readOrThrow(): ByteArray? =
        StrictReads.value("the record", { NSFileManager.defaultManager.contentsAtPath(path)?.toByteArray() }) { NSFileManager.defaultManager.fileExistsAtPath(path) }

    override fun delete() {
        runCatching { NSFileManager.defaultManager.removeItemAtPath(path, error = null) }
        runCatching { NSFileManager.defaultManager.removeItemAtPath("$path.tmp", error = null) }
    }
}

/**
 * The record the app hands its extensions so that they can unlock for filling ([FillUnlockStore]), in one file of the
 * App Group: replaced by a rename so a reader sees the old record or the new one, never a torn one; excluded from
 * backup, with the protection class [protection] ([FileClasses]). A class of its own, apart from [FileFillSnapshots]:
 * the record and the fill snapshot are never one file. Never throws.
 */
internal class FileFillUnlock(private val path: String, private val protection: Any?) : FillUnlockStore {
    override fun write(bytes: ByteArray): Boolean = runCatching {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(path.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null)
        val tmp = "$path.tmp"
        val attributes = mapOf<Any?, Any?>(NSFileProtectionKey to protection)
        if (!fm.createFileAtPath(tmp, contents = bytes.toNSData(), attributes = attributes)) return@runCatching false
        if (rename(tmp, path) != 0) {
            fm.removeItemAtPath(tmp, error = null)
            return@runCatching false
        }
        NSURL.fileURLWithPath(path).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        true
    }.getOrDefault(false)

    override fun read(): ByteArray? = runCatching { NSFileManager.defaultManager.contentsAtPath(path)?.toByteArray() }.getOrNull()

    /** True only when neither the record nor a temporary file of a write is left. */
    override fun delete(): Boolean = runCatching {
        val fm = NSFileManager.defaultManager
        fm.removeItemAtPath(path, error = null)
        fm.removeItemAtPath("$path.tmp", error = null)
        !fm.fileExistsAtPath(path) && !fm.fileExistsAtPath("$path.tmp")
    }.getOrDefault(false)
}

/**
 * The files set aside for a save with new files (owner decision 2026-11-12): one file per attachment id in [dir] of the
 * app's own container, never the App Group. Each is the attachment encrypted under its own key, as it goes up; written
 * whole through a rename, excluded from backup, readable after the first unlock ([FileClasses.AFTER_FIRST_UNLOCK]): the
 * upload grace reads them while the person may have locked the phone.
 */
internal class FileBlobStore(private val dir: String) : BlobStore, StrictBlobStore {
    private val fm get() = NSFileManager.defaultManager
    private val attributes get() = mapOf<Any?, Any?>(NSFileProtectionKey to FileClasses.AFTER_FIRST_UNLOCK)

    /** Only an id this app mints names a file here (a UUID), so no name reaches outside [dir]. */
    private fun pathOf(id: String): String? = if (ID.matches(id)) "$dir/$id" else null

    override fun put(id: String, bytes: ByteArray): Boolean = runCatching {
        val path = pathOf(id) ?: return@runCatching false
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = attributes, error = null)
        NSURL.fileURLWithPath(dir).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        val tmp = "$path.${NSUUID().UUIDString}.tmp"
        if (!fm.createFileAtPath(tmp, contents = bytes.toNSData(), attributes = attributes)) return@runCatching false
        if (rename(tmp, path) != 0) {
            fm.removeItemAtPath(tmp, error = null)
            return@runCatching false
        }
        true
    }.getOrDefault(false)

    override fun get(id: String): ByteArray? = runCatching { pathOf(id)?.let { fm.contentsAtPath(it)?.toByteArray() } }.getOrNull()

    override fun delete(id: String) {
        pathOf(id)?.let { path -> runCatching { fm.removeItemAtPath(path, error = null) } }
    }

    override fun ids(): List<String> =
        runCatching { fm.contentsOfDirectoryAtPath(dir, error = null)?.mapNotNull { it as? String } }.getOrNull().orEmpty().filter { ID.matches(it) }

    /** The vault's content's readers: "not there" only when there is no file, or no directory. */
    override fun getOrThrow(id: String): ByteArray? {
        val path = pathOf(id) ?: return null
        return StrictReads.value("a file set aside", { fm.contentsAtPath(path)?.toByteArray() }) { fm.fileExistsAtPath(path) }
    }

    override fun idsOrThrow(): List<String> =
        StrictReads.names("the files set aside", { fm.contentsOfDirectoryAtPath(dir, error = null)?.mapNotNull { it as? String } }) { fm.fileExistsAtPath(dir) }
            .filter { ID.matches(it) }

    override fun clear() {
        runCatching { fm.removeItemAtPath(dir, error = null) }
    }

    private companion object {
        val ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}

/**
 * The save queue in a directory of the App Group container: `key.json` is the published key, and each queued save is
 * `q-<id>.json`. The Safari extension's native handler writes entries in this same layout
 * (SafariWebExtensionHandler.swift). Every write is a rename into place; entries are ciphertext. An entry is never
 * replaced: it goes into place with RENAME_EXCL, which fails when the name is taken, here and in the handler alike.
 * [keepsAll]: a listing never removes anything (the store of waiting passkeys, whose entries a site already relies
 * on); a file it does not take stays where it is, unread.
 * [inBackup]: the folder is part of the phone's backup; only for a store whose entries are the only copy of something
 * and are sealed to the account. Every other queue stays out of the backup.
 */
internal class FileSaveQueue(private val dir: String, private val keepsAll: Boolean = false, private val inBackup: Boolean = false) : SaveQueueStore, StrictSaveQueueStore {
    private val fm get() = NSFileManager.defaultManager
    private val attributes get() = mapOf<Any?, Any?>(NSFileProtectionKey to FileClasses.OPEN_OR_NEW)

    /** The folder's backup mark as this store wants it; a failure is ignored. */
    private fun markBackup() {
        NSURL.fileURLWithPath(dir).setResourceValue(!inBackup, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }

    /** [bytes] to [path] whole, through a temporary file of its own; [exclusive]: never over an existing [path]. */
    private fun writeWhole(path: String, bytes: ByteArray, exclusive: Boolean = false): Boolean = runCatching {
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = attributes, error = null)
        markBackup()
        val tmp = "$path.${NSUUID().UUIDString}.tmp"
        if (!fm.createFileAtPath(tmp, contents = bytes.toNSData(), attributes = attributes)) return@runCatching false
        if (exclusive) {
            // The bytes reach the disk before the name does: an entry the caller is told was kept outlives a forced restart.
            val fd = open(tmp, O_RDONLY)
            val synced = fd >= 0 && (fcntl(fd, F_FULLFSYNC) == 0 || fsync(fd) == 0)
            if (fd >= 0) close(fd)
            if (!synced) {
                fm.removeItemAtPath(tmp, error = null)
                return@runCatching false
            }
        }
        val moved = if (exclusive) renamex_np(tmp, path, RENAME_EXCL.convert()) else rename(tmp, path)
        if (moved != 0) {
            fm.removeItemAtPath(tmp, error = null)
            return@runCatching false
        }
        if (exclusive) {
            // The folder too, so the new name is on disk; an entry whose name may not be is taken back.
            val folder = open(dir, O_RDONLY)
            val named = folder >= 0 && (fcntl(folder, F_FULLFSYNC) == 0 || fsync(folder) == 0)
            if (folder >= 0) close(folder)
            if (!named) {
                fm.removeItemAtPath(path, error = null)
                return@runCatching false
            }
        }
        true
    }.getOrDefault(false)

    private fun names(): List<String> = runCatching { fm.contentsOfDirectoryAtPath(dir, error = null)?.mapNotNull { it as? String } }.getOrNull().orEmpty()

    /**
     * The names in the directory that are entries, counted from the listing alone: no entry is read or removed, so the
     * AutoFill extension can bound the queue of uses with it.
     */
    override fun count(): Int = names().count { name ->
        name != KEY_FILE && name.startsWith(ENTRY_PREFIX) && name.endsWith(ENTRY_SUFFIX) && SaveQueue.validId(name.removePrefix(ENTRY_PREFIX).removeSuffix(ENTRY_SUFFIX))
    }

    override fun publication(): ByteArray? = runCatching { fm.contentsAtPath("$dir/$KEY_FILE")?.toByteArray() }.getOrNull()

    override fun publish(bytes: ByteArray?) {
        if (bytes == null) runCatching { fm.removeItemAtPath("$dir/$KEY_FILE", error = null) } else writeWhole("$dir/$KEY_FILE", bytes)
    }

    /**
     * The entries, bounded before anything is read: a file is sized first and never read past the entry bound, at
     * most [SaveQueue.MAX_STORED] are returned (each account may have [SaveQueue.MAX_ENTRIES] of its own), and whatever
     * else sits in the directory as an entry (a name that is
     * not an id, an oversized file, one past the count) is removed. Another process writes here.
     */
    override fun entries(): Map<String, ByteArray> = collect(names(), strict = false)

    /**
     * The vault's content's reader: as [entries], but a directory that cannot be listed, or an entry that is there and
     * cannot be sized or read, throws instead of being left out (or removed for want of a size). An entry removed
     * between the listing and the read is not there.
     */
    override fun entriesOrThrow(): Map<String, ByteArray> = collect(
        StrictReads.names("the save queue", { fm.contentsOfDirectoryAtPath(dir, error = null)?.mapNotNull { it as? String } }) { fm.fileExistsAtPath(dir) },
        strict = true,
    )

    private fun sizeOf(path: String): Long? = runCatching { (fm.attributesOfItemAtPath(path, error = null)?.get(NSFileSize) as? Number)?.toLong() }.getOrNull()

    private fun collect(names: List<String>, strict: Boolean): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        if (inBackup && fm.fileExistsAtPath(dir)) runCatching { markBackup() }
        for (name in names.sorted()) {
            if (name == KEY_FILE) continue
            val path = "$dir/$name"
            val id = name.removePrefix(ENTRY_PREFIX).removeSuffix(ENTRY_SUFFIX)
            val listed = name.startsWith(ENTRY_PREFIX) && name.endsWith(ENTRY_SUFFIX) && SaveQueue.validId(id)
            val size = if (strict && listed) {
                StrictReads.value("a queued save", { sizeOf(path) }) { fm.fileExistsAtPath(path) } ?: continue
            } else {
                sizeOf(path)
            }
            if (!listed || size == null || size > SaveQueue.MAX_ENTRY_BYTES || out.size >= SaveQueue.MAX_STORED) {
                if (keepsAll) continue
                // A temporary file of a write in flight is left to its writer; one left behind by a writer that died
                // (older than a minute) goes with everything else.
                if (!name.endsWith(".tmp") || staleTmp(path)) runCatching { fm.removeItemAtPath(path, error = null) }
                continue
            }
            val bytes = if (strict) {
                StrictReads.value("a queued save", { fm.contentsAtPath(path)?.toByteArray() }) { fm.fileExistsAtPath(path) }
            } else {
                runCatching { fm.contentsAtPath(path)?.toByteArray() }.getOrNull()
            }
            bytes?.let { out[id] = it }
        }
        return out
    }

    override fun add(id: String, bytes: ByteArray): Boolean = SaveQueue.validId(id) && writeWhole("$dir/$ENTRY_PREFIX$id$ENTRY_SUFFIX", bytes, exclusive = true)

    override fun remove(id: String) {
        if (SaveQueue.validId(id)) runCatching { fm.removeItemAtPath("$dir/$ENTRY_PREFIX$id$ENTRY_SUFFIX", error = null) }
    }

    override fun clear() {
        for (name in names()) runCatching { fm.removeItemAtPath("$dir/$name", error = null) }
    }

    private fun staleTmp(path: String): Boolean {
        val modified = runCatching { fm.attributesOfItemAtPath(path, error = null)?.get(NSFileModificationDate) as? NSDate }.getOrNull() ?: return true
        return NSDate().timeIntervalSinceDate(modified) > 60.0
    }

    private companion object {
        const val KEY_FILE = "key.json"
        const val ENTRY_PREFIX = "q-"
        const val ENTRY_SUFFIX = ".json"
    }
}
