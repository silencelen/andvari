package io.silencelen.andvari.uitestseed

import io.silencelen.andvari.cli.Cli
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.useOwnLogging
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.GateDecision
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.pin.GateInput
import io.silencelen.andvari.core.client.pin.GatePurpose
import io.silencelen.andvari.core.client.pin.PasswordGate
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.model.wire.WirePlatform
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Seeds a THROWAWAY andvari server for the iOS UI tests, after `andvari setup --test --enrol 2` made it
 * (app-ios/uitest/start-backend.sh). Every step is a command of andvari-cli, run in this process, so the accounts are
 * made and filled exactly as the command-line tool makes and fills them: through an enrol link, past the Trust Gate
 * with the card 0 hash setup printed, the recovery kit captured and confirmed, the items written by the item engine.
 * `seed`, `verify` and `sign-in` read a password only from a file. `vault`, `share`, `connect-link`, `app-device` and
 * `item` take the test account's password as the test site passes it (a fixture of a throwaway server, on loopback) and
 * hand it to andvari-cli through a file in their own owner-only work folder (`connect-link revoke` has no use for it);
 * they never print it.
 *
 *   seed <origin> <setup output> <email> <password file> <https site origin> <http site origin>
 *        [<throwaway email> <throwaway password file>]
 *                     enrol the test account with the first enrol link of setup's output and save its eight items;
 *                     with the last two, enrol a second, empty account with the second link, for a test to delete
 *   verify <origin> <email> <password file> <name>...
 *                     sign in as a new device, read the personal vault, print the names found, and exit 0 only when
 *                     every given name is there
 *   sign-in <origin> <email> <password file>
 *                     sign in as a new device; exit 0 only when the server lets the account in
 *   vault create|delete|restore <origin> <email> <password> <name>
 *                     sign in as another device of the account and create, delete (as its owner) or restore the shared
 *                     vault of that name; `delete` keeps the deleted vault's id in a record for `restore` (a file named
 *                     by a hash, in UITEST_SEED_STATE, else in andvari-uitest-seed-state in the temporary folder)
 *   share <origin> <email> <password> <vault name> <item name>
 *                     a second account, enrolled with a register link the test account makes, shares a new vault holding
 *                     one login read-only with the test account; another device of the test account types the sharer's
 *                     code and accepts it
 *   connect-link make <origin> <email> <password> <link file>
 *                     a second account, enrolled with a register link the test account makes, makes a connect link that
 *                     lasts an hour and writes it into the link file, owner-only, never on its output: a link is a
 *                     capability. Only on a loopback server (127.0.0.1, ::1 or localhost), so that the link opens
 *                     nothing outside the machine it was made on. The second account's device is kept in a record for
 *                     `revoke` (a folder named by a hash, beside `vault delete`'s records)
 *   connect-link revoke <origin> <email> <password>
 *                     the connect link on record for the account revoked by the second account's own device, and the
 *                     record removed
 *   app-device revoke <origin> <email> <password>
 *                     sign in as another device of the account and revoke the account's signed-in iPhone devices, which
 *                     are the app's, so that the server ends their sessions; only how many is printed. Only on a
 *                     loopback server, as `connect-link make`
 *   item delete <origin> <email> <password> <name>
 *                     sign in as another device of the account and delete the one item named exactly that in its
 *                     personal vault; with none, or more than one, nothing is deleted. Only on a loopback server
 *
 * `verify`, `sign-in`, `vault`, `share`, `connect-link`, `app-device` and `item` pass the Trust Gate with the card 0 hash
 * in UITEST_CARD0. Nothing here is a backdoor: the server is unmodified and every call is one the command-line tool makes.
 */
fun main(args: Array<String>) {
    useOwnLogging()
    when (args.firstOrNull()) {
        "seed" -> when (args.size) {
            7 -> seed(args[1], File(args[2]), args[3], args[4], args[5], args[6], null)
            9 -> seed(args[1], File(args[2]), args[3], args[4], args[5], args[6], args[7] to args[8])
            else -> usage()
        }
        "verify" -> if (args.size >= 5) verify(args[1], args[2], args[3], args.drop(4)) else usage()
        "sign-in" -> if (args.size == 4) signIn(args[1], args[2], args[3]) else usage()
        "vault", "share", "connect-link", "app-device", "item" -> exitProcess(runControl(args.toList(), card0FromEnvironment()))
        else -> usage()
    }
    // The HTTP client's threads are not daemons.
    exitProcess(0)
}

/** A step of a control command that did not happen: [why] is said on standard error and the command exits 1. */
private class Stopped(val why: String) : Exception(why)

/**
 * The control commands the test site runs (app-ios/uitest/serve-site.py), as `<command> <origin> <email> <password> ...`:
 *
 *   vault create|delete|restore <origin> <email> <password> <name>
 *   share <origin> <email> <password> <vault name> <item name>
 *   connect-link make <origin> <email> <password> <link file>
 *   connect-link revoke <origin> <email> <password>
 *   app-device revoke <origin> <email> <password>
 *   item delete <origin> <email> <password> <name>
 *
 * Answers the exit code: 0 when the server holds the change, 1 when a step was refused (said why on standard error),
 * 2 for a wrong call. Each device is a home of its own in this run's work folder, so every one of them is a new device
 * to the server; only `connect-link make` keeps one, the second account's, for `connect-link revoke`. [card0] is the
 * server's card 0 hash, for the Trust Gate; [beforeAccept] runs in `share` after the second account added the test
 * account and before the test account's device accepts; [state] is the folder of the records `vault delete` leaves for
 * `vault restore` and `connect-link make` leaves for `connect-link revoke`.
 */
fun runControl(args: List<String>, card0: String, beforeAccept: () -> Unit = {}, state: File = stateFolder()): Int {
    val vaultCall = args.size == 6 && args[0] == "vault" && args[1] in setOf("create", "delete", "restore")
    val shareCall = args.size == 6 && args[0] == "share"
    val linkCall = args.size >= 2 && args[0] == "connect-link" &&
        ((args[1] == "make" && args.size == 6) || (args[1] == "revoke" && args.size == 5))
    val deviceCall = args.size == 5 && args[0] == "app-device" && args[1] == "revoke"
    val itemCall = args.size == 6 && args[0] == "item" && args[1] == "delete"
    if (!(vaultCall || shareCall || linkCall || deviceCall || itemCall) || args.any { it.isBlank() }) {
        System.err.println(
            "usage: uitest-seed vault create|delete|restore <origin> <email> <password> <name> | " +
                "share <origin> <email> <password> <vault name> <item name> | " +
                "connect-link make <origin> <email> <password> <link file> | connect-link revoke <origin> <email> <password> | " +
                "app-device revoke <origin> <email> <password> | item delete <origin> <email> <password> <name>",
        )
        return 2
    }
    val (origin, email, given) = if (shareCall) Triple(args[1], args[2], args[3]) else Triple(args[2], args[3], args[4])
    return try {
        if (linkCall && args[1] == "revoke") {
            revokeConnectLink(origin, email, card0, state)
        } else if (deviceCall) {
            revokeOtherDevices(origin, email, given, card0)
        } else if (itemCall) {
            deleteItemByName(origin, email, given, card0, args[5])
        } else {
            inWorkDir { dir ->
                // andvari-cli reads a password only from a file: this run's folder is its user's alone.
                val passFile = File(dir, "account-pass").also { it.writeText(given + "\n") }
                val device = account(File(dir, "device"), origin, email, passFile.path, card0)
                when {
                    vaultCall -> vault(device, args[1], args[5], origin, email, given, card0, state)
                    shareCall -> share(dir, device, origin, card0, args[4], args[5], beforeAccept)
                    else -> makeConnectLink(dir, device, origin, email, card0, File(args[5]), state)
                }
            }
        }
        0
    } catch (e: Stopped) {
        System.err.println("uitest-seed: ${e.why}")
        1
    }
}

/** One andvari-cli run that must succeed; its result lines. */
private fun step(args: List<String>, what: String, input: String? = null): String {
    val r = cli(args, input)
    if (r.code != 0) throw Stopped("$what (andvari-cli exit ${r.code})")
    return r.out
}

/** The rows of a `--json` list andvari-cli printed. */
private fun rows(out: String, what: String): List<JsonObject> =
    runCatching { Json.parseToJsonElement(out).jsonArray.map { it.jsonObject } }.getOrNull()
        ?: throw Stopped("andvari-cli printed no JSON list for $what")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The ids of the shared vaults named [name] that [device] holds, after a sync (`andvari-cli vault list`). */
private fun sharedVaults(device: List<String>, name: String): List<String> =
    rows(step(device + listOf("vault", "list", "--json"), "the vaults could not be read"), "the vaults")
        .filter { it.text("kind") == "shared" && it.text("name") == name }
        .mapNotNull { it.text("vaultId") }

/**
 * `vault create|delete|restore <name>` from [device], another device of the test account [email]. A deleted vault drops
 * out of every list a new device can read by name (its name is read with a key only a device that held it before the
 * deletion is offered), so `delete` leaves the vault's id in a record ([recordFile]) and `restore` restores that id.
 */
private fun vault(device: List<String>, action: String, name: String, origin: String, email: String, given: String, card0: String, state: File) {
    val record = recordFile(state, origin, email, name)
    when (action) {
        "create" -> step(device + listOf("vault", "create", name), "the shared vault $name was not created")
        "delete" -> {
            // By its id, so that the record names exactly the vault deleted: one shared vault of that name, or nothing.
            val ids = sharedVaults(device, name)
            if (ids.size != 1) throw Stopped(if (ids.isEmpty()) "no shared vault $name to delete" else "$name names ${ids.size} shared vaults: none was deleted")
            step(device + listOf("vault", "delete", ids[0]), "the shared vault $name was not deleted")
            writeOwnerOnly(record, ids[0] + "\n")
        }
        else -> {
            val id = record.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw Stopped("no deleted shared vault $name is on record")
            restore(origin, email, given, card0, id, name)
            if (id !in sharedVaults(device, name)) throw Stopped("the server does not show $name live again after the restore")
            record.delete()
        }
    }
    println("vault $action: $name")
}

/**
 * The owner's `restore` of the vault [vaultId]. andvari-cli's `vault restore` cannot do it from a new device: its sync
 * never fetches a deleted vault's log, so it answers `log_not_verified`, and no command of it fetches one. So this does
 * what andvari-cli's host does, through the shared code: a new device of the account in memory, past the Trust Gate
 * with [card0] and the password gate, signs in with [given], fetches and verifies the vault's log
 * (`VaultLogEngine.refresh`, forced) and appends the owner's `restore` (`VaultLogEngine.append`, as `vault restore` does).
 * The id must be a deleted shared vault of the account, as its verified log says; otherwise nothing is sent.
 */
private fun restore(origin: String, email: String, given: String, card0: String, vaultId: String, name: String) = runBlocking {
    val h = Host(MemoryDeviceState(), MemoryDeviceState(), System::currentTimeMillis, http = Host.defaultHttp(), deviceName = "uitest-seed")
    val gate = h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS) as? FirstPin.NeedsTrustGate
        ?: throw Stopped("the server showed no Trust Gate to a new device")
    if (gate.confirm.card0Hash != card0) throw Stopped("the server's card 0 is not the one in UITEST_CARD0: nothing was trusted or sent")
    if (h.trust.confirmTrustGate(gate.confirm) !is FirstPin.Pinned) throw Stopped("the Trust Gate was not passed")
    val gateInput = GateInput(GatePurpose.SIGN_IN, GateEntry.SERVER_CHOICE, null, origin, TrustGrammar.emailNorm(email), h.trust.gatePins())
    val decision = PasswordGate.decide(gateInput)
    if (decision != GateDecision.PROCEED) throw Stopped("the password gate did not let the sign-in of $email proceed ($decision)")
    val typed = given.toCharArray()
    val signedIn = try { h.onboarding(origin).signIn(email, typed) } finally { typed.fill(' ') }
    if (signedIn !is SignIn.SignedIn) throw Stopped("the sign-in of $email as a new device was refused")
    val s = h.account(origin) ?: throw Stopped("the sign-in of $email kept no session")
    if (s.sync() !is SyncOutcome.Synced) throw Stopped("the sync of $email was refused")
    val status = s.logs.refresh(vaultId, null, null, force = true)
    val state = (status as? VaultLogStatus.Verified)?.state ?: throw Stopped("the vault on record for $name has no verified log here (${status::class.simpleName})")
    if (state.owner != s.userId || state.deletedId == null) throw Stopped("the vault on record for $name is not a deleted shared vault of $email")
    when (val r = s.logs.append(vaultId, LogAction.Restore)) {
        is AppendOutcome.Appended -> Unit
        is AppendOutcome.Refused -> throw Stopped("the restore of $name was refused (${r.code})")
        else -> throw Stopped("the restore of $name was not stored (${r::class.simpleName})")
    }
}

/** The folder of the records of deleted vaults: UITEST_SEED_STATE, else `andvari-uitest-seed-state` in the system's temporary folder. */
private fun stateFolder(): File =
    System.getenv("UITEST_SEED_STATE")?.takeIf { it.isNotEmpty() }?.let(::File)
        ?: File(System.getProperty("java.io.tmpdir"), "andvari-uitest-seed-state")

/** The record of [name]'s deleted vault for [email] at [origin]: its file's name is a hash of the three and nothing else. */
private fun recordFile(state: File, origin: String, email: String, name: String): File {
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest("$origin\n$email\n$name".toByteArray(Charsets.UTF_8))
    return File(state, digest.joinToString("") { "%02x".format(it) })
}

/** [text] into [file], its folder made first; both owner-only where the file system allows it. */
private fun writeOwnerOnly(file: File, text: String) {
    val dir = file.parentFile.toPath()
    Files.createDirectories(dir)
    runCatching { Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")) }
    file.writeText(text)
    runCatching { Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
}

private val random = java.security.SecureRandom()

private fun randomHex(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

/** The code `andvari-cli link code` shows for a contact: what the other side types. */
private fun contactCode(device: List<String>, contact: String, what: String): String =
    Regex("Your code: ([0-9][0-9 ]*[0-9])").find(step(device + listOf("link", "code", contact), what))?.groupValues?.get(1)
        ?: throw Stopped("andvari-cli showed no code for $what")

/**
 * `share <vault name> <item name>`: a second account, enrolled with a register link the test account's [device] makes,
 * creates the vault, saves one login into it and adds the test account as a reader; the test account's device then
 * types the sharer's code and accepts. Every step is a command of andvari-cli.
 */
private fun share(dir: File, device: List<String>, origin: String, card0: String, vaultName: String, itemName: String, beforeAccept: () -> Unit) {
    val sharerPass = File(dir, "sharer-pass").also { it.writeText(randomHex(24) + "\n") }
    val sharer = account(File(dir, "sharer"), origin, "uitest-sharer-${randomHex(6)}@example.org", sharerPass.path, card0)

    // The invite: a register link of the test account (never printed: it is a capability), and the second account's enrolment.
    val link = step(device + listOf("link", "create", "--kind", "register", "--name", "UI test"), "the test account's invite was refused")
        .lines().lastOrNull { it.isNotBlank() }?.trim() ?: throw Stopped("andvari-cli printed no invite")
    step(sharer + listOf("enrol", "-", "--name", "UI test sharer", "--kit-out", File(dir, "sharer-kit.txt").path), "the second account's enrolment was refused", link)

    // The two accounts are contacts now: each side reads its code, and the sharer types the test account's.
    val answers = rows(step(device + listOf("link", "answers", "--json"), "the invite's answer was not processed"), "the invite's answer")
    val sharerId = answers.singleOrNull { it.text("outcome") == "connected" }?.text("userId")
        ?: throw Stopped("the invite's answer did not connect the two accounts")
    val testId = rows(step(sharer + listOf("contacts", "--json"), "the second account's contacts could not be read"), "the contacts")
        .singleOrNull()?.text("userId") ?: throw Stopped("the second account does not hold the test account as its one contact")
    val testCode = contactCode(device, sharerId, "the test account's code")
    val sharerCode = contactCode(sharer, testId, "the second account's code")
    step(sharer + listOf("link", "compare", testId, "--code", testCode), "the second account's comparison of the codes failed")

    // The vault, its one login, and the test account added as a reader.
    step(sharer + listOf("vault", "create", vaultName), "the vault $vaultName was not created")
    val login = ItemDoc(type = "login", name = itemName, login = LoginData("uitest-friend", randomHex(12), listOf("https://shared.example.com/")))
    step(sharer + listOf("item", "put", vaultName), "the login $itemName was not stored", Json.encodeToJsonElement(ItemDoc.serializer(), login).toString())
    step(sharer + listOf("vault", "add", vaultName, testId, "--role", "reader"), "the test account was not added to $vaultName")
    val vaultId = sharedVaults(sharer, vaultName).singleOrNull() ?: throw Stopped("the second account does not hold one vault $vaultName")

    beforeAccept()

    // The acceptance on another device of the test account: the sharer's code typed first, as the tool asks for it.
    step(device + listOf("link", "compare", sharerId, "--code", sharerCode), "the test account's comparison of the codes failed")
    step(device + listOf("vault", "incoming", vaultId, "--accept"), "the test account did not accept $vaultName")
    if (vaultId !in sharedVaults(device, vaultName)) throw Stopped("the test account does not hold $vaultName after accepting it")
    val names = rows(step(device + listOf("item", "list", vaultId, "--json"), "$vaultName could not be read"), "the items")
        .mapNotNull { (it["doc"] as? JsonObject)?.text("name") }
    if (names != listOf(itemName)) throw Stopped("$vaultName does not hold the one login $itemName")
    println("shared read-only: $vaultName with $itemName")
}

/** The record of the connect link made for [email] at [origin]: a folder whose name is a hash of the two and nothing else. */
private fun linkRecord(state: File, origin: String, email: String): File {
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest("connect-link\n$origin\n$email".toByteArray(Charsets.UTF_8))
    return File(state, "link-" + digest.joinToString("") { "%02x".format(it) })
}

/** Whether [origin]'s host is 127.0.0.1, ::1 or localhost: a server that only the machine it runs on can reach. */
private fun onLoopback(origin: String): Boolean {
    val host = runCatching { java.net.URI(origin).host }.getOrNull()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
    return host == "127.0.0.1" || host == "::1" || host == "localhost"
}

/**
 * `connect-link make <link file>`: a second account, enrolled with a register link the test account's [device] makes,
 * makes a connect link that lasts an hour, and [linkFile] receives it, owner-only. The link is never printed: it is a
 * capability. It is made only on a loopback server ([onLoopback]); for any other origin nothing is sent. The two
 * accounts stay as the enrolment leaves them, with no codes compared. The second account's device, address and
 * password stay in the record [linkRecord] for `connect-link revoke`; a record already there is a link not revoked yet,
 * and then nothing new is made. A step that fails takes the record away again.
 */
private fun makeConnectLink(dir: File, device: List<String>, origin: String, email: String, card0: String, linkFile: File, state: File) {
    if (!onLoopback(origin)) throw Stopped("a connect link is made only on a loopback server (127.0.0.1, ::1 or localhost), not at $origin: nothing was sent")
    val record = linkRecord(state, origin, email)
    if (record.exists()) throw Stopped("a connect link made for $email is on record and not revoked yet: nothing new was made")
    try {
        val linkerEmail = "uitest-linker-${randomHex(6)}@example.org"
        val linkerPass = File(record, "pass")
        writeOwnerOnly(linkerPass, randomHex(24) + "\n")
        writeOwnerOnly(File(record, "email"), linkerEmail + "\n")
        val linker = account(File(record, "home"), origin, linkerEmail, linkerPass.path, card0)

        // The invite: a register link of the test account (never printed: it is a capability), and the second account's enrolment.
        val invite = step(device + listOf("link", "create", "--kind", "register", "--name", "UI test"), "the test account's invite was refused")
            .lines().lastOrNull { it.isNotBlank() }?.trim() ?: throw Stopped("andvari-cli printed no invite")
        step(linker + listOf("enrol", "-", "--name", "UI test linker", "--kit-out", File(dir, "linker-kit.txt").path), "the second account's enrolment was refused", invite)

        val link = step(linker + listOf("link", "create", "--kind", "connect", "--hours", "1", "--name", "UI test linker"), "the second account's connect link was refused")
            .lines().lastOrNull { it.isNotBlank() }?.trim() ?: throw Stopped("andvari-cli printed no connect link")
        if (!link.startsWith("https://") || !link.contains("/l#")) throw Stopped("andvari-cli printed no connect link")
        writeOwnerOnly(linkFile, link + "\n")
    } catch (e: Exception) {
        record.deleteRecursively()
        throw e
    }
    println("connect link made for $email by a second account, written to ${linkFile.path}")
}

/**
 * `connect-link revoke`: the connect link on record for [email] at [origin], revoked by the second account's own
 * device, which `make` kept; then the record goes. With no record (nothing made, or revoked already) it stops.
 */
private fun revokeConnectLink(origin: String, email: String, card0: String, state: File) {
    val record = linkRecord(state, origin, email)
    val linkerEmail = File(record, "email").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw Stopped("no connect link made for $email is on record")
    val linker = account(File(record, "home"), origin, linkerEmail, File(record, "pass").path, card0)
    val ids = rows(step(linker + listOf("link", "list", "--json"), "the second account's links could not be read"), "the second account's links")
        .filter { it.text("kind") == "connect" }
        .mapNotNull { it.text("linkId") }
    if (ids.isEmpty()) throw Stopped("the second account holds no connect link to revoke")
    for (id in ids) step(linker + listOf("link", "revoke", id), "the connect link was not revoked")
    record.deleteRecursively()
    println("connect link revoked for $email")
}

/** The JSON boolean [key] of a row andvari-cli printed, or null. */
private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/** The options of a new device of [email]'s account at home in [dir], whose password file is this run's own. */
private fun newDevice(dir: File, origin: String, email: String, given: String, card0: String): List<String> {
    // andvari-cli reads a password only from a file: this run's folder is its user's alone.
    val passFile = File(dir, "account-pass").also { it.writeText(given + "\n") }
    return account(File(dir, "device"), origin, email, passFile.path, card0)
}

/**
 * `app-device revoke`: the signed-in iPhone devices of the test account [email] (platform [WirePlatform.IOS]), which
 * are the app's, revoked from a new device of the account (`andvari-cli account devices`, then `account revoke-device`
 * for each), so that the server ends their sessions. Every other device stays signed in: the new device itself, and
 * the command-line devices that earlier calls of this tool left behind, which can be many (each revocation proves the
 * password again). A device that is not signed in is left as it is: the server's list keeps a revoked device, and
 * andvari-cli's list tells it from a signed-out one in no field. Only on a loopback server ([onLoopback]); for any
 * other origin nothing is sent. No device's id or name is printed, only how many were revoked. With no signed-in
 * iPhone device it stops, for the call ended nothing.
 */
private fun revokeOtherDevices(origin: String, email: String, given: String, card0: String) {
    if (!onLoopback(origin)) throw Stopped("devices are revoked only on a loopback server (127.0.0.1, ::1 or localhost), not at $origin: nothing was sent")
    val revoked = inWorkDir { dir ->
        val device = newDevice(dir, origin, email, given, card0)
        val listed = rows(step(device + listOf("account", "devices", "--json"), "the devices of $email could not be read"), "the devices")
        // This device is known by the server's own mark, and never revoked (andvari-cli refuses it as well).
        if (listed.count { it.flag("current") == true } != 1) throw Stopped("the list of the devices of $email does not mark this device once: nothing was revoked")
        val iphones = listed.filter { it.flag("current") == false && it.flag("live") == true && it.text("platform") == WirePlatform.IOS }
            .map { it.text("deviceId") ?: throw Stopped("the list of the devices of $email holds a device with no id: nothing was revoked") }
        if (iphones.isEmpty()) throw Stopped("no signed-in iPhone device of $email to revoke: nothing was revoked")
        iphones.forEachIndexed { done, id ->
            step(device + listOf("account", "revoke-device", id), "a device of $email was not revoked, after $done of ${iphones.size}")
        }
        iphones.size
    }
    println("revoked $revoked device" + if (revoked == 1) "" else "s")
}

/**
 * `item delete <name>`: the one item named exactly [name] among the test account's own items (its personal vault),
 * found and deleted from a new device of the account (`andvari-cli item list personal`, then `item delete`). With no
 * item of that name, or more than one, nothing is deleted. Only on a loopback server ([onLoopback]); for any other
 * origin nothing is sent.
 */
private fun deleteItemByName(origin: String, email: String, given: String, card0: String, name: String) {
    if (!onLoopback(origin)) throw Stopped("an item is deleted only on a loopback server (127.0.0.1, ::1 or localhost), not at $origin: nothing was sent")
    inWorkDir { dir ->
        val device = newDevice(dir, origin, email, given, card0)
        val ids = rows(step(device + listOf("item", "list", "personal", "--json"), "the items of $email could not be read"), "the items")
            .filter { (it["doc"] as? JsonObject)?.text("name") == name }
            .map { it.text("itemId") ?: throw Stopped("andvari-cli listed an item named $name with no id: nothing was deleted") }
        if (ids.size != 1) {
            throw Stopped(if (ids.isEmpty()) "no item named $name among the items of $email: nothing was deleted" else "$name names ${ids.size} items of $email: none was deleted")
        }
        step(device + listOf("item", "delete", "personal", ids[0]), "the item $name was not deleted")
    }
    println("item deleted: $name")
}

private fun usage(): Nothing {
    System.err.println(
        "usage: uitest-seed seed <origin> <setup output> <email> <password file> <https site> <http site> [<throwaway email> <throwaway password file>] | " +
            "verify <origin> <email> <password file> <name>... | sign-in <origin> <email> <password file>",
    )
    exitProcess(2)
}

private fun fail(why: String): Nothing {
    System.err.println("uitest-seed: $why")
    exitProcess(1)
}

/** RFC 6238's test secret, so anyone can check a code the tests show. */
private const val TOTP = "otpauth://totp/andvari-uitest?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&algorithm=SHA1&digits=6&period=30"

/** The test account's items: what AndvariUITests' `Fixture` expects. */
private fun items(site: String, httpSite: String) = listOf(
    ItemDoc(type = "login", name = "UITest Site", favorite = true, login = LoginData("alice", "alice-Passw0rd-site", listOf("$site/"), TOTP)),
    ItemDoc(type = "login", name = "UITest Site second", login = LoginData("alice.second", "second-Passw0rd-site", listOf("$site/login.html"))),
    ItemDoc(type = "login", name = "UITest Plain HTTP", login = LoginData("bob", "bob-Passw0rd-http", listOf("$httpSite/"))),
    ItemDoc(type = "login", name = "Example Mail", login = LoginData("carol@example.com", "carol-Passw0rd-mail", listOf("https://mail.example.com"), TOTP)),
    ItemDoc(type = "login", name = "No Address", login = LoginData("dave", "dave-Passw0rd-none")),
    // A website with a name before its host, which the app does not open, on a host no other test's page offers.
    ItemDoc(type = "login", name = "UITest Website With A Name", login = LoginData("tom", "tom-Passw0rd-named", listOf("https://tom@refused-uitest.test/sign-in"))),
    ItemDoc(type = "note", name = "UITest Note", notes = "A note the tests open."),
    // The industry's test number: it passes the check digit and belongs to no one.
    ItemDoc(type = "card", name = "UITest Card", card = CardData(cardholderName = "UI Test", number = "4111111111111111", expMonth = "12", expYear = "2031", securityCode = "123")),
)

private class Ran(val code: Int, val out: String)

/**
 * One run of andvari-cli in this process: [args], at most one line of standard input ([input]), and no environment
 * of its own (the password comes from `--password-file`). Its result lines are captured; its notes go to standard error.
 */
private fun cli(args: List<String>, input: String? = null): Ran {
    val buffer = ByteArrayOutputStream()
    var given = input == null
    val code = Cli.run(args, PrintStream(buffer, true, Charsets.UTF_8), env = { null }, stdin = {
        if (given) null else { given = true; input }
    })
    return Ran(code, buffer.toString(Charsets.UTF_8))
}

/** The options every run for one account takes: its device's home, the server, the account and the Trust Gate's card. */
private fun account(home: File, origin: String, email: String, passwordFile: String, card0: String) = listOf(
    "--home", home.path, "--origin", origin, "--email", email, "--password-file", passwordFile,
    "--trust-card", card0, "--device-name", "uitest-seed",
)

/** A folder for this run's device homes and kits, owner-only, removed when [block] ends. */
private fun <T> inWorkDir(block: (File) -> T): T {
    val dir = Files.createTempDirectory("uitest-seed").toFile()
    try {
        return block(dir)
    } finally {
        dir.deleteRecursively()
    }
}

private fun card0FromEnvironment(): String =
    System.getenv("UITEST_CARD0")?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
        ?: fail("UITEST_CARD0 must hold the server's card 0 hash (64 hex digits)")

private fun seed(origin: String, setupOutput: File, email: String, passwordFile: String, site: String, httpSite: String, throwaway: Pair<String, String>?) {
    val setup = runCatching { Json.parseToJsonElement(setupOutput.readText()).jsonObject }.getOrNull()
        ?: fail("${setupOutput.path} is not the JSON object andvari setup --test prints")
    if (setup["origin"]?.jsonPrimitive?.content != origin) fail("${setupOutput.path} is the setup of another origin than $origin")
    val card0 = setup["card0Hash"]?.jsonPrimitive?.content ?: fail("${setupOutput.path} names no card 0: the test operator was not enrolled")
    val links = setup["enrolLinks"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    val needed = if (throwaway == null) 1 else 2
    if (links.size < needed) fail("${setupOutput.path} holds ${links.size} enrol links; $needed are needed (andvari setup --test --enrol 2)")
    val docs = items(site, httpSite)
    inWorkDir { dir ->
        val home = File(dir, "account")
        enrol(dir, home, origin, card0, links[0], email, passwordFile, "UI test")
        for (doc in docs) {
            val json = Json.encodeToJsonElement(ItemDoc.serializer(), doc).toString()
            val r = cli(account(home, origin, email, passwordFile, card0) + listOf("item", "put", "personal"), json)
            if (r.code != 0) fail("${doc.name} was not stored for $email (andvari-cli exit ${r.code})")
        }
        println("seeded ${docs.size} items for $email at $origin")
        if (throwaway != null) {
            val (throwawayEmail, throwawayPasswordFile) = throwaway
            enrol(dir, File(dir, "throwaway"), origin, card0, links[1], throwawayEmail, throwawayPasswordFile, "UI test throwaway")
            println("seeded a throwaway account $throwawayEmail at $origin")
        }
    }
}

/** `andvari-cli enrol -` with the link on standard input; the kit is written into [dir] and confirmed from there. */
private fun enrol(dir: File, home: File, origin: String, card0: String, link: String, email: String, passwordFile: String, name: String) {
    val kit = File(dir, "${home.name}-kit.txt")
    val r = cli(account(home, origin, email, passwordFile, card0) + listOf("enrol", "-", "--name", name, "--kit-out", kit.path), link)
    if (r.code != 0) fail("the enrolment of $email was refused (andvari-cli exit ${r.code})")
    print(r.out)
}

private fun verify(origin: String, email: String, passwordFile: String, names: List<String>) {
    if (names.isEmpty() || names.any { it.isBlank() }) fail("verify needs the name of every item to look for")
    if (names.toSet().size != names.size) fail("verify was given a name twice")
    val card0 = card0FromEnvironment()
    val found = inWorkDir { dir ->
        val r = cli(account(File(dir, "device"), origin, email, passwordFile, card0) + listOf("item", "list", "personal", "--json"))
        if (r.code != 0) fail("the sign-in of $email as a new device, or the reading of its vault, was refused (andvari-cli exit ${r.code})")
        val rows = runCatching { Json.parseToJsonElement(r.out).jsonArray }.getOrNull() ?: fail("andvari-cli item list printed no JSON list")
        rows.mapNotNull { ((it as? JsonObject)?.get("doc") as? JsonObject)?.get("name") as? JsonPrimitive }.map { it.content }
    }
    println("found for $email: ${found.joinToString(", ").ifEmpty { "no item" }}")
    val missing = names.filter { it !in found }
    if (missing.isNotEmpty()) fail("missing for $email: ${missing.joinToString(", ")}")
    // The account holds exactly the items asked for: none twice, and none beside them.
    val twice = names.filter { name -> found.count { it == name } > 1 }
    if (twice.isNotEmpty()) fail("stored more than once for $email: ${twice.joinToString(", ")}")
    val beside = found.filter { it !in names }
    if (beside.isNotEmpty()) fail("stored for $email but not asked for: ${beside.joinToString(", ")}")
    println("verified ${names.size} items for $email at $origin")
}

private fun signIn(origin: String, email: String, passwordFile: String) {
    val card0 = card0FromEnvironment()
    inWorkDir { dir ->
        val r = cli(account(File(dir, "device"), origin, email, passwordFile, card0) + listOf("sign-in"))
        if (r.code != 0) fail("the sign-in of $email as a new device was refused (andvari-cli exit ${r.code})")
    }
    println("signed in: $email at $origin")
}
