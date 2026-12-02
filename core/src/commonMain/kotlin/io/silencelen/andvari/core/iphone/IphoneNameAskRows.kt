package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey

/**
 * The question for the name this account goes by in its links ([IphoneTrustModel.nameAsk]), drawn over whatever screen
 * stands while it is open, as Android draws it: the shared code's sentence as the question; a field for the name, empty
 * at first and learned by the keyboard as a name is; the engine's refusal of a name under it; Cancel
 * ([IphoneActions.dropNameAsk]), which does nothing else; and Continue ([IphoneActions.giveOwnName]), which gives the
 * typed text once and is off while the field is empty or the app is busy. Both act only on the question they were
 * drawn for. Nothing typed stands in an id or a line.
 */
internal object IphoneNameAskRows {
    const val ASK = "frame.nameAsk"
    const val FIELD = "$ASK.field"
    const val REFUSED = "$ASK.refused"
    const val GIVE = "$ASK.give"
    const val CANCEL = "$ASK.cancel"

    /** The question while [ask] is open; null while it is closed. */
    fun ask(form: IphoneForm, ask: NameAsk?, s: AppSnapshot, actions: IphoneActions): IphoneRow.Ask? {
        val words = IphoneSentences.nameAsk(ask) ?: return null
        val open = ask ?: return null
        val question = words.lines.firstOrNull() ?: IphoneText.of(CopyKey.LINK_NAME_NEEDED)
        val body = ArrayList<IphoneRow>()
        // After a refusal the field starts with what the model holds of the person's text, for the field alone.
        val held = open.typed.takeIf { it.isNotEmpty() }
        body += form.input(
            FIELD, IphoneSentences.placeholder(IphonePlaceholder.LINK_NAME_FIELD), IphoneInputKind.NAME,
            mono = false, eye = false, strength = false, echo = true, returnKey = GIVE,
            start = if (held != null) ({ held }) else null,
        )
        words.lines.drop(1).forEach { body += IphoneRow.Line(REFUSED, it, IphoneLineLook.ERROR) }
        val yes = form.press(GIVE, IphoneSentences.placeholder(IphonePlaceholder.CONTINUE), null, IphonePressStyle.MAIN, form.echoed(FIELD).isNotEmpty() && !s.busy, false, listOf(FIELD)) { texts, run ->
            val name = texts[FIELD]
            if (!name.isNullOrEmpty()) actions.giveOwnName(open, name)
            run.done()
        }
        val no = form.press(CANCEL, IphoneSentences.key(CopyKey.CANCEL), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            actions.dropNameAsk(open)
            run.done()
        }
        return IphoneRow.Ask(ASK, question, body, yes, no, true)
    }
}
