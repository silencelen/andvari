package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.PlantedFiles
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `andvari-cli restore` of a backup that brings a passkey with a credential id the personal vault already holds: the
 * backup's passkey is not restored, its item is restored without it, the person's own passkey stays as it is, byte for
 * byte, and the preview and the end each name it with one line, the same whatever account the backup names (this one,
 * another, or none). The credential id is no secret, so any file can carry the person's own with a later date.
 */
class RestoreLeavesOutHeldPasskeyToolTest {
    private val site = "shop.example"
    private val personal = BackupVault(RestoreFiles.PERSONAL, "personal", "Personal", "owner")

    /** The approved words for a passkey the vault already has (`{0}` the item, `{1}` the site). */
    private val words = "“{0}” in this backup brings a passkey for {1}, but your vault already has one there. Your vault's own passkey is kept, and the one in the backup isn't restored."

    /** The approved words for a passkey a backup of another account brings (`{0}` the item, `{1}` the site). */
    private val anotherAccount = "“{0}” brings a passkey for {1}. This backup is from another account, or from this account at a server address it has since moved from. Whoever made it may still have that passkey."

    private fun line(item: String, rpId: String) = "  " + words.replace("{0}", item).replace("{1}", rpId)

    private fun restore(w: CliWorld, home: File, file: File, vararg more: String) =
        w.run(home, "restore", "--backup", file.path, *more, env = { RestoreFiles.env[it] })

    /** The passkey lines of [out], as printed. */
    private fun passkeyLines(out: String): List<String> = out.lines().filter { it.contains("brings a passkey for") }

    private fun get(w: CliWorld, home: File, id: String): JsonObject = Json.parseToJsonElement(w.run(home, "item", "get", "personal", id).ok().trim()).jsonObject

    private fun idOf(w: CliWorld, home: File, name: String): String =
        w.run(home, "item", "list", "personal").ok().lines().single { it.trim().substringAfter(' ').trim() == name }.trim().substringBefore(' ')

    /** This account's own marks: its server, its user id, its account ID as its recovery kit names it. */
    private fun own(w: CliWorld, email: String, p: BackupPayload): BackupPayload {
        val kit = w.kit(email).readLines().first { it.startsWith("andvari recovery kit for account ") }
        return p.copy(origin = w.s.origin, userId = w.userId(email), identityFingerprint = kit.removePrefix("andvari recovery kit for account ").trim())
    }

    /** [email]'s account with Shop (personal) holding its own passkey, from its own backup; answers Shop's passkey as stored. */
    private fun withOwnPasskey(w: CliWorld, me: File, email: String): JsonObject {
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "", userId = "", identityFingerprint = "", vaults = listOf(personal),
            items = listOf(PlantedFiles.login(1, RestoreFiles.PERSONAL, "Shop", PlantedFiles.record(site, PlantedFiles.OWN_KEY))),
        )
        val fileId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeee951"
        restore(w, me, RestoreFiles.write(w.tmp, "own.andvari", PlantedFiles.sealed(own(w, email, p), emptyList(), fileId))).ok()
        val pk = get(w, me, idOf(w, me, "Shop"))["login"]!!.jsonObject["passkey"]!!.jsonObject
        assertEquals(PlantedFiles.OWN_KEY, pk["privateKey"]?.jsonPrimitive?.content)
        return pk
    }

    /** "Shop login" (personal): the person's credential id and site, a day later, another key. */
    private fun shopLogin(n: Int): BackupItem =
        PlantedFiles.login(n, RestoreFiles.PERSONAL, "Shop login", PlantedFiles.record(site, PlantedFiles.PLANTED_KEY).copy(createdAt = 1_764_979_200_000L + 86_400_000L))

    /**
     * [p] restored with `--dry-run`, then for real: each prints [lines] as its passkey lines, the run twice (the preview,
     * then the end). Then: "Shop login" is restored without a passkey, nothing of the backup's key is in it, and Shop keeps
     * [held], the passkey it holds, unchanged.
     */
    private fun leftOut(w: CliWorld, me: File, p: BackupPayload, fileId: String, held: JsonObject, lines: List<String>) {
        val file = RestoreFiles.write(w.tmp, "$fileId.andvari", PlantedFiles.sealed(p, emptyList(), fileId))
        val dry = restore(w, me, file, "--dry-run")
        assertEquals(0, dry.code, dry.out + dry.err)
        assertEquals(lines, passkeyLines(dry.out), "the preview: ${dry.out}")
        val run = restore(w, me, file)
        assertEquals(0, run.code, run.out + run.err)
        assertEquals(lines + lines, passkeyLines(run.out), "the preview and the end: ${run.out}")

        val restored = get(w, me, idOf(w, me, "Shop login"))
        assertNull(restored["login"]!!.jsonObject["passkey"], "the backup's passkey is not restored: $restored")
        assertTrue(!restored.toString().contains(PlantedFiles.PLANTED_KEY), "the backup's key is nowhere in the item")
        assertEquals("secret-password-2", restored["login"]!!.jsonObject["password"]?.jsonPrimitive?.content, "the rest of the item is restored")
        assertEquals(held, get(w, me, idOf(w, me, "Shop"))["login"]!!.jsonObject["passkey"], "the person's own passkey is as it was")
    }

    @Test fun aBackupOfThisAccount_leavesItOut_andNamesIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "heldthis@example.org"
            val me = w.account(email)
            val held = withOwnPasskey(w, me, email)
            val p = own(w, email, BackupPayload(exportedAt = 1_760_000_000_000L, origin = "", userId = "", identityFingerprint = "", vaults = listOf(personal), items = listOf(shopLogin(2))))
            leftOut(w, me, p, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee952", held, listOf(line("Shop login", site)))
        }
    }

    @Test fun aBackupOfAnotherAccount_namesItWithThatLineOnly_andItsOtherPasskeyAsBefore() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "heldother@example.org"
            val me = w.account(email)
            val held = withOwnPasskey(w, me, email)
            val otherEmail = "heldothermaker@example.org"
            w.account(otherEmail)
            val router = PlantedFiles.login(3, RestoreFiles.PERSONAL, "Router", PlantedFiles.record("router.example", PlantedFiles.PLANTED_KEY, credentialId = "Um91dGVyQ3JlZElkMTIzNA"))
            val p = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = s.origin, userId = w.userId(otherEmail), identityFingerprint = "",
                vaults = listOf(personal), items = listOf(shopLogin(2), router),
            )
            val other = "  " + anotherAccount.replace("{0}", "Router").replace("{1}", "router.example")
            leftOut(w, me, p, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee953", held, listOf(other, line("Shop login", site)))
            val routerPk = get(w, me, idOf(w, me, "Router"))["login"]!!.jsonObject["passkey"]?.jsonObject
            assertEquals(PlantedFiles.PLANTED_KEY, routerPk?.get("privateKey")?.jsonPrimitive?.content, "a passkey the vault does not hold is restored, named as before")
        }
    }

    @Test fun aBackupThatNamesNoAccount_leavesItOut_andNamesIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "heldnone@example.org"
            val me = w.account(email)
            val held = withOwnPasskey(w, me, email)
            val p = BackupPayload(exportedAt = 1_760_000_000_000L, origin = s.origin, userId = "", identityFingerprint = "", vaults = listOf(personal), items = listOf(shopLogin(2)))
            leftOut(w, me, p, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee954", held, listOf(line("Shop login", site)))
        }
    }
}
