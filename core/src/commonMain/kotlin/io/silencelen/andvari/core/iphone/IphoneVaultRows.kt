package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ContentVault
import io.silencelen.andvari.core.app.content.SpaceVerdict
import io.silencelen.andvari.core.app.content.VaultSyncState

/**
 * The rows of the open vault ([AppPhase.UNLOCKED], none of the account's own screens open), in the phone's order: what
 * needs the person wherever they are ([above]), the search, the sort and the filter by kind ([controlRows]), the Add press
 * while something can be saved ([canAdd]), the items as the engine's state gives them, cut and ordered as those hold
 * ([listView]) (or one line where none stands), the lock, and one quiet line for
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
    const val SYNC = "vault.sync"
    const val ERROR = "vault.error"
    const val ERROR_CLOSE = "vault.error.close"
    const val SPACE = "vault.space"
    const val NOTICE = "vault.notice"
    const val SORT = "vault.sort"
    const val KIND = "vault.kind"
    const val KIND_CANCEL = "vault.kind.cancel"

    /** Every kind, for the filter by kind. */
    const val KIND_ALL = "all"

    /** The filter's choices, in Android's order: every kind, then one of the three. */
    val KIND_CHOICES = listOf(KIND_ALL, "login", "note", "card")

    const val VAULT_IN = "vault.in"
    const val VAULT_IN_CLOSED_LINE = "vault.in.closedLine"

    /** Every vault, for the filter by vault. */
    const val VAULT_ALL = "all"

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
        val searched = state?.items.orEmpty()
        val vault = effectiveVault(model.listVault, state?.vaults.orEmpty())
        val items = listView(searched, model.listByRecent, model.listKind, vault)
        rows += above(form, model, s, actions)
        if (state != null) rows += stateLines(form, state, rows.any { it.id == STOPPED }, s, actions)
        rows += form.input(SEARCH, IphoneSentences.placeholder(IphonePlaceholder.VAULT_SEARCH), IphoneInputKind.PLAIN, false, false, false, true, null)
        if (state != null) rows += controlRows(form, model, s, actions)
        if (state != null) rows += vaultRows(form, model, state, vault, s, actions)
        if (state != null && canAdd(state)) rows += addRows(form, model, s, actions)
        if (items.isEmpty()) {
            // Nothing matches a search or a filter that leaves nothing of the items; else the vault holds nothing yet.
            val filtering = searched.isNotEmpty() && (model.listKind != KIND_ALL || vault != VAULT_ALL)
            val words = if (state?.query.orEmpty().isNotBlank() || filtering) IphonePlaceholder.VAULT_NO_MATCH else IphonePlaceholder.VAULT_EMPTY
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

    /**
     * The items on show, as Android's list: the content's items (already searched and in name order), cut to [kind]
     * unless it is every kind and to [vault] unless it is every vault, then by the last change, newest first, where
     * [recent] holds; a stable sort, so items changed at the same time keep their name order. [vault] is the vault in
     * force ([effectiveVault]).
     */
    internal fun listView(items: List<ItemSummary>, recent: Boolean, kind: String, vault: String = VAULT_ALL): List<ItemSummary> {
        var out = items
        if (kind != KIND_ALL) out = out.filter { it.type == kind }
        if (vault != VAULT_ALL) out = out.filter { it.vaultId == vault }
        if (recent) out = out.sortedByDescending { it.updatedAt }
        return out
    }

    /**
     * The vault filter in force, as Android's: [held], unless it names a vault [vaults] no longer lists, which counts as
     * every vault ([VAULT_ALL]), never a silently empty list.
     */
    internal fun effectiveVault(held: String, vaults: List<ContentVault>): String =
        if (held != VAULT_ALL && vaults.none { it.vaultId == held }) VAULT_ALL else held

    /**
     * The vault's press, only where the content lists more than one vault, with the words of the vault in force ([vault]):
     * every vault, or that vault's name as the content gives it. While the model holds that the vault's choices are asked
     * ([IphoneTrustModel.listVaultsAsked]), in its place a quiet press for every vault, one per listed vault in the
     * content's order (a vault closed for writing followed by its closed line, as Android's menu entry carries it) and a
     * quiet cancel. Under them, the closed line of the vault in force where it is closed, as Android says it above its
     * items. Enabled only while the engine is not busy.
     */
    private fun vaultRows(form: IphoneForm, model: IphoneTrustModel, state: ContentState, vault: String, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val vaults = state.vaults
        if (vaults.size < 2) return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        val inForce = vaults.firstOrNull { it.vaultId == vault }
        if (!model.listVaultsAsked) {
            val label = inForce?.let { IphoneText.Plain(it.name) } ?: IphoneSentences.placeholder(IphonePlaceholder.LIST_ALL_VAULTS)
            rows += form.press(VAULT_IN, label, null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.askListVaults()
                run.done()
            }
        } else {
            rows += form.press("$VAULT_IN.$VAULT_ALL", IphoneSentences.placeholder(IphonePlaceholder.LIST_ALL_VAULTS), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.chooseListVault(VAULT_ALL)
                run.done()
            }
            for (v in vaults) {
                val id = "$VAULT_IN.${v.vaultId}"
                rows += form.press(id, IphoneText.Plain(v.name), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                    actions.chooseListVault(v.vaultId)
                    run.done()
                }
                v.closedLine?.let { rows += IphoneRow.Line("$id.closed", IphoneText.Plain(it), IphoneLineLook.QUIET) }
            }
            rows += form.press("$VAULT_IN.cancel", IphoneSentences.placeholder(IphonePlaceholder.ITEM_CANCEL), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.cancelListVaults()
                run.done()
            }
        }
        inForce?.closedLine?.let { rows += IphoneRow.Line(VAULT_IN_CLOSED_LINE, IphoneText.Plain(it), IphoneLineLook.QUIET) }
        return rows
    }

    /**
     * The sort's press, with the words of the sort in force, and the kind's press, with the words of the kind in force;
     * while the model holds that the kind's choices are asked ([IphoneTrustModel.listKindsAsked]), in the kind press's
     * place one quiet press per choice and a quiet cancel. Enabled only while the engine is not busy.
     */
    private fun controlRows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        val sortWords = if (model.listByRecent) IphonePlaceholder.LIST_SORT_RECENT else IphonePlaceholder.LIST_SORT_NAME
        rows += form.press(SORT, IphoneSentences.placeholder(sortWords), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.toggleListSort()
            run.done()
        }
        if (!model.listKindsAsked) {
            rows += form.press(KIND, IphoneSentences.placeholder(kindFilterWords(model.listKind)), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.askListKinds()
                run.done()
            }
            return rows
        }
        for (kind in KIND_CHOICES) {
            rows += form.press("$KIND.$kind", IphoneSentences.placeholder(kindFilterWords(kind)), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.chooseListKind(kind)
                run.done()
            }
        }
        rows += form.press(KIND_CANCEL, IphoneSentences.placeholder(IphonePlaceholder.ITEM_CANCEL), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.cancelListKinds()
            run.done()
        }
        return rows
    }

    /** The words of the filter by kind: one of the three kinds, else every kind. */
    private fun kindFilterWords(kind: String): IphonePlaceholder = when (kind) {
        "login" -> IphonePlaceholder.LIST_LOGINS
        "note" -> IphonePlaceholder.LIST_NOTES
        "card" -> IphonePlaceholder.LIST_CARDS
        else -> IphonePlaceholder.LIST_ALL_TYPES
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
     * What the content's state says directly before the search, in the phone's order: how the last sync went ([syncText]),
     * the content's error with a quiet close, the line of a copy that went on although it may not fit, and the notices
     * about vaults, each with a quiet close. A close's id carries a mark of what it puts away, so that a press read for one
     * error or notice finds no row once another stands. The closes are enabled only while the engine is not busy.
     */
    private fun stateLines(form: IphoneForm, state: ContentState, stoppedSaid: Boolean, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val enabled = !s.busy
        syncText(state, stoppedSaid)?.let { rows += IphoneRow.Line(SYNC, it, IphoneLineLook.QUIET) }
        state.error?.let { error ->
            rows += IphoneRow.Line(ERROR, IphoneText.Plain(error), IphoneLineLook.ERROR)
            val id = ERROR_CLOSE + "." + error.hashCode()
            rows += form.press(id, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.dismissContentError()
                run.done()
            }
        }
        val space = state.space
        val spaceLine = space?.line
        if (space != null && spaceLine != null && space.verdict == SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES) {
            rows += IphoneRow.Line(SPACE, IphoneSentences.line(spaceLine), IphoneLineLook.QUIET)
        }
        for (notice in state.vaultNotices) {
            val id = NOTICE + "." + notice.id
            rows += IphoneRow.Line(id, IphoneText.Plain(notice.text), if (notice.warning) IphoneLineLook.ERROR else IphoneLineLook.PLAIN)
            rows += form.press("$id.close", IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.dismissVaultNotice(notice.id)
                run.done()
            }
        }
        return rows
    }

    /**
     * How the last sync went, as the phone says it: a copy being removed says its own line first; then a stop (not where
     * the stopped line already stands on the list, [stoppedSaid]), an older vault refused, a sync refused, offline with
     * the changes waiting, changes waiting, not synced yet; nothing when all is well.
     */
    private fun syncText(state: ContentState, stoppedSaid: Boolean): IphoneText? = when {
        state.removingLine != null -> IphoneText.Plain(state.removingLine)
        state.serverStopped || state.sync == VaultSyncState.STOPPED -> if (stoppedSaid) null else IphoneText.ph(IphonePlaceholder.SYNC_STOPPED)
        state.sync == VaultSyncState.ROLLBACK -> IphoneText.ph(IphonePlaceholder.SYNC_ROLLBACK)
        state.sync == VaultSyncState.REFUSED -> IphoneText.ph(IphonePlaceholder.SYNC_REFUSED)
        state.sync == VaultSyncState.OFFLINE -> IphoneText.ph(IphonePlaceholder.SYNC_OFFLINE, state.queued.toString())
        state.queued > 0 -> IphoneText.ph(IphonePlaceholder.SYNC_QUEUED, state.queued.toString())
        state.sync == VaultSyncState.NOT_YET -> IphoneText.ph(IphonePlaceholder.SYNC_NOT_YET)
        else -> null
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
