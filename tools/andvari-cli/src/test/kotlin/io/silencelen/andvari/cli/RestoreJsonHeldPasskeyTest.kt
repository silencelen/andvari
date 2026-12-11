package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `andvari-cli restore --json` of a backup of another account that brings two passkeys: one whose credential id the
 * personal vault already holds, and one it does not. The document's `incomingPasskeys` lists only the one the restore
 * brings in; the one it leaves out is listed under `alreadyHeldPasskeys` only, as the text lines say it. So in the
 * preview (`--dry-run`), and in both the preview and the restored part of a real run.
 */
class RestoreJsonHeldPasskeyTest {
    private val site = "shop.example"
    private val personal = BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { RestoreFiles.env[it] })

    /** One passkey as the document names it. */
    private fun passkey(n: Int, name: String, rpId: String) = buildJsonObject {
        put("itemId", JsonPrimitive(PlantedFiles.id(n))); put("name", JsonPrimitive(name)); put("rpId", JsonPrimitive(rpId))
    }

    /** [email]'s account with Shop (personal) holding its own passkey, from its own backup. */
    private fun withOwnPasskey(w: CliWorld, me: File, email: String) {
        val kit = w.kit(email).readLines().first { it.startsWith("andvari recovery kit for account ") }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = w.s.origin, userId = w.userId(email),
            identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim(), vaults = listOf(personal),
            items = listOf(PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shop", PlantedFiles.record(site, PlantedFiles.OWN_KEY))),
        )
        val fileId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeee961"
        assertEquals(0, restore(w, me, RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(p, emptyList(), fileId))).code)
    }

    private fun assertPasskeys(doc: JsonObject, incoming: JsonArray, held: JsonArray, where: String) {
        assertEquals(incoming, doc.getValue("incomingPasskeys").jsonArray, "$where: incomingPasskeys lists only the passkey brought in: $doc")
        assertEquals(held, doc.getValue("alreadyHeldPasskeys").jsonArray, "$where: alreadyHeldPasskeys lists the one left out: $doc")
    }

    @Test fun incomingPasskeys_leavesOutTheOneTheVaultAlreadyHolds_inThePreviewAndTheRun() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "jsonheld@example.org"
            val me = w.account(email)
            withOwnPasskey(w, me, email)
            val otherEmail = "jsonheldmaker@example.org"
            w.account(otherEmail)
            val shopLogin = PlantedFiles.login(2, RestoreFiles.PERSONAL, "Shop login", PlantedFiles.record(site, PlantedFiles.PLANTED_KEY))
            val router = PlantedFiles.login(3, RestoreFiles.PERSONAL, "Router", PlantedFiles.record("router.example", PlantedFiles.PLANTED_KEY, credentialId = "Um91dGVyQ3JlZElkMTIzNA"))
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = s.origin, userId = w.userId(otherEmail), identityFingerprint = "",
                vaults = listOf(personal), items = listOf(shopLogin, router),
            )
            val fileId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeee962"
            val file = RestoreFiles.write(w.tmp, "$fileId.andvari", PlantedFiles.sealed(p, emptyList(), fileId))
            val incoming = JsonArray(listOf(passkey(3, "Router", "router.example")))
            val held = JsonArray(listOf(passkey(2, "Shop login", site)))

            val dry = restore(w, me, file, "--dry-run", "--json")
            assertEquals(0, dry.code, dry.out + dry.err)
            val preview = Json.parseToJsonElement(dry.out.trim()).jsonObject
            assertEquals(JsonNull, preview["restored"])
            assertPasskeys(preview, incoming, held, "the preview")

            val run = restore(w, me, file, "--json")
            assertEquals(0, run.code, run.out + run.err)
            val doc = Json.parseToJsonElement(run.out.trim()).jsonObject
            assertPasskeys(doc, incoming, held, "the run's preview")
            assertPasskeys(doc.getValue("restored").jsonObject, incoming, held, "what was restored")
        }
    }
}
