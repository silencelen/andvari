package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `andvari-cli item put personal` is a road into the personal vault too, and the tool cannot tell where the JSON it reads
 * came from: `item get <shared vault> <item> | item put personal` hands it a passkey record a co-member planted, and a file
 * of JSON someone sent hands it one of anyone's. So, as a copy from a shared vault into the personal vault is written
 * without its record (spec 08 §10), a record the personal vault does not hold already is left out: the rest of the item
 * is stored, the command ends as a stored item does, and it names the passkey's site id, made safe as every printed line
 * is ([Shown.text]). A record the personal vault already holds for that item (the person's own, put back after an edit)
 * stays. A value under `login.passkey` that is no record at all is stored as written, as before.
 *
 * The wording of the line is not pinned: a printed line names the site id.
 */
class PasskeyIntoPersonalPutTest {
    private val planted = PlantedFiles.PLANTED_KEY
    private val own = PlantedFiles.OWN_KEY

    /** A site id a planter chose, with characters that must never reach a terminal as themselves. */
    private val plantedSite = "shop.example\u202Emoc.knab\u001B[2J"

    private fun record(rpId: String, key: String, userHandle: String = "UsDL98hOkjE") =
        """{"credentialId":"X1yz3kOC7zdKePj0iIWgVA","rpId":${JsonPrimitive(rpId)},"userHandle":"$userHandle","userName":"sam","alg":-7,"privateKey":"$key","createdAt":1764979200000}"""

    /** A whole login holding [passkey] (raw JSON), with every other kind of field and an unknown key at each level. */
    private fun login(passkey: String, password: String = "pw-shop") =
        """{"type":"login","name":"Shop","notes":"n-shop","x-kept":"kept","login":{"username":"sam","password":"$password","uris":["https://shop.example/"],"totp":"JBSWY3DPEHPK3PXP","x-login-kept":7,"passkey":$passkey}}"""

    private fun stdin(text: String) = CliRun.lines(text)

    private fun storedId(out: String): String = Regex("stored (\\S+) \\(").find(out)?.groupValues?.get(1) ?: error("no item id in: $out")

    private fun ids(w: CliWorld, home: File, vault: String): List<String> =
        w.run(home, "item", "list", vault).ok().lines().filter { it.isNotBlank() }.map { it.trim().substringBefore(' ') }

    private fun get(w: CliWorld, home: File, id: String): JsonObject = Json.parseToJsonElement(w.run(home, "item", "get", "personal", id).ok().trim()).jsonObject

    private fun noRawControl(out: String) {
        assertTrue(out.none { it == '\u001B' || it == '\u202E' }, "nothing raw reaches the terminal")
    }

    /** Some printed line names [site] as the tool shows it. */
    private fun named(run: CliRun, site: String) = (run.out + "\n" + run.err).lines().any { it.contains(Shown.text(site)) }

    /** Every field of the login but the passkey is stored as given. */
    private fun restStored(doc: JsonObject, password: String = "pw-shop") {
        val l = doc["login"]!!.jsonObject
        assertEquals("sam", l["username"]?.jsonPrimitive?.content)
        assertEquals(password, l["password"]?.jsonPrimitive?.content)
        assertEquals(listOf("https://shop.example/"), l["uris"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("JBSWY3DPEHPK3PXP", l["totp"]?.jsonPrimitive?.content)
        assertEquals("7", l["x-login-kept"]?.jsonPrimitive?.content)
        assertEquals("n-shop", doc["notes"]?.jsonPrimitive?.content)
        assertEquals("kept", doc["x-kept"]?.jsonPrimitive?.content)
    }

    @Test fun aPasskeyTheAccountDidNotMake_isLeftOutOfThePersonalVault_theRestIsStored_andTheSiteIsNamed() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("putplanted@example.org")
            val run = w.run(me, "item", "put", "personal", stdin = stdin(login(record(plantedSite, planted))))
            assertEquals(0, run.code, run.out + run.err)
            noRawControl(run.out + run.err)
            assertTrue(named(run, plantedSite), "the command names the passkey it left out: ${run.out}${run.err}")
            val stored = ids(w, me, "personal")
            assertEquals(listOf(storedId(run.out)), stored, "the item is stored once")
            val doc = get(w, me, stored.single())
            assertNull(doc["login"]!!.jsonObject["passkey"], "no passkey of another party lands in the personal vault")
            assertTrue(!doc.toString().contains(planted), "the planter's key is nowhere in the item")
            restStored(doc)
        }
    }

    @Test fun aChangeUnderAnItemsIdThatBringsAPasskey_storesTheChangeWithoutIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("putchange@example.org")
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin("""{"type":"login","name":"Shop","login":{"username":"sam","password":"old"}}""")).ok())
            val run = w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(login(record("shop.example", planted), password = "pw-new")))
            assertEquals(0, run.code, run.out + run.err)
            assertTrue(named(run, "shop.example"), "the command names the passkey it left out: ${run.out}${run.err}")
            val doc = get(w, me, id)
            assertNull(doc["login"]!!.jsonObject["passkey"])
            assertTrue(!doc.toString().contains(planted))
            restStored(doc, password = "pw-new")
            assertEquals(listOf(id), ids(w, me, "personal"), "no second item")
        }
    }

    @Test fun aRecordWithLooseNumbersOrUnderANote_isAPasskeyToo_andIsLeftOut() {
        // The tool's own boundary counts `-7.0`, `-7e0`, `1764979200000.0` and `1.7649792E12` as the integers they are, as
        // the web reads them; and the shared engine reads a record under `login` on every type of item.
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("putloose@example.org")
            val r = record("shop.example", planted)
            val loose = listOf(
                login(r.replace("\"alg\":-7", "\"alg\":-7.0")),
                login(r.replace("\"alg\":-7", "\"alg\":-7e0")),
                login(r.replace("1764979200000", "1764979200000.0")),
                login(r.replace("1764979200000", "1.7649792E12")),
                """{"type":"note","name":"Shed","notes":"n-a1","login":{"passkey":$r}}""",
            )
            for (each in loose) {
                val run = w.run(me, "item", "put", "personal", stdin = stdin(each))
                assertEquals(0, run.code, each + run.out + run.err)
                assertTrue(named(run, "shop.example"), "named: $each ${run.out}${run.err}")
            }
            val all = ids(w, me, "personal")
            assertEquals(loose.size, all.size, "each is stored once")
            for (id in all) assertTrue(!get(w, me, id).toString().contains(planted), "the planter's key is nowhere: $id")
        }
    }

    @Test fun control_aValueThatIsNoRecord_isStoredAsWritten() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("putodd@example.org")
            for (odd in listOf("\"X1yz3kOC7zdKePj0iIWgVA\"", record("shop.example", planted).replace("\"alg\":-7", "\"alg\":\"-7\""))) {
                val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(login(odd))).ok())
                assertEquals(Json.parseToJsonElement(odd), get(w, me, id)["login"]!!.jsonObject["passkey"], "a value that is no record is stored as written")
            }
        }
    }

    // ---- the account's own passkey ----

    /**
     * [email]'s account at [me] with Shop (personal) holding a passkey of its own, put there by a restore of a backup
     * marked as its writers mark it (its server, its user id, its account ID as its recovery kit names it); answers
     * Shop's id.
     */
    private fun withOwnPasskey(w: CliWorld, me: File, email: String): String {
        val fileId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeee911"
        val kit = w.kit(email).readLines().first { it.startsWith("andvari recovery kit for account ") }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = w.s.origin, userId = w.userId(email),
            identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim(),
            vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
            items = listOf(PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shop", PlantedFiles.record("shop.example", own))),
        )
        val file = RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(p, emptyList(), fileId))
        w.run(me, "restore", "--backup", file.path, env = { RestoreFiles.env[it] }).ok()
        val id = w.run(me, "item", "list", "personal").ok().lines().single { it.contains("Shop") }.trim().substringBefore(' ')
        val pk = get(w, me, id)["login"]!!.jsonObject["passkey"]?.jsonObject
        assertEquals(own, pk?.get("privateKey")?.jsonPrimitive?.content, "the account's own backup brings its own passkey back")
        return id
    }

    @Test fun control_theAccountsOwnPasskey_putBackUnderItsItemAfterAnEdit_isKept() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "putown@example.org"
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val edited = get(w, me, id).let { d ->
                JsonObject(d + ("login" to JsonObject(d["login"]!!.jsonObject + ("password" to JsonPrimitive("pw-edited")))))
            }
            w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(edited.toString())).ok()
            val after = get(w, me, id)["login"]!!.jsonObject
            assertEquals("pw-edited", after["password"]?.jsonPrimitive?.content)
            assertEquals(own, after["passkey"]?.jsonObject?.get("privateKey")?.jsonPrimitive?.content, "the account's own passkey stays with its item")
        }
    }

    @Test fun theAccountsOwnRecordWithThePlantersKeyAndUserHandle_isLeftOut() {
        // The same credential id and site as the person's own passkey, but the key and the account at the site are the
        // planter's: it is not the record the personal vault holds.
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "putswap@example.org"
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val swapped = get(w, me, id).let { d ->
                val l = d["login"]!!.jsonObject
                val pk = JsonObject(l["passkey"]!!.jsonObject + mapOf("privateKey" to JsonPrimitive(planted), "userHandle" to JsonPrimitive("cGxhbnRlcg")))
                JsonObject(d + ("login" to JsonObject(l + mapOf("passkey" to pk, "password" to JsonPrimitive("pw-swapped")))))
            }
            val run = w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(swapped.toString()))
            assertEquals(0, run.code, run.out + run.err)
            assertTrue(named(run, "shop.example"), "the command names the passkey it left out: ${run.out}${run.err}")
            val after = get(w, me, id)
            assertTrue(!after.toString().contains(planted), "the planter's key is nowhere in the item")
            assertEquals("pw-swapped", after["login"]!!.jsonObject["password"]?.jsonPrimitive?.content, "the rest of the change is stored")
        }
    }
}
