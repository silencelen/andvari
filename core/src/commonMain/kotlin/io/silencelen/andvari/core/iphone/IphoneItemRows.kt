package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.VaultContent

/**
 * The rows of an item's own page, drawn by the open vault's list in place of its search and its items
 * ([IphoneVaultRows]), in the phone's order: the way back, the name, one quiet line of the kind, the card's summary, the
 * vault and whether the item is view only, then the plain fields the engine's detail gives ([ItemDetail]), each as a
 * quiet line of its label over a line of its value, and one quiet line for what is not drawn yet. Nothing here reads a
 * secret: the password, the card's number and code, the notes and the one-time code are not drawn, and no row says
 * whether the item has one.
 */
internal object IphoneItemRows {
    const val BACK = "vault.item.back"
    const val NAME = "vault.item.name"
    const val KIND = "vault.item.kind"
    const val USERNAME = "vault.item.username"
    const val ADDRESS = "vault.item.address"
    const val CARDHOLDER = "vault.item.cardholder"
    const val EXPIRY = "vault.item.expiry"
    const val POSTAL = "vault.item.postal"
    const val MORE = "vault.item.more.notDrawn"

    /** What a value's row adds to its label's id. */
    private const val VALUE = ".value"

    /** What stands between the parts of the kind line. */
    private const val PARTS = " · "

    fun rows(form: IphoneForm, content: VaultContent, d: ItemDetail, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), !busy) { actions.closeItem() }
        rows += IphoneRow.Title(NAME, IphoneText.Plain(d.name), false, false)
        rows += IphoneRow.Line(KIND, IphoneText.Plain(kindLine(content, d)), IphoneLineLook.QUIET)
        d.username?.let { rows += field(USERNAME, IphonePlaceholder.ITEM_USERNAME, it) }
        d.uris.forEachIndexed { i, uri -> rows += field("$ADDRESS.$i", IphonePlaceholder.ITEM_ADDRESS, uri) }
        d.card?.let { card ->
            card.cardholder?.let { rows += field(CARDHOLDER, IphonePlaceholder.ITEM_CARDHOLDER, it) }
            // The expiry as the content reads it, with its expired mark; else as the detail gives it.
            val expiry = content.cardExpiry(d.itemId)
            if (expiry != null) {
                rows += field(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, expiry.label)
                if (expiry.expired) rows += IphoneRow.Line("$EXPIRY.expired", IphoneSentences.placeholder(IphonePlaceholder.ITEM_EXPIRED), IphoneLineLook.ERROR)
            } else {
                card.expiry?.let { rows += field(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, it) }
            }
            card.postalCode?.takeIf { it.isNotBlank() }?.let { rows += field(POSTAL, IphonePlaceholder.ITEM_POSTAL_CODE, it) }
        }
        // The secrets, the one-time code, copying, the history, changing and deleting are drawn later: one quiet line.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /** A field's label as a quiet line of id [id], then its value as a plain line. */
    private fun field(id: String, label: IphonePlaceholder, value: String): List<IphoneRow> = listOf(
        IphoneRow.Line(id, IphoneSentences.placeholder(label), IphoneLineLook.QUIET),
        IphoneRow.Line(id + VALUE, IphoneText.Plain(value), IphoneLineLook.PLAIN),
    )

    /** The kind's words, the card's summary, the vault's name and the view-only mark where the item is not editable. */
    private fun kindLine(content: VaultContent, d: ItemDetail): String =
        (listOfNotNull(IphoneVaultRows.kindWords(d.type), d.card?.summary, content.vaultName(d.vaultId)) +
            listOfNotNull(IphoneSentences.placeholder(IphonePlaceholder.ITEM_VIEW_ONLY).shown().takeIf { !d.editable })).joinToString(PARTS)
}
