package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The two backup files the released 0.30.0 apps wrote (spec/test-vectors/backups: one by the web app, one by the desktop
 * app) come back whole through this tool's commands: verify passes and counts the vault and the attached file, the dump
 * with --secrets shows every field of the login, the note and the card, and extract writes the attached file with the
 * original's bytes. A wrong passphrase is refused by each command.
 */
class Restore030FilesTest {
    private val crypto = TestBackups.crypto

    private class Fixture(val name: String, val sha256: String, val phrase: String, val otherPhrase: String)

    private val web = Fixture(
        "web-0.30.0-andvari-backup-2026-12-07.andvari",
        "7c8888d83b7db671bc87ad07be06c497826feefa8c9d3eb504a3921fed7588a4",
        WEB_PHRASE, DESKTOP_PHRASE,
    )
    private val desktop = Fixture(
        "desktop-0.30.0-andvari-backup-2026-12-07.andvari",
        "c6a1825af60745f8ce219b96219c2a30f25a77fb167df49987df16ff4ef04aeb",
        DESKTOP_PHRASE, WEB_PHRASE,
    )

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The file, found in spec/test-vectors/backups from the module's directory upwards. */
    private fun bytesOf(f: Fixture): ByteArray {
        var dir: File? = File("").absoluteFile
        var found: File? = null
        while (dir != null && found == null) {
            found = File(dir, "spec/test-vectors/backups/${f.name}").takeIf { it.isFile }
            dir = dir.parentFile
        }
        val bytes = (found ?: error("spec/test-vectors/backups/${f.name} not found above ${File("").absolutePath}")).readBytes()
        assertEquals(f.sha256, sha(bytes), "${f.name} is the file 0.30.0 wrote, byte for byte")
        return bytes
    }

    private fun verifies(f: Fixture) {
        val report = BackupInspect.verify(crypto, f.phrase, bytesOf(f))
        assertTrue(report.pass, report.checks.toString())
        assertEquals(null, report.framingMismatch)
        assertEquals(listOf("Personal (personal, owner)" to 3), report.itemsPerVault)
        val check = report.checks.single()
        assertTrue(check.pass, check.detail)
        assertEquals(listOf(LOGIN_NAME, FILE_NAME, "135"), listOf(check.itemName, check.entry.name, "${check.entry.size}"))
    }

    @Test fun verifyPassesTheWebAppsFile() = verifies(web)

    @Test fun verifyPassesTheDesktopAppsFile() = verifies(desktop)

    /** The text at [path] under [o]; null where a step of it is missing. */
    private fun field(o: JsonObject, vararg path: String): String? {
        var at: JsonObject = o
        for (p in path.dropLast(1)) at = at[p]?.jsonObject ?: return null
        return at[path.last()]?.jsonPrimitive?.content
    }

    private fun dumpsEveryField(f: Fixture) {
        val opened = Backup.open(crypto, f.phrase, bytesOf(f))
        val root = Json.parseToJsonElement(BackupInspect.dumpJson(opened.payload, secrets = true)).jsonObject
        assertEquals(ORIGIN, root["origin"]?.jsonPrimitive?.content)
        val vaults = root["vaults"]!!.jsonArray
        assertEquals(1, vaults.size)
        val vault = vaults[0].jsonObject
        assertEquals(listOf("Personal", "personal", "owner"), listOf("name", "type", "role").map { vault[it]?.jsonPrimitive?.content })
        val items = (root["items"] as JsonArray).map { it.jsonObject }
        assertEquals(3, items.size)
        assertTrue(items.all { it["vaultId"] == vault["vaultId"] }, "every item is in the personal vault")
        fun doc(type: String) = items.single { field(it, "doc", "type") == type }["doc"]!!.jsonObject

        val login = doc("login")
        assertEquals(
            listOf(LOGIN_NAME, LOGIN_USER, LOGIN_WORD, LOGIN_NOTE),
            listOf(field(login, "name"), field(login, "login", "username"), field(login, "login", "password"), field(login, "notes")),
        )
        assertEquals(listOf(LOGIN_SITE), login["login"]!!.jsonObject["uris"]!!.jsonArray.map { it.jsonPrimitive.content })
        val ref = login["attachments"]!!.jsonArray.single().jsonObject
        assertEquals(listOf(FILE_NAME, "135"), listOf(field(ref, "name"), field(ref, "size")))

        val note = doc("note")
        assertEquals(listOf(NOTE_NAME, NOTE_TEXT), listOf(field(note, "name"), field(note, "notes")))

        val card = doc("card")
        assertEquals(
            listOf(CARD_NAME, CARD_HOLDER, CARD_NUMBER, "12", "2031", CARD_CODE, CARD_NOTE),
            listOf(
                field(card, "name"), field(card, "card", "cardholderName"), field(card, "card", "number"),
                field(card, "card", "expMonth"), field(card, "card", "expYear"), field(card, "card", "securityCode"),
                field(card, "notes"),
            ),
        )
    }

    @Test fun theDumpOfTheWebAppsFileShowsEveryField() = dumpsEveryField(web)

    @Test fun theDumpOfTheDesktopAppsFileShowsEveryField() = dumpsEveryField(desktop)

    private fun extractsTheFile(f: Fixture) {
        val opened = Backup.open(crypto, f.phrase, bytesOf(f))
        val out = createTempDirectory("restore030-extract").toFile()
        val written = BackupInspect.extract(opened, out).single()
        assertEquals("$LOGIN_NAME-$FILE_NAME", written.file.name)
        assertEquals(135L, written.bytes)
        assertEquals(FILE_SHA256, sha(written.file.readBytes()))
    }

    @Test fun extractWritesTheWebAppsAttachedFile() = extractsTheFile(web)

    @Test fun extractWritesTheDesktopAppsAttachedFile() = extractsTheFile(desktop)

    private fun refusesWrongPhrase(f: Fixture) {
        val bytes = bytesOf(f)
        val v = assertFailsWith<BackupException> { BackupInspect.verify(crypto, f.otherPhrase, bytes) }
        assertEquals(Backup.ERR_WRONG_PASSPHRASE_OR_CORRUPT, v.code)
        val o = assertFailsWith<BackupException> { Backup.open(crypto, f.otherPhrase, bytes) }
        assertEquals(Backup.ERR_WRONG_PASSPHRASE_OR_CORRUPT, o.code)
    }

    @Test fun aWrongPassphraseIsRefusedForTheWebAppsFile() = refusesWrongPhrase(web)

    @Test fun aWrongPassphraseIsRefusedForTheDesktopAppsFile() = refusesWrongPhrase(desktop)

    private companion object {
        // Made-up values, as the 0.30.0 apps were given them when the files were made.
        const val WEB_PHRASE = "web030-tO7j-XpcC-WIB8-MwwD-HwpD"
        const val DESKTOP_PHRASE = "desk030-8I02-UGvt-jkPl-M2jh-2fOI"
        const val ORIGIN = "http://127.0.0.1:23131"
        const val LOGIN_NAME = "Example Garden Club"
        const val LOGIN_USER = "rowan.ashby"
        const val LOGIN_WORD = "Trellis-Marigold-42-Fern"
        const val LOGIN_SITE = "https://garden-club.example.com"
        const val LOGIN_NOTE = "Made-up test login for the andvari 0.30.0 backup files."
        const val FILE_NAME = "garden-notes.txt"
        const val FILE_SHA256 = "aec1b6cfb1288d0ae675122af41fb9a5ed032b763c799a2d79e7342a09f458e7"
        const val NOTE_NAME = "Allotment plan"
        const val NOTE_TEXT = "Plot 14: tomatoes, runner beans, marigolds. Made-up test note for the andvari 0.30.0 backup files."
        const val CARD_NAME = "Test Visa"
        const val CARD_HOLDER = "Rowan Ashby"
        const val CARD_NUMBER = "4111111111111111"
        const val CARD_CODE = "123"
        const val CARD_NOTE = "The standard test card number; made-up test card for the andvari 0.30.0 backup files."
    }
}
