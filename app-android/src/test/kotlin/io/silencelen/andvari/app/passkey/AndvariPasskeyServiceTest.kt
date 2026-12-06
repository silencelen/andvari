package io.silencelen.andvari.app.passkey

import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The passkey provider answers every request, and for now answers it with nothing: no sign-in entry, no action, no
 * unlock row and no place to create a passkey. The system then lists no andvari entry, so a person sees no change.
 * Runs on the real Android 14+ framework classes the provider is built on (Robolectric at [ROBOLECTRIC_SDK]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class AndvariPasskeyServiceTest {

    private fun service(): AndvariPasskeyService = Robolectric.buildService(AndvariPasskeyService::class.java).create().get()

    // From Android 9 on the library takes a caller's certificates only as a SigningInfo; an empty one will do here.
    private val caller = CallingAppInfo("com.example.browser", SigningInfo())

    private val getJson = """{"challenge":"AAECAwQFBgcICQoLDA0ODw","rpId":"example.com","allowCredentials":[]}"""

    private val createJson = """{"challenge":"AAECAwQFBgcICQoLDA0ODw","rp":{"id":"example.com","name":"Example"},""" +
        """"user":{"id":"AQID","name":"pat@example.com","displayName":"Pat"},""" +
        """"pubKeyCredParams":[{"type":"public-key","alg":-7}]}"""

    /** Collects what a request's callback was given; a request answers exactly once. */
    private class Answer<R, E : Throwable> : OutcomeReceiver<R, E> {
        val results = mutableListOf<R>()
        val errors = mutableListOf<E>()
        override fun onResult(result: R) { results += result }
        override fun onError(error: E) { errors += error }
    }

    @Test
    fun aSignInRequestIsAnsweredWithNoEntriesAtAll() {
        val option = BeginGetPublicKeyCredentialOption(Bundle(), "andvari-option-1", getJson)
        val answer = Answer<BeginGetCredentialResponse, GetCredentialException>()
        service().onBeginGetCredentialRequest(BeginGetCredentialRequest(listOf(option), caller), CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors, "a sign-in request is never refused with an error")
        assertEquals(1, answer.results.size, "a sign-in request is answered exactly once")
        val response = answer.results.single()
        assertTrue(response.credentialEntries.isEmpty(), "no passkey is offered")
        assertTrue(response.actions.isEmpty(), "no action is offered")
        assertTrue(response.authenticationActions.isEmpty(), "no unlock row is offered")
        assertNull(response.remoteEntry, "no remote entry is offered")
    }

    @Test
    fun aSignInRequestWithNoOptionsIsAnsweredEmptyToo() {
        val answer = Answer<BeginGetCredentialResponse, GetCredentialException>()
        service().onBeginGetCredentialRequest(BeginGetCredentialRequest(emptyList(), caller), CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors)
        val response = assertNotNull(answer.results.singleOrNull(), "answered exactly once")
        assertTrue(response.credentialEntries.isEmpty() && response.actions.isEmpty() && response.authenticationActions.isEmpty())
    }

    @Test
    fun aCreateRequestIsAnsweredWithNoPlaceToCreateAPasskey() {
        val request = BeginCreatePublicKeyCredentialRequest(createJson, caller, Bundle())
        val answer = Answer<BeginCreateCredentialResponse, CreateCredentialException>()
        service().onBeginCreateCredentialRequest(request, CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors, "a create request is never refused with an error")
        assertEquals(1, answer.results.size, "a create request is answered exactly once")
        val response = answer.results.single()
        assertTrue(response.createEntries.isEmpty(), "no vault is offered to create a passkey in")
        assertNull(response.remoteEntry, "no remote entry is offered")
    }

    @Test
    fun aClearStateRequestSucceedsAndKeepsNothing() {
        val answer = Answer<Void?, ClearCredentialException>()
        service().onClearCredentialStateRequest(ProviderClearCredentialStateRequest(caller), CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors)
        assertEquals(1, answer.results.size, "a clear request is answered exactly once")
    }
}
