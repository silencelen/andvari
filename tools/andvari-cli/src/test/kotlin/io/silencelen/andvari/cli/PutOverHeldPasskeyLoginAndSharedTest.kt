package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli item put --id <item>` over an item that holds a passkey record (spec 08 §6, §10):
 * - a `login` that is no object (a text, or null) is refused as a bad item, and the item stays as it is;
 * - into a shared vault, whatever is put under `login.passkey` (nothing at all, null, a text, a record with a part
 *   missing) keeps the record the item holds, byte for byte, the rest of the change is stored, and the line that the
 *   item keeps its passkey is printed.
 */
class PutOverHeldPasskeyLoginAndSharedTest {
    private val own = PlantedFiles.OWN_KEY
    private val personal = BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")
    private val family = BackupVault(RestoreFiles.FAMILY, "shared", "Family", "owner")

    /** The approved words for a passkey the item keeps (`{0}` the site). */
    private val kept = "The item keeps its passkey for {0}, unchanged."

    private fun get(w: CliWorld, home: File, vault: String, id: String): JsonObject =
        Json.parseToJsonElement(w.run(home, "item", "get", vault, id).ok().trim()).jsonObject

    /**
     * [email]'s account at [me] with Shop holding a passkey of its own, put there by a restore of the account's own
     * backup: in the personal vault, or in the shared vault Family when [shared]. Answers the vault as `item` takes it
     * and Shop's id.
     */
    private fun withOwnPasskey(w: CliWorld, me: File, email: String, shared: Boolean): Pair<String, String> {
        val kit = w.kit(email).readLines().first { it.startsWith("andvari recovery kit for account ") }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = w.s.origin, userId = w.userId(email),
            identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim(),
            vaults = if (shared) listOf(personal, family) else listOf(personal),
            items = listOf(PlantedFiles.login(1, if (shared) RestoreFiles.FAMILY else RestoreFiles.PERSONAL, "Shop", PlantedFiles.record("shop.example", own))),
        )
        val file = RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(p, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee971"))
        w.run(me, "restore", "--backup", file.path, *(if (shared) arrayOf("--vaults", "all") else emptyArray()), env = { RestoreFiles.env[it] }).ok()
        val vault = if (!shared) "personal" else
            Json.parseToJsonElement(w.run(me, "vault", "list", "--json").ok()).jsonArray.map { it.jsonObject }
                .single { it["kind"]?.jsonPrimitive?.content == "shared" }["vaultId"]!!.jsonPrimitive.content
        val id = w.run(me, "item", "list", vault).ok().lines().single { it.contains("Shop") }.trim().substringBefore(' ')
        assertEquals(own, get(w, me, vault, id)["login"]!!.jsonObject["passkey"]?.jsonObject?.get("privateKey")?.jsonPrimitive?.content)
        return vault to id
    }

    /**
     * A fresh account holding Shop with its own passkey in the personal vault; the item as `item get` gives it, with
     * [login] in place of its login, is put back under Shop's id. Checks: the put is refused as a bad item, and Shop is
     * as it was, its record and its password too.
     */
    private fun refused(email: String, login: JsonElement) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account(email)
            val (vault, id) = withOwnPasskey(w, me, email, shared = false)
            val before = get(w, me, vault, id)
            val text = JsonObject(before + ("login" to login)).toString()
            val run = w.run(me, "item", "put", vault, "--id", id, stdin = CliRun.lines(text))
            assertTrue(run.code != 0, "the put is refused: ${run.out}${run.err}")
            assertTrue(run.err.contains("not stored: bad_item"), "refused as a bad item: ${run.err}")
            assertEquals(before, get(w, me, vault, id), "the item is as it was, its passkey too")
        }
    }

    @Test fun aLoginThatIsText_overAHeldPasskey_isRefusedAsABadItem() = refused("putlogintext@example.org", JsonPrimitive("text"))

    @Test fun aLoginThatIsNull_overAHeldPasskey_isRefusedAsABadItem() = refused("putloginnull@example.org", JsonNull)

    /**
     * A fresh account holding Shop with its own passkey in a shared vault; the item as `item get` gives it, with a new
     * password and its login changed by [change], is put back under Shop's id. Checks: the command ends as a stored item
     * does; the item keeps the record it held, unchanged, the private key byte for byte; the password of the change is
     * stored; the line that the item keeps its passkey is printed, for Shop's site, and the line for a passkey not saved
     * is not.
     */
    private fun sharedKeeps(email: String, password: String, change: (JsonObject) -> JsonObject) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account(email)
            val (vault, id) = withOwnPasskey(w, me, email, shared = true)
            val doc = get(w, me, vault, id)
            val l = doc["login"]!!.jsonObject
            val before = l["passkey"]!!.jsonObject
            val text = JsonObject(doc + ("login" to change(JsonObject(l + ("password" to JsonPrimitive(password)))))).toString()
            val run = w.run(me, "item", "put", vault, "--id", id, stdin = CliRun.lines(text))
            assertEquals(0, run.code, run.out + run.err)
            val after = get(w, me, vault, id)["login"]!!.jsonObject
            assertEquals(before, after["passkey"], "the item keeps the record it holds, unchanged: ${run.out}")
            assertEquals(own, after["passkey"]!!.jsonObject["privateKey"]?.jsonPrimitive?.content, "the private key byte for byte")
            assertEquals(password, after["password"]?.jsonPrimitive?.content, "the rest of the change is stored")
            val line = fill(kept, "shop.example")
            assertTrue(run.out.lines().any { it.trim() == line }, "the line is printed: ${run.out}${run.err}")
            val leftOut = PasskeyBoundary.PUT_LEFT_OUT.substringBefore("{0}")
            assertTrue((run.out + run.err).lines().none { it.trim().startsWith(leftOut) }, "the line for a passkey not saved is not printed: ${run.out}${run.err}")
        }
    }

    @Test fun intoASharedVault_noPasskeyAtAll_keepsTheStoredRecord() =
        sharedKeeps("sharedabsent@example.org", "pw-shared-absent") { l -> JsonObject(l - "passkey") }

    @Test fun intoASharedVault_aNullPasskey_keepsTheStoredRecord() =
        sharedKeeps("sharednull@example.org", "pw-shared-null") { l -> JsonObject(l + ("passkey" to JsonNull)) }

    @Test fun intoASharedVault_aTextInPlaceOfTheRecord_keepsTheStoredRecord() =
        sharedKeeps("sharedtext@example.org", "pw-shared-text") { l -> JsonObject(l + ("passkey" to JsonPrimitive("my passkey"))) }

    @Test fun intoASharedVault_aRecordWithoutItsPrivateKey_keepsTheStoredRecord() =
        sharedKeeps("sharednokey@example.org", "pw-shared-nokey") { l ->
            JsonObject(l + ("passkey" to JsonObject(l["passkey"]!!.jsonObject - "privateKey")))
        }
}
