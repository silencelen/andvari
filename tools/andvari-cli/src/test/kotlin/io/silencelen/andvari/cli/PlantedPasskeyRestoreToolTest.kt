package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli restore` of a backup another account made: every item is restored with its passkey (nothing is lost), and
 * the tool PRINTS each passkey the file brings in with its item, on the preview (also `--dry-run`) and at the end, each
 * name made safe by the tool's one escaping ([Shown.text]) as every line it prints is. The wording of the lines is not
 * pinned here; a line names the item and the site id together.
 */
class PlantedPasskeyRestoreToolTest {
    /** An item name and a site id another party chose, each with a character that must never reach a terminal as itself. */
    private val itemName = "Bank\u202Egnp.exe"
    private val site = "bank.example\u001B[2J"

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { RestoreFiles.env[it] })

    /** Some line of [out] names the item and the site id together, as the tool shows them. */
    private fun namedTogether(out: String, item: String, site: String): Boolean =
        out.lines().any { it.contains(Shown.text(item)) && it.contains(Shown.text(site)) }

    private fun noRawControl(out: String) {
        assertTrue(out.none { it == '\u001B' || it == '\u202E' }, "nothing raw reaches the terminal")
    }

    @Test fun aBackupOfAnotherAccount_isRestoredWithItsPasskeys_andTheToolPrintsEachWithItsItem() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("restoreme@example.org")
            // The other account is real: its writer would write its own user id, server and account ID.
            val otherEmail = "restoreother@example.org"
            w.account(otherEmail)
            val otherKit = w.kit(otherEmail).readLines().first { it.startsWith("andvari recovery kit for account ") }
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = s.origin, userId = w.userId(otherEmail),
                identityFingerprint = otherKit.removePrefix("andvari recovery kit for account ").trim(),
                vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
                items = listOf(
                    PlantedFiles.login(1, RestoreFiles.PERSONAL, itemName, PlantedFiles.record(site, PlantedFiles.PLANTED_KEY)),
                    PlantedFiles.login(2, RestoreFiles.PERSONAL, "Mail", null),
                ),
            )
            val file = RestoreFiles.write(w.tmp, "other.andvari", PlantedFiles.sealed(p, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee921"))

            val dry = restore(w, me, file, "--dry-run")
            assertEquals(0, dry.code, dry.out + dry.err)
            noRawControl(dry.out + dry.err)
            assertTrue(namedTogether(dry.out, itemName, site), "the preview names the item with the site id: ${dry.out}")

            val run = restore(w, me, file)
            assertEquals(0, run.code, run.out + run.err)
            noRawControl(run.out + run.err)
            assertTrue(namedTogether(run.out, itemName, site), "the end names the item with the site id: ${run.out}")

            val listed = w.run(me, "item", "list", "personal").ok().lines().filter { it.isNotBlank() }
            assertEquals(2, listed.size, "every item is restored, each once")
            val docs = listed.map { line -> Json.parseToJsonElement(w.run(me, "item", "get", "personal", line.trim().substringBefore(' ')).ok().trim()).jsonObject }
            val withKey = docs.filter { d -> d["login"]?.jsonObject?.get("passkey")?.jsonObject?.get("privateKey")?.jsonPrimitive?.content == PlantedFiles.PLANTED_KEY }
            assertEquals(1, withKey.size, "the passkey comes back with its item: nothing is lost")
            assertTrue(docs.all { d -> d["login"]?.jsonObject?.get("password")?.jsonPrimitive?.content.orEmpty().startsWith("secret-password-") })
        }
    }
}
