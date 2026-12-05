package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.AutofillVault
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.SaveNotQueued
import io.silencelen.andvari.core.iphone.IphoneSentences

/**
 * The sentence the iPhone's filling extension says for each answer of the new fill that is not a fill. The sentences of
 * a gate, an unlock and an availability are the earlier layer's, word for word: each of those answers names one of
 * [AutofillVault]'s constants for the same situation and nothing is typed again here. A reason a save was not queued
 * ([SaveNotQueued]) names a key of the shared copy ([CopyKey]) instead, drawn as the iPhone draws a key
 * ([IphoneSentences.key]): a placeholder while the key waits for its words. An answer that needs no sentence (a fill, a
 * cancelled prompt, a closed fill, a fill that may start) answers null. Every `when` is exhaustive with no `else`, so a
 * new gate, answer or reason stops the compile here.
 */
object IosExtensionWords {
    /** The sentence for a gate that refused. */
    fun of(gate: ExtensionGate): String = when (gate) {
        ExtensionGate.NOTHING_TO_FILL -> AutofillVault.NO_SNAPSHOT
        ExtensionGate.NO_BIOMETRIC -> AutofillVault.NO_BIOMETRIC
        ExtensionGate.POLICY_FORBIDS -> AutofillVault.FORBIDDEN
        ExtensionGate.POLICY_STALE -> AutofillVault.POLICY_UNSEEN
        ExtensionGate.PASSWORD_DUE -> AutofillVault.EXPIRED
    }

    /** The sentence for an unlock's answer, or null where the answer needs none. */
    fun of(unlock: ExtensionUnlock): String? = when (unlock) {
        ExtensionUnlock.Unlocked -> null
        is ExtensionUnlock.Refused -> of(unlock.gate)
        ExtensionUnlock.Cancelled -> null
        ExtensionUnlock.UseApp -> AutofillVault.USE_APP
        ExtensionUnlock.KeyGone -> AutofillVault.NOT_ENROLLED
        ExtensionUnlock.FillCopyAbsent -> AutofillVault.NO_SNAPSHOT
        ExtensionUnlock.FillCopyUnreadable -> AutofillVault.USE_APP
        ExtensionUnlock.Closed -> null
    }

    /** The sentence for an availability, or null while a fill may start. */
    fun of(availability: ExtensionAvailability): String? = when (availability) {
        is ExtensionAvailability.Ready -> null
        is ExtensionAvailability.Refused -> of(availability.gate)
    }

    /**
     * The sentence for a save that was not queued, by its [reason]. Needs no fill: where the AutoFill part could not
     * start, [SaveNotQueued.FAULT]'s sentence is the one to say.
     */
    fun of(reason: SaveNotQueued): String = IphoneSentences.key(key(reason)).shown()

    /** The key of the shared copy whose sentence [of] says for [reason]: one key for each reason. */
    fun key(reason: SaveNotQueued): CopyKey = when (reason) {
        SaveNotQueued.NO_PUBLISHED_KEY -> CopyKey.SAVE_NOT_KEPT_NO_ACCOUNT
        SaveNotQueued.NOT_TAKEN -> CopyKey.SAVE_NOT_KEPT_NOT_TAKEN
        SaveNotQueued.QUEUE_FULL -> CopyKey.SAVE_NOT_KEPT_QUEUE_FULL
        SaveNotQueued.FAULT -> CopyKey.SAVE_NOT_KEPT_FAULT
    }
}
