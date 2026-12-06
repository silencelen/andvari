package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.iphone.IphoneText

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

    /**
     * The prompt of an unlock that releases one login, card field or code named by its caller (the Safari extension's
     * release without an open vault): the earlier iPhone app's line, word for word, with [NAME_SLOT] as the one place for
     * the name, cut by [promptName].
     */
    const val NAMED_UNLOCK_REASON = "Unlock andvari to use “{name}”"

    /** Where the name goes in [NAMED_UNLOCK_REASON]. */
    const val NAME_SLOT = "{name}"

    /** The most characters of a name a prompt shows; a pair of surrogates counts as one. */
    const val PROMPT_NAME_MAX = 60

    /** [NAMED_UNLOCK_REASON] for [name] as [promptName] cuts it; null when nothing of the name is left to show. */
    fun namedUnlockReason(name: String): String? = promptName(name)?.let { NAMED_UNLOCK_REASON.replace(NAME_SLOT, it) }

    /**
     * The prompt of the unlock before a passkey is made for the site id [rpId]: [CopyKey.PASSKEY_MAKE_UNLOCK] with the
     * site id, cut by [promptName] as a login's name is, in its one slot (filled once, so a site id that reads as a slot
     * is shown as it is); null when nothing of the site id is left to show.
     */
    fun makePasskeyReason(rpId: String): String? = promptName(rpId)?.let { IphoneText.of(CopyKey.PASSKEY_MAKE_UNLOCK, it).shown() }

    /**
     * [name] cut to one short line a prompt can show: control characters, line and paragraph separators, format
     * characters (direction marks, overrides and isolates, the zero-width ones, the tag characters) and halves of a pair
     * are taken out, and the first [PROMPT_NAME_MAX] characters of what is left are kept, a pair never split. Null when
     * what is left is empty or blank: such a name gives the person nothing to refuse by.
     */
    fun promptName(name: String): String? {
        val kept = StringBuilder()
        var count = 0
        var i = 0
        while (i < name.length && count < PROMPT_NAME_MAX) {
            val ch = name[i]
            if (ch.isHighSurrogate() && i + 1 < name.length && name[i + 1].isLowSurrogate()) {
                val code = 0x10000 + ((ch.code - 0xD800) shl 10) + (name[i + 1].code - 0xDC00)
                if (!isHiddenAbove(code)) {
                    kept.append(ch).append(name[i + 1])
                    count++
                }
                i += 2
                continue
            }
            i++
            if (ch.isSurrogate()) continue
            when (ch.category) {
                CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> continue
                else -> {
                    kept.append(ch)
                    count++
                }
            }
        }
        return kept.toString().takeIf { it.isNotBlank() }
    }

    /**
     * The format characters above the first plane, which a [Char]'s category does not reach: Unicode's Cf there, and the
     * whole plane-14 block of tags and variation selectors (none of it shows).
     */
    private fun isHiddenAbove(code: Int): Boolean =
        code == 0x110BD || code == 0x110CD || code in 0x13430..0x1343F || code in 0x1BCA0..0x1BCA3 ||
            code in 0x1D173..0x1D17A || code in 0xE0000..0xE0FFF
}

/**
 * The first-launch wipe of an app that installs under a new id (as Android's `NoOldStores`): the old app's stores
 * belong to the old app, which stays installed beside it, so every store is "gone" for this one and nothing is touched.
 * The engine then sets its format marker at the first start and never shows the old-data notice.
 */
internal object NothingOfTheOldAppUnderANewId : PreCutoverStores {
    override fun wipe(store: PreCutoverStore): Boolean = true
}
