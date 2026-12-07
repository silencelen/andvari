package io.silencelen.andvari.app.passkey

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** What the person check answered for one sign-in request. */
enum class PersonCheck {
    /** The person gave a biometric or the device's screen lock for this request. */
    VERIFIED,

    /** The person said no to the prompt, or it failed after it was shown: the request ends, nothing is signed. */
    CANCELLED,

    /** The device can run no check at all (no screen lock set, no biometric hardware); nothing was shown. */
    UNAVAILABLE,
}

/**
 * The person check for THIS sign-in request (spec 08: a biometric or the device's screen lock given for it; an open
 * vault alone is presence only). Whether a check can run at all is asked BEFORE anything is shown.
 */
fun interface PasskeyPersonCheck {
    suspend fun outcome(activity: FragmentActivity): PersonCheck

    companion object {
        /** The system prompt's title, the approved line for a passkey sign-in with the vault already open. */
        internal const val PROMPT_TITLE: String = "Confirm it's you to sign in with your passkey"

        private const val AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

        /**
         * Whether the prompt is shown for [status], the device's answer to "can a strong biometric or the screen lock
         * run". Only a plain no means the check cannot run; an unknown answer tries the prompt, whose failure then
         * counts as a cancel (the safer side).
         */
        internal fun canPrompt(status: Int): Boolean =
            status == BiometricManager.BIOMETRIC_SUCCESS || status == BiometricManager.BIOMETRIC_STATUS_UNKNOWN

        /** The app's own: the system's biometric or screen-lock prompt under [PROMPT_TITLE]. */
        val forApp: PasskeyPersonCheck = PasskeyPersonCheck { activity ->
            val status = runCatching { BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS) }
                .getOrDefault(BiometricManager.BIOMETRIC_STATUS_UNKNOWN)
            if (canPrompt(status)) systemPrompt(activity, PROMPT_TITLE) else PersonCheck.UNAVAILABLE
        }

        private suspend fun systemPrompt(activity: FragmentActivity, title: String): PersonCheck = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val prompt = BiometricPrompt(
                    activity,
                    activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(code: Int, msg: CharSequence) {
                            if (cont.isActive) cont.resume(PersonCheck.CANCELLED)
                        }

                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (cont.isActive) cont.resume(PersonCheck.VERIFIED)
                        }

                        override fun onAuthenticationFailed() { /* one bad read; the prompt remains */ }
                    },
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setAllowedAuthenticators(AUTHENTICATORS)
                    .setConfirmationRequired(false)
                    .build()
                runCatching { prompt.authenticate(info) }.onFailure { if (cont.isActive) cont.resume(PersonCheck.CANCELLED) }
                cont.invokeOnCancellation { runCatching { prompt.cancelAuthentication() } }
            }
        }
    }
}
