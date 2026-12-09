package io.silencelen.andvari.app.passkey

import android.content.ComponentName
import android.content.Context
import androidx.annotation.RequiresApi
import io.silencelen.andvari.app.autofill.FillLog

/** Whether the phone uses andvari for passkeys, as far as it says. */
internal enum class ProviderState { ON, OFF, UNKNOWN }

/**
 * From Android 14 an app may ask the phone whether its own passkey provider is turned on. The phone can turn andvari's
 * off without andvari taking part (after an update, or when another app asks to be used instead), so the app asks
 * each time its window comes on show, says the answer in one log line, and remembers on the device whether it was on.
 * When it was on and is now off, a notice is due until the person answers it or the provider is on again.
 *
 * Remembered: two marks of this device, nothing of the person and no secret.
 */
internal object ProviderWatch {
    const val PREFS = "passkey_provider"
    const val WAS_ON = "was_on"
    const val NOTICE_DUE = "notice_due"

    /** The phone's answer for andvari's own provider; it may throw. A test puts its own answer here. */
    @Volatile
    internal var platform: (Context) -> Boolean = { context -> if (android.os.Build.VERSION.SDK_INT >= 34) askPlatform(context) else error("before Android 14") }

    @RequiresApi(34)
    private fun askPlatform(context: Context): Boolean {
        val manager = context.getSystemService(android.credentials.CredentialManager::class.java) ?: error("no credential manager")
        return manager.isEnabledCredentialProviderService(ComponentName(context, AndvariPasskeyService::class.java))
    }

    /** The provider's state: asked only from Android 14 with the build's passkey switch on; no answer is [ProviderState.UNKNOWN]. */
    fun state(context: Context, sdk: Int, switchOn: Boolean): ProviderState {
        if (sdk < 34 || !switchOn) return ProviderState.UNKNOWN
        return runCatching { if (platform(context)) ProviderState.ON else ProviderState.OFF }.getOrDefault(ProviderState.UNKNOWN)
    }

    /** What is remembered, and the next of it after a look that found [now]. */
    internal data class Marks(val wasOn: Boolean?, val noticeDue: Boolean) {
        fun after(now: ProviderState): Marks = when (now) {
            ProviderState.UNKNOWN -> this
            ProviderState.ON -> Marks(wasOn = true, noticeDue = false)
            ProviderState.OFF -> Marks(wasOn = false, noticeDue = noticeDue || wasOn == true)
        }
    }

    /** Asks, writes the log line, remembers the answer; true while the notice is due. Never throws. */
    fun look(context: Context, sdk: Int, switchOn: Boolean): Boolean = runCatching {
        val now = state(context, sdk, switchOn)
        FillLog.passkeyProvider(now.name)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val was = Marks(if (prefs.contains(WAS_ON)) prefs.getBoolean(WAS_ON, false) else null, prefs.getBoolean(NOTICE_DUE, false))
        val next = was.after(now)
        if (next != was) prefs.edit().putBoolean(WAS_ON, next.wasOn == true).putBoolean(NOTICE_DUE, next.noticeDue).apply()
        next.noticeDue
    }.getOrDefault(false)

    /** The person answered the notice: it is not shown again until the provider is on and then off once more. */
    fun dismiss(context: Context) {
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(NOTICE_DUE, false).apply() }
    }
}
