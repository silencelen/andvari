package io.silencelen.andvari.app.passkey

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.RequiresApi
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.PublicKeyCredentialEntry
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.OneUseTokens
import io.silencelen.andvari.app.trust.AndroidKeyWrap
import io.silencelen.andvari.core.app.content.VaultContent
import java.security.SecureRandom
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger

/**
 * One-use values for the passkey PendingIntents. The system, and through it the caller, holds each PendingIntent and
 * may fire it again; the value baked into the BASE intent (which a fill-in cannot override) is spent at the first use,
 * so a second firing does nothing. Kept in this process's memory only: after the process died, nothing is live.
 */
internal object PasskeyTokens {
    private const val EXTRA_ONE_USE = "io.silencelen.andvari.passkey.ONE_USE"
    private val random = SecureRandom()

    private fun fresh(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /** For the entries: spent when the person's pick is answered or refused. */
    val picks = OneUseTokens(cap = 64, newToken = ::fresh)

    /** For the unlock row: spent when the unlock answers with the entries. */
    val unlocks = OneUseTokens(cap = 16, newToken = ::fresh)

    /** For the place to create a passkey: spent first thing when the person picks it. */
    val creates = OneUseTokens(cap = 16, newToken = ::fresh)

    fun bake(intent: Intent, tokens: OneUseTokens): Intent = intent.putExtra(EXTRA_ONE_USE, tokens.mint())

    fun of(intent: Intent): String? = runCatching { intent.getStringExtra(EXTRA_ONE_USE) }.getOrNull()
}

/**
 * What the passkey screens reach outside themselves, replaceable by a test: the vault's access, and the site that
 * vouches for an app (the only network call of a sign-in, made only after the person picked an andvari entry).
 */
internal object PasskeySeams {
    @Volatile
    var access: (Context) -> ContentFillSession.Access = { ContentFillSession.access(it) }

    /** Null means the app's own: each site's assetlinks.json over the network ([AssetLinks.process]). */
    @Volatile
    var site: SiteVouching? = null

    /** Whether the person was verified for this request; see [PasskeyPersonCheck]. */
    @Volatile
    var personCheck: PasskeyPersonCheck = PasskeyPersonCheck.forApp

    /** Whether the person was verified for this creation request, under the creation's own title. */
    @Volatile
    var createPersonCheck: PasskeyPersonCheck = PasskeyPersonCheck.forCreate

    fun callerOrigin(context: Context): CallerOrigin = CallerOrigin(
        CallerOrigin.readBrowserList { context.assets.open(CallerOrigin.BROWSER_LIST_ASSET) },
        site ?: AssetLinks.process,
    )

    fun reset() {
        access = { ContentFillSession.access(it) }
        site = null
        personCheck = PasskeyPersonCheck.forApp
        createPersonCheck = PasskeyPersonCheck.forCreate
    }
}

/**
 * The first answer to a sign-in request: fast, with no screen and no network. Only the request's own options that
 * read as a well-formed passkey request ([PasskeyGetJson]) count; with none, nothing is offered.
 * - Signed out: nothing.
 * - Locked: one unlock row, the fill window's own line ([AndroidKeyWrap.UNLOCK_TITLE]); its screen answers with the
 *   entries once the vault is open ([PasskeyUnlockActivity]).
 * - Open: one entry per passkey [VaultContent.offerablePasskeys] offers for the option's rpId (the personal vault only,
 *   one per credential id), kept to the allow list when the request has one, the username as its title. The caller is
 *   not checked here: that check may ask the site over the network, so it waits for the person's pick.
 */
@RequiresApi(34)
internal object PasskeyEntries {
    private const val EXTRA_ITEM = "io.silencelen.andvari.passkey.ITEM"
    private const val EXTRA_PASSKEY_ID = "io.silencelen.andvari.passkey.PASSKEY_ID"
    /** One counter for every passkey PendingIntent, sign-in and creation alike, so no two share a request code. */
    internal val requestCodes = RequestCodes(SecureRandom())

    fun itemOf(intent: Intent): String? = runCatching { intent.getStringExtra(EXTRA_ITEM) }.getOrNull()

    fun credentialIdOf(intent: Intent): String? = runCatching { intent.getStringExtra(EXTRA_PASSKEY_ID) }.getOrNull()

    fun answer(context: Context, request: BeginGetCredentialRequest, access: ContentFillSession.Access): BeginGetCredentialResponse {
        val options = options(request)
        if (options.isEmpty()) return BeginGetCredentialResponse()
        return when (access) {
            ContentFillSession.Access.SignedOut -> BeginGetCredentialResponse()
            ContentFillSession.Access.Locked -> BeginGetCredentialResponse.Builder()
                .addAuthenticationAction(AuthenticationAction(AndroidKeyWrap.UNLOCK_TITLE, unlockIntent(context)))
                .build()
            is ContentFillSession.Access.Open -> offers(context, options, access.content)
        }
    }

    /** The entries for an open vault; the unlock screen answers with these too. */
    fun offers(context: Context, request: BeginGetCredentialRequest, content: VaultContent): BeginGetCredentialResponse =
        offers(context, options(request), content)

    /** The well-formed passkey options; one whose allow list offers nothing counts as none (no unlock row for it either). */
    private fun options(request: BeginGetCredentialRequest): List<Pair<BeginGetPublicKeyCredentialOption, PasskeyGetJson>> =
        request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()
            .mapNotNull { o -> PasskeyGetJson.parse(o.requestJson)?.takeUnless { it.offersNothing }?.let { o to it } }

    private fun offers(
        context: Context,
        options: List<Pair<BeginGetPublicKeyCredentialOption, PasskeyGetJson>>,
        content: VaultContent,
    ): BeginGetCredentialResponse {
        val b = BeginGetCredentialResponse.Builder()
        val seen = HashSet<String>()
        for ((option, parsed) in options) {
            for (offer in content.offerablePasskeys(parsed.rpId)) {
                if (offer.rpId != parsed.rpId || !parsed.allows(offer.credentialId) || !seen.add(offer.credentialId)) continue
                val title = offer.userName.ifEmpty { offer.userDisplayName.orEmpty() }.ifEmpty { offer.rpId }
                val entry = PublicKeyCredentialEntry.Builder(context, title, pickIntent(context, offer.itemId, offer.credentialId), option)
                offer.userDisplayName?.takeIf { it.isNotEmpty() && it != title }?.let { entry.setDisplayName(it) }
                b.addCredentialEntry(entry.build())
            }
        }
        return b.build()
    }

    internal const val FLAGS = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    /** The item, the credential id and a one-use value, all in the base intent; mutable so the system adds the request. */
    private fun pickIntent(context: Context, itemId: String, credentialId: String): PendingIntent {
        val intent = Intent(context, PasskeyGetActivity::class.java).putExtra(EXTRA_ITEM, itemId).putExtra(EXTRA_PASSKEY_ID, credentialId)
        return PendingIntent.getActivity(context, requestCodes.next(), PasskeyTokens.bake(intent, PasskeyTokens.picks), FLAGS)
    }

    private fun unlockIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, requestCodes.next(), PasskeyTokens.bake(Intent(context, PasskeyUnlockActivity::class.java), PasskeyTokens.unlocks), FLAGS,
    )
}

/**
 * Request codes for the passkey PendingIntents, counted on from a random base drawn once per process: after the
 * process died, new entries do not reuse an older entry's code, so FLAG_UPDATE_CURRENT never rewrites the extras of a
 * PendingIntent the system still holds.
 */
internal class RequestCodes(random: Random) {
    private val last = AtomicInteger(random.nextInt())

    fun next(): Int = last.incrementAndGet()
}
