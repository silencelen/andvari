package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli item put personal --id <item>` over an item that holds the person's own passkey, with anything else under
 * `login.passkey`: a record with a part missing, a part of the wrong type, or an extra part, a text or a number in
 * place of the record, or no value at all (taken out, or null). The item keeps the record it holds, byte for byte, the
 * rest of the change is stored, and the command prints the line that the item keeps its passkey (spec 08 §10). The tool
 * has no command that takes a passkey off an item, so no edit loses one.
 */
class PutKeepsHeldPasskeyWhateverIsPutTest {
    private val own = PlantedFiles.OWN_KEY

    /** The approved words for a passkey the item keeps (`{0}` the site). */
    private val kept = "The item keeps its passkey for {0}, unchanged."

    private fun get(w: CliWorld, home: File, id: String): JsonObject = Json.parseToJsonElement(w.run(home, "item", "get", "personal", id).ok().trim()).jsonObject

    /**
     * [email]'s account at [me] with Shop (personal) holding a passkey of its own, put there by a restore of the
     * account's own backup; answers Shop's id.
     */
    private fun withOwnPasskey(w: CliWorld, me: File, email: String): String {
        val kit = w.kit(email).readLines().first { it.startsWith("andvari recovery kit for account ") }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = w.s.origin, userId = w.userId(email),
            identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim(),
            vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
            items = listOf(PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shop", PlantedFiles.record("shop.example", own))),
        )
        val file = RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(p, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee941"))
        w.run(me, "restore", "--backup", file.path, env = { RestoreFiles.env[it] }).ok()
        val id = w.run(me, "item", "list", "personal").ok().lines().single { it.contains("Shop") }.trim().substringBefore(' ')
        assertEquals(own, get(w, me, id)["login"]!!.jsonObject["passkey"]?.jsonObject?.get("privateKey")?.jsonPrimitive?.content)
        return id
    }

    /**
     * A fresh account holding Shop with its own passkey; the item as `item get` gives it, with a new password and its
     * login changed by [change], is put back under Shop's id. Checks: the command ends as a stored item does; the item
     * keeps the record it held, unchanged, the private key byte for byte; the password of the change is stored; the line
     * that the item keeps its passkey is printed, for Shop's site, and the line for a passkey not saved is not.
     */
    private fun putKeeps(email: String, password: String, change: (JsonObject) -> JsonObject) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val doc = get(w, me, id)
            val l = doc["login"]!!.jsonObject
            val before = l["passkey"]!!.jsonObject
            val text = JsonObject(doc + ("login" to change(JsonObject(l + ("password" to JsonPrimitive(password)))))).toString()
            val run = w.run(me, "item", "put", "personal", "--id", id, stdin = CliRun.lines(text))
            assertEquals(0, run.code, run.out + run.err)
            val after = get(w, me, id)["login"]!!.jsonObject
            assertEquals(before, after["passkey"], "the item keeps the record it holds, unchanged: ${run.out}")
            assertEquals(own, after["passkey"]!!.jsonObject["privateKey"]?.jsonPrimitive?.content, "the private key byte for byte")
            assertEquals(password, after["password"]?.jsonPrimitive?.content, "the rest of the change is stored")
            val line = fill(kept, "shop.example")
            assertTrue(run.out.lines().any { it.trim() == line }, "the line is printed: ${run.out}${run.err}")
            val leftOut = PasskeyBoundary.PUT_LEFT_OUT.substringBefore("{0}")
            assertTrue((run.out + run.err).lines().none { it.trim().startsWith(leftOut) }, "the line for a passkey not saved is not printed: ${run.out}${run.err}")
        }
    }

    /** [login] with its passkey record changed by [change]. */
    private fun record(login: JsonObject, change: (JsonObject) -> JsonObject): JsonObject =
        JsonObject(login + ("passkey" to change(login["passkey"]!!.jsonObject)))

    @Test fun aRecordWithoutItsPrivateKey_keepsTheStoredRecord() =
        putKeeps("putnokey@example.org", "pw-nokey") { l -> record(l) { JsonObject(it - "privateKey") } }

    @Test fun aRecordWhoseCreatedAtIsText_keepsTheStoredRecord() =
        putKeeps("putcreatedtext@example.org", "pw-createdtext") { l ->
            record(l) { JsonObject(it + ("createdAt" to JsonPrimitive(it["createdAt"]!!.jsonPrimitive.content))) }
        }

    @Test fun aRecordWhoseDisplayNameIsANumber_keepsTheStoredRecord() =
        putKeeps("putdisplaynumber@example.org", "pw-displaynumber") { l -> record(l) { JsonObject(it + ("userDisplayName" to JsonPrimitive(7))) } }

    @Test fun noPasskeyAtAll_keepsTheStoredRecord() =
        putKeeps("putabsent@example.org", "pw-absent") { l -> JsonObject(l - "passkey") }

    @Test fun aNullPasskey_keepsTheStoredRecord() =
        putKeeps("putnull@example.org", "pw-null") { l -> JsonObject(l + ("passkey" to JsonNull)) }

    @Test fun aTextInPlaceOfTheRecord_keepsTheStoredRecord() =
        putKeeps("puttext@example.org", "pw-text") { l -> JsonObject(l + ("passkey" to JsonPrimitive("my passkey"))) }

    @Test fun aNumberInPlaceOfTheRecord_keepsTheStoredRecord() =
        putKeeps("putwholenumber@example.org", "pw-wholenumber") { l -> JsonObject(l + ("passkey" to JsonPrimitive(7))) }

    @Test fun aRecordWithAnExtraPart_keepsTheStoredRecord() =
        putKeeps("putextra@example.org", "pw-extra") { l -> record(l) { JsonObject(it + ("x-extra" to JsonPrimitive("more"))) } }
}
