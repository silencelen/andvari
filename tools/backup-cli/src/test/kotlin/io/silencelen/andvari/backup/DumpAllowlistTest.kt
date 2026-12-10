package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemCheck
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The default `dump` prints a value only when its field path is on the allowlist: ids, the
 * item type, a vault's id, kind and role, timestamps, counts and sizes. Every other value,
 * nested ones included, prints as one fixed mask, whatever its key is called.
 */
class DumpAllowlistTest {
    private val crypto = TestBackups.crypto
    private val payloadJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mask = JsonPrimitive(Redact.MASK)

    private val cardItem = "99999999-9999-4999-8999-999999999999"
    private val unknownTypeItem = "66666666-6666-4666-8666-666666666666"

    private val keyBytes = ByteArray(67) { (it * 37 + 11).toByte() }
    private val handleBytes = ByteArray(20) { (it * 53 + 5).toByte() }
    private val credentialBytes = ByteArray(16) { (it * 29 + 3).toByte() }

    private val title = "Zephyr Ledger Login"
    private val siteUrl = "https://zephyr-ledger.example.org/signin"
    private val sharedVaultName = "Kestrel Household"
    private val ownVaultName = "Quill Private Shelf"
    private val userName = "marigold.ferro"
    private val loginPw = "pw-q7z"
    private val oldPw = "pw-old1"
    private val totpSeed = "KRSXG5CTMVRXEZLU"
    private val totpUri = "otpauth://totp/zl?secret=$totpSeed"
    private val rpName = "Zephyr Ledger"
    private val displayName = "Marigold Ferro"
    private val cardNumber = "4929000011112222"
    private val cardCvv = "8642"
    private val cardHolder = "Orrin Vale"
    private val cardPostal = "K7L 3N6"
    private val hiddenFieldName = "Door code"
    private val hiddenFieldValue = "cobalt-5150"
    private val noteBody = "the spare key is under the heron"
    private val unknownTitle = "Passport record"
    private val unknownValue = "X9184-PQ"
    private val sameNameValue = "shown-if-judged-by-name"

    private fun everyKindPayload(p: BackupPayload): BackupPayload = p.copy(
        vaults = listOf(
            BackupVault(TestBackups.PERSONAL_VAULT, "personal", ownVaultName, "owner"),
            BackupVault(TestBackups.FAMILY_VAULT, "shared", sharedVaultName, "writer"),
        ),
        items = listOf(
            BackupItem(
                TestBackups.GITHUB_ITEM, TestBackups.PERSONAL_VAULT, 1, 1751840000000,
                ItemDoc(
                    type = "login", name = title,
                    login = LoginData(
                        username = userName, password = loginPw, uris = listOf(siteUrl), totp = totpUri,
                        passwordHistory = listOf(PasswordHistoryEntry(oldPw, 1690000000000)),
                        passkey = PasskeyRecord(
                            credentialId = Bytes.toB64(credentialBytes), rpId = "zephyr-ledger.example.org",
                            rpName = rpName, userHandle = Bytes.toB64(handleBytes), userName = userName,
                            userDisplayName = displayName, alg = -7, privateKey = Bytes.toB64(keyBytes),
                            createdAt = 1751830000000,
                        ),
                    ),
                    check = ItemCheck(at = 1751820000000, result = "ok", okAt = 1751820000000),
                ),
            ),
            BackupItem(
                TestBackups.WIFI_ITEM, TestBackups.PERSONAL_VAULT, 2, 1751841000000,
                ItemDoc(
                    type = "note", name = "Heron note", notes = noteBody,
                    extras = mapOf(
                        "fields" to JsonArray(
                            listOf(
                                JsonObject(
                                    mapOf(
                                        "name" to JsonPrimitive(hiddenFieldName),
                                        "value" to JsonPrimitive(hiddenFieldValue),
                                        "hidden" to JsonPrimitive(true),
                                    ),
                                ),
                            ),
                        ),
                        // A later key that shares its name with a shown field elsewhere.
                        "size" to JsonPrimitive(sameNameValue),
                    ),
                ),
            ),
            BackupItem(
                cardItem, TestBackups.FAMILY_VAULT, 1, 1751842000000,
                ItemDoc(
                    type = "card", name = "Travel card",
                    card = CardData(
                        cardholderName = cardHolder, number = cardNumber, expMonth = "09", expYear = "2031",
                        securityCode = cardCvv, brand = "visa", postalCode = cardPostal,
                    ),
                ),
            ),
            BackupItem(
                unknownTypeItem, TestBackups.FAMILY_VAULT, 2, 1751843000000,
                ItemDoc(
                    type = "identity", name = unknownTitle,
                    extras = mapOf("identity" to JsonObject(mapOf("passportNumber" to JsonPrimitive(unknownValue)))),
                ),
            ),
        ),
    )

    private fun dumpOfEveryKind(): Pair<TestBackups.Sample, String> {
        val sample = TestBackups.buildSample("allowlist dump phrase", edit = ::everyKindPayload)
        val opened = Backup.open(crypto, sample.passphrase, sample.file)
        return sample to BackupInspect.dumpJson(opened.payload, secrets = false)
    }

    private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        for (start in 0..hay.size - needle.size) {
            var i = 0
            while (i < needle.size && hay[start + i] == needle[i]) i++
            if (i == needle.size) return true
        }
        return false
    }

    private fun binaryForms(bytes: ByteArray): List<Pair<String, ByteArray>> = listOf(
        "raw" to bytes,
        "base64url" to Bytes.toB64(bytes).encodeToByteArray(),
        "base64" to Base64.getEncoder().encodeToString(bytes).encodeToByteArray(),
        "base64 unpadded" to Base64.getEncoder().withoutPadding().encodeToString(bytes).encodeToByteArray(),
        "hex" to Bytes.toHexLower(bytes).encodeToByteArray(),
        "HEX" to Bytes.toHexUpper(bytes).encodeToByteArray(),
    )

    @Test
    fun dump_byteSearchFindsNoMaskedValue() {
        val (sample, dump) = dumpOfEveryKind()
        val out = dump.encodeToByteArray()
        val texts = listOf(
            title, siteUrl, sharedVaultName, ownVaultName, userName, loginPw, oldPw, totpSeed, totpUri,
            rpName, displayName, "zephyr-ledger.example.org", cardNumber, cardCvv, cardHolder, cardPostal,
            hiddenFieldName, hiddenFieldValue, noteBody, unknownTitle, unknownValue, sameNameValue,
            "Heron note", "Travel card", "router-config.txt", "scan.pdf", "tax-archive.zip",
            "https://andvari.example.net", "0123456789abcdef",
        )
        for (t in texts) assertTrue(!contains(out, t.encodeToByteArray()), "the dump shows '$t'")
        for ((what, bytes) in listOf("private key" to keyBytes, "user handle" to handleBytes, "credential id" to credentialBytes)) {
            for ((form, needle) in binaryForms(bytes)) {
                assertTrue(!contains(out, needle), "the dump shows the $what as $form")
            }
        }
        for (key in sample.attachmentKeys) {
            for ((form, needle) in binaryForms(key)) assertTrue(!contains(out, needle), "the dump shows a file key as $form")
        }
    }

    @Test
    fun dump_aFieldNotOnTheListIsMaskedWhatever() {
        val sample = TestBackups.buildSample("later field phrase", edit = ::everyKindPayload)
        val tree = payloadJson.encodeToJsonElement(BackupPayload.serializer(), sample.payload).jsonObject
        fun JsonObject.plus(key: String, value: JsonElement) = JsonObject(this + (key to value))
        fun JsonElement.at(i: Int) = jsonArray[i].jsonObject

        val item0 = tree["items"]!!.at(0)
        val doc0 = item0["doc"]!!.jsonObject
        val login0 = doc0["login"]!!.jsonObject
        val passkey0 = login0["passkey"]!!.jsonObject
        val laterTree = JsonObject(mapOf("deep" to JsonArray(listOf(JsonPrimitive(1), JsonPrimitive("two")))))
        val changed = tree
            .plus("laterField", JsonPrimitive("a"))
            .plus("laterTree", laterTree)
            .plus("vaults", JsonArray(listOf(tree["vaults"]!!.at(0).plus("laterLabel", JsonPrimitive("b".repeat(500))))))
            .plus("attachments", JsonArray(listOf(tree["attachments"]!!.at(0).plus("laterCount", JsonPrimitive(12345)))))
            .plus("skipped", tree["skipped"]!!.jsonObject.plus("laterList", JsonArray(listOf(JsonPrimitive("c")))))
            .plus(
                "items",
                JsonArray(
                    listOf(
                        item0.plus("laterFlag", JsonPrimitive(true)).plus(
                            "doc",
                            doc0.plus("updatedAt", JsonPrimitive("d")).plus(
                                "login",
                                login0.plus("itemId", JsonPrimitive("e"))
                                    .plus("passkey", passkey0.plus("laterKey", JsonPrimitive("f"))),
                            ),
                        ),
                    ),
                ),
            )
        val out = Redact.tree(changed).jsonObject
        val outItem = out["items"]!!.at(0)
        val outLogin = outItem["doc"]!!.jsonObject["login"]!!.jsonObject
        assertEquals(mask, out["laterField"])
        assertEquals(mask, out["laterTree"])
        assertEquals(mask, out["vaults"]!!.at(0)["laterLabel"], "a long value gets the same mask")
        assertEquals(mask, out["attachments"]!!.at(0)["laterCount"])
        assertEquals(mask, out["skipped"]!!.jsonObject["laterList"])
        assertEquals(mask, outItem["laterFlag"])
        assertEquals(mask, outItem["doc"]!!.jsonObject["updatedAt"], "a shown name in another place")
        assertEquals(mask, outLogin["itemId"], "a shown name in another place")
        assertEquals(mask, outLogin["passkey"]!!.jsonObject["laterKey"])
        // The same rule holds through a real file: a doc key named like a shown field.
        val (_, dump) = dumpOfEveryKind()
        val wifiDoc = Json.parseToJsonElement(dump).jsonObject["items"]!!.at(1)["doc"]!!.jsonObject
        assertEquals(mask, wifiDoc["size"])
        assertEquals(mask, wifiDoc["fields"])
    }

    @Test
    fun dump_allowedFieldsPrintExactly() {
        val (sample, dump) = dumpOfEveryKind()
        val p = sample.payload
        val out = Json.parseToJsonElement(dump).jsonObject
        fun JsonElement.at(i: Int) = jsonArray[i].jsonObject

        assertEquals(JsonPrimitive(p.exportedAt), out["exportedAt"])
        assertEquals(JsonPrimitive(p.userId), out["userId"])
        assertEquals(p.vaults.size, out["vaults"]!!.jsonArray.size)
        p.vaults.forEachIndexed { i, v ->
            val o = out["vaults"]!!.at(i)
            assertEquals(JsonPrimitive(v.vaultId), o["vaultId"])
            assertEquals(JsonPrimitive(v.type), o["type"])
            assertEquals(JsonPrimitive(v.role), o["role"])
            assertEquals(mask, o["name"])
        }
        assertEquals(p.items.size, out["items"]!!.jsonArray.size)
        p.items.forEachIndexed { i, it ->
            val o = out["items"]!!.at(i)
            assertEquals(JsonPrimitive(it.itemId), o["itemId"])
            assertEquals(JsonPrimitive(it.vaultId), o["vaultId"])
            assertEquals(JsonPrimitive(it.updatedAt), o["updatedAt"])
            val doc = o["doc"]!!.jsonObject
            assertEquals(JsonPrimitive(it.doc.type), doc["type"])
            assertEquals(mask, doc["name"])
        }
        val login = out["items"]!!.at(0)["doc"]!!.jsonObject["login"]!!.jsonObject
        assertEquals(JsonArray(listOf(mask)), login["uris"], "the count of web addresses shows, not the address")
        assertEquals(JsonPrimitive(1690000000000), login["passwordHistory"]!!.at(0)["retiredAt"])
        assertEquals(mask, login["passwordHistory"]!!.at(0)["password"])
        assertEquals(JsonPrimitive(1751830000000), login["passkey"]!!.jsonObject["createdAt"])
        assertEquals(mask, login["passkey"]!!.jsonObject["privateKey"])
        assertEquals(mask, login["passkey"]!!.jsonObject["userHandle"])
        val check = out["items"]!!.at(0)["doc"]!!.jsonObject["check"]!!.jsonObject
        assertEquals(JsonPrimitive(1751820000000), check["at"])
        assertEquals(JsonPrimitive(1751820000000), check["okAt"])
        assertEquals(mask, check["result"])
        assertEquals(mask, out["items"]!!.at(2)["doc"]!!.jsonObject["card"])
        assertEquals(p.attachments.size, out["attachments"]!!.jsonArray.size)
        p.attachments.forEachIndexed { i, a ->
            val o = out["attachments"]!!.at(i)
            assertEquals(JsonPrimitive(a.attachmentId), o["attachmentId"])
            assertEquals(JsonPrimitive(a.itemId), o["itemId"])
            assertEquals(JsonPrimitive(a.size), o["size"])
            assertEquals(mask, o["name"])
            assertEquals(mask, o["fileKey"])
        }
        val skipped = out["skipped"]!!.jsonObject
        p.skipped.undecryptable.forEachIndexed { i, s ->
            val o = skipped["undecryptable"]!!.at(i)
            assertEquals(JsonPrimitive(s.itemId), o["itemId"])
            assertEquals(JsonPrimitive(s.vaultId), o["vaultId"])
        }
        assertEquals(JsonArray(p.skipped.attachmentsOverCap.map { mask }), skipped["attachmentsOverCap"])
        assertEquals(mask, out["origin"])
    }
}
