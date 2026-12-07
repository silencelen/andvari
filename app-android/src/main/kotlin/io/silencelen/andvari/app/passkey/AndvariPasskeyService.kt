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
 * Android 14 (API 34) on. A sign-in request is answered with an unlock row while the vault is locked and with the
 * personal vault's passkeys for the request's rpId while it is open ([PasskeyEntries]); the press on an entry is
 * handled by [PasskeyGetActivity]. Creating comes later: a creation request is answered with an empty response.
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
        // Fast, with no screen and no network: the caller is checked only after the person picks an entry.
        val response = runCatching { PasskeyEntries.answer(this, request, PasskeySeams.access(applicationContext)) }
            .getOrElse { BeginGetCredentialResponse() }
        callback.onResult(response)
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
