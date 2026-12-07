package io.silencelen.andvari.app.passkey

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.credentials.GetCredentialResponse
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.PendingIntentHandler
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import io.silencelen.andvari.app.autofill.ContentFillSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The person pressed an andvari passkey entry in the system's sheet. This screen shows nothing of its own: it checks
 * the pick and the caller ([PasskeySignIn.pick]), asks the system to verify the person for this request
 * ([PasskeySeams.personCheck]), signs ([PasskeySignIn.sign]) and answers the system, or answers with a DOM error and
 * nothing signed. It never writes to the vault. The idle lock is armed afterwards, as after a fill.
 */
@RequiresApi(34)
class PasskeyGetActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setResult(RESULT_CANCELED)
        val request = runCatching { PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) }.getOrNull()
        val itemId = PasskeyEntries.itemOf(intent)
        val credentialId = PasskeyEntries.credentialIdOf(intent)
        val oneUse = PasskeyTokens.of(intent)
        lifecycleScope.launch {
            val step = runCatching {
                val content = (PasskeySeams.access(applicationContext) as? ContentFillSession.Access.Open)?.content
                val origin = PasskeySeams.callerOrigin(applicationContext)
                val picked = withContext(Dispatchers.IO) {
                    PasskeySignIn.pick(itemId, credentialId, oneUse, PasskeyTokens.picks, request, content, origin::check)
                }
                if (picked is PasskeyStep.Ready && content != null) {
                    val person = PasskeySignIn.askPerson(picked) { PasskeySeams.personCheck.outcome(this@PasskeyGetActivity) }
                    withContext(Dispatchers.Default) { PasskeySignIn.signAfter(picked, content, person) }
                } else {
                    picked
                }
            }.getOrNull()
            answer(step)
        }
    }

    private fun answer(step: PasskeyStep?) {
        val result = Intent()
        when (step) {
            is PasskeyStep.Answer ->
                PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(step.responseJson)))
            is PasskeyStep.Refused -> PendingIntentHandler.setGetCredentialException(result, PasskeySignIn.errorFor(step.error))
            else -> PendingIntentHandler.setGetCredentialException(result, GetCredentialUnknownException())
        }
        runCatching { ContentFillSession.HardLock.arm(applicationContext) }
        setResult(RESULT_OK, result)
        finish()
    }
}
