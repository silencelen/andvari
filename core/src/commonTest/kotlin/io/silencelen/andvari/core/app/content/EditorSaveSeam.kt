package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput

/**
 * THE SEAM of the tests of this set ([OfferSaveTakesNoEditorDraftTest], [PasskeyRemovalTakesNoEditorDraftTest]): the
 * only file of the set that the change these tests were written ahead of may edit, and only the body below, to name the
 * mark the change adds. No assertion, value or step of the set's other files changes with it.
 *
 * The defect these tests pin: [ContentController]'s one save path ([ContentController.write]) takes the open editor's
 * file draft for every save of the draft's item unless the caller passes `fromEditor = false`, and its default is
 * true. A save that is not the editor's own Save (the weak-password offer's save of a login, a passkey's removal) then
 * stores the editor's added and removed files without that Save, and with an added file it is kept to be finished after
 * the next unlock. The rule the change makes: only the editor's own Save, which names no mark, takes the draft; every
 * other save takes none and keeps nothing.
 */
internal object EditorSaveSeam {
    /**
     * MEANING: the editor's own Save of a login, as the editors' Save hands it to the content: on Android and desktop
     * their saveTyped (the kept form the editor opened with, edited with what is typed), on the iPhone its model's
     * saveOf. [input] is built as they build it; the seam adds nothing to it: the editor's own Save names no mark.
     *
     * TODAY: [VaultContent.saveLogin] as it is. The editor's own Save names no mark and takes its item's draft; a save
     * whose form is marked at its call (`fromNoEditor()` or `fromOffer()`) takes none.
     *
     * MUST BECOME: the same call, unchanged: the editor's own Save names no mark. Every other save names one at its
     * call: `fromNoEditor()` for a save that is not an editor's, and `fromOffer()` for the weak-password offers
     * (`c.saveLogin(itemId, form.edited(password = made).fromOffer(), vaultId)`). No other entry, value or retry here.
     */
    suspend fun saveLogin(c: VaultContent, itemId: String?, input: LoginInput, vaultId: String?): ActionResult =
        c.saveLogin(itemId, input, vaultId)
}
