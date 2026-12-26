package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.service.autofill.Dataset
import android.view.autofill.AutofillManager
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.fakes.RoboIntentSender
import org.robolectric.shadows.ShadowToast
import org.w3c.dom.Element
import java.io.File
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The rig the fill windows' ask tests share ([FillConfirmAskTest], [CardConfirmAndChooserAskTest]): the real engine
 * behind the app's one session over a made-up server, Ask Again on, a phone, the model put in through TrustSeam; apps
 * installed through [BrowserTrustRig]; the windows launched from their rows' authentication senders; Fill pressed as
 * the button presses it; and every launched window destroyed after the test, so none stays started into the next.
 */
internal class FillConfirmRig {
    val rig = BrowserTrustRig()
    val ctx get() = rig.ctx
    private val crypto = createCryptoProvider()
    val master = "correct horse Battery 9 staple"

    /** The engine's and the model's monotonic clock, moved by the rig and the cases. */
    val mono = longArrayOf(1_000_000L)

    private val builtField = TrustSeam::class.java.getDeclaredField("built").also { it.isAccessible = true }

    lateinit var api: EngineAppApi
    lateinit var model: TrustModel

    // ---- The model over the made-up server ----

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** One account's item plane over the made-up instance. */
    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: AppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", master, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** The engine over the made-up server, an account registered and open, a phone; the model put in through TrustSeam. */
    fun startModel() {
        val server = Server(FakeInstance(crypto))
        val clocks = object : Clocks {
            override fun wallMs(): Long = server.instance.now
            override fun monotonicMs(): Long = mono[0]
            override fun bootId(): String? = "boot-one"
        }
        api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(),
                crypto, { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
                work = Dispatchers.Unconfined, clocks = clocks, cacheFiles = Files(), keepsAtRest = { true },
            ),
        )
        runBlocking {
            api.start()
            register(api, "someone@example.com")
        }
        model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { mono[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        builtField.set(TrustSeam, model)
    }

    /** The 30 seconds after an unlock or a yes are over: from here every value read is due the ask. */
    fun noGrace() {
        mono[0] += 31_000L
    }

    /** The vault is locked and opened again by a fill unlock bound to [requester]. */
    fun fillUnlock(requester: FillRequester) {
        api.lock()
        val locked = assertNotNull(api.snapshot.locked, "rig: the vault is locked")
        runBlocking { api.unlockForFilling(locked, master, requester) }
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: the fill unlock opened the vault")
    }

    // ---- Apps, logins and forms ----

    /** A login saved in the personal vault for the app [pkg] (`androidapp://[pkg]`). */
    fun addAppLogin(name: String, user: String, word: String, pkg: String) {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput(name, user, word, listOf("androidapp://$pkg"), "", "", false), personal) })
    }

    /**
     * [pkg] installed from a downloaded file (the system's package installer): not a verified browser, not
     * Play-installed and not a system app, so its rows go through the confirm. Returns its native sign-in form.
     */
    fun installUnvettedApp(pkg: String): ParsedForm {
        rig.install(pkg, Source.PACKAGE_INSTALLER, rig.cert("the maker of $pkg"))
        return rig.appLoginForm(pkg)
    }

    /** The intent [d]'s authentication launches, as the platform fires it on a pick. */
    fun launchIntentOf(d: Dataset): Intent? {
        val sender = Dataset::class.java.getMethod("getAuthentication").invoke(d) ?: return null
        return shadowOf((sender as RoboIntentSender).pendingIntent).savedIntent
    }

    /** The intent behind [form]'s one row, which must launch [window]. */
    fun rowWindowOf(form: ParsedForm, window: Class<out Activity>): Intent {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val rows = rig.datasets(BrowserTrustSeam.directResponse(ctx, content, form))
        assertEquals(1, rows.size, "rig: one login, one row for ${form.appPackage}")
        val intent = assertNotNull(launchIntentOf(rows.single()), "rig: the row for ${form.appPackage} launches a window")
        assertEquals(window.name, intent.component?.className, "rig: the row for ${form.appPackage} launches ${window.simpleName}")
        return intent
    }

    // ---- Windows ----

    /** Every window this test launched: each is destroyed after the test, so none stays started into the next test. */
    val launched = ArrayList<ActivityController<out Activity>>()

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The main looper run past the confirm button's arming delay. */
    fun idlePastArming() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppFillConfirmActivity.ARM_DELAY_MS + 100))

    /**
     * Fires [window] from [intent] as the platform does on a pick: created, and, unless it finished at once, started,
     * resumed, made visible, given window focus and left past its arming delay.
     */
    fun <T : Activity> launchWindow(window: Class<T>, intent: Intent): ActivityController<T> {
        registerAsTheManifestSays(window)
        val c = Robolectric.buildActivity(window, Intent(intent)).create()
        launched += c
        if (!c.get().isFinishing) {
            c.start().resume().visible().windowFocusChanged(true)
            idlePastArming()
        }
        idle()
        return c
    }

    /**
     * Fill pressed as the button presses it: the confirm window's own confirmAndFill(form, bake), reached by
     * reflection, with the form and the bake its intent carries. A window that already finished is not pressed.
     */
    fun pressFill(a: Activity) {
        if (a.isFinishing) return
        val press = a.javaClass.declaredMethods.single { it.name == "confirmAndFill" }
        press.isAccessible = true
        press.invoke(a, assertNotNull(FillBinding.resolve(a.intent), "rig: the form"), assertNotNull(AppFillBinding.resolve(a.intent), "rig: the bake"))
        idle()
    }

    /**
     * The ask's Cancel pressed as the dialog presses it: FillAsk's onCancel, which is the window's own stopWaiting,
     * reached by reflection as [pressFill] reaches confirmAndFill. The case idles after it.
     */
    fun pressAskCancel(a: Activity) {
        val cancel = a.javaClass.declaredMethods.single { it.name == "stopWaiting" && it.parameterCount == 0 }
        cancel.isAccessible = true
        cancel.invoke(a)
    }

    // ---- The window as the phone's manifest declares it ----

    /** The manifest's android:configChanges flag names, each to its ActivityInfo bit. A name not here is not mapped. */
    private val configFlags = mapOf(
        "mcc" to ActivityInfo.CONFIG_MCC,
        "mnc" to ActivityInfo.CONFIG_MNC,
        "locale" to ActivityInfo.CONFIG_LOCALE,
        "touchscreen" to ActivityInfo.CONFIG_TOUCHSCREEN,
        "keyboard" to ActivityInfo.CONFIG_KEYBOARD,
        "keyboardHidden" to ActivityInfo.CONFIG_KEYBOARD_HIDDEN,
        "navigation" to ActivityInfo.CONFIG_NAVIGATION,
        "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT,
        "fontScale" to ActivityInfo.CONFIG_FONT_SCALE,
        "uiMode" to ActivityInfo.CONFIG_UI_MODE,
        "orientation" to ActivityInfo.CONFIG_ORIENTATION,
        "density" to ActivityInfo.CONFIG_DENSITY,
        "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
        "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
        "layoutDirection" to ActivityInfo.CONFIG_LAYOUT_DIRECTION,
        "colorMode" to ActivityInfo.CONFIG_COLOR_MODE,
    )

    /** The app's real manifest, the one the phone's build merges from: app-android/src/main/AndroidManifest.xml. */
    private fun appManifest(): File =
        listOf(File("src/main/AndroidManifest.xml"), File("app-android/src/main/AndroidManifest.xml")).firstOrNull { it.isFile }
            ?: fail("rig: app-android/src/main/AndroidManifest.xml is not found from ${File("").absolutePath}")

    /**
     * [window]'s configChanges, from its OWN `<activity android:name="...">` entry in the real manifest's text. An entry
     * the rig cannot find (or finds twice), or a flag name it cannot map, fails the test and sets no flag. No attribute
     * is 0: every configuration change rebuilds the window.
     */
    fun manifestConfigChanges(window: Class<out Activity>): Int {
        val manifest = appManifest()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val pkg = doc.documentElement.getAttribute("package").ifEmpty { ctx.packageName }
        val activities = doc.getElementsByTagName("activity")
        val entries = (0 until activities.length).map { activities.item(it) as Element }.filter { e ->
            val name = e.getAttribute("android:name")
            val full = when {
                name.startsWith(".") -> pkg + name
                '.' !in name -> "$pkg.$name"
                else -> name
            }
            full == window.name
        }
        val entry = entries.singleOrNull() ?: fail("rig: ${entries.size} <activity> entries for ${window.name} in $manifest, not one")
        if (!entry.hasAttribute("android:configChanges")) return 0
        return entry.getAttribute("android:configChanges").split('|').fold(0) { bits, flag ->
            bits or (configFlags[flag.trim()] ?: fail("rig: ${window.simpleName}'s configChanges flag \"$flag\" maps to no ActivityInfo bit; no flag is set"))
        }
    }

    /**
     * [window]'s ActivityInfo put in the runner's package manager with the manifest's configChanges before it is launched,
     * so the runner keeps or rebuilds the window on a configuration change as the phone's manifest decides.
     */
    @Suppress("DEPRECATION")
    fun registerAsTheManifestSays(window: Class<out Activity>) {
        val bits = manifestConfigChanges(window)
        val component = ComponentName(ctx.packageName, window.name)
        val info = runCatching { ActivityInfo(ctx.packageManager.getActivityInfo(component, PackageManager.MATCH_ALL)) }.getOrNull()
            ?: ActivityInfo().apply {
                name = window.name
                packageName = ctx.packageName
                applicationInfo = ctx.applicationInfo
            }
        info.configChanges = bits
        shadowOf(ctx.packageManager).addOrUpdateActivity(info)
        assertEquals(
            bits,
            ctx.packageManager.getActivityInfo(component, PackageManager.MATCH_ALL).configChanges,
            "rig: ${window.simpleName} is registered with the manifest's configChanges",
        )
    }

    // ---- What is on show and what was handed back ----

    /** The FILL ask on show, if any. */
    fun fillAsk(): AskState.Asking? = (api.snapshot.ask as? AskState.Asking)?.takeIf { it.use == SecretUse.FILL }

    fun assertFillAskOnShow(case: String, a: Activity): AskState.Asking = assertNotNull(
        fillAsk(),
        "$case: after the tap the FILL ask is on show (ask ${api.snapshot.ask}; window finishing ${a.isFinishing}, " +
            "result ${shadowOf(a).resultCode}, latest toast ${ShadowToast.getTextOfLatestToast()})",
    )

    /** The values the window handed back, or none. */
    fun handedBack(a: Activity): List<String> {
        val result = shadowOf(a).resultIntent ?: return emptyList()
        @Suppress("DEPRECATION")
        val row = result.getParcelableExtra<Dataset>(AutofillManager.EXTRA_AUTHENTICATION_RESULT) ?: return emptyList()
        return rig.texts(row)
    }

    /** What the window and the ask show now, for a failure's message. */
    fun stateOf(a: Activity): String =
        "ask ${api.snapshot.ask}; window finishing ${a.isFinishing}, result ${shadowOf(a).resultCode}, latest toast ${ShadowToast.getTextOfLatestToast()}"

    /**
     * Compose's main dispatcher (AndroidUiDispatcher.Main) is one per process and posts its own run on the main looper,
     * counting that run as posted until it runs. Between tests this runner empties the main looper, so a run posted at
     * the end of an earlier test is dropped while the dispatcher still counts it as posted: it never posts again, so
     * nothing it holds runs and nothing recomposes after a state change (a window's ask after the tap stays undrawn). A
     * phone never empties the looper under it. So, before a test builds anything: when the dispatcher counts a run as
     * posted and the main looper holds no message at all, the dispatcher's own run is posted again on its own handler,
     * as it was before the runner dropped it, and the looper is run on past a frame. Compose then drives every
     * recomposition by its own machinery.
     *
     * It fails closed: every field it reads is read on every call, a missing field throws, and a field that holds
     * nothing of its kind is a named red, so a library bump goes red and is never a silent skip.
     */
    fun rearmComposeDispatcher() {
        val d = androidx.compose.ui.platform.AndroidUiDispatcher.Main[kotlin.coroutines.ContinuationInterceptor]
            ?: fail("rig: the re-arm found no ContinuationInterceptor in AndroidUiDispatcher.Main, so Compose's main dispatcher cannot be read (fail closed)")
        fun field(name: String) = d.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val trampolinePosted = field("scheduledTrampolineDispatch").getBoolean(d)
        val framePosted = field("scheduledFrameDispatch").getBoolean(d)
        val handler = field("handler").get(d) as? android.os.Handler
            ?: fail("rig: the re-arm found no Handler in AndroidUiDispatcher's field \"handler\" (fail closed)")
        val dispatchRun = field("dispatchCallback").get(d) as? Runnable
            ?: fail("rig: the re-arm found no Runnable in AndroidUiDispatcher's field \"dispatchCallback\" (fail closed)")
        val looper = shadowOf(Looper.getMainLooper())
        if ((trampolinePosted || framePosted) && looper.isIdle && looper.nextScheduledTaskTime == Duration.ZERO) {
            handler.post(dispatchRun)
            frame()
        }
    }

    /**
     * Liveness: a probe launched on Compose's main dispatcher (AndroidUiDispatcher.Main)
     * that awaits a frame through withFrameNanos (public API, no reflection); frames run; the probe must have RUN, which
     * proves the dispatcher's trampoline and its frame road both ran after the case's last action; then it is cancelled.
     * Called after the last frame of every case that makes an absence check: under a wedged dispatcher those checks
     * pass with nothing recomposed, and this goes red.
     */
    fun assertComposeLive(case: String) {
        var ran = false
        val probe = CoroutineScope(androidx.compose.ui.platform.AndroidUiDispatcher.Main).launch {
            androidx.compose.runtime.withFrameNanos { }
            ran = true
        }
        try {
            frame()
            frame()
            assertTrue(ran, "$case: liveness: a probe on Compose's main dispatcher awaiting withFrameNanos did not run after the case's last frame (the dispatcher is wedged, so the case's absence checks proved nothing)")
        } finally {
            probe.cancel()
        }
    }

    /** Cross-test: no dialog is showing, neither in the runner's shown list nor as its latest. */
    fun assertNoDialogShowing(case: String) {
        val showing = (org.robolectric.shadows.ShadowDialog.getShownDialogs() + listOfNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()))
            .distinct().filter { it.isShowing }
        assertTrue(showing.isEmpty(), "$case: no dialog is showing (cross-test), but ${showing.size} show, over ${showing.map { ownerName(it) }}")
    }

    /** What [dialog]'s context unwraps to, for a failure's message. */
    private fun ownerName(dialog: android.app.Dialog): String =
        unwrapToActivity(dialog)?.let { "${it.javaClass.simpleName}@${Integer.toHexString(System.identityHashCode(it))}" } ?: "no activity"

    /** [dialog]'s context unwrapped through ContextWrapper.baseContext, repeatedly, to an activity; null when none. */
    private fun unwrapToActivity(dialog: android.app.Dialog): Activity? {
        var c: android.content.Context? = dialog.context
        while (c != null && c !is Activity) c = (c as? android.content.ContextWrapper)?.baseContext
        return c as? Activity
    }

    /**
     * Cross-test: [dialog] unwraps (ContextWrapper.baseContext, repeatedly) to a window THIS
     * test launched, or red. Every dialog a check reads goes through here first.
     */
    fun assertOwnDialog(case: String, dialog: android.app.Dialog): Activity {
        val owner = unwrapToActivity(dialog) ?: fail("$case: the dialog's context (${dialog.context.javaClass.name}) unwraps to no activity")
        assertTrue(
            launched.any { it.get() === owner },
            "$case: the dialog belongs to ${ownerName(dialog)}, not to a window this test launched (${launched.map { it.get().javaClass.simpleName }})",
        )
        return owner
    }

    fun assertGaveNothing(case: String, a: Activity) {
        assertTrue(a.isFinishing, "$case: the window finished")
        assertEquals(Activity.RESULT_CANCELED, shadowOf(a).resultCode, "$case: the window refused")
        assertEquals(emptyList<String>(), handedBack(a), "$case: no row is handed back")
    }

    /** A road that ends the ask as the person's own cancel: nothing, no ask left, no toast. */
    fun assertEndedSilently(case: String, a: Activity) {
        assertNull(fillAsk(), "$case: no FILL ask is left")
        assertGaveNothing(case, a)
        assertEquals(0, ShadowToast.shownToastCount(), "$case: no toast (the person's own cancel is silent)")
    }

    // ---- The ask's dialog, really drawn (the draw check) ----

    /** One frame: the main looper run on past a frame, so the ask's Dialog is shown, laid out and its semantics built. */
    fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    /**
     * The FILL ask is by master password, asserted per test before any draw check. EngineAsk answers by fingerprint only
     * on Android with an ask key kept in the engine's secure store, quick unlock on and no master-password-only; this
     * rig builds a new engine for each test over new MemoryDeviceState stores and keeps no ask key, so nothing an
     * earlier test left can send this ask to the fingerprint prompt without this assert going red.
     */
    fun assertPasswordRoad(case: String): AskState.Asking {
        val asking = assertNotNull(fillAsk(), "$case: a FILL ask is on show (ask ${api.snapshot.ask})")
        assertEquals(io.silencelen.andvari.core.app.AskMethod.PASSWORD, asking.method, "$case: the FILL ask is by master password")
        return asking
    }

    /** The words AskPasswordDialog draws as its title for [asking], from the dialog's own askTitleFor (never typed in). */
    fun fillAskTitle(asking: AskState.Asking): String {
        val m = Class.forName("io.silencelen.andvari.app.trust.AskAgainScreensKt").declaredMethods.single { it.name == "askTitleFor" }
        m.isAccessible = true
        assertEquals(3, m.parameterCount, "rig: askTitleFor(use, turnsOnFingerprint, forExport)")
        return when (val t = m.invoke(null, SecretUse.FILL, false, asking.forExport)) {
            is io.silencelen.andvari.app.trust.UiText -> t.shown().toString()
            is io.silencelen.andvari.app.trust.Placeholder -> io.silencelen.andvari.app.trust.UiText.ph(t).shown().toString()
            else -> fail("rig: askTitleFor(FILL) gave no title ($t)")
        }
    }

    private fun nodesOf(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.SemanticsNode> =
        listOf(n) + n.children.flatMap { nodesOf(it) }

    private fun textOf(n: androidx.compose.ui.semantics.SemanticsNode): String {
        val key = androidx.compose.ui.semantics.SemanticsProperties.Text
        return if (key in n.config) n.config[key].joinToString("") { it.text } else ""
    }

    private fun subtreeText(n: androidx.compose.ui.semantics.SemanticsNode): String = nodesOf(n).joinToString("") { textOf(it) }

    private fun composeViewIn(v: android.view.View): androidx.compose.ui.platform.ViewRootForTest? = when (v) {
        is androidx.compose.ui.platform.ViewRootForTest -> v
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { composeViewIn(v.getChildAt(it)) }
        else -> null
    }

    /** The latest dialog shown, if it is showing now. */
    fun showingDialog(): android.app.Dialog? = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }

    /** The dialog's unmerged semantics nodes, read through its window's AndroidComposeView (ViewRootForTest). */
    fun askNodes(case: String, dialog: android.app.Dialog): List<androidx.compose.ui.semantics.SemanticsNode> {
        assertOwnDialog(case, dialog)
        val view = assertNotNull(composeViewIn(assertNotNull(dialog.window, "$case: the dialog has a window").decorView), "$case: the dialog's window holds a Compose view")
        return nodesOf(view.semanticsOwner.unmergedRootSemanticsNode)
    }

    private fun secretField(case: String, nodes: List<androidx.compose.ui.semantics.SemanticsNode>): androidx.compose.ui.semantics.SemanticsNode {
        val fields = nodes.filter { androidx.compose.ui.semantics.SemanticsActions.SetText in it.config }
        val field = fields.singleOrNull() ?: fail("$case: ${fields.size} text fields in the ask's dialog, not one")
        assertTrue(androidx.compose.ui.semantics.SemanticsProperties.Password in field.config, "$case: the dialog's field is a secret field (SemanticsProperties.Password)")
        return field
    }

    /**
     * The draw check: the PASSWORD road asserted first; one frame; the latest dialog non-null and showing; its window
     * carries FLAG_SECURE; through its semantics, the FILL ask's title and a secret field. Returns the dialog.
     */
    fun assertAskDrawn(case: String): android.app.Dialog {
        val asking = assertPasswordRoad(case)
        frame()
        val dialog = assertNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "$case: the ask's dialog was shown (${stateOfAsk()})")
        assertTrue(dialog.isShowing, "$case: the ask's dialog is showing")
        assertOwnDialog(case, dialog)
        val flags = assertNotNull(dialog.window, "$case: the dialog has a window").attributes.flags
        assertTrue(
            flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0,
            "$case: the dialog's window carries FLAG_SECURE (flags 0x${Integer.toHexString(flags)})",
        )
        val nodes = askNodes(case, dialog)
        val title = fillAskTitle(asking)
        assertTrue(nodes.any { textOf(it) == title }, "$case: the dialog draws the FILL ask's title \"$title\" (drew ${nodes.map { textOf(it) }.filter { it.isNotEmpty() }})")
        secretField(case, nodes)
        return dialog
    }

    private fun stateOfAsk(): String = "ask ${api.snapshot.ask}; latest toast ${ShadowToast.getTextOfLatestToast()}"

    /** [words] typed into the dialog's secret field through the field's own SetText action, then one frame. */
    fun typeIntoAsk(case: String, dialog: android.app.Dialog, words: String) {
        val field = secretField(case, askNodes(case, dialog))
        val typed = field.config[androidx.compose.ui.semantics.SemanticsActions.SetText].action?.invoke(androidx.compose.ui.text.AnnotatedString(words))
        assertEquals(true, typed, "$case: the dialog's field took the typing")
        frame()
    }

    /** The dialog's buttons: its clickable nodes that are not its field. */
    private fun buttonsOf(nodes: List<androidx.compose.ui.semantics.SemanticsNode>) = nodes.filter {
        androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config && androidx.compose.ui.semantics.SemanticsActions.SetText !in it.config
    }

    private fun confirmWords(): String =
        io.silencelen.andvari.app.trust.UiText.ph(io.silencelen.andvari.app.trust.Placeholder.ASK_CONFIRM).shown().toString()

    private fun click(case: String, node: androidx.compose.ui.semantics.SemanticsNode, what: String) {
        val clicked = node.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, clicked, "$case: the dialog's $what node took the click")
        frame()
    }

    /** The dialog's own confirm (its ASK_CONFIRM button) clicked through its OnClick action, then one frame. */
    fun clickAskConfirm(case: String, dialog: android.app.Dialog) {
        val buttons = buttonsOf(askNodes(case, dialog))
        val confirm = buttons.singleOrNull { subtreeText(it) == confirmWords() }
            ?: fail("$case: no one confirm button \"${confirmWords()}\" in the dialog (buttons ${buttons.map { subtreeText(it) }})")
        click(case, confirm, "confirm")
    }

    /** The words AskPasswordDialog draws on its dismiss button, from its own CANCEL key (never typed in). */
    private fun cancelWords(): String =
        io.silencelen.andvari.app.trust.UiText.of(io.silencelen.andvari.core.app.CopyKey.CANCEL).shown().toString()

    /**
     * The dialog's own Cancel, found by its own words: exactly one clickable node whose text is AskPasswordDialog's
     * CANCEL words, clicked through its OnClick action, then one frame. Any other count is red.
     */
    fun clickAskCancel(case: String, dialog: android.app.Dialog) {
        val nodes = askNodes(case, dialog)
        val withTheWords = nodes.filter { androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config && subtreeText(it) == cancelWords() }
        val cancel = withTheWords.singleOrNull()
            ?: fail("$case: ${withTheWords.size} clickable nodes with the words \"${cancelWords()}\" in the dialog, not one (buttons ${buttonsOf(nodes).map { subtreeText(it) }})")
        click(case, cancel, "Cancel")
    }

    // ---- Set up and tear down ----

    fun setUp() {
        rearmComposeDispatcher()
        frame()
        assertNoDialogShowing("rig setUp, after the re-arm's frame")
        rig.setUp()
        startModel()
    }

    fun tearDown() {
        for (c in launched) {
            if (runCatching { c.get().isDestroyed }.getOrDefault(true)) continue
            runCatching { c.pause().stop().destroy() }.onFailure { runCatching { c.destroy() } }
        }
        launched.clear()
        rig.tearDown()
        runCatching { api.close() }
    }
}
