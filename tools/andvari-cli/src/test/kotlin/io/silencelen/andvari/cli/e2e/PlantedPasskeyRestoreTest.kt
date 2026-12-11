package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.RestoreResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A restore loses nothing: every item comes back with its passkey, from any file, since a person rebuilding after a total
 * loss always restores into a new account. But the restore puts the file's "personal" vault into THIS account's personal
 * vault, where every platform offers its passkeys (spec 08 §6), so a passkey a file of ANOTHER account brings in is said:
 * when the file's account (its `origin` and `userId`) is not this account, or the file names none, the preview (before
 * anything is sent) and the end name each passkey the file brings in, item and site id, in a list of their own. A file of
 * this account names none. A shared vault of the file is recreated as a new shared vault with its records untouched
 * (spec 08 §10) and never lands in the personal vault.
 *
 * Bed: the shared restore over real accounts of the test server, as `RestoreRealPartsTest` runs it. What the restore
 * names comes from [PlantedPasskeyCliSeam].
 */
class PlantedPasskeyRestoreTest {
    private val f = PlantedFiles
    private val personal = f.PERSONAL
    private val family = f.FAMILY
    private val personalVault = BackupVault(personal, "personal", "Personal", "owner")
    private val familyVault = BackupVault(family, "shared", "Family", "owner")
    private val fileX = "44444444-4444-4444-8444-4444444444f1"
    private val routerCredential = "Um91dGVyQ3JlZElkMTIzNA"

    /**
     * Shop (personal): a passkey for shop.example under [key], and one attached file. Mail (personal): no passkey. Router
     * (Family): a passkey for router.example under [key]. Marked as made by nobody: the caller sets the maker's fields.
     */
    private fun file(key: String): Pair<BackupPayload, List<Pair<ByteArray, String>>> {
        val k = f.crypto.randomBytes(32)
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "", userId = "", identityFingerprint = "",
            vaults = listOf(personalVault, familyVault),
            items = listOf(
                f.login(1, personal, "Shop", f.record("shop.example", key), f.ref(fileX, "receipt.txt", 4)),
                f.login(2, personal, "Mail", null),
                f.login(3, family, "Router", f.record("router.example", key, credentialId = routerCredential)),
            ),
            attachments = listOf(f.entry(1, fileX, 1, "receipt.txt", 4, k)),
        )
        return p to listOf(k to "RCPT")
    }

    /** [p] as another account's writer makes it: that account's server, user id and account ID. */
    private fun byOther(p: BackupPayload, other: PlantedAccount): BackupPayload = other.own(p)

    private fun login(h: PlantedHeld): JsonObject = h.doc["login"]!!.jsonObject

    /** [h]'s passkey is the record the file holds: the same key, site, account at the site and credential id. */
    private fun sameRecord(h: PlantedHeld, key: String, rpId: String, credentialId: String) {
        val pk = assertNotNull(login(h)["passkey"] as? JsonObject, "${h.name} keeps its passkey")
        assertEquals(key, pk["privateKey"]?.jsonPrimitive?.content, "${h.name}: the key")
        assertEquals(rpId, pk["rpId"]?.jsonPrimitive?.content, "${h.name}: the site id")
        assertEquals("UsDL98hOkjE", pk["userHandle"]?.jsonPrimitive?.content, "${h.name}: the account at the site")
        assertEquals(credentialId, pk["credentialId"]?.jsonPrimitive?.content, "${h.name}: the credential id")
    }

    /** Everything of Shop came back as the file holds it. */
    private fun restOfShop(shop: PlantedHeld) {
        val l = login(shop)
        assertEquals("user1", l["username"]?.jsonPrimitive?.content)
        assertEquals("secret-password-1", l["password"]?.jsonPrimitive?.content)
        assertEquals(listOf("https://1.example/", "https://old.1.example/"), (l["uris"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals("JBSWY3DPEHPK3PXP", l["totp"]?.jsonPrimitive?.content)
        assertEquals("login-1", l["x-login-kept"]?.jsonPrimitive?.content, "an unknown key of the login is kept")
        assertEquals("notes of Shop", shop.doc["notes"]?.jsonPrimitive?.content)
        assertEquals("kept-1", shop.doc["x-kept"]?.jsonPrimitive?.content, "an unknown key of the item is kept")
        assertEquals(listOf("receipt.txt" to "RCPT"), shop.files, "the attached file comes back")
    }

    private fun named(list: List<IncomingPasskey>, n: Int, rpId: String) = list.any { it.itemId == f.id(n) && it.rpId == rpId }

    // ---- another account's file ----

    @Test fun aBackupMadeByAnotherAccount_restoresEveryPasskey_andNamesEachBeforeAndAtTheEnd() {
        TestServer().use { it.journey {
            val alice = plantedAccount("alice@example.org", withOperator = true)
            val bob = plantedAccount("bob@example.org", withOperator = false)
            val (p, parts) = file(f.PLANTED_KEY)
            val opened = f.opened(f.sealed(byOther(p, bob), parts, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee901"))
            val restore = alice.restore()

            val before = PlantedPasskeyCliSeam.incomingPasskeys(restore.preview(opened))
            assertTrue(named(before, 1, "shop.example") && named(before, 3, "router.example"), "named before anything is sent: $before")
            assertTrue(before.none { e -> e.itemId == f.id(2) }, "an item without a passkey is not named: $before")

            val done = assertIs<RestoreResult.Done>(restore.restore(opened, setOf(personal, family)))
            assertEquals(3, done.stored, "every item is stored")
            assertEquals(emptyList(), done.refused, "the server refused nothing")
            val after = PlantedPasskeyCliSeam.incomingPasskeys(done)
            assertTrue(named(after, 1, "shop.example") && named(after, 3, "router.example"), "named at the end: $after")

            val held = plantedHeld(alice.session)
            assertEquals(listOf("Mail", "Router", "Shop"), held.map { h -> h.name }.sorted(), "each item once")
            val shop = held.single { h -> h.name == "Shop" }
            assertEquals(alice.session.personalVaultId, shop.vaultId)
            sameRecord(shop, f.PLANTED_KEY, "shop.example", "X1yz3kOC7zdKePj0iIWgVA")
            restOfShop(shop)
            val router = held.single { h -> h.name == "Router" }
            assertTrue(router.vaultId != alice.session.personalVaultId, "a shared vault of the file never lands in the personal vault")
            sameRecord(router, f.PLANTED_KEY, "router.example", routerCredential)
            assertEquals(
                listOf("Mail", "Shop"), held.filter { h -> h.vaultId == alice.session.personalVaultId }.map { h -> h.name }.sorted(),
                "the personal vault holds the file's personal items only",
            )

            val again = assertIs<RestoreResult.Done>(alice.restore().restore(opened, setOf(personal, family)))
            assertEquals(0, again.stored, "a second run stores nothing")
            assertEquals(3, plantedHeld(alice.session).size, "no item twice")
        } }
    }

    @Test fun aBackupThatNamesNoAccount_isNamedToo_andItsSharedVaultUnchosenLandsNowhere() {
        TestServer().use { it.journey {
            val alice = plantedAccount("alice@example.org", withOperator = true)
            val (p, parts) = file(f.PLANTED_KEY)
            val opened = f.opened(f.sealed(p.copy(origin = alice.session.origin), parts, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee902"))
            val restore = alice.restore()
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(restore.preview(opened)), 1, "shop.example"), "named before anything is sent")
            val done = assertIs<RestoreResult.Done>(restore.restore(opened, setOf(personal)))
            assertEquals(2, done.stored)
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(done), 1, "shop.example"), "named at the end")
            val held = plantedHeld(alice.session)
            assertEquals(listOf("Mail", "Shop"), held.map { h -> h.name }.sorted(), "the shared vault, not chosen, lands nowhere")
            assertTrue(held.all { h -> h.vaultId == alice.session.personalVaultId })
            sameRecord(held.single { h -> h.name == "Shop" }, f.PLANTED_KEY, "shop.example", "X1yz3kOC7zdKePj0iIWgVA")
        } }
    }

    @Test fun aBackupNamingThisUserIdOnAnotherServer_isNotThisAccountsFile() {
        // The account is its server and its user id together, as the restore's own record names it.
        TestServer().use { it.journey {
            val alice = plantedAccount("alice@example.org", withOperator = true)
            val (p, parts) = file(f.PLANTED_KEY)
            val claim = alice.own(p).copy(origin = "https://another.example")
            val opened = f.opened(f.sealed(claim, parts, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee903"))
            val restore = alice.restore()
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(restore.preview(opened)), 1, "shop.example"), "named before anything is sent")
            val done = assertIs<RestoreResult.Done>(restore.restore(opened, setOf(personal)))
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(done), 1, "shop.example"), "named at the end")
        } }
    }

    @Test fun aRecordWrittenWithNumbersTheWebReadsAsIntegers_isKeptAsWritten_andNamed() {
        // `-7.0` and `1.7649792E12` are no integers to the shared engine, which keeps such a value as an unknown key, but
        // the web reads them as -7 and 1764979200000 (`Number.isSafeInteger`): to the web it IS a passkey record.
        TestServer().use { it.journey {
            val alice = plantedAccount("alice@example.org", withOperator = true)
            val bob = plantedAccount("bob@example.org", withOperator = false)
            val (p, _) = file(f.PLANTED_KEY)
            val only = p.copy(items = p.items.filter { i -> i.itemId == f.id(1) }.map { i -> i.copy(doc = i.doc.copy(attachments = emptyList())) }, attachments = emptyList())
            val text = f.payloadJson(byOther(only, bob)).toString()
            val loose = text.replace("\"alg\":-7,", "\"alg\":-7.0,").replace("\"createdAt\":1764979200000", "\"createdAt\":1.7649792E12")
            assertTrue(loose != text && loose.contains("-7.0") && loose.contains("1.7649792E12"), "the record is written loosely: $loose")
            val opened = f.opened(f.sealedText(loose, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee904"))
            val restore = alice.restore()
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(restore.preview(opened)), 1, "shop.example"), "named before anything is sent")
            val done = assertIs<RestoreResult.Done>(restore.restore(opened, setOf(personal)))
            assertEquals(1, done.stored)
            assertTrue(named(PlantedPasskeyCliSeam.incomingPasskeys(done), 1, "shop.example"), "named at the end")
            val shop = plantedHeld(alice.session).single()
            assertTrue(shop.doc.toString().contains(f.PLANTED_KEY), "nothing of the item is lost")
            assertEquals("secret-password-1", login(shop)["password"]?.jsonPrimitive?.content)
        } }
    }

    // ---- control: this account's own file ----

    @Test fun control_thisAccountsOwnBackup_comesBackWithItsPasskeys_andNamesNone() {
        TestServer().use { it.journey {
            val alice = plantedAccount("alice@example.org", withOperator = true)
            val (p, parts) = file(f.OWN_KEY)
            val opened = f.opened(f.sealed(alice.own(p), parts, "eeeeeeee-eeee-4eee-8eee-eeeeeeeee905"))
            val restore = alice.restore()
            assertEquals(emptyList(), PlantedPasskeyCliSeam.incomingPasskeys(restore.preview(opened)), "nothing is named")
            val done = assertIs<RestoreResult.Done>(restore.restore(opened, setOf(personal, family)))
            assertEquals(3, done.stored)
            assertEquals(emptyList(), PlantedPasskeyCliSeam.incomingPasskeys(done), "nothing is named")
            val held = plantedHeld(alice.session)
            val shop = held.single { h -> h.name == "Shop" }
            sameRecord(shop, f.OWN_KEY, "shop.example", "X1yz3kOC7zdKePj0iIWgVA")
            restOfShop(shop)
            val router = held.single { h -> h.name == "Router" }
            assertTrue(router.vaultId != alice.session.personalVaultId, "a shared vault of the file never lands in the personal vault")
            sameRecord(router, f.OWN_KEY, "router.example", routerCredential)
        } }
    }
}
