package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot

/**
 * The rows that stand above every screen, in front of the screen's own rows, in the order the phone stacks them: the
 * update notice, a contained fault with its close, then what was said on the screen on show. Built inside the list's
 * build, so that a tap acts on the frame as it stands at that moment.
 */
internal object IphoneFrameRows {
    /**
     * [own], the screen's own rows, with the frame's rows of the snapshot [now] gives in front; last of them, while it is
     * open, the question for the name ([IphoneNameAskRows]), over whatever screen stands.
     */
    fun inFront(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions, own: List<IphoneRow>): List<IphoneRow> {
        val s = now()
        val frame = buildList {
            // A notice above the screen that stays usable, never a wall.
            if (model.updateNoticeOn(s)) {
                add(IphoneRow.Line("frame.update", IphoneSentences.placeholder(IphonePlaceholder.UPDATE_REQUIRED), IphoneLineLook.ERROR))
            }
            val fault = model.wentWrong.value
            if (fault != null) {
                add(IphoneRow.Line("frame.wentWrong", IphoneSentences.wentWrong(fault), IphoneLineLook.ERROR))
                add(dismissFault(form, model, now, fault))
            }
            // An answer a part of the screen shows in place is not repeated here, nor a line the fault above already says.
            val said = model.saidOn(s)?.takeIf { it.section == null && !(fault != null && it.words.own == fault.line) }
            val text = said?.let { IphoneSentences.said(it) }
            if (text != null) add(IphoneRow.Line("frame.said", text, IphoneLineLook.ERROR))
            IphoneNameAskRows.ask(form, model.nameAsk.value, s, actions)?.let { add(it) }
        }
        return frame + own
    }

    /**
     * The fault's close. Its id holds the fault's line and vault, so that a close read for one fault finds no row of its
     * own once another fault has taken its place, and acts on nothing. The same line said in place on the screen goes
     * with it, since it was left out above for the fault's sake.
     */
    private fun dismissFault(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, fault: WentWrong): IphoneRow.Press =
        form.press(
            "frame.wentWrong.dismiss." + fault.line.name + "." + (fault.vaultId ?: "none"),
            IphoneSentences.placeholder(IphonePlaceholder.DISMISS),
            null,
            IphonePressStyle.QUIET,
            true,
            false,
            emptyList(),
        ) { _, run ->
            val held = model.wentWrong.value
            if (held != null && held.line == fault.line && held.vaultId == fault.vaultId) {
                model.dismissWentWrong()
                if (model.saidOn(now())?.takeIf { it.section == null }?.words?.own == fault.line) model.clearSaid()
            }
            run.done()
        }
}
