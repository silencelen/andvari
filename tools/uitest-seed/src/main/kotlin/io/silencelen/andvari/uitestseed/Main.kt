package io.silencelen.andvari.uitestseed

import io.silencelen.andvari.cli.Cli
import io.silencelen.andvari.cli.useOwnLogging
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * A password is only ever read from a file, never taken as an argument.
 *
 *   seed <origin> <setup output> <email> <password file> <https site origin> <http site origin>
 *        [<throwaway email> <throwaway password file>]
 *                     enrol the test account with the first enrol link of setup's output and save its seven items;
 *                     with the last two, enrol a second, empty account with the second link, for a test to delete
 *   verify <origin> <email> <password file> <name>...
 *                     sign in as a new device, read the personal vault, print the names found, and exit 0 only when
 *                     every given name is there
 *   sign-in <origin> <email> <password file>
 *                     sign in as a new device; exit 0 only when the server lets the account in
 *   vault ..., share ...
 *                     not rebuilt for this server: they exit 3
 *
 * `verify` and `sign-in` pass the Trust Gate with the card 0 hash in UITEST_CARD0. Nothing here is a backdoor: the
 * server is unmodified and every call is one the command-line tool makes.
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
        "vault", "share" -> {
            System.err.println("uitest-seed: ${args[0]} is not rebuilt for this server yet")
            exitProcess(3)
        }
        else -> usage()
    }
    // The HTTP client's threads are not daemons.
    exitProcess(0)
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
