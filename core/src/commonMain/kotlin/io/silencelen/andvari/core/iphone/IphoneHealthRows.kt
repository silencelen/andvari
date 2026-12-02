package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.content.ContentState

/**
 * The Password health page of the open vault, in Android's order: a way back that lets the content's view go
 * ([IphoneActions.closeHealth]) and its title; the view's message, where it has one, with a quiet Close
 * ([IphoneActions.dismissHealthMessage]); the seven counts, one line each ([tiles], [tileText], [tileLook]); Check again
 * ([IphoneActions.refreshHealth]), enabled only while nothing is busy; and one quiet line for what is not drawn yet.
 */
internal object IphoneHealthRows {
    const val BACK = "vault.health.back"
    const val TITLE = "vault.health.title"
    const val MESSAGE = "vault.health.message"
    const val MESSAGE_CLOSE = "vault.health.message.close"
    const val TILE = "vault.health.tile"
    const val REFRESH = "vault.health.refresh"
    const val MORE = "vault.health.more.notDrawn"

    /** What stands between the Breached count and what qualifies it, as Android's card says it. */
    private const val HINT_PARTS = " · "

    /** One of the seven counts: its label, its value as text, its verdict (null: none) and what qualifies it. */
    internal class Tile(val label: IphonePlaceholder, val value: String, val bad: Boolean?, val hint: String?)

    fun rows(form: IphoneForm, state: ContentState, h: HealthView, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeHealth() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH), false, false)
        h.message?.let {
            rows += IphoneRow.Line(MESSAGE, IphoneText.Plain(it), IphoneLineLook.PLAIN)
            rows += form.press(MESSAGE_CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.dismissHealthMessage()
                run.done()
            }
        }
        tiles(h.tiles).forEachIndexed { n, t -> rows += IphoneRow.Line("$TILE.$n", IphoneText.Plain(tileText(t)), tileLook(t.bad)) }
        val free = !s.busy && !state.busy
        rows += form.press(REFRESH, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_REFRESH), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.refreshHealth()
            run.done()
        }
        // The breach check, the lists and the offers are drawn later: one quiet line in their place.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * The seven counts in Android's order. A count above nought is bad and nought is good; the logins have no verdict;
     * the breached count has none while it is not known (shown as a question mark) or while the view qualifies a count
     * of nought ([HealthTilesView.breachedHint]), and is bad above nought.
     */
    internal fun tiles(t: HealthTilesView): List<Tile> {
        fun n(label: IphonePlaceholder, v: Int, judged: Boolean = true) = Tile(label, v.toString(), if (judged) v > 0 else null, null)
        val breached = t.breached
        return listOf(
            n(IphonePlaceholder.HEALTH_TILE_LOGINS, t.logins, judged = false),
            n(IphonePlaceholder.HEALTH_TILE_WEAK, t.weak),
            n(IphonePlaceholder.HEALTH_TILE_REUSED, t.reused),
            Tile(
                IphonePlaceholder.HEALTH_TILE_BREACHED, breached?.toString() ?: "?",
                when {
                    breached == null -> null
                    breached > 0 -> true
                    t.breachedHint != null -> null
                    else -> false
                },
                t.breachedHint,
            ),
            n(IphonePlaceholder.HEALTH_TILE_DUPLICATES, t.duplicates),
            n(IphonePlaceholder.HEALTH_TILE_UNCHECKED, t.unchecked),
            n(IphonePlaceholder.HEALTH_TILE_FAILING, t.failing),
        )
    }

    /** A count's one line, as Android's card says it to a screen reader: its label, a colon, its value, and what qualifies it. */
    internal fun tileText(t: Tile): String =
        IphoneSentences.placeholder(t.label).shown() + ": " + t.value + (t.hint?.let { HINT_PARTS + it } ?: "")

    /** The look of a count's verdict: bad in the error look, good plain, none quiet. */
    internal fun tileLook(bad: Boolean?): IphoneLineLook = when (bad) {
        null -> IphoneLineLook.QUIET
        true -> IphoneLineLook.ERROR
        false -> IphoneLineLook.PLAIN
    }
}
