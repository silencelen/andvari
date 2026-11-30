package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen

/**
 * The rows of the screen on show ([IphoneScreens.rows]). A screen whose rows are built gets them ([IphoneEntryRows]);
 * every other place gets one line that says it is not drawn yet, under an id that holds the screen's class, so that the
 * Swift view and its tests can walk every screen.
 */
internal object IphoneScreenRows {
    /** The phase and the kind of screen, not the screen object: two objects of one class are one screen. */
    fun keyOf(place: Place): String = place.phase.name + ":" + nameOf(place)

    private fun nameOf(place: Place): String = place.screen?.simpleName ?: "none"

    /**
     * The list for [place], the place of [snapshot]: its taps call [actions], with the screen object of the snapshot
     * [now] gives when the list is built (at the read, and again at a tap). Every list, the not-drawn one too, has the
     * rows above every screen ([IphoneFrameRows]) in front of its own, built inside the list's build.
     */
    fun of(form: IphoneForm, model: IphoneTrustModel, place: Place, snapshot: AppSnapshot, actions: IphoneActions, now: () -> AppSnapshot): IphoneRowList {
        val entry = snapshot.entry
        val frame: (List<IphoneRow>) -> List<IphoneRow> = { own -> IphoneFrameRows.inFront(form, model, now, own) }
        return when {
            place.screen == EntryScreen.FirstRun::class && entry is EntryScreen.FirstRun ->
                IphoneEntryRows.firstRun(form, keyOf(place), now, actions, frame)
            place.screen == EntryScreen.SignInChoice::class && entry is EntryScreen.SignInChoice ->
                IphoneEntryRows.signInChoice(form, keyOf(place), now, actions, frame)
            place.screen == EntryScreen.Forgot::class && entry is EntryScreen.Forgot ->
                IphoneEntryRows.forgot(form, keyOf(place), now, actions, frame)
            else -> notDrawn(form, place, frame)
        }
    }

    /** The list of a screen whose rows are not built yet; [frame] puts the rows above every screen in front. */
    fun notDrawn(form: IphoneForm, place: Place, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(keyOf(place), false, false, false) {
            frame(listOf(IphoneRow.Line("notDrawn." + nameOf(place), IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)))
        }
}
