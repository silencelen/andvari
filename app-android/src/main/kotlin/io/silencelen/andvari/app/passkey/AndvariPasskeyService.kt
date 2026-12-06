package io.silencelen.andvari.app.passkey

import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest

/**
 * andvari as a passkey provider for Android's Credential Manager, which exists for apps other than Google's from
 * Android 14 (API 34) on. For now it offers nothing and creates nothing: every request is answered at once with an
 * empty response, so the system lists no andvari entry. Signing in and creating come later.
 *
 * The manifest takes the service's `android:enabled` from `@bool/passkeys_enabled`: false below Android 14 (where the
 * class could not even load), and from Android 14 on the build's PASSKEYS_ENABLED switch, which is off. With it off
 * the system never binds the service, and the app behaves as it did before the service existed.
 */
@RequiresApi(34)
class AndvariPasskeyService : CredentialProviderService() {

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        callback.onResult(BeginGetCredentialResponse())
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        callback.onResult(BeginCreateCredentialResponse())
    }

    /** andvari keeps no sign-in state for a caller, so there is nothing to clear. */
    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)
    }
}
