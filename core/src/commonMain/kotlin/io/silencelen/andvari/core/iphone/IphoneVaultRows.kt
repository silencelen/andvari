package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary

/**
 * The rows of the open vault ([AppPhase.UNLOCKED], none of the account's own screens open), in the phone's order: the
 * search, the items as the engine's state gives them (or one line where it gives none), the lock, and one quiet line for
 * what is not drawn yet. Only what the engine's summary of an item gives is drawn ([ItemSummary]), never a secret, and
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
     * text differs from the query it holds. Nothing is asked unless [form] is this list's.
     */
    fun search(form: IphoneForm, model: IphoneTrustModel) {
        if (form.key?.contains(MARK) != true) return
        val content = model.content.value ?: return
        val typed = form.echoed(SEARCH)
        if (content.state.query != typed) content.setQuery(typed)
    }

    fun open(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) { frame(rows(form, model, now, actions)) }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        // The field is what the query is: a list built after the form was dropped (an account's screen came and went)
        // shows an empty field, and the engine's query follows it.
        search(form, model)
        val state = model.content.value?.state
        val items = state?.items.orEmpty()
        val rows = ArrayList<IphoneRow>()
        rows += form.input(SEARCH, IphoneSentences.placeholder(IphonePlaceholder.VAULT_SEARCH), IphoneInputKind.PLAIN, false, false, false, true, null)
        if (items.isEmpty()) {
            val words = if (state?.query.orEmpty().isNotBlank()) IphonePlaceholder.VAULT_NO_MATCH else IphonePlaceholder.VAULT_EMPTY
            rows += IphoneRow.Line(EMPTY, IphoneSentences.placeholder(words), IphoneLineLook.QUIET)
        } else {
            // An item's own page is drawn later: each entry stands, not enabled.
            rows += form.many(ITEMS, items.map { item -> form.entry(ITEMS, item.itemId, IphoneText.Plain(item.name), IphoneText.Plain(detail(item)), false) { run -> run.done() } })
        }
        rows += form.press(LOCK, IphoneSentences.placeholder(IphonePlaceholder.LOCK), null, IphonePressStyle.SECOND, !s.busy, false, emptyList()) { _, run ->
            actions.lock()
            run.done()
        }
        // Adding and opening items, sharing and the settings are drawn later: one quiet line in their place.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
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

    private fun kindWords(type: String): String = words(
        when (type) {
            "login" -> IphonePlaceholder.KIND_LOGIN
            "card" -> IphonePlaceholder.KIND_CARD
            "note" -> IphonePlaceholder.KIND_NOTE
            else -> IphonePlaceholder.KIND_OTHER
        },
    )

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()
}
