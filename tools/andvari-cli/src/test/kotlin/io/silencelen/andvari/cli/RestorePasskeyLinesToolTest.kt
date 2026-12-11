package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The exact words `andvari-cli restore` prints for a passkey a backup brings in, on the preview (`--dry-run`) and, on a
 * run, on the preview and at the end: the line for a backup of another account, here for an item with no name (its
 * words are the subject, unquoted), and the line for a backup that names no account.
 */
class RestorePasskeyLinesToolTest {
    private val site = "shop.example"

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { RestoreFiles.env[it] })

    /** The passkey lines of [out], as printed. */
    private fun passkeyLines(out: String): List<String> = out.lines().filter { it.contains("brings a passkey for") }

    /** [p] restored with `--dry-run`, then for real: each prints exactly [line] for its passkey, the run once more at the end. */
    private fun printsExactly(w: CliWorld, me: File, p: BackupPayload, fileId: String, line: String) {
        val file = RestoreFiles.write(w.tmp, "$fileId.andvari", PlantedFiles.sealed(p, emptyList(), fileId))
        val dry = restore(w, me, file, "--dry-run")
        assertEquals(0, dry.code, dry.out + dry.err)
        assertEquals(listOf(line), passkeyLines(dry.out), "the preview: ${dry.out}")
        val run = restore(w, me, file)
        assertEquals(0, run.code, run.out + run.err)
        assertEquals(listOf(line, line), passkeyLines(run.out), "the preview and the end: ${run.out}")
    }

    @Test fun aBackupOfAnotherAccount_anItemWithNoName_isTheSubjectUnquoted() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("linesme@example.org")
            val otherEmail = "linesother@example.org"
            w.account(otherEmail)
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = s.origin, userId = w.userId(otherEmail), identityFingerprint = "",
                vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
                items = listOf(
                    PlantedFiles.login(1, RestoreFiles.PERSONAL, "", PlantedFiles.record(site, PlantedFiles.PLANTED_KEY)),
                    PlantedFiles.login(2, RestoreFiles.PERSONAL, "Mail", null),
                ),
            )
            printsExactly(
                w, me, p, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee931",
                "  An item with no name brings a passkey for shop.example. This backup is from another account, or from this account at a server address it has since moved from. Whoever made it may still have that passkey.",
            )
        }
    }

    @Test fun aBackupThatNamesNoAccount_hasItsOwnLine() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("linesnone@example.org")
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = s.origin, userId = "", identityFingerprint = "",
                vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")),
                items = listOf(
                    PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shop", PlantedFiles.record(site, PlantedFiles.PLANTED_KEY)),
                    PlantedFiles.login(2, RestoreFiles.PERSONAL, "Mail", null),
                ),
            )
            printsExactly(
                w, me, p, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee932",
                "  “Shop” brings a passkey for shop.example. This backup doesn't say which account made it, and whoever made it may still have that passkey.",
            )
        }
    }
}
