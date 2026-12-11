package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A login's passkey stays in the personal vault, at the command line too: `item put` of a login holding a passkey into
 * any other vault is refused before anything is stored, for a new item and for a change under its id; the account's own
 * passkey, back in the personal vault from its own backup, stays there, and `item get` prints the whole item. A value
 * where a passkey goes that is no well-typed record is
 * no passkey: it is stored as an unknown key.
 */
class PasskeyStaysPersonalPutTest {
    private val refusal =
        "This login has a passkey, and passkeys stay in your personal vault, so it wasn't stored. Store it in your personal vault (andvari-cli item put personal), or take login.passkey out of it first."

    private val key = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e"
    private val record =
        """{"credentialId":"X1yz3kOC7zdKePj0iIWgVA","rpId":"example.com","userHandle":"UsDL98hOkjE","userName":"sam","alg":-7,"privateKey":"$key","createdAt":1764979200000}"""

    private fun login(passkey: String) = """{"type":"login","name":"Shed","login":{"username":"sam","passkey":$passkey}}"""

    private fun stdin(text: String) = CliRun.lines(text)

    private fun storedId(out: String): String = Regex("stored (\\S+) \\(").find(out)?.groupValues?.get(1) ?: error("no item id in: $out")

    private fun ids(w: CliWorld, home: java.io.File, vault: String): List<String> =
        w.run(home, "item", "list", vault).ok().lines().filter { it.isNotBlank() }.map { it.trim().substringBefore(' ') }

    @Test fun aLoginWithAPasskeyIsRefusedIntoASharedVaultAndStoredInThePersonalOne() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("passkeyput@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())

            val refused = w.run(me, "item", "put", v, stdin = stdin(login(record)))
            assertNotEquals(0, refused.code, refused.out + refused.err)
            assertTrue(refused.err.contains(refusal), refused.err)
            assertEquals(emptyList(), ids(w, me, v), "nothing was stored")

            // The record reaches the personal vault as the account's own: a restore of a backup this account made.
            val kit = w.kit("passkeyput@example.org").readLines().first { it.startsWith("andvari recovery kit for account ") }
            val own = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = w.s.origin, userId = w.userId("passkeyput@example.org"),
                identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim(),
                vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
                items = listOf(PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shed", PlantedFiles.record("example.com", key))),
            )
            val file = RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(own, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee931"))
            w.run(me, "restore", "--backup", file.path, env = { RestoreFiles.env[it] }).ok()
            val id = w.run(me, "item", "list", "personal").ok().lines().single { it.contains("Shed") }.trim().substringBefore(' ')
            val got = Json.parseToJsonElement(w.run(me, "item", "get", "personal", id).ok().trim()).jsonObject
            val pk = got["login"]!!.jsonObject["passkey"]!!.jsonObject
            assertEquals(key, pk["privateKey"]!!.jsonPrimitive.content, "item get prints the whole item")
        }
    }

    @Test fun aNoteHoldingAWellTypedRecordIsRefusedIntoASharedVaultToo() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("passkeynote@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            val note = """{"type":"note","name":"Shed","notes":"n-a1","login":{"passkey":$record}}"""

            val refused = w.run(me, "item", "put", v, stdin = stdin(note))
            assertNotEquals(0, refused.code, refused.out + refused.err)
            assertTrue(refused.err.contains(refusal), refused.err)
            assertEquals(emptyList(), ids(w, me, v), "nothing was stored")
        }
    }

    @Test fun anIntegerWrittenWithAFractionOrAnExponentCountsAsThatInteger() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("passkeyint@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            val written = listOf(
                record.replace("\"alg\":-7", "\"alg\":-7.0"),
                record.replace("\"alg\":-7", "\"alg\":-7e0"),
                record.replace("1764979200000", "1764979200000.0"),
                record.replace("1764979200000", "1.7649792E12"),
            )
            for (each in written) {
                val refused = w.run(me, "item", "put", v, stdin = stdin(login(each)))
                assertNotEquals(0, refused.code, each + refused.out + refused.err)
                assertTrue(refused.err.contains(refusal), refused.err)
            }
            assertEquals(emptyList(), ids(w, me, v), "nothing was stored")

            val half = record.replace("\"alg\":-7", "\"alg\":-7.5")
            val halfId = storedId(w.run(me, "item", "put", v, stdin = stdin(login(half))).ok())
            val got = Json.parseToJsonElement(w.run(me, "item", "get", v, halfId).ok().trim()).jsonObject
            assertEquals(Json.parseToJsonElement(half), got["login"]!!.jsonObject["passkey"], "a number with a fraction is no integer")
        }
    }

    @Test fun aChangeUnderItsIdIsRefusedTooAndAnOddValueIsNoPasskey() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("passkeyedit@example.org")
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            val id = storedId(w.run(me, "item", "put", v, stdin = stdin("""{"type":"login","name":"Shed","login":{"username":"sam"}}""")).ok())

            val refused = w.run(me, "item", "put", v, "--id", id, stdin = stdin(login(record)))
            assertNotEquals(0, refused.code, refused.out + refused.err)
            assertTrue(refused.err.contains(refusal), refused.err)
            val kept = Json.parseToJsonElement(w.run(me, "item", "get", v, id).ok().trim()).jsonObject
            assertEquals(null, kept["login"]!!.jsonObject["passkey"], "the item is as it was")

            for (odd in listOf("\"X1yz3kOC7zdKePj0iIWgVA\"", record.replace("\"alg\":-7", "\"alg\":\"-7\""), record.replace("1764979200000", "9007199254740992"))) {
                val oddId = storedId(w.run(me, "item", "put", v, stdin = stdin(login(odd))).ok())
                val got = Json.parseToJsonElement(w.run(me, "item", "get", v, oddId).ok().trim()).jsonObject
                assertEquals(Json.parseToJsonElement(odd), got["login"]!!.jsonObject["passkey"], "an odd value is stored as written")
            }
        }
    }
}
