package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ItemDetail

/**
 * The rows of the editor that stands on an item's page, in place of all the page's own rows (no secret, no copy, no code,
 * no Delete): the way back, which asks before leaving and closes nothing; the title with the item's kind as Android
 * gives it; the name, starting with the item's name read from the content at the ask only; and one quiet line for what
 * is not drawn yet; the engine's message of a save that was not done, where one is held; and the save press, which
 * changes the name alone. While the question for leaving stands, it is the editor's last row, in place; while a save
 * runs, neither the way back nor the question's answers are enabled. Every id carries the editor's number
 * ([IphoneTrustModel.ItemEditor.number]), so nothing kept from one editor (a press, a start, a typed text) is read or
 * acts in another.
 */
internal object IphoneItemEditRows {
    /** The root of every id of the editor and of the page's Edit press. */
    const val ROOT = "vault.item.edit"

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
        rows += IphoneRow.Line("$id.more.notDrawn", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        editor.said?.let { rows += IphoneRow.Line("$id.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        rows += savePress(form, id, itemId, opening, number, canSave && !busy && !editor.saving, editor.saving, actions)
        if (editor.leaveAsked) rows += leaveAsk(form, id, itemId, number, leaving, actions)
        return rows
    }

    /**
     * The save press, as Android's editor offers it: it sends the name as typed, and its run ends with the engine's
     * answer ([IphoneActions.saveItem], for the item, the opening and the editor of this list only).
     */
    private fun savePress(
        form: IphoneForm,
        id: String,
        itemId: String,
        opening: Any,
        number: Long,
        enabled: Boolean,
        saving: Boolean,
        actions: IphoneActions,
    ): IphoneRow.Press {
        val name = "$id.name"
        return form.press("$id.save", IphoneSentences.placeholder(IphonePlaceholder.ITEM_SAVE), null, IphonePressStyle.MAIN, enabled, saving, listOf(name)) { typed, run ->
            actions.saveItem(itemId, opening, number, typed[name].orEmpty()) { run.done() }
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
