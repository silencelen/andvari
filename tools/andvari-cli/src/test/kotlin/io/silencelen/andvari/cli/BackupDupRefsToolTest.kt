package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.DupRefsFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `andvari-cli restore` over a backup whose attached files are arranged badly: it restores what it can and PRINTS each
 * file it left out with its item, on the preview (also `--dry-run`) and at the end, each name made safe by the tool's one
 * escaping ([Shown.text]) as every line it prints is. The wording of the lines is not pinned here; a line names the item
 * and the file together.
 */
class BackupDupRefsToolTest {
    private val f = DupRefsFiles
    private val x = "44444444-4444-4444-8444-4444444444e1"
    private val y = "44444444-4444-4444-8444-4444444444e2"

    /** An item name and a file name a co-member chose, each with a character that must never reach a terminal as itself. */
    private val itemName = "Bank\u202Egnp.exe"
    private val fileName = "scan\u001B[2J.pdf"

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { RestoreFiles.env[it] })

    private fun count(w: CliWorld, home: File) = w.run(home, "item", "list", "personal").ok().lines().count { it.isNotBlank() }

    /** Some line of [out] names the item and the file together, as the tool shows them. */
    private fun namedTogether(out: String, item: String, file: String): Boolean =
        out.lines().any { it.contains(Shown.text(item)) && it.contains(Shown.text(file)) }

    private fun noRawControl(out: String) {
        assertTrue(out.none { it == '\u001B' || it == '\u202E' }, "nothing raw reaches the terminal")
    }

    @Test fun theSamePairTwice_isRestored_andTheToolPrintsTheItemWithTheFile() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val k = List(2) { f.crypto.randomBytes(32) }
            val p = RestoreFiles.personalOnly(emptyList()).copy(
                items = listOf(f.item(1, RestoreFiles.PERSONAL, itemName, f.ref(x, fileName, 4)), RestoreFiles.login(2, RestoreFiles.PERSONAL, "Mail")),
                attachments = listOf(f.entry(1, x, 1, fileName, 4, k[0]), f.entry(2, x, 1, fileName, 4, k[1])),
            )
            val file = RestoreFiles.write(w.tmp, "twice.andvari", f.sealed(p, listOf(k[0] to "SCAN", k[1] to "SCAN"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee501"))

            val dry = restore(w, me, file, "--dry-run")
            assertEquals(0, dry.code, dry.out + dry.err)
            noRawControl(dry.out + dry.err)
            assertTrue(namedTogether(dry.out, itemName, fileName), "the preview names the item with the file: ${dry.out}")

            val run = restore(w, me, file)
            assertEquals(0, run.code, run.out + run.err)
            noRawControl(run.out + run.err)
            assertTrue(namedTogether(run.out, itemName, fileName), "the end names the item with the file: ${run.out}")
            assertEquals(2, count(w, me), "every item is restored")
        }
    }

    @Test fun oneFileIdUnderTwoVaults_restoresEveryItem_andTheToolPrintsBothItemsWithTheFile() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val k = List(3) { f.crypto.randomBytes(32) }
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = "https://old.example",
                vaults = listOf(BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner"), BackupVault(RestoreFiles.FAMILY, "shared", "Family", "owner")),
                items = listOf(
                    f.item(1, RestoreFiles.PERSONAL, "Passport", f.ref(x, "a.txt", 4)),
                    f.item(2, RestoreFiles.PERSONAL, "Mail", f.ref(y, "b.txt", 4)),
                    f.item(3, RestoreFiles.FAMILY, "Planted", f.ref(x, "a.txt", 4)),
                ),
                attachments = listOf(f.entry(1, x, 1, "a.txt", 4, k[0]), f.entry(2, y, 2, "b.txt", 4, k[1]), f.entry(3, x, 3, "a.txt", 4, k[2])),
            )
            val file = RestoreFiles.write(w.tmp, "two-vaults.andvari", f.sealed(p, listOf(k[0] to "AAAA", k[1] to "BBBB", k[2] to "EVIL"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee502"))
            val run = restore(w, me, file, "--vaults", "all")
            assertEquals(0, run.code, run.out + run.err)
            assertTrue(!run.err.contains("the backup does not open"), run.err)
            assertTrue(namedTogether(run.out, "Passport", "a.txt") && namedTogether(run.out, "Planted", "a.txt"), run.out)
            assertEquals(2, count(w, me), "the personal vault's items are restored")
        }
    }
}
