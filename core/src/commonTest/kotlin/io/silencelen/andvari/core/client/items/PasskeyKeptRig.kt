package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the tests of blank-key passkey records share: the record as JSON text, the login that holds it, the blank keys,
 * and a row sealed as another (older) client sealed it, straight from the document's JSON text, never through this
 * client's own seal.
 */
object PasskeyKeptRig {
    const val KEY =
        "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e"
    const val CRED = "X1yz3kOC7zdKePj0iIWgVA"
    const val OTHER_CRED = "q8Rr2WbYc1nT0aE5LkPzXg"
    const val PASSWORD = "pw-shed"
    const val NOTES = "the spare key is under the pot"

    /** Each blank key and what it is called: empty, white space of three kinds, and padding with nothing before it. */
    val BLANK_TEXTS: List<Pair<String, String>> = listOf(
        "" to "an empty key",
        " " to "a key of one space",
        "\t\n" to "a key of a tab and a line break",
        "\u00A0" to "a key of a no-break space",
        "=" to "a key of one padding sign",
        "==" to "a key of two padding signs",
    )

    /** A JSON string holding [text]. */
    fun str(text: String): String = JsonPrimitive(text).toString()

    /** The record as JSON text; [keyJson] is the key's JSON value (null: no key at all; "null": a null key). */
    fun recordJson(keyJson: String?, credentialId: String = CRED, createdAt: Long = 1_764_979_200_000): String =
        "{\"credentialId\":\"$credentialId\",\"rpId\":\"example.com\",\"rpName\":\"Example\",\"userHandle\":\"UsDL98hOkjE\"," +
            "\"userName\":\"sam@example.com\",\"userDisplayName\":\"Sam Example\",\"alg\":-7,\"createdAt\":$createdAt" +
            (if (keyJson == null) "" else ",\"privateKey\":$keyJson") + "}"

    /** The login [name] as JSON text, holding [passkeyJson] (no passkey key at all when null). */
    fun loginJson(name: String, passkeyJson: String?): String =
        "{\"type\":\"login\",\"name\":\"$name\",\"notes\":\"$NOTES\",\"login\":{\"username\":\"sam\",\"password\":\"$PASSWORD\"," +
            "\"uris\":[\"https://example.com/\"]" + (if (passkeyJson == null) "" else ",\"passkey\":$passkeyJson") + "}}"

    /** A row of [vaultId] sealed under [key] from [docJson] itself, as another client sealed it. */
    fun plantedRow(crypto: CryptoProvider, key: ByteArray, vaultId: String, itemId: String, docJson: String, rev: Long, updatedAt: Long = rev): SyncItem {
        val blob = Envelope.sealB64(crypto, key, docJson.encodeToByteArray(), Ad.item(vaultId, itemId, 1))
        return SyncItem(itemId, vaultId, rev, 0, updatedAt, false, false, 1, emptyList(), blob)
    }

    /** A personal-vault row of [rig] planted as above. */
    fun plantedRow(rig: ItemRig, itemId: String, docJson: String, rev: Long = 6): SyncItem =
        plantedRow(rig.crypto, rig.personalKey, rig.personal, itemId, docJson, rev)
}
