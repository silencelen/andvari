package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.OwnerOnlyFile
import io.silencelen.andvari.cli.RestoreFiles
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.PasskeyRecord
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Support for the tests of a passkey another party brings in (no placeholder here: the seam is [PlantedPasskeyCliSeam]).
 * Files are sealed with the shared code's own `Backup.buildWithPayloadBytes`, whose items document is written as given,
 * so that a file can carry whatever account another writer, or no writer, puts in it. Accounts are real accounts of the
 * test server.
 */
internal object PlantedFiles {
    val crypto = createCryptoProvider()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    const val PASS = RestoreFiles.PASS
    const val PERSONAL = RestoreFiles.PERSONAL
    const val FAMILY = RestoreFiles.FAMILY

    /** The private key a planter holds for their own account on a site: base64url text, never a key of the victim's. */
    const val PLANTED_KEY = "UExBTlRFRC1LRVktZm9yLXRoZS1wbGFudGVycy1vd24tYWNjb3VudC1hdC10aGUtc2l0ZQ"

    /** A private key of the account's own (as its own authenticator made it): base64url text. */
    const val OWN_KEY = "T1dOLUtFWS1tYWRlLWJ5LXRoaXMtYWNjb3VudHMtb3duLWF1dGhlbnRpY2F0b3ItZm9yLWl0"

    fun id(n: Int) = RestoreFiles.itemId(n)

    /** A well-typed passkey record for [rpId] holding [key]. */
    fun record(rpId: String, key: String, credentialId: String = "X1yz3kOC7zdKePj0iIWgVA", userHandle: String = "UsDL98hOkjE") =
        PasskeyRecord(credentialId = credentialId, rpId = rpId, userHandle = userHandle, userName = "sam", alg = -7, privateKey = key, createdAt = 1_764_979_200_000L)

    /**
     * Login [n] of [vault] named [name]: a user name, a password, two addresses, a one-time code secret, notes, an unknown
     * key at the top and one in the login, the passkey [passkey] (null: none) and the attached files [refs].
     */
    fun login(n: Int, vault: String, name: String, passkey: PasskeyRecord?, vararg refs: AttachmentRef): BackupItem =
        BackupItem(
            id(n), vault, 1, 1_760_000_000_000L,
            ItemDoc(
                type = "login", name = name, notes = "notes of $name",
                login = LoginData(
                    username = "user$n", password = "secret-password-$n", uris = listOf("https://$n.example/", "https://old.$n.example/"),
                    totp = "JBSWY3DPEHPK3PXP", passkey = passkey, extras = mapOf("x-login-kept" to JsonPrimitive("login-$n")),
                ),
                attachments = refs.toList(),
                extras = mapOf("x-kept" to JsonPrimitive("kept-$n")),
            ),
        )

    fun ref(fileId: String, name: String, size: Long) = AttachmentRef(fileId, name, size, Bytes.toB64(crypto.randomBytes(32)))

    fun entry(section: Int, fileId: String, n: Int, name: String, size: Long, key: ByteArray) =
        BackupAttachmentEntry(section, fileId, id(n), name, size, Bytes.toB64(key))

    /** [payload] as the JSON object a file holds. */
    fun payloadJson(payload: BackupPayload): JsonObject = json.encodeToJsonElement(BackupPayload.serializer(), payload).jsonObject

    /** The items document [text] sealed as written, with one part per (key, text) of [parts] in order. */
    fun sealedText(text: String, parts: List<Pair<ByteArray, String>>, fileId: String): ByteArray {
        val out = ArrayList<ByteArray>()
        Backup.buildWithPayloadBytes(
            crypto, PASS, fileId, crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024),
            text.encodeToByteArray(),
            parts.map { (k, t) -> Backup.AttachmentSection(k.copyOf()) { t.encodeToByteArray() } }, null,
        ) { out += it.copyOf() }
        return out.fold(ByteArray(0)) { acc, b -> acc + b }
    }

    fun sealed(payload: BackupPayload, parts: List<Pair<ByteArray, String>>, fileId: String): ByteArray =
        sealedText(payloadJson(payload).toString(), parts, fileId)

    /** [bytes] opened for a restore; fails the test when the restore refuses the file. */
    fun opened(bytes: ByteArray): RestoreFile =
        when (val o = BackupRestore.open(crypto, PASS, bytes)) {
            is RestoreOpening.Opened -> o.file
            is RestoreOpening.NotOpened -> throw AssertionError("the restore refuses the whole file: ${o.code}")
            RestoreOpening.IdRefused -> throw AssertionError("the restore refuses the file's id")
        }
}

/** An account of the test server on a device of its own. */
internal class PlantedAccount(val server: TestServer, val session: AccountSession) {
    val dir: File = java.nio.file.Files.createTempDirectory("andvari-restore-passkey").toFile()

    /** A restore over this account, its record kept as files of [dir]. */
    fun restore(): BackupRestore = BackupRestore(plantedRestoreHost(session, dir, server::now))

    /** [payload] with this account's own marks, as its writers write them: its server, its user id, its account ID. */
    fun own(payload: BackupPayload): BackupPayload = payload.copy(
        origin = session.origin, userId = session.userId,
        identityFingerprint = session.held.session.account.accountId(session.host.crypto),
    )
}

/** The operator through the setup link when [withOperator] (once per server, first), then [email] through an enrol link. */
internal suspend fun TestServer.plantedAccount(email: String, withOperator: Boolean): PlantedAccount {
    if (withOperator) Steps.registerThrough(device("operator"), origin, setupLink, "op@example.org")
    val h = Host(MemoryDeviceState(), MemoryDeviceState(), ::now, deviceName = email.substringBefore('@'))
    Steps.registerThrough(h, origin, Steps.enrolLink(this), email, trustGate = true)
    val a = h.account(origin)!!
    a.synced()
    return PlantedAccount(this, a)
}

/** The account of [session] as the shared restore asks for it, its record kept as files of [dir]. */
internal fun plantedRestoreHost(session: AccountSession, dir: File, now: () -> Long) = object : RestoreHost {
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

/** One item the account holds after a sync: its name, its vault, its whole document as JSON, and its files (name, text). */
internal class PlantedHeld(val name: String, val vaultId: String, val doc: JsonObject, val files: List<Pair<String, String>>)

private val plantedJson = Json { encodeDefaults = false }

/** Every item [a] holds after a sync, each opened whole, with its files downloaded. */
internal suspend fun plantedHeld(a: AccountSession): List<PlantedHeld> {
    a.sync()
    val listed = a.items.items()
    val open = listed.mapNotNull { a.items.open(it.itemId) }
    check(open.size == listed.size) { "an item the account lists does not open" }
    return open.map { i ->
        PlantedHeld(
            i.doc.name, i.vaultId, plantedJson.encodeToJsonElement(ItemDoc.serializer(), i.doc).jsonObject,
            i.doc.attachments.map { r ->
                r.name to when (val got = a.items.downloadAttachment(r)) {
                    is ItemResult.Ok -> got.value.decodeToString()
                    is ItemResult.Failed -> "not downloaded: ${got.why}"
                }
            },
        )
    }
}
