package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.client.Strength

/** One line under a field where a new master password is chosen: its words and its tone. */
class IphoneStrengthLine internal constructor(val text: IphoneText, val tone: IphoneTone)

/**
 * The lines that judge a new master password while it is typed, drawn by Swift under an input that asks for them
 * ([IphoneRow.Input.strength]). The text of a secret field stays in Swift until a press, so Swift asks here with the
 * typed text, on every change.
 *
 * The lines are the Android app's for the same text, from the same calls of [Strength] in the same order: first one of
 * three (below the master-password floor, in the error tone; else the strength, with a caveat in the caution tone where
 * a pattern cost it a score; else the strength, plain), then the pattern's own warning (caution), then the caution about
 * characters outside ASCII. No line for an empty text. Advice only: the floor that refuses is checked at the press.
 *
 * This object holds nothing: no property, no cache, nothing logged; the text lives only for the call. A call from Swift
 * must never throw (an exception there ends the app), so anything thrown while judging is contained and answers no
 * line: the person then learns of a weak password from the refusal at the press, as before.
 */
object IphoneStrengthLines {
    fun lines(typed: String): List<IphoneStrengthLine> =
        try {
            judged(typed)
        } catch (e: Throwable) {
            emptyList()
        }

    private fun judged(typed: String): List<IphoneStrengthLine> {
        if (typed.isEmpty()) return emptyList()
        val label = Strength.label(Strength.estimateStrength(typed))
        val pattern = Strength.patternWarning(typed)
        val out = ArrayList<IphoneStrengthLine>(3)
        out += when {
            !Strength.meetsMasterPasswordFloor(typed) ->
                IphoneStrengthLine(IphoneText.ph(IphonePlaceholder.STRENGTH_TOO_WEAK, label), IphoneTone.ERROR)
            pattern != null ->
                IphoneStrengthLine(IphoneText.ph(IphonePlaceholder.STRENGTH_WEAKER_THAN_IT_LOOKS, label), IphoneTone.CAUTION)
            else ->
                IphoneStrengthLine(IphoneText.ph(IphonePlaceholder.STRENGTH_LABEL, label), IphoneTone.PLAIN)
        }
        if (pattern != null) out += IphoneStrengthLine(IphoneText.Plain(pattern), IphoneTone.CAUTION)
        if (Strength.masterPasswordHasNonAscii(typed)) {
            out += IphoneStrengthLine(IphoneText.ph(IphonePlaceholder.STRENGTH_NON_ASCII), IphoneTone.CAUTION)
        }
        return out
    }
}
