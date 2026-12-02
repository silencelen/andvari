package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultSyncState

/**
 * The rows of the open vault ([AppPhase.UNLOCKED], none of the account's own screens open), in the phone's order: what
 * needs the person wherever they are ([above]), the search, the Add press while something can be saved ([canAdd]), the
 * items as the engine's state gives them (or one line where it gives none), the lock, and one quiet line for
 * what is not drawn yet. While the model holds an item on show ([IphoneTrustModel.itemOnShow]) and the content still has
 * it, that item's own page ([IphoneItemRows]) stands in place of the search and the items, under the same key; while a
 * new item's editor stands ([IphoneTrustModel.addingItem]), that editor ([IphoneItemNewRows]) stands there in the same
 * way. Only what the engine's summary of an item gives is drawn ([ItemSummary]), never a secret, and
 * only while the vault is open: the content the model hands goes at a lock, a sign-out or a session's end, and so does
 * everything this list drew of it. The list's key carries the number of the vault's opening ([keyMark]), so that a search
 * typed, or a press kept, in one opening is never read or acted on in the next.
 */
internal object IphoneVaultRows {
    const val SEARCH = "vault.search"
    const val ITEMS = "vault.items"
    const val EMPTY = "vault.empty"
    const val LOCK = "vault.lock"
    const val MORE = "vault.more.notDrawn"
    const val CARD = "vault.card"
    const val STOPPED = "vault.stopped"
    const val RESTORED = "vault.restored"
    const val LINK_NOT_USED = "vault.linkNotUsed"
    const val LINK_NOT_USED_DISMISS = "vault.linkNotUsed.dismiss"
    const val ABOVE_MORE = "vault.above.notDrawn"
    const val ADD = "vault.add"
    const val ADD_CANCEL = "vault.add.cancel"

    /** The form's flag of a search field whose text the engine's query holds while an item's page is drawn. */
    private const val SEARCH_HELD = "vault.search.held"

    /** What a key of this list carries after its screen's own key. */
    private const val MARK = "@vault"

    /** What stands between the parts of an entry's second line. */
    private const val PARTS = " · "

    /** The list draws [snapshot]: the vault is open on an account and none of the account's own screens is. */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean {
        val a = snapshot.account ?: return false
        return place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null &&
            a.kit == null && a.deviceLink == null && a.opened == null && a.comparing == null && a.contacts == null &&
            a.links == null && a.members == null && a.moving == null && a.devices == null && a.recovery == null &&
            a.deletion == null && a.twoStep == null
    }

    /** The mark of the vault's opening on show for a key of this list, as [model] numbers openings. */
    fun keyMark(model: IphoneTrustModel): String = MARK + (model.openingNow()?.toString() ?: "-")

    /**
     * The search typed into [form] reaches the open content's query once per change: the engine is asked only when the
     * text differs from the query it holds. Nothing is asked unless [form] is this list's, nor while the query holds the
     * field's text ([searchHeld]).
     */
    fun search(form: IphoneForm, model: IphoneTrustModel) {
        if (form.key?.contains(MARK) != true || searchHeld(form)) return
        val content = model.content.value ?: return
        val typed = form.echoed(SEARCH)
        if (content.state.query != typed) content.setQuery(typed)
    }

    fun open(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList {
        val list = form.list(key, false, false, false) { frame(rows(form, model, now, actions)) }
        searchBack(form, model)
        return list
    }

    /**
     * The search field's text is held by the engine's query while an item's page stands in its place ([SEARCH_HELD],
     * raised at an entry's tap): the form keeps no text of a field it does not draw.
     */
    private fun searchHeld(form: IphoneForm): Boolean = form.flag(SEARCH_HELD) && SEARCH !in form.keptTexts

    /** The list drawn again after an item's page: its field gets back the query it held, so the engine's query stays. */
    private fun searchBack(form: IphoneForm, model: IphoneTrustModel) {
        if (!searchHeld(form)) return
        val query = model.content.value?.state?.query.orEmpty()
        if (query.isNotEmpty()) form.typed(SEARCH, query)
    }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val content = model.content.value
        // The item's page, read from the content at every build: an item that is gone draws the list again.
        val onShow = model.itemOnShowDetail()
        val rows = ArrayList<IphoneRow>()
        if (content != null && onShow != null) {
            rows += above(form, model, s, actions)
            rows += IphoneItemRows.rows(form, content, onShow, s.busy, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // A new item's editor of this opening stands in place of the search, the items and the Add.
        val adding = model.addingOnShow()
        if (content != null && adding != null) {
            rows += above(form, model, s, actions)
            rows += IphoneItemNewRows.rows(form, content, adding, s.busy, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The field is what the query is: a list built after the form was dropped (an account's screen came and went)
        // shows an empty field, and the engine's query follows it.
        search(form, model)
        val state = model.content.value?.state
        val items = state?.items.orEmpty()
        rows += above(form, model, s, actions)
        rows += form.input(SEARCH, IphoneSentences.placeholder(IphonePlaceholder.VAULT_SEARCH), IphoneInputKind.PLAIN, false, false, false, true, null)
        if (state != null && canAdd(state)) rows += addRows(form, model, s, actions)
        if (items.isEmpty()) {
            val words = if (state?.query.orEmpty().isNotBlank()) IphonePlaceholder.VAULT_NO_MATCH else IphonePlaceholder.VAULT_EMPTY
            rows += IphoneRow.Line(EMPTY, IphoneSentences.placeholder(words), IphoneLineLook.QUIET)
        } else {
            // An entry's tap opens its item's page; the field's text is then held by the engine's query.
            rows += form.many(
                ITEMS,
                items.map { item ->
                    form.entry(ITEMS, item.itemId, IphoneText.Plain(item.name), IphoneText.Plain(detail(item)), !s.busy) { run ->
                        run.setFlag(SEARCH_HELD, true)
                        actions.openItem(item.itemId)
                        run.done()
                    }
                },
            )
        }
        rows += lockPress(form, s, actions)
        // Sharing and the settings are drawn later: one quiet line in their place.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /** Anything can be saved at all, as Android offers its Add and its Save: the server is not stopped, nor the sync. */
    fun canAdd(state: ContentState): Boolean = !state.serverStopped && state.sync != VaultSyncState.STOPPED

    /**
     * The Add press, as Android offers it on the plain list; while the model holds that the kinds are asked
     * ([IphoneTrustModel.addKindsAsked]), in its place one press per kind with the kind's words and a quiet cancel that
     * puts the Add press back. A kind's press opens the new item's editor ([IphoneActions.openAddingItem]); the search
     * field's text is then held by the engine's query, as at an entry's tap.
     */
    private fun addRows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val enabled = !s.busy
        if (!model.addKindsAsked) {
            return listOf(
                form.press(ADD, IphoneSentences.placeholder(IphonePlaceholder.ITEM_ADD), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                    actions.askAddKinds()
                    run.done()
                },
            )
        }
        val rows = ArrayList<IphoneRow>()
        for (kind in IphoneItemNewRows.KINDS) {
            rows += form.press("$ADD.$kind", IphoneSentences.placeholder(kindPlaceholder(kind)), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                run.setFlag(SEARCH_HELD, true)
                actions.openAddingItem(kind)
                run.done()
            }
        }
        rows += form.press(ADD_CANCEL, IphoneSentences.placeholder(IphonePlaceholder.ITEM_CANCEL), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.cancelAddKinds()
            run.done()
        }
        return rows
    }

    private fun lockPress(form: IphoneForm, s: AppSnapshot, actions: IphoneActions): IphoneRow =
        form.press(LOCK, IphoneSentences.placeholder(IphonePlaceholder.LOCK), null, IphonePressStyle.SECOND, !s.busy, false, emptyList()) { _, run ->
            actions.lock()
            run.done()
        }

    /**
     * What needs the person above the search, in the phone's order: the server's card, its lines only ([cardRows]); the
     * line of a stopped server ([stoppedLine]); the lines of a copy stopped at a jump of the server's change counter, where
     * [restoredStopSaid] holds; the line of a link this account could not use, with the quiet press that puts it away
     * ([IphoneActions.dismissLinkNotUsed]), enabled only while the engine is not busy; and one quiet line for the offers,
     * notices and prompts that are drawn later.
     */
    private fun above(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val a = s.account ?: return emptyList()
        val instance = s.instance
        val card = instance?.card
        val rows = ArrayList<IphoneRow>()
        if (instance != null) rows += cardRows(instance.card, instance.label.origin)
        stoppedLine(model, s, a)?.let { rows += IphoneRow.Line(STOPPED, it, IphoneLineLook.ERROR) }
        if (restoredStopSaid(a.serverStopped, a.signedOutByServer, card)) {
            a.restoredStop.forEachIndexed { i, line -> rows += IphoneRow.Line("$RESTORED.$i", IphoneSentences.line(line), IphoneLineLook.ERROR) }
        }
        a.inviteNotUsed?.let { line ->
            rows += IphoneRow.Line(LINK_NOT_USED, IphoneSentences.line(line), IphoneLineLook.PLAIN)
            // The id holds a mark of this notice, so that a press read for one notice finds no row once another stands.
            val id = LINK_NOT_USED_DISMISS + "." + line.key.name + "." + line.hashCode()
            rows += form.press(id, IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, !s.busy, false, emptyList()) { _, run ->
                actions.dismissLinkNotUsed(line)
                run.done()
            }
        }
        // A kit due after a move, unfinished moves, moves stored outside a run, notes of a move, notices of waiting
        // changes and prompts are drawn later: one quiet line in their place.
        if (a.kitAfterMove != null || a.unfinishedMoves.isNotEmpty() || a.movesStoredOutside.isNotEmpty() || a.moveNotes.isNotEmpty() ||
            a.waitingNotices.isNotEmpty() || a.prompts.isNotEmpty()
        ) {
            rows += IphoneRow.Line(ABOVE_MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        }
        return rows
    }

    /**
     * The server's card as the changed server's screen draws it, its titles, bodies and lines only, with the same texts and
     * looks. Where that screen has a press for the card (forget the server, follow a move or forget the other server, the
     * gate of a changed kind), one quiet line stands in its place; the gate's own question is not drawn here.
     */
    private fun cardRows(card: InstanceCardState, origin: String): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        when (card) {
            is InstanceCardState.Withheld -> rows += cardLine(IphoneText.of(CopyKey.CARD_WITHHELD))
            is InstanceCardState.NotVerified -> rows += cardLine(IphoneText.Plain(IphoneApproved.CARD_NOT_VERIFIED))
            is InstanceCardState.UpdateAndvari -> rows += cardLine(IphoneText.of(card.sentence))
            is InstanceCardState.Moved -> {
                rows += cardLine(IphoneSentences.line(card.line))
                if (card.alreadyPinnedThere) {
                    rows += IphoneRow.Title("$CARD.title", IphoneText.Plain(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_TITLE), false, false)
                    rows += IphoneRow.Line("$CARD.body", IphoneText.approved(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_BODY, card.toOrigin), IphoneLineLook.PLAIN)
                }
            }
            is InstanceCardState.KindChanged -> if (card.putOff) {
                rows += IphoneRow.Line("$CARD.putOff", IphoneSentences.placeholder(IphonePlaceholder.KIND_CHANGE_PUT_OFF), IphoneLineLook.PLAIN)
            }
            is InstanceCardState.Stopped -> rows += IphoneRow.Line("$CARD.line", IphoneText.of(CopyKey.CARD_FORK), IphoneLineLook.ERROR)
            is InstanceCardState.Damaged -> {
                rows += IphoneRow.Title("$CARD.title", IphoneText.Plain(IphoneApproved.CARD_RECORD_DAMAGED_TITLE), false, false)
                rows += IphoneRow.Line("$CARD.body", IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, origin), IphoneLineLook.PLAIN)
            }
            else -> Unit
        }
        val pressed = card is InstanceCardState.Stopped || card is InstanceCardState.Damaged || card is InstanceCardState.Moved ||
            card is InstanceCardState.KindChanged
        if (pressed) rows += IphoneRow.Line("$CARD.notDrawn", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    private fun cardLine(text: IphoneText): IphoneRow = IphoneRow.Line("$CARD.line", text, IphoneLineLook.PLAIN)

    /**
     * The line of a server stopped on this device: a session the server ended says so, with the account's own end line
     * where it has one; anything else is a fork, unless the server's card already says it.
     */
    private fun stoppedLine(model: IphoneTrustModel, s: AppSnapshot, account: AccountSnapshot): IphoneText? = when {
        !account.serverStopped -> null
        model.openedSignedOutByServer(s) -> account.endLine?.let { IphoneText.of(it) } ?: IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER_OPEN)
        s.instance?.card is InstanceCardState.Stopped -> null
        else -> IphoneText.of(CopyKey.CARD_FORK)
    }

    /**
     * Where several stops hold, a fork is said first, then a session the server ended, then the stop at a jump of the
     * counter: its lines are drawn only where none of the others holds.
     */
    internal fun restoredStopSaid(serverStopped: Boolean, signedOutByServer: Boolean, card: InstanceCardState?): Boolean = when {
        serverStopped -> false
        signedOutByServer -> false
        card is InstanceCardState.Stopped -> false
        card is InstanceCardState.Damaged -> false
        else -> true
    }

    /** An entry's second line: the item's own line, then the wait for the server where it waits, then its shared vault. */
    private fun detail(item: ItemSummary): String =
        listOfNotNull(secondLine(item), if (item.pendingSync) words(IphonePlaceholder.ITEM_WAITING) else null, sharedVaultMark(item)).joinToString(PARTS)

    /**
     * A login's username, else its address, else its kind; a card's brand (its kind where none is known) and its last four
     * digits, else its kind; any other item's kind. No more of a card's number than the last four.
     */
    private fun secondLine(item: ItemSummary): String = when (item.type) {
        "login" -> item.username?.takeIf { it.isNotBlank() } ?: item.host?.takeIf { it.isNotBlank() } ?: kindWords("login")
        "card" -> item.cardLastFour?.takeIf { it.isNotEmpty() }?.let { last -> (item.cardBrand ?: kindWords("card")) + " ••" + last }
            ?: kindWords("card")
        else -> kindWords(item.type)
    }

    /** The shared vault's name (its own words where this device holds no name); none for the personal vault. */
    private fun sharedVaultMark(item: ItemSummary): String? =
        if (!item.sharedVault) null else item.vaultName?.takeIf { it.isNotBlank() } ?: words(IphonePlaceholder.LIST_SHARED_VAULT)

    internal fun kindWords(type: String): String = words(kindPlaceholder(type))

    /** The words of an item's kind, as the engine's detail names the kind. */
    private fun kindPlaceholder(type: String): IphonePlaceholder = when (type) {
        "login" -> IphonePlaceholder.KIND_LOGIN
        "card" -> IphonePlaceholder.KIND_CARD
        "note" -> IphonePlaceholder.KIND_NOTE
        else -> IphonePlaceholder.KIND_OTHER
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()
}
