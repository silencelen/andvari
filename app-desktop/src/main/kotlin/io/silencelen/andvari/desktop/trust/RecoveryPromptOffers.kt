package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.CopyKey

/**
 * What a recovery prompt offers: the buttons by key in the order they are drawn, whether the master-password field is
 * drawn, and the line the shared code hands for a copy that is stopped (null where the copy is not stopped).
 */
internal class RecoveryPromptOffer(val buttons: List<CopyKey>, val passwordField: Boolean, val stoppedLine: CopyKey?)

/**
 * The prompt for a recovery key that changed unsigned: on a stopped copy only the button that sends nothing, under the
 * shared code's line and with no password field; otherwise the three buttons and the field.
 */
internal fun recoveryKeyChangedOffer(p: AccountPrompt.RecoveryKeyChanged): RecoveryPromptOffer {
    val line = p.stoppedLine
    return if (line != null) {
        RecoveryPromptOffer(listOf(CopyKey.RECOVERY_KEY_CHANGED_LATER), passwordField = false, stoppedLine = line)
    } else {
        RecoveryPromptOffer(
            listOf(CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF, CopyKey.RECOVERY_KEY_CHANGED_KEEP, CopyKey.RECOVERY_KEY_CHANGED_LATER),
            passwordField = true,
            stoppedLine = null,
        )
    }
}

/**
 * The prompt asking whether the operator may keep restoring the account: on a stopped copy only the button that sends
 * nothing, under the shared code's line and with no password field; otherwise the three buttons and the field.
 */
internal fun keepOperatorRecoveryOffer(p: AccountPrompt.KeepOperatorRecovery): RecoveryPromptOffer {
    val line = p.stoppedLine
    return if (line != null) {
        RecoveryPromptOffer(listOf(CopyKey.KEEP_OPERATOR_NOT_NOW), passwordField = false, stoppedLine = line)
    } else {
        RecoveryPromptOffer(
            listOf(CopyKey.KEEP_OPERATOR_NOT_NOW, CopyKey.KEEP_OPERATOR_KEEP, CopyKey.KEEP_OPERATOR_TURN_OFF),
            passwordField = true,
            stoppedLine = null,
        )
    }
}

/**
 * What the recovery-request alert says over a request that could not be read, as the shared code hands it: the line that
 * the Cancel still goes (if any), the line for the unreadable request (if any), and whether the way to Settings' recovery
 * screen is offered under them.
 */
internal class RecoveryAlertOffer(val stoppedLine: CopyKey?, val unreadableLine: CopyKey?, val recoverySettings: Boolean)

internal fun recoveryRequestAlertOffer(p: AccountPrompt.RecoveryRequest): RecoveryAlertOffer =
    RecoveryAlertOffer(p.stoppedLine, p.unreadableLine, p.offersRecoverySettings)
