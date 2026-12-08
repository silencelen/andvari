package io.silencelen.andvari.app.passkey

import android.content.Context
import android.content.pm.Signature
import androidx.credentials.provider.CallingAppInfo
import io.silencelen.andvari.core.client.autofill.Psl
import io.silencelen.andvari.core.client.autofill.PslResult
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/** Who asked for a passkey, and for which origin; or why the request is refused. */
sealed interface CallerVerdict {
    /** True when the signature covers the caller's own clientDataHash (a browser builds clientDataJSON itself). */
    val usesCallersClientDataHash: Boolean

    /** A browser on the shipped list, known by a release certificate the list names (see [CallerOrigin]), asking for [origin]. */
    data class Browser(val origin: String, val packageName: String) : CallerVerdict {
        override val usesCallersClientDataHash: Boolean get() = true
    }

    /** An app the rpId's site vouches for; [origin] is `android:apk-key-hash:` and its certificate's hash. */
    data class App(val origin: String, val packageName: String) : CallerVerdict {
        override val usesCallersClientDataHash: Boolean get() = false
    }

    data class Refused(val reason: Refusal) : CallerVerdict {
        override val usesCallersClientDataHash: Boolean get() = false
    }
}

enum class Refusal {
    /** The caller names a web origin, and the app has no list of browsers (missing, empty or unreadable). */
    NO_BROWSER_LIST,

    /** The caller names a web origin but is not a listed browser with a listed release certificate. */
    NOT_A_LISTED_BROWSER,

    /** The caller's certificates are missing, several, or do not agree with its signing history. */
    SIGNER_IN_DOUBT,

    /** The rpId is not a lower-case host name under a registrable domain (an IP, a public suffix, a name with a port). */
    BAD_RP_ID,

    /** The browser's origin is not https, or its host is neither the rpId nor under it. */
    ORIGIN_NOT_FOR_RP_ID,

    /** The rpId's site does not name this app and certificate for sign-in. */
    NOT_VOUCHED_FOR,

    /** Anything unexpected on the way: refused rather than guessed. */
    ERROR,
}

/** Whether the site of an rpId names an app (by package and SHA-256 certificate fingerprint) for sign-in. */
fun interface SiteVouching {
    fun vouches(rpId: String, packageName: String, certFingerprint: String): Boolean
}

/**
 * Decides who may ask andvari for a passkey and for which origin, failing closed at every doubt.
 *
 * - A caller that names a web origin is a browser. It counts only when its package is on [browserList] (the shipped
 *   copy of Google's list of privileged apps, release certificates only) AND, under that package's own entry, the list
 *   names the original certificate of its verified signing lineage; androidx's own `getOrigin` must agree. Its origin
 *   must then be https and its host the rpId or a name under it. andvari's own browser pins and any on-device approval
 *   never count here: a browser's word on the origin can name any site.
 * - The lineage is the caller's SigningInfo as the platform hands it over in [CallingAppInfo] (read by the system from
 *   the calling package's installed signing details, never from anything the caller sends). A browser with one signer
 *   must sign with the LAST certificate of that lineage, which must not be empty ([Refusal.SIGNER_IN_DOUBT] otherwise),
 *   and the list must name its FIRST certificate: a browser that rotated its key (APK signature scheme v3) is known by
 *   the certificate it started with, which is the certificate Google's list names and the one `getOrigin` checks. A
 *   certificate in the middle of the lineage, or only the current one, does not count. A browser with several signers
 *   has no lineage: every one of its signers must be listed.
 * - Why this is as safe as requiring the current certificate: the platform reports past certificates only from a
 *   proof-of-rotation lineage it verified at install, in which each certificate signed the next. A lineage that starts
 *   at a listed certificate can only be made with that certificate's private key, and whoever holds that key would pass
 *   the stricter check too, by signing with it directly. The per-certificate capabilities a lineage carries are not
 *   read: the holder of the original key can grant every one of them, so requiring one would stop no attacker. What
 *   remains is the same for every reader of the list: a browser that rotated away from a leaked key stays trusted
 *   until the list drops that key, so the shipped copy is refreshed from Google's list at each release.
 * - A caller that names no origin is an app. It counts only when the rpId's site vouches for its package and its
 *   current certificate (Digital Asset Links, [SiteVouching]); its origin is `android:apk-key-hash:` and the
 *   unpadded base64url of its certificate's SHA-256.
 * - With no list (missing, empty or unreadable), every browser is refused and apps are still checked.
 *
 * The rpId must be a lower-case ASCII host name that is not an IP address and has a registrable domain under the
 * public suffix list the shared code already carries ([Psl]): `example.com` and `login.example.co.uk` pass, `com`,
 * `co.uk`, `localhost` and names the list does not know are refused.
 *
 * [check] may ask the site over the network (through [SiteVouching]): call it off the main thread.
 */
class CallerOrigin(browserList: String?, private val site: SiteVouching) {

    /** Release fingerprints by package, or null when there is no usable list. */
    private val browsers: Map<String, Set<String>>? = parseBrowserList(browserList)

    fun check(caller: CallingAppInfo, rpId: String): CallerVerdict = try {
        decide(caller, rpId)
    } catch (e: Exception) {
        CallerVerdict.Refused(Refusal.ERROR)
    }

    private fun decide(caller: CallingAppInfo, rpId: String): CallerVerdict {
        val signers = caller.signingInfoCompat
        val apkSigners = signers.apkContentsSigners
        if (caller.isOriginPopulated()) {
            val list = browsers ?: return CallerVerdict.Refused(Refusal.NO_BROWSER_LIST)
            val listJson = browserListJson ?: return CallerVerdict.Refused(Refusal.NO_BROWSER_LIST)
            val listed = list[caller.packageName] ?: return CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER)
            val named: List<Signature> = when {
                signers.hasMultipleSigners -> apkSigners
                else -> listOfNotNull(originalOfLineage(apkSigners, signers.signingCertificateHistory))
            }
            if (named.isEmpty()) return CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT)
            if (!named.all { fingerprintOf(it.toByteArray()) in listed }) return CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER)
            val origin = try {
                caller.getOrigin(listJson)
            } catch (e: IllegalStateException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            } ?: return CallerVerdict.Refused(Refusal.NOT_A_LISTED_BROWSER)
            if (!validRpId(rpId)) return CallerVerdict.Refused(Refusal.BAD_RP_ID)
            if (!originBelongsTo(origin, rpId)) return CallerVerdict.Refused(Refusal.ORIGIN_NOT_FOR_RP_ID)
            return CallerVerdict.Browser(origin, caller.packageName)
        }
        if (signers.hasMultipleSigners) return CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT)
        val signer = currentSigner(apkSigners, signers.signingCertificateHistory)
            ?: return CallerVerdict.Refused(Refusal.SIGNER_IN_DOUBT)
        if (!validRpId(rpId)) return CallerVerdict.Refused(Refusal.BAD_RP_ID)
        val cert = signer.toByteArray()
        if (!site.vouches(rpId, caller.packageName, fingerprintOf(cert))) return CallerVerdict.Refused(Refusal.NOT_VOUCHED_FOR)
        return CallerVerdict.App(appOrigin(cert), caller.packageName)
    }

    /** The list as androidx reads it; kept only when [browsers] parsed. */
    private val browserListJson: String? = browserList?.takeIf { browsers != null }

    companion object {
        /** The one asset that holds the list (made by scripts/gen-passkey-browsers.py). */
        const val BROWSER_LIST_ASSET = "passkeys/browsers.json"

        /** Larger than any list we ship by far; a bigger file is not read. */
        private const val MAX_LIST_BYTES = 1024 * 1024

        /** The check as the app runs it: the shipped list, and each site's word over the network. */
        fun forApp(context: Context): CallerOrigin =
            CallerOrigin(readBrowserList { context.assets.open(BROWSER_LIST_ASSET) }, AssetLinks.process)

        /** The list's text, or null when it is missing, unreadable or too large. */
        fun readBrowserList(open: () -> InputStream): String? = try {
            open().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_LIST_BYTES) return null
                }
                out.toString(Charsets.UTF_8.name())
            }
        } catch (e: Exception) {
            null
        }

        /** `android:apk-key-hash:` and the unpadded base64url of the certificate's SHA-256. */
        fun appOrigin(cert: ByteArray): String =
            "android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(cert))

        /** The certificate's SHA-256 as upper-case hex pairs joined by colons, the form both lists use. */
        fun fingerprintOf(cert: ByteArray): String = sha256(cert).joinToString(":") { "%02X".format(it) }

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        /**
         * The certificate a single-signer browser is listed by: the FIRST (original) entry of its signing lineage,
         * once [currentSigner] found the lineage consistent; null when it is not. Only the first entry is ever
         * returned: a certificate in the middle or at the end of the lineage never stands for the browser.
         */
        private fun originalOfLineage(apkSigners: List<Signature>, history: List<Signature>): Signature? {
            currentSigner(apkSigners, history) ?: return null
            return history.first()
        }

        /**
         * The one certificate the caller signs with now: exactly one APK signer, and the platform's signing history
         * is not empty and ends with that signer (its newest entry). Anything else is doubt.
         */
        private fun currentSigner(apkSigners: List<Signature>, history: List<Signature>): Signature? {
            val signer = apkSigners.singleOrNull() ?: return null
            if (history.isEmpty() || history.last() != signer) return null
            return signer
        }

        /** Release fingerprints by package from the list's text; null for no list, an empty one or bad JSON. */
        private fun parseBrowserList(text: String?): Map<String, Set<String>>? {
            if (text.isNullOrBlank()) return null
            return try {
                val apps = JSONObject(text).getJSONArray("apps")
                val out = HashMap<String, MutableSet<String>>()
                for (i in 0 until apps.length()) {
                    val app = apps.getJSONObject(i)
                    if (app.getString("type") != "android") continue
                    val info = app.getJSONObject("info")
                    val sigs = info.getJSONArray("signatures")
                    for (j in 0 until sigs.length()) {
                        val sig = sigs.getJSONObject(j)
                        if (sig.optString("build") != "release") continue
                        out.getOrPut(info.getString("package_name")) { HashSet() } += sig.getString("cert_fingerprint_sha256").uppercase()
                    }
                }
                out.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                null
            }
        }

        private val HOST_CHARS = Regex("^[a-z0-9.-]+$")

        /** A lower-case ASCII host name, not an IP, with a registrable domain (so never a public suffix itself). */
        internal fun validRpId(rpId: String): Boolean {
            if (rpId.isEmpty() || rpId.length > 253 || !HOST_CHARS.matches(rpId)) return false
            val labels = rpId.split('.')
            if (labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') }) return false
            if (labels.last().all { it.isDigit() }) return false
            return Psl.resolve(rpId) is PslResult.Registrable
        }

        /** An https origin with no user, path, query or fragment, whose host is the rpId or a name under it. */
        internal fun originBelongsTo(origin: String, rpId: String): Boolean {
            val uri = try {
                URI(origin)
            } catch (e: Exception) {
                return false
            }
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
            if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return false
            val host = uri.host ?: return false
            if (!HOST_CHARS.matches(host)) return false
            return host == rpId || host.endsWith(".$rpId")
        }
    }
}
