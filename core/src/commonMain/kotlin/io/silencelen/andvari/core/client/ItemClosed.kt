package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.autofill.CardNormalize
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The closed form of an item document: what the working set keeps of an item between two uses. The whole document is
 * opened from the item's sealed envelope for one use ([io.silencelen.andvari.core.client.items.ItemEngine.open]) and
 * nothing of it is kept.
 *
 * Kept, because the list, search, sort, icons and fill matching read them: the type, the name, the favourite mark, the
 * duplicate mark, the last check of a login; a login's user name and addresses; a passkey's public description (its
 * credential id, site id and name, user handle and names, algorithm and creation time); a card's brand and last four
 * digits; each attachment's id, name and size.
 *
 * Closed, never kept: notes (a secure note's body included) unless [NOTES_KEPT_FOR_SEARCH], a login's password, its one-time code key, its password
 * history, a passkey's private key, a card's holder, number, expiry, security code and postal code, each attachment's
 * file key, and every field this client does not know, at any level (custom and hidden fields arrive there). Whether a
 * closed field is set is kept as a yes or no, so the list can say that a login has a one-time code.
 *
 * Outside the closed form, one secret is held between uses: a copy of an item into another vault that is not yet
 * confirmed keeps the fresh file key it made for each attachment, so a retry seals the same keys
 * ([io.silencelen.andvari.core.client.items.MovedAttachment.newFileKey]); it is dropped once the copy is confirmed.
 *
 * Whether a document is closed is decided out of band, by nothing a decrypted document can carry: [close] puts one value
 * into the closed form's facts that only it makes, and [isClosed] compares that value by identity. A decoder only ever
 * makes values of its own, so no plaintext can make a document closed. The item document's decoder also drops the keys
 * [MARK] and [KEPT] from every plaintext it reads, and its encoder refuses a closed form and writes neither key, so a
 * closed form is never sealed or written as plaintext and no plaintext names either key again.
 */
object ItemClosed {
    /** The key of the closed form's facts in [ItemDoc.extras]. Its presence alone never makes a document closed. */
    const val MARK = "andvari.closed"

    /** A key the web vault's editor uses for what it keeps of an item while it is edited; never read from plaintext. */
    const val KEPT = "andvari.kept"

    /** The keys no item plaintext is read with or written with: dropped at every decode, never encoded. */
    val RESERVED: Set<String> = setOf(MARK, KEPT)

    /** The facts' key of [SEAL]. */
    private const val SEALED = "closedBy"

    /**
     * The one value that makes a document closed: made here once, and compared by identity ([isClosed]). A decoder makes
     * a new value for every one it reads, so a document decoded from any text never holds this one.
     */
    private val SEAL: JsonPrimitive = JsonPrimitive("andvari")

    private const val HAS_PW = "pw"
    private const val HAS_TOTP = "totp"
    private const val HAS_NOTES = "notes"
    private const val HAS_NUMBER = "number"
    private const val HAS_EXPIRY = "expiry"
    private const val HAS_CODE = "code"
    private const val HAS_NAME = "holder"
    private const val LAST_FOUR = "last4"
    private const val BRAND = "brand"

    /**
     * Whether the closed form keeps an item's notes, a secure note's body included. It does not: notes are closed like
     * every other secret field. Search finds whole words of a note through the keyed index of [NoteWords], made at each
     * unlock from each note opened once; no part of a word matches.
     */
    const val NOTES_KEPT_FOR_SEARCH: Boolean = false

    /** Whether [doc] is a closed form that [close] made (or a copy of one): its facts hold [SEAL] itself. */
    fun isClosed(doc: ItemDoc): Boolean = (doc.extras[MARK] as? JsonObject)?.get(SEALED) === SEAL

    /**
     * The closed form of [doc]. A closed form that holds no field the closed form leaves out is returned as it is; one
     * that does (a copy of a closed form given such a field) is closed again with its own facts, so no closed field is
     * ever kept.
     */
    fun close(doc: ItemDoc): ItemDoc {
        if (isClosed(doc)) {
            val again = shaped(doc, doc.extras.getValue(MARK) as JsonObject)
            return if (again == doc) doc else again
        }
        val facts = LinkedHashMap<String, JsonElement>()
        facts[SEALED] = SEAL
        facts[HAS_NOTES] = JsonPrimitive(!doc.notes.isNullOrEmpty())
        doc.login?.let { l ->
            facts[HAS_PW] = JsonPrimitive(!l.password.isNullOrEmpty())
            facts[HAS_TOTP] = JsonPrimitive(!l.totp.isNullOrEmpty())
        }
        doc.card?.let { c ->
            val digits = CardNormalize.digitsOnly(c.number ?: "")
            facts[HAS_NUMBER] = JsonPrimitive(!c.number.isNullOrEmpty())
            facts[HAS_EXPIRY] = JsonPrimitive(expiryParses(c))
            facts[HAS_CODE] = JsonPrimitive(!c.securityCode.isNullOrEmpty())
            facts[HAS_NAME] = JsonPrimitive(!c.cardholderName.isNullOrEmpty())
            if (digits.isNotEmpty()) {
                facts[LAST_FOUR] = JsonPrimitive(digits.takeLast(4))
                CardNormalize.brand(digits)?.let { facts[BRAND] = JsonPrimitive(it) }
            }
        }
        return shaped(doc, JsonObject(facts))
    }

    /** What the closed form keeps of [doc], with [facts] as its facts. */
    private fun shaped(doc: ItemDoc, facts: JsonObject): ItemDoc = ItemDoc(
        type = doc.type,
        name = doc.name,
        notes = if (NOTES_KEPT_FOR_SEARCH) doc.notes else null,
        favorite = doc.favorite,
        login = doc.login?.let { l ->
            LoginData(
                username = l.username,
                uris = l.uris,
                passkey = l.passkey?.let { PasskeyRecord(it.credentialId, it.rpId, it.rpName, it.userHandle, it.userName, it.userDisplayName, it.alg, "", it.createdAt) },
            )
        },
        card = doc.card?.let { CardData() },
        attachments = doc.attachments.map { AttachmentRef(it.id, it.name, it.size, "") },
        dupeAck = doc.dupeAck,
        check = doc.check?.let { ItemCheck(it.at, it.result, it.okAt, it.until) },
        extras = mapOf(MARK to facts),
    )

    private fun fact(doc: ItemDoc, key: String): JsonPrimitive? =
        runCatching { doc.extras[MARK]?.jsonObject?.get(key) as? JsonPrimitive }.getOrNull()

    private fun flag(doc: ItemDoc, key: String): Boolean = fact(doc, key)?.booleanOrNull == true

    /** Whether the login of [doc] has a password, closed or whole. */
    fun hasPassword(doc: ItemDoc): Boolean = if (isClosed(doc)) flag(doc, HAS_PW) else !doc.login?.password.isNullOrEmpty()

    /** Whether [doc] has notes, closed or whole. */
    fun hasNotes(doc: ItemDoc): Boolean = if (isClosed(doc)) flag(doc, HAS_NOTES) else !doc.notes.isNullOrEmpty()

    /** Whether the login of [doc] has a one-time code key, closed or whole. */
    fun hasTotp(doc: ItemDoc): Boolean = if (isClosed(doc)) flag(doc, HAS_TOTP) else !doc.login?.totp.isNullOrEmpty()

    /** Whether the card of [doc] has a number, closed or whole. */
    fun hasCardNumber(doc: ItemDoc): Boolean =
        if (isClosed(doc)) flag(doc, HAS_NUMBER) else !doc.card?.number.isNullOrEmpty()

    /**
     * Whether the card of [doc] has an expiry, closed or whole: both its month and its year are set and parse (the
     * month 1 to 12, the year two or four digits), so a fill can write it. The web vault and the extension keep the
     * same rule.
     */
    fun hasCardExpiry(doc: ItemDoc): Boolean =
        if (isClosed(doc)) flag(doc, HAS_EXPIRY) else doc.card?.let { expiryParses(it) } == true

    private fun expiryParses(c: CardData): Boolean {
        val month = c.expMonth ?: return false
        val year = c.expYear ?: return false
        return CardNormalize.composeShortExpiry(month, year) != null
    }

    /** Whether the card of [doc] has a security code, closed or whole. */
    fun hasCardCode(doc: ItemDoc): Boolean =
        if (isClosed(doc)) flag(doc, HAS_CODE) else !doc.card?.securityCode.isNullOrEmpty()

    /** Whether the card of [doc] has a holder's name, closed or whole. */
    fun hasCardHolder(doc: ItemDoc): Boolean =
        if (isClosed(doc)) flag(doc, HAS_NAME) else !doc.card?.cardholderName.isNullOrEmpty()

    /** The last four digits of the card of [doc]; null without a number. */
    fun cardLastFour(doc: ItemDoc): String? =
        if (isClosed(doc)) fact(doc, LAST_FOUR)?.contentOrNull?.ifEmpty { null }
        else CardNormalize.digitsOnly(doc.card?.number ?: "").ifEmpty { null }?.takeLast(4)

    /** The brand of the card of [doc], worked out from its number when it was whole; null when none is known. */
    fun cardBrand(doc: ItemDoc): String? =
        if (isClosed(doc)) fact(doc, BRAND)?.contentOrNull
        else CardNormalize.digitsOnly(doc.card?.number ?: "").ifEmpty { null }?.let { CardNormalize.brand(it) }
}
