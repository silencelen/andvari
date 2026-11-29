package io.silencelen.andvari.core.iphone

/**
 * The rows of the screen on show ([IphoneScreens.rows]). No screen is drawn as rows yet: every place gets one line that
 * says so, under an id that holds the screen's class, so that the Swift view and its tests can walk every screen.
 */
internal object IphoneScreenRows {
    /** The phase and the kind of screen, not the screen object: two objects of one class are one screen. */
    fun keyOf(place: Place): String = place.phase.name + ":" + nameOf(place)

    private fun nameOf(place: Place): String = place.screen?.simpleName ?: "none"

    fun of(form: IphoneForm, place: Place): IphoneRowList = notDrawn(form, place)

    /** The list of a screen whose rows are not built yet. */
    fun notDrawn(form: IphoneForm, place: Place): IphoneRowList = form.list(keyOf(place), false, false, false) {
        listOf(IphoneRow.Line("notDrawn." + nameOf(place), IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET))
    }
}
