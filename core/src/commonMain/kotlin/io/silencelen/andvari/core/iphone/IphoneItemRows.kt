package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.VaultContent

/**
 * The rows of an item's own page, drawn by the open vault's list in place of its search and its items
 * ([IphoneVaultRows]), in the phone's order: the way back, the name, one quiet line of the kind, the card's summary, the
 * vault and whether the item is view only, then the plain fields the engine's detail gives ([ItemDetail]), each as a
 * quiet line of its label over a line of its value, and one quiet line for what is not drawn yet. The password, the
 * card's number and code and the notes stand at Android's places where the detail says the item has them, masked until
 * the person's press shows one; a secret is read from the engine only at a press, never at a build. The one-time code is
 * not drawn.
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
    const val PASSWORD_ROW = "vault.item.password"
    const val CARD_NUMBER = "vault.item.cardNumber"
    const val CARD_CODE = "vault.item.cardCode"
    const val NOTES = "vault.item.notes"
    const val MORE = "vault.item.more.notDrawn"

    /** What a hidden secret shows in its place, as Android's page shows it. */
    const val MASK = "••••••••••"

    /** What a value's row adds to its label's id. */
    private const val VALUE = ".value"

    /** What a secret's show, hide and copy presses add to its label's id, before the item's id. */
    private const val SHOW = ".show."
    private const val HIDE = ".hide."
    private const val COPY = ".copy."

    /** What stands between the parts of the kind line. */
    private const val PARTS = " · "

    fun rows(form: IphoneForm, content: VaultContent, d: ItemDetail, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), !busy) { actions.closeItem() }
        rows += IphoneRow.Title(NAME, IphoneText.Plain(d.name), false, false)
        rows += IphoneRow.Line(KIND, IphoneText.Plain(kindLine(content, d)), IphoneLineLook.QUIET)
        // The page of this item as the model holds it: its secrets shown at the person's press, and its model.
        val page = actions.itemOnShow?.takeIf { it.itemId == d.itemId }
        fun addSecret(id: String, label: IphonePlaceholder, f: SecretField) {
            if (page != null) rows += secretRows(form, page, id, label, f, busy, actions)
        }
        // A plain field's copy press, read from the content at the tap: it names only the item's id, never a value the
        // list was built with.
        val itemId = d.itemId
        fun addCopy(id: String, read: (VaultContent) -> String?) {
            if (page != null) rows += plainCopy(form, page, id, busy, read)
        }
        d.username?.let {
            rows += field(USERNAME, IphonePlaceholder.ITEM_USERNAME, it)
            addCopy(USERNAME) { c -> c.itemDetail(itemId)?.username }
        }
        if (d.hasPassword) addSecret(PASSWORD_ROW, IphonePlaceholder.ITEM_PASSWORD, SecretField.PASSWORD)
        d.uris.forEachIndexed { i, uri -> rows += field("$ADDRESS.$i", IphonePlaceholder.ITEM_ADDRESS, uri) }
        d.card?.let { card ->
            card.cardholder?.let {
                rows += field(CARDHOLDER, IphonePlaceholder.ITEM_CARDHOLDER, it)
                addCopy(CARDHOLDER) { c -> c.itemDetail(itemId)?.card?.cardholder }
            }
            if (card.hasNumber) addSecret(CARD_NUMBER, IphonePlaceholder.ITEM_CARD_NUMBER, SecretField.CARD_NUMBER)
            // The expiry as the content reads it, with its expired mark; else as the detail gives it. Its copy is the
            // short form, offered only where the content gives one.
            val expiry = content.cardExpiry(d.itemId)
            if (expiry != null) {
                rows += field(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, expiry.label)
                if (expiry.shortExpiry != null) addCopy(EXPIRY) { c -> c.cardExpiry(itemId)?.shortExpiry }
                if (expiry.expired) rows += IphoneRow.Line("$EXPIRY.expired", IphoneSentences.placeholder(IphonePlaceholder.ITEM_EXPIRED), IphoneLineLook.ERROR)
            } else {
                card.expiry?.let { rows += field(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, it) }
            }
            if (card.hasCode) addSecret(CARD_CODE, IphonePlaceholder.ITEM_CARD_CODE, SecretField.CARD_CODE)
            card.postalCode?.takeIf { it.isNotBlank() }?.let {
                rows += field(POSTAL, IphonePlaceholder.ITEM_POSTAL_CODE, it)
                addCopy(POSTAL) { c -> c.itemDetail(itemId)?.card?.postalCode?.takeIf { p -> p.isNotBlank() } }
            }
        }
        if (d.hasNotes) addSecret(NOTES, IphonePlaceholder.ITEM_NOTES, SecretField.NOTES)
        // The one-time code, the line of a copy made, the history, changing and deleting are drawn later: one quiet line.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * A secret's rows, as Android's page draws them: its label as a quiet line of id [id]; its value, the mask while
     * hidden and the text [page] holds while shown; the quiet press that shows or hides it ([IphoneActions.showSecret],
     * [IphoneActions.hideSecret]); and the press that copies it, read from the engine at the tap while [page]'s item is
     * still on show ([IphoneTrustModel.secretToCopy]), for the model's time ([IphoneTrustModel.clipboardClearMs]). The
     * presses carry the item's id, so a press kept from one item's page is never offered on another's.
     */
    private fun secretRows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        id: String,
        label: IphonePlaceholder,
        f: SecretField,
        busy: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val value = page.shown[f]
        val eye = if (value == null) IphonePlaceholder.ITEM_REVEAL else IphonePlaceholder.ITEM_HIDE
        return listOf(
            IphoneRow.Line(id, IphoneSentences.placeholder(label), IphoneLineLook.QUIET),
            IphoneRow.Line(id + VALUE, IphoneText.Plain(value ?: MASK), IphoneLineLook.PLAIN),
            if (value == null) {
                form.press("$id$SHOW$itemId", IphoneSentences.placeholder(eye), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                    actions.showSecret(itemId, f)
                    run.done()
                }
            } else {
                form.press("$id$HIDE$itemId", IphoneSentences.placeholder(eye), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                    actions.hideSecret(itemId, f)
                    run.done()
                }
            },
            form.clipPress("$id$COPY$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_COPY), null, IphonePressStyle.QUIET, !busy, { owner.clipboardClearMs() }) {
                owner.secretToCopy(itemId, opening, f)
            },
        )
    }

    /**
     * The quiet press that copies a plain field, as Android's page offers it: [read] gives the text from the content at
     * the tap, while [page]'s item is still on show in the same opening ([IphoneTrustModel.plainToCopy]), for the model's
     * time ([IphoneTrustModel.clipboardClearMs]). The press carries the item's id, so a press kept from one item's page is
     * never offered on another's.
     */
    private fun plainCopy(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        id: String,
        busy: Boolean,
        read: (VaultContent) -> String?,
    ): IphoneRow.Press {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        return form.clipPress("$id$COPY$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_COPY), null, IphonePressStyle.QUIET, !busy, { owner.clipboardClearMs() }) {
            owner.plainToCopy(itemId, opening, read)
        }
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
