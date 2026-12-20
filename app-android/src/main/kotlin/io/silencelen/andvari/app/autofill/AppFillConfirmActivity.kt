package io.silencelen.andvari.app.autofill

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.autofill.AutofillManager
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.andvariCardColors
import io.silencelen.andvari.app.andvariCardEdge
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.app.trust.nameLines
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillOnePick
import io.silencelen.andvari.core.client.autofill.AppFillGate

/**
 * Security review 2026-10, A14 (F7): the one-tap confirm before an `androidapp://` login is released
 * into an app that is neither a system app nor Play-installed (or whose identity could not be read).
 * Launched by the dataset's authentication IntentSender ([DatasetBuilder.confirmDataset]); the
 * dataset itself carried no credential.
 *
 * Root cause G: everything shown and used comes from the service's bake ([AppFillBinding] — the
 * identity PackageManager gave the service; [FillBinding] — the form it parsed), never from the
 * structure or fill-in the host app delivers. The host does hold the row's IntentSender and can fire
 * it again, so every launch is a fresh confirm and nothing is released without a tap here.
 *
 * Since the A14 review:
 *  - N2: the app label, the installer label and the login's name and username are one escaped,
 *    bounded line each ([AppFillGate.oneLine]), rendered maxLines = 1 with an ellipsis. The app's and the
 *    installer's labels are the app's own choice and stay on that one line at every text size, so a label
 *    can never draw a second line that reads like a package; only the login's name and username, the
 *    vault's own words, take a bounded few lines from the large text sizes ([nameLines]). The installer
 *    line names its PACKAGE and whether it is a system app; the card names the login it would release.
 *  - N6: touches that arrive through another window are dropped (filterTouchesWhenObscured on the
 *    decor view and the compose host), other apps' overlays are hidden on API 31+, and the Fill button
 *    accepts a tap only [ARM_DELAY_MS] after the window gained focus; losing focus disarms it.
 *  - N7: the live identity (signer, installer, installer kind, system flag) is read again at the TAP,
 *    not only at onCreate, and a change refuses the fill; the (package, signer) binding is remembered
 *    only when a fill was actually delivered.
 *
 * The card is drawn from the login's offer for this form, with no value read. The armed tap asks the app for this one
 * login's values through the one pick ([FillOnePick]), naming the form as the one asking for them; when the ask to fill
 * is due, it is drawn over the card ([FillAsk]) and Fill stays disarmed while it waits. The answer is taken once, and
 * the identity is read again at the answer before any value goes out (N7b). Back, Cancel, or leaving the window while
 * the pick waits cancels the ask and hands back nothing.
 */
class AppFillConfirmActivity : FragmentActivity() {
    private val model: TrustModel by lazy { TrustSeam.model(applicationContext) }
    private val armed = mutableStateOf(false)

    /** True while the one pick waits on its answer; the answer is taken once. */
    private val waiting = mutableStateOf(false)

    /**
     * The person ended the wait (the ask's Cancel, Back, or leaving the window), marked only by [stopWaiting]: nothing
     * is handed back, with no toast. Any other end of the ask shows the not-filled words.
     */
    private var ownCancel = false
    private val handler = Handler(Looper.getMainLooper())
    private val arm = Runnable { if (!waiting.value) armed.value = true }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED) // back / dismiss = nothing filled, nothing remembered
        // N6: before anything is drawn. A touch that passed through another app's window is dropped,
        // and on API 31+ other apps' overlay windows are hidden while this one is shown.
        window.decorView.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        // It shows a login's name and user name, so it is a secure window.
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val form = FillBinding.resolve(intent)
        val bake = AppFillBinding.resolve(intent)
        if (form == null || bake == null || form.appPackage != bake.identity.pkg) {
            finish(); return
        }
        if (!AppFillGate.unchangedSince(bake.identity, AppIdentityLookup.lookup(applicationContext, bake.identity.pkg))) {
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_APP_CHANGED_BEFORE).shown(), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        // N2: the card names the login it would release, from its offer on this form: no value is read. With no
        // unlocked vault, or a login that no longer fills this form, there is nothing to confirm (and nothing is remembered).
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        val offer = open?.let { ContentFill.offersFor(it.content, form, trusted = false).firstOrNull { o -> o.itemId == bake.itemId } }
        if (offer == null) {
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_LOGIN_NOT_FILLED).shown(), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val login = LoginLine(offer.doc.name, offer.doc.login?.username)
        onBackPressedDispatcher.addCallback(this) { if (waiting.value) stopWaiting() else finish() }
        val ask = FillAsk(this, model, bake.itemId, ownPickWaiting = { ownPick.get() }, onCancel = ::stopWaiting).also { fillAsk = it }
        setContent {
            AndvariTheme {
                ConfirmCard(
                    bake = bake,
                    login = login,
                    armed = armed.value,
                    onFill = { confirmAndFill(form, bake) },
                    onCancel = { finish() },
                )
                if (waiting.value) ask.OnShow()
            }
        }
    }

    private fun confirmAndFill(form: ParsedForm, bake: AppFillBinding.Bake) {
        if (!armed.value) return // N6: the state layer refuses an unarmed tap, not only the disabled button
        // N7: the identity at the TAP, not the one onCreate saw.
        if (!AppFillGate.unchangedSince(bake.identity, AppIdentityLookup.lookup(applicationContext, bake.identity.pkg))) {
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_APP_CHANGED).shown(), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        // A second tap starts no second pick; Fill stays disarmed while the pick waits.
        if (waiting.value) return
        waiting.value = true
        val own = java.util.concurrent.atomic.AtomicBoolean(true).also { ownPick = it }
        armed.value = false
        // A pick that needs no ask answers inside this call.
        val picking = (model.api as? FillOnePick)?.fillOnePick(bake.itemId, requester = fillRequester(form)) { cred ->
            own.set(false)
            runOnUiThread { answer(form, bake, cred) }
        }
        if (picking == null && waiting.value) {
            // No one pick on this app interface: nothing is handed back.
            waiting.value = false
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_LOGIN_NOT_FILLED).shown(), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /** The pick's answer, taken once: [cred] gives this login's values for the form; null gives nothing. */
    private fun answer(form: ParsedForm, bake: AppFillBinding.Bake, cred: FillCredential?) {
        if (!waiting.value) return
        waiting.value = false
        if (cred == null) {
            // Only the person's own cancel ([stopWaiting]: the ask's Cancel, Back, or leaving the window) is silent, as
            // the card's Cancel is. Any other end (a lock, a sign-out, an identity change, another ask overtaking this
            // one) says the login was not filled.
            if (!ownCancel) Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_LOGIN_NOT_FILLED).shown(), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        // N7b: the identity again at the ANSWER, before any value goes out; the ask can last as long as typing the
        // master password.
        if (!AppFillGate.unchangedSince(bake.identity, AppIdentityLookup.lookup(applicationContext, bake.identity.pkg))) {
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_APP_CHANGED).shown(), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val open = ContentFillSession.access(applicationContext) as? ContentFillSession.Access.Open
        val item = open?.let { ContentFill.loginWithPicked(it.content, bake.itemId, cred) }
        val dataset = item?.let { runCatching { DatasetBuilder.appLoginResultDataset(it, form, bake.pageDomain) }.getOrNull() }
        if (dataset != null) {
            // N7: remembered only now, with a fill actually delivered. A binding needs a signer to bind
            // to: an unreadable identity confirms again next time. A fill into a web
            // page inside the app is never remembered, so that page asks again every time.
            if (bake.pageDomain == null) bake.identity.signerDigest?.let { digest -> AppSignerBindings.remember(applicationContext, bake.identity.pkg, digest) }
            ContentFillSession.HardLock.arm(applicationContext)
            setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        } else {
            Toast.makeText(applicationContext, UiText.ph(Placeholder.FILL_CONFIRM_LOGIN_NOT_FILLED).shown(), Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // N6: the button arms a moment after the window gains focus, and any loss of focus (a dialog,
        // an overlay, the notification shade) disarms it, so a tap timed to land as the card appears,
        // or as something covering it disappears, does nothing.
        handler.removeCallbacks(arm)
        if (hasFocus) {
            handler.postDelayed(arm, ARM_DELAY_MS)
        } else {
            armed.value = false
        }
    }

    /** This window's own pick still waits: set false first thing in the pick's callback, whatever answers it. */
    private var ownPick = java.util.concurrent.atomic.AtomicBoolean(false)

    /** This window's ask UI: its stop cancels only this window's own ask. */
    private var fillAsk: FillAsk? = null

    /** The pick still waits: its ask to fill is cancelled, and the window finishes with nothing, with no toast. */
    private fun stopWaiting() {
        if (!waiting.value) return
        ownCancel = true
        fillAsk?.cancelIfOurs()
        // Taken once: the cancel may already have answered the pick with nothing.
        if (!waiting.value) return
        waiting.value = false
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (waiting.value) stopWaiting()
    }

    override fun onDestroy() {
        stopWaiting()
        handler.removeCallbacks(arm)
        super.onDestroy()
    }

    private val obscuredTold = BooleanArray(1)

    /** On Android 10 and 11 a touch while the window is partly covered is dropped ([FillWindow]). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = FillWindow.dispatch(this, ev, obscuredTold) { super.dispatchTouchEvent(it) }

    companion object {
        /** N6: how long after gaining focus the Fill button starts accepting a tap. */
        const val ARM_DELAY_MS = 500L
    }
}

/** The confirm's title: an app, or a web page inside an app. */
internal fun confirmTitle(pageDomain: String?): String =
    if (pageDomain == null) "Fill this login into an app?" else "Fill this app's login into a web page?"

/** What the page line means. PLACEHOLDER wording: the owner's copy pass replaces it. */
internal fun pageWarning(): String =
    "The app says it is showing this web page. This login is saved for the app, not for this site, so andvari asks " +
        "every time here and never remembers it. Continue only if this page is the app's own sign-in."

/** The login a confirm would release, as the vault holds it (escaped for display by the card). */
internal data class LoginLine(val name: String, val username: String?)

/** Also shown by andvari's own chooser ([FillChooserActivity]) once the person picked a login there. */
@Composable
internal fun ConfirmCard(bake: AppFillBinding.Bake, login: LoginLine, armed: Boolean, onFill: () -> Unit, onCancel: () -> Unit) {
    // N6: the compose host view filters obscured touches too (the decor view already does).
    val view = LocalView.current
    SideEffect { view.filterTouchesWhenObscured = true }
    val id = bake.identity
    val app = AppFillGate.oneLine(id.label) ?: id.pkg
    Column(
        // It scrolls, as the unlock card does: at the largest font Fill and Cancel were below the screen's edge.
        Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(Modifier.fillMaxWidth(), colors = andvariCardColors(), border = andvariCardEdge()) {
            Column(Modifier.padding(20.dp)) {
                Text(confirmTitle(bake.pageDomain), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                bake.pageDomain?.let { page ->
                    // A web page inside an app: the page is named, and said to be the app's claim, before anything else.
                    Text("Web page", style = MaterialTheme.typography.labelMedium)
                    Text(AppFillGate.oneLine(page) ?: "?", style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace))
                    Text(pageWarning(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                }
                if (bake.verdict == AppFillGate.Verdict.CONFIRM_SIGNER_CHANGED) {
                    Text(
                        "This app's signer changed since you last allowed it. An update usually keeps the signer, so " +
                            "this may be a different app using the same name. Fill only if the update came from the " +
                            "app's maker, such as through your phone's app store, not from a file or a link.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text("Login", style = MaterialTheme.typography.labelMedium)
                Text(AppFillGate.oneLine(login.name) ?: "(no name)", style = MaterialTheme.typography.titleMedium, maxLines = nameLines(), overflow = TextOverflow.Ellipsis)
                AppFillGate.oneLine(login.username)?.let { user ->
                    Text(user, style = MaterialTheme.typography.bodyMedium, maxLines = nameLines(), overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(12.dp))
                Text("App", style = MaterialTheme.typography.labelMedium)
                Text(app, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // The package is what the login was matched on: shown whole (package names are plain identifiers).
                Text(id.pkg, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                // A14 review 3 (A1): the installer's package and kind first, never ellipsized (it wraps), so no label
                // can push "NOT a system app" off-screen; its self-chosen label is a single line of its own below.
                Text(
                    AppFillGate.installerLine(id.installer, id.installerSystem),
                    style = MaterialTheme.typography.bodySmall,
                )
                AppFillGate.installerLabelLine(id.installer, bake.installerLabel)?.let { label ->
                    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(8.dp))
                Text("Signer (SHA-256)", style = MaterialTheme.typography.labelMedium)
                Text(AppFillGate.signerLine(id.signerDigest), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                Spacer(Modifier.height(12.dp))
                Text(
                    "This login is saved for an app with this name, and the name is all it was matched on. Any app " +
                        "can use a name that is free on this phone, so continue only if this is the app you meant.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Button(onClick = onFill, enabled = armed, modifier = Modifier.fillMaxWidth()) { Text("Fill") }
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            }
        }
    }
}
