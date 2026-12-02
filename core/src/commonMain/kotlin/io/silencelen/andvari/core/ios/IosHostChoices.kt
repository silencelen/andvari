package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.client.items.AfterRestore

/**
 * The choices the iPhone's host makes for the engine, in one place. The iPhone app of 1.0.0 installs as a new app with
 * a new app id (`com.andvaripass.app`, the same as the Android app of 1.0.0), beside the app of today, and nothing of the
 * old app is deleted (decided on 24 November 2026). Its shared storage group is new too, named after the new id, so the
 * new app cannot read or clear what the app of today stored.
 */
internal object IosHostChoices {
    /**
     * What a vault's copy does when a sync shows that the server was put back from a backup: the iPhone takes what the
     * server holds (the other hosts keep the engine's default, which stops).
     */
    val afterRestore: AfterRestore = AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS

    /** The first-launch wipe's answer: an app under a new id has no old store to delete. */
    val oldStores: PreCutoverStores = NothingOfTheOldAppUnderANewId

    /** The new path's App Group, named after the new app id. */
    const val APP_GROUP: String = "group.com.andvaripass.app"

    /** The new path's Keychain service (the Keychain matches it exactly, so it shares no item with another service). */
    const val KEYCHAIN_SERVICE: String = "io.silencelen.andvari.ovh"

    /**
     * The words of each Face ID prompt: the Android app's own, character for character (its `AndroidKeyWrap`), so both
     * apps ask in the same words. A confirmation shows the reason the engine hands over as it is; the button that gives
     * up on Face ID for the master password says the same on every prompt.
     */
    fun faceIdWords(prompt: FaceIdPrompt): PromptWords = PromptWords(
        when (prompt) {
            FaceIdPrompt.Consent -> ENROL_TITLE
            FaceIdPrompt.Unlock -> UNLOCK_TITLE
            is FaceIdPrompt.Confirm -> prompt.reason
            FaceIdPrompt.ConfirmWithoutReason -> CONFIRM_TITLE
        },
        NEGATIVE,
    )

    private const val ENROL_TITLE = "Enable quick unlock"
    private const val UNLOCK_TITLE = "Unlock andvari"
    private const val NEGATIVE = "Use master password"
    private const val CONFIRM_TITLE = "Approve adding a device"
}

/**
 * The first-launch wipe of an app that installs under a new id (as Android's `NoOldStores`): the old app's stores
 * belong to the old app, which stays installed beside it, so every store is "gone" for this one and nothing is touched.
 * The engine then sets its format marker at the first start and never shows the old-data notice.
 */
internal object NothingOfTheOldAppUnderANewId : PreCutoverStores {
    override fun wipe(store: PreCutoverStore): Boolean = true
}
