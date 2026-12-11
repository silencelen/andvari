package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli item put personal --id <item>` over an item that holds the person's own passkey, with a passkey part that
 * differs from the stored record in any way (a changed display name or site name, a number another tool wrote another
 * way): the item keeps the record it holds, the private key byte for byte, the rest of the change is stored, and the
 * command prints the line it prints for a passkey it did not save, or, for the same record written another way, the line
 * that the item keeps its passkey (spec 08 §10). Nothing of the person's own passkey is lost by an edit.
 */
class PutKeepsHeldPasskeyTest {
    private val own = PlantedFiles.OWN_KEY

    private fun stdin(text: String) = CliRun.lines(text)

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
        val file = RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(p, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee921"))
        w.run(me, "restore", "--backup", file.path, env = { RestoreFiles.env[it] }).ok()
        val id = w.run(me, "item", "list", "personal").ok().lines().single { it.contains("Shop") }.trim().substringBefore(' ')
        assertEquals(own, get(w, me, id)["login"]!!.jsonObject["passkey"]?.jsonObject?.get("privateKey")?.jsonPrimitive?.content)
        return id
    }

    /** [doc] with its login's password set to [password] and its passkey record changed by [change]. */
    private fun edited(doc: JsonObject, password: String, change: (JsonObject) -> JsonObject): JsonObject {
        val l = doc["login"]!!.jsonObject
        return JsonObject(doc + ("login" to JsonObject(l + mapOf("passkey" to change(l["passkey"]!!.jsonObject), "password" to JsonPrimitive(password)))))
    }

    /**
     * Puts [text] under [id] and checks: the command ends as a stored item does and prints [words] (the line for a
     * passkey it did not save, unless given) and not the other of the two lines; the item keeps [before], the record it held, unchanged; the password of the
     * change is stored.
     */
    private fun putKeeps(w: CliWorld, me: File, id: String, text: String, before: JsonObject, password: String, words: String = PasskeyBoundary.PUT_LEFT_OUT) {
        val run = w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(text))
        assertEquals(0, run.code, run.out + run.err)
        val line = fill(words, "shop.example")
        assertTrue(run.out.lines().any { it.trim() == line }, "the line is printed: ${run.out}${run.err}")
        val other = (if (words == PasskeyBoundary.PUT_KEPT) PasskeyBoundary.PUT_LEFT_OUT else PasskeyBoundary.PUT_KEPT).substringBefore("{0}")
        assertTrue((run.out + run.err).lines().none { it.trim().startsWith(other) }, "the other line is not printed: ${run.out}${run.err}")
        val after = get(w, me, id)["login"]!!.jsonObject
        assertEquals(before, after["passkey"], "the item keeps the record it holds, unchanged")
        assertEquals(own, after["passkey"]!!.jsonObject["privateKey"]?.jsonPrimitive?.content, "the private key byte for byte")
        assertEquals(password, after["password"]?.jsonPrimitive?.content, "the rest of the change is stored")
    }

    @Test fun anEditThatChangesOnlyTheDisplayName_keepsTheStoredKeyByteForByte() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "putdisplay@example.org"
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val doc = get(w, me, id)
            val before = doc["login"]!!.jsonObject["passkey"]!!.jsonObject
            val text = edited(doc, "pw-display") { JsonObject(it + ("userDisplayName" to JsonPrimitive("Sam Example"))) }.toString()
            putKeeps(w, me, id, text, before, "pw-display")
        }
    }

    @Test fun anEditThatChangesOnlyTheSiteName_keepsTheStoredKeyByteForByte() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "putrpname@example.org"
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val doc = get(w, me, id)
            val before = doc["login"]!!.jsonObject["passkey"]!!.jsonObject
            val text = edited(doc, "pw-rpname") { JsonObject(it + ("rpName" to JsonPrimitive("Shop Example"))) }.toString()
            putKeeps(w, me, id, text, before, "pw-rpname")
        }
    }

    @Test fun aNumberWrittenAnotherWay_keepsTheStoredKeyByteForByte() {
        // A tool between `item get` and `item put` may write 1764979200000 as 1.7649792E12: the same number, another text.
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "putnumber@example.org"
            val me = w.account(email)
            val id = withOwnPasskey(w, me, email)
            val doc = get(w, me, id)
            val before = doc["login"]!!.jsonObject["passkey"]!!.jsonObject
            val plain = edited(doc, "pw-number") { it }.toString()
            val text = plain.replace("\"createdAt\":1764979200000", "\"createdAt\":1.7649792E12")
            assertTrue(text != plain && text.contains("1.7649792E12"), "the number is written another way: $text")
            putKeeps(w, me, id, text, before, "pw-number", PasskeyBoundary.PUT_KEPT)
        }
    }
}
