package io.silencelen.andvari.cli.e2e

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpMethod
import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.OwnerOnlyFile
import io.silencelen.andvari.cli.RestoreFiles
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreFile
import io.silencelen.andvari.core.client.restore.RestoreHost
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.client.restore.RestoreRecords
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Support for the restore tests of files whose attached files are arranged badly (no placeholder here: the seam is
 * [BackupDupRefsCliSeam]). Files are sealed with the shared code's own `Backup.buildWithPayloadBytes`, whose manifest is
 * written as given, so that a file can hold what no honest writer makes. Accounts are real accounts of the test server,
 * on a device whose HTTP client counts every attachment download and can lose the answer to one push.
 */
internal object DupRefsFiles {
    val crypto = createCryptoProvider()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    const val PERSONAL = RestoreFiles.PERSONAL
    const val FAMILY = RestoreFiles.FAMILY

    fun id(n: Int) = RestoreFiles.itemId(n)

    fun ref(fileId: String, name: String, size: Long) = AttachmentRef(fileId, name, size, Bytes.toB64(crypto.randomBytes(32)))

    /** Login [n] of [vault] named [name], whose document names [refs] in that order. */
    fun item(n: Int, vault: String, name: String, vararg refs: AttachmentRef): BackupItem =
        RestoreFiles.login(n, vault, name).let { it.copy(doc = it.doc.copy(attachments = refs.toList())) }

    /** An entry of the manifest: part [section], file [fileId] under item [n], opened by [key]. */
    fun entry(section: Int, fileId: String, n: Int, name: String, size: Long, key: ByteArray) =
        BackupAttachmentEntry(section, fileId, id(n), name, size, Bytes.toB64(key))

    /** [payload] sealed as written, with one part per (key, text) of [parts] in order, whatever the manifest says. */
    fun sealed(payload: BackupPayload, parts: List<Pair<ByteArray, String>>, fileId: String): ByteArray {
        val out = ArrayList<ByteArray>()
        Backup.buildWithPayloadBytes(
            crypto, RestoreFiles.PASS, fileId, crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024),
            json.encodeToString(BackupPayload.serializer(), payload).encodeToByteArray(),
            parts.map { (k, text) -> Backup.AttachmentSection(k.copyOf()) { text.encodeToByteArray() } }, null,
        ) { out += it.copyOf() }
        return out.fold(ByteArray(0)) { acc, b -> acc + b }
    }

    /** [bytes] opened for a restore; fails the test when the restore refuses the file. */
    fun opened(bytes: ByteArray): RestoreFile =
        when (val o = BackupRestore.open(crypto, RestoreFiles.PASS, bytes)) {
            is RestoreOpening.Opened -> o.file
            is RestoreOpening.NotOpened -> throw AssertionError("the restore refuses the whole file: ${o.code}")
            RestoreOpening.IdRefused -> throw AssertionError("the restore refuses the file's id")
        }

    fun open(bytes: ByteArray): RestoreOpening = BackupRestore.open(crypto, RestoreFiles.PASS, bytes)
}

/** A device's account on the test server: [gets] counts its attachment downloads; [loseNextPush] loses one push's answer. */
internal class Watched(
    val server: TestServer,
    val state: MemoryDeviceState,
    val secure: MemoryDeviceState,
    val http: HttpClient,
    val host: Host,
    val session: AccountSession,
    val gets: AtomicInteger,
    val loseNextPush: AtomicBoolean,
) {
    val dir: File = java.nio.file.Files.createTempDirectory("andvari-restore-dup").toFile()

    /** A restore over this account, its record kept as files of [dir]. */
    fun restore(session: AccountSession = this.session): BackupRestore = BackupRestore(restoreHost(session, dir, server::now))

    /** The device started again: a new host over the same device state, the same record; nothing of a run in memory. */
    fun restarted(): AccountSession {
        val again = Host(state, secure, server::now, http = http, deviceName = "alice")
        again.adopt(host.session(server.origin)!!)
        return again.account(server.origin)!!
    }
}

private val attachmentPath = Regex("^/api/v1/attachments/[^/]+$")
private val pushPath = Regex("^/api/v1/sync/push$")

/** Alice, signed up through the operator's setup on [this] server, on a device that counts its downloads. */
internal suspend fun TestServer.watchedAlice(): Watched {
    Steps.registerThrough(device("operator"), origin, setupLink, "op@example.org")
    val gets = AtomicInteger(0)
    val loseNext = AtomicBoolean(false)
    val http = HttpClient(Java) {
        install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        expectSuccess = false
        install(createClientPlugin("watch") {
            on(Send) { req ->
                val path = req.url.build().encodedPath
                if (req.method == HttpMethod.Get && attachmentPath.matches(path)) gets.incrementAndGet()
                val call = proceed(req)
                if (req.method == HttpMethod.Post && pushPath.matches(path) && loseNext.compareAndSet(true, false)) {
                    throw java.io.IOException("the answer was lost")
                }
                call
            }
        })
    }
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val h = Host(state, secure, ::now, http = http, deviceName = "alice")
    Steps.registerThrough(h, origin, Steps.enrolLink(this), "alice@example.org", trustGate = true)
    val a = h.account(origin)!!
    a.synced()
    return Watched(this, state, secure, http, h, a, gets, loseNext)
}

/** The account of [session] as the shared restore asks for it, its record kept as files of [dir]. */
internal fun restoreHost(session: AccountSession, dir: File, now: () -> Long) = object : RestoreHost {
    override val crypto get() = session.host.crypto
    override val origin get() = session.origin
    override val userId get() = session.userId
    override val account get() = session.held.session.account
    override val items get() = session.items
    override val logs get() = session.logs
    override val records = object : RestoreRecords {
        private fun f(name: String) = File(dir, "$name.json")
        override fun read(name: String) = f(name).takeIf { it.isFile }?.readText()
        override fun replace(name: String, text: String) = OwnerOnlyFile(f(name)).replace(text)
        override fun remove(name: String) = throw AssertionError("no older record to remove: $name")
    }
    override suspend fun sync() {
        session.sync()
    }
    override fun now() = now()
}

/** One item the account holds after a sync: its name, its vault, and its files (name and text), in the document's order. */
internal class HeldItem(val name: String, val vaultId: String, val fileIds: List<String>, val files: List<Pair<String, String>>)

/** Every item [a] holds after a sync, each opened, with its files downloaded (the downloads are counted by [Watched.gets]). */
internal suspend fun heldItems(a: AccountSession): List<HeldItem> {
    a.sync()
    val listed = a.items.items()
    val open = listed.mapNotNull { a.items.open(it.itemId) }
    check(open.size == listed.size) { "an item the account lists does not open" }
    return open.map { i ->
        HeldItem(i.doc.name, i.vaultId, i.doc.attachments.map { it.id }, i.doc.attachments.map { r ->
            r.name to when (val got = a.items.downloadAttachment(r)) {
                is ItemResult.Ok -> got.value.decodeToString()
                is ItemResult.Failed -> "not downloaded: ${got.why}"
            }
        })
    }
}

/** Whether [list] names the item [n] of the file for [reason], by the file's [name] or by one of [sections]. */
internal fun List<FileLeftOut>.names(n: Int, reason: FileLeftOutReason, name: String, vararg sections: Int): Boolean =
    any { it.itemId == DupRefsFiles.id(n) && it.reason == reason && (it.fileName == name || (it.section != null && it.section in sections)) }

