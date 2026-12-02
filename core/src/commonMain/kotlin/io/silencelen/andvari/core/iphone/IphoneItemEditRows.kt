package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ItemDetail

/**
 * The rows of the editor that stands on an item's page, in place of all the page's own rows (no secret, no copy, no code,
 * no Delete): the way back, which asks before leaving and closes nothing; the title with the item's kind as Android
 * gives it; the name, starting with the item's name read from the content at the ask only; for a login, its user name,
 * password with Android's Generate press under it ([generateRows]), first address and one-time key, and for a card, its cardholder, number, expiry month, expiry year, security
 * code and postal code, each starting with the item's value read at the ask only
 * ([IphoneTrustModel.editorStart]); for every kind the notes (a note's text), of many lines, starting the same way; and
 * one quiet line for what is not drawn yet; the engine's message of a save that
 * was not done, where one is held; and the save press, which changes what was typed alone. While the question for leaving stands, it is the editor's last row, in place; while a save
 * runs, neither the way back nor the question's answers are enabled. Every id carries the editor's number
 * ([IphoneTrustModel.ItemEditor.number]), so nothing kept from one editor (a press, a start, a typed text) is read or
 * acts in another.
 */
internal object IphoneItemEditRows {
    /** The root of every id of the editor and of the page's Edit press. */
    const val ROOT = "vault.item.edit"

    /** The last part of the id of the notes input, every kind's last field. */
    internal const val NOTES = "notes"

    fun rows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        editor: IphoneTrustModel.ItemEditor,
        d: ItemDetail,
        canSave: Boolean,
        busy: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val number = editor.number
        val id = "$ROOT.$number"
        // While the save runs, no way out of the editor is offered.
        val leaving = !busy && !editor.saving
        val rows = ArrayList<IphoneRow>()
        rows += form.back("$id.back", IphoneSentences.placeholder(IphonePlaceholder.ITEM_CANCEL), leaving) {
            actions.askLeaveItemEditor(itemId, number)
        }
        rows += IphoneRow.Title("$id.title", IphoneText.ph(IphonePlaceholder.ITEM_EDIT, d.type), false, false)
        rows += form.input(
            "$id.name",
            IphoneSentences.placeholder(IphonePlaceholder.ITEM_NAME),
            IphoneInputKind.NAME,
            false,
            false,
            false,
            false,
            null,
        ) { owner.editorName(itemId, opening, number) }
        val own = ownFields(d.type)
        for ((field, look) in own) {
            val (name, label, kind) = look
            // A secret field is drawn hidden with the eye, of a kind the system offers no password of its own for.
            val eye = kind == IphoneInputKind.NO_LEARN
            rows += form.input("$id.$name", IphoneSentences.placeholder(label), kind, false, eye, false, false, null) {
                owner.editorStart(itemId, opening, number, field)
            }
            if (field == IphoneTrustModel.EditField.PASSWORD) {
                rows += generateRows(form, id, "$id.$name", editor.generateAsk != null, leaving) { typed ->
                    actions.generateInItemEditor(itemId, opening, number, typed)
                }
            }
        }
        // Every kind ends with the notes (a note's text): of many lines, not learned by the keyboard, never echoed.
        rows += form.input(
            "$id.$NOTES",
            IphoneSentences.placeholder(IphonePlaceholder.ITEM_NOTES),
            IphoneInputKind.NO_LEARN,
            false,
            false,
            false,
            false,
            null,
            lines = true,
        ) { owner.editorStart(itemId, opening, number, IphoneTrustModel.EditField.NOTES) }
        rows += IphoneRow.Line("$id.more.notDrawn", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        editor.said?.let { rows += IphoneRow.Line("$id.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        rows += savePress(form, id, itemId, opening, number, own, canSave && !busy && !editor.saving, editor.saving, actions)
        if (editor.leaveAsked) rows += leaveAsk(form, id, itemId, number, leaving, actions)
        return rows
    }

    /**
     * A login's fields after the name, in Android's order: each field with the last part of its row's id, its label and
     * its kind.
     */
    private val LOGIN_FIELDS: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = listOf(
        IphoneTrustModel.EditField.USERNAME to Triple("username", IphonePlaceholder.ITEM_USERNAME, IphoneInputKind.USERNAME),
        IphoneTrustModel.EditField.PASSWORD to Triple("password", IphonePlaceholder.ITEM_PASSWORD, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.ADDRESS to Triple("address", IphonePlaceholder.ITEM_ADDRESS, IphoneInputKind.ADDRESS),
        IphoneTrustModel.EditField.TOTP to Triple("totp", IphonePlaceholder.ITEM_TOTP, IphoneInputKind.NO_LEARN),
    )

    /**
     * A card's fields after the name, in Android's order: each field with the last part of its row's id, its label and
     * its kind.
     */
    private val CARD_FIELDS: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = listOf(
        IphoneTrustModel.EditField.CARDHOLDER to Triple("cardholder", IphonePlaceholder.ITEM_CARDHOLDER, IphoneInputKind.NAME),
        // Android's editor also names the card's brand after this label and draws a warning line under the number; both
        // follow the typed number, which the shared code does not see, so neither is drawn here.
        IphoneTrustModel.EditField.CARD_NUMBER to Triple("cardNumber", IphonePlaceholder.ITEM_CARD_NUMBER, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.EXP_MONTH to Triple("expMonth", IphonePlaceholder.ITEM_EXP_MONTH, IphoneInputKind.NUMBER),
        IphoneTrustModel.EditField.EXP_YEAR to Triple("expYear", IphonePlaceholder.ITEM_EXP_YEAR, IphoneInputKind.NUMBER),
        IphoneTrustModel.EditField.CARD_CODE to Triple("cardCode", IphonePlaceholder.ITEM_CARD_CODE, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.POSTAL_CODE to Triple("postalCode", IphonePlaceholder.ITEM_POSTAL_CODE, IphoneInputKind.PLAIN),
    )

    /**
     * The fields of an item of [type] between the name and the notes: a login's four, a card's six, none for a note. The
     * new item's editor draws the same ([IphoneItemNewRows]).
     */
    internal fun ownFields(type: String): List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = when (type) {
        "login" -> LOGIN_FIELDS
        "card" -> CARD_FIELDS
        else -> emptyList()
    }

    /**
     * Android's Generate press under a login's password, for the editor of the id root [id]: a quiet press that hands its
     * action the password input [field] as typed, the empty text too, and sends nothing. Its label asks to replace while
     * the editor's question stands ([asked]), with the quiet note under it. [generate] answers whether a password was made;
     * then the run ends spending the password input, so that its start is asked again and answers that password; else it
     * ends with the field untouched.
     */
    internal fun generateRows(form: IphoneForm, id: String, field: String, asked: Boolean, enabled: Boolean, generate: (String) -> Boolean): List<IphoneRow> {
        val label = if (asked) IphonePlaceholder.ITEM_GENERATE_REPLACE else IphonePlaceholder.ITEM_GENERATE
        val press = form.press("$id.generate", IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, enabled, false, emptyList(), listOf(field)) { typed, run ->
            val text = typed[field]
            if (text != null && generate(text)) run.answered(listOf(field)) else run.done()
        }
        if (!asked) return listOf(press)
        return listOf(press, IphoneRow.Line("$id.generate.note", IphoneSentences.placeholder(IphonePlaceholder.ITEM_GENERATE_REPLACE_NOTE), IphoneLineLook.QUIET))
    }

    /**
     * The save press, as Android's editor offers it: it sends the name as typed and the item's [own] fields (a login's
     * four, a card's six) and for every kind the notes, as typed or empty, and its run ends with the engine's answer
     * ([IphoneActions.saveItem], for the item, the opening and the editor of this list only).
     */
    private fun savePress(
        form: IphoneForm,
        id: String,
        itemId: String,
        opening: Any,
        number: Long,
        own: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>>,
        enabled: Boolean,
        saving: Boolean,
        actions: IphoneActions,
    ): IphoneRow.Press {
        val name = "$id.name"
        val fields = own.map { (field, look) -> field to "$id.${look.first}" } + (IphoneTrustModel.EditField.NOTES to "$id.$NOTES")
        return form.press("$id.save", IphoneSentences.placeholder(IphonePlaceholder.ITEM_SAVE), null, IphonePressStyle.MAIN, enabled, saving, listOf(name), fields.map { it.second }) { typed, run ->
            val given = HashMap<IphoneTrustModel.EditField, String>()
            for ((field, rowId) in fields) typed[rowId]?.let { given[field] = it }
            actions.saveItem(itemId, opening, number, typed[name].orEmpty(), given) { run.done() }
        }
    }

    /**
     * The question for leaving the editor, in place: its yes in the danger style closes the editor
     * ([IphoneActions.leaveItemEditor]) and its no, Keep editing, closes the question ([IphoneActions.keepItemEditor]).
     */
    private fun leaveAsk(form: IphoneForm, id: String, itemId: String, number: Long, answering: Boolean, actions: IphoneActions): IphoneRow.Ask {
        val ask = "$id.leave.ask"
        val yes = form.press("$id.leave.yes", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD), null, IphonePressStyle.DANGER, answering, false, emptyList()) { _, run ->
            actions.leaveItemEditor(itemId, number)
            run.done()
        }
        val no = form.press("$id.leave.keep", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP_EDITING), null, IphonePressStyle.SECOND, answering, false, emptyList()) { _, run ->
            actions.keepItemEditor(itemId, number)
            run.done()
        }
        val body = listOf(IphoneRow.Line("$ask.line", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_BODY), IphoneLineLook.PLAIN))
        return IphoneRow.Ask(ask, IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_TITLE), body, yes, no, false)
    }
}
