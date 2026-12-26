package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server ends the session while an item's editor holds work not saved, over the shared code's REAL engine and its
 * test server, drawn in a Robolectric activity. The lock screen says that the work was not kept, in its own paragraph
 * under the end's line, in the plain color, above the ask's lock after five wrong answers; the shared code hears once
 * that it stood (counted at [AppApi.editorNotKeptShown]), so nothing says it again. "Forget this server" over a lock
 * screen whose paragraph no screen reported leaves its line on the first screen, said there until Dismiss; beside
 * another notice of that screen it is that notice's second paragraph, under one Dismiss.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EditorNotKeptAtServerEndOnPhoneTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing (the app's mark) a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /**
     * The library-words stand-in ([LibraryWordsStandIn], unchanged) with one read more: the build's passkey switch. The
     * build writes that switch as a resource value of its own, build.gradle.kts :321
     * `resValue("bool", "passkeys_switch", PASSKEYS_ENABLED.toString())`, the value defined at :239; the closed-test
     * bundle writes "true" too (:396). This module's unit tests carry no compiled resources, so the app's passkeys notice
     * ([PasskeysDroppedNotice], drawn by [TrustApp]) finds no such resource: it reads the switch ([passkeysSwitchOn])
     * through the [LocalContext] it was composed with, as the window comes on show, and [Resources.getBoolean] does not go
     * through the stand-in's own [Resources.getValue]. So [Resources.getBoolean] is answered here for
     * `R.bool.passkeys_switch` only: the compiled value where there is one, else [switchOn], read from the build file
     * ([buildPasskeysSwitch]). Every build writes the switch with that one value, so only that one value has a road here:
     * no test draws the switch the other way. Any other boolean is read through the stand-in, untouched: a missing one
     * still throws its NotFoundException. The texts, values and drawables the stand-in answers are read through it as
     * before; every other read uses the same assets, as the stand-in's own does.
     */
    private class PasskeysSwitchWords(private val standIn: Context, private val switchOn: Boolean) : ContextWrapper(standIn) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(standIn.resources.assets, standIn.resources.displayMetrics, standIn.resources.configuration) {
            override fun getBoolean(id: Int): Boolean {
                if (id != R.bool.passkeys_switch) return standIn.resources.getBoolean(id)
                return try { standIn.resources.getBoolean(id) } catch (_: NotFoundException) { switchOn }
            }

            override fun getText(id: Int): CharSequence = standIn.resources.getText(id)
            override fun getString(id: Int): String = standIn.resources.getString(id)
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) = standIn.resources.getValue(id, outValue, resolveRefs)
            override fun getDrawable(id: Int, theme: Theme?): Drawable = standIn.resources.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words
    }

    /**
     * The build's passkey switch as the build file defines it: `val PASSKEYS_ENABLED = ...` (build.gradle.kts :239),
     * written into every build by `resValue("bool", "passkeys_switch", PASSKEYS_ENABLED.toString())` (:321); the
     * closed-test bundle writes "true" too (:396). The file is read from app-android, where this module's tests run. The
     * bed fails when the file does not define it exactly once, as true or false, or when any build would write the
     * switch with another value.
     */
    private fun buildPasskeysSwitch(): Boolean {
        val buildFile = File("build.gradle.kts")
        assertTrue(buildFile.isFile, "the bed: the build file is read from app-android, where the tests run: ${buildFile.absolutePath}")
        val build = buildFile.readText()
        val defined = Regex("""(?m)^val\s+PASSKEYS_ENABLED\s*=\s*(true|false)\s*$""").findAll(build).map { it.groupValues[1] }.toList()
        assertEquals(1, defined.size, "the bed: the build file defines PASSKEYS_ENABLED once, as true or false: $defined")
        val value = defined.single()
        val written = Regex("""(?m)^\s*resValue\(\s*"bool"\s*,\s*"passkeys_switch"\s*,\s*(.+?)\s*\)\s*$""").findAll(build).map { it.groupValues[1] }.toList()
        assertTrue("PASSKEYS_ENABLED.toString()" in written, "the bed: the build writes PASSKEYS_ENABLED as passkeys_switch: $written")
        assertTrue(
            written.all { (if (it == "PASSKEYS_ENABLED.toString()") value else it.removeSurrounding("\"")) == value },
            "the bed: every build writes passkeys_switch as PASSKEYS_ENABLED ($value): $written",
        )
        return value.toBooleanStrict()
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** [instance] with an empty item plane; [end]: the server ends this device's session (every token refused). */
    private class Server(val instance: FakeInstance) : WireClient by instance {
        val transport = BearerTransport(mapOf(instance.origin to this)).also { it.clock = { instance.now } }

        fun end() {
            transport.expired += transport.sent.mapNotNull { it.bearer }
            transport.refreshAnswer = { WireResult.Refused(401, WireError("invalid_refresh", "invalid_refresh")) }
        }

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            if (route == WireRoute.SYNC) {
                val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(1, true, vaults, emptyList(), emptyList(), emptyList(), emptyList(), 0, 0))), 200)
            } else {
                instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
    }

    /** The engine, the app's model over it (its reports of the lock paragraph counted), and the server. */
    private class Bed(val server: Server, val api: EngineAppApi, val m: TrustModel, val reports: IntArray)

    private val opened = ArrayList<EngineAppApi>()

    private fun walk(body: (Bed) -> Unit) = try {
        body(bed())
    } finally {
        opened.forEach { runCatching { it.close() } }
        opened.clear()
    }

    /** A new phone and server: the engine (closed by [walk]), the model over it, its reports counted. */
    private fun bed(): Bed {
        val server = Server(FakeInstance(crypto))
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", server.transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = Files(), keepsAtRest = { true }, contentStores = ContentStores(crypto, Records(), InMemorySaveQueue()),
            ),
        ).also { opened += it }
        val reports = IntArray(1)
        val counted = object : AppApi by api {
            override fun editorNotKeptShown() {
                reports[0]++
                api.editorNotKeptShown()
            }
        }
        val m = TrustModel(counted, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        return Bed(server, api, m, reports)
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "the bed: on ${snapshot.entry}")

    private fun <R : IntentResult> TrustModel.done(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        runBlocking { run(intent) { result = it }.join() }
        onSnapshot(api.snapshot)
        return assertNotNull(result, "the bed: the intent ended without a result: ${wentWrong.value?.text}")
    }

    private fun TrustModel.step(intent: AppApi.() -> Unit) {
        act(intent)
        onSnapshot(api.snapshot)
    }

    /**
     * A new account, its copy kept here (locked and opened again), an item's editor drawn and typed in; then the server
     * ends the session and the next sync learns it: the lock screen follows, holding the editor's note.
     */
    private fun Bed.endOverAnEditorHoldingWork() {
        m.step { entry.openOwnServer(at()) }
        assertEquals(ServerResult.DONE, m.done { entry.submitServerAddress(at(), "h.example") }, "the bed: the server's address")
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, m.done { entry.confirmTrustGate(gate) }, "the bed: trusted") }
        assertEquals(ServerResult.DONE, m.done { entry.createAccountHere(at()) }, "the bed: an account here")
        assertEquals(SignUpStartResult.DONE, m.done { entry.startSignUp(at(), "alice@example.com", true) }, "the bed: sign-up starts")
        assertEquals(CodeResult.DONE, m.done { entry.verifySignUpCode(at(), "482915") }, "the bed: the code")
        assertEquals(CreateAccountResult.DONE, m.done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) }, "the bed: the account")
        val reveal = api.at<EntryScreen.Kit>().kit
        val doc = assertNotNull(api.kit.kitDocument(reveal), "the bed: the kit")
        m.step { kit.proceedToConfirm(reveal) }
        val confirm = api.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, m.done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) }, "the bed: the kit confirmed")
        m.step { lock() }
        assertEquals(VaultUnlockResult.DONE, m.done { unlock(assertNotNull(snapshot.locked, "the bed: locked"), strong) }, "the bed: opened again")
        val c = assertNotNull(m.content.value, "the bed: the content the screens are handed")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor holds work")
        server.end()
        runBlocking { runCatching { c.refresh() } }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: the server's end closed the vault")
        val locked = assertNotNull(api.snapshot.locked, "the bed: the lock screen")
        assertTrue(locked.signedOutByServer, "the bed: an end the server made")
        assertTrue(locked.editorNotKept, "the bed: the lock screen holds the editor's note")
        assertEquals(0, reports[0], "the bed: nothing reported before any screen drew it")
    }

    /** "Forget this server" confirmed, as every Forget button runs it, with the check its question reads. */
    private fun Bed.forget() {
        val shown = assertNotNull(api.snapshot.instance, "the bed: the server's card")
        m.forgetServerRoad(shown, api.instance.forgetServerCheck(shown)?.takeIf { it.needsConfirmation }) {}
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the bed: the server forgotten")
    }

    /**
     * One drawing in its own activity, in front (resumed): its text nodes, the theme's colors, and pixels per dp. Its
     * words are the library-words stand-in's with the build's passkey switch ([PasskeysSwitchWords]), handed to the
     * drawing as its [LocalContext], the context the app's passkeys notice reads the switch through.
     */
    private inner class Drawn(content: @Composable () -> Unit) {
        // Read before anything is drawn: the app's passkeys notice reads the switch as the window comes on show.
        private val passkeysSwitch: Boolean = buildPasskeysSwitch()
        private val controller: ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var scheme: ColorScheme? = null
        var pxPerDp = 0f

        init {
            val activity = controller.get()
            activity.setContent {
                val density = LocalDensity.current
                pxPerDp = density.density
                // The words with the build's passkey switch; at the largest text, where the lock screen draws the mark alone.
                CompositionLocalProvider(
                    LocalContext provides PasskeysSwitchWords(LibraryWordsStandIn(activity), passkeysSwitch),
                    LocalDensity provides Density(density.density, 2f),
                ) {
                    AndvariTheme {
                        scheme = MaterialTheme.colorScheme
                        content()
                    }
                }
            }
            settle()
        }

        fun settle() = repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        fun nodes(merged: Boolean = false): List<SemanticsNode> =
            roots(controller.get().window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged) }

        fun texts(): List<String> = nodes().mapNotNull { DrawnForReading.textOf(it) }

        fun count(line: String): Int = texts().count { it == line }

        fun node(line: String): SemanticsNode {
            val found = nodes().filter { DrawnForReading.textOf(it) == line }
            assertEquals(1, found.size, "one node draws \"$line\"; drawn: ${texts()}")
            return found.single()
        }

        fun style(line: String): TextStyle {
            val results = ArrayList<TextLayoutResult>()
            val get = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out text")
            assertTrue(get(results), "\"$line\" has its layout")
            return results.first().layoutInput.style
        }

        /** The text lines from top to bottom. */
        fun byTop(): List<String> = nodes().filter { DrawnForReading.textOf(it) != null }.sortedBy { it.boundsInRoot.top }.mapNotNull { DrawnForReading.textOf(it) }

        /** The gap in dp from the bottom of [upper] to the top of [lower]. */
        fun gapDp(upper: String, lower: String): Float = (node(lower).boundsInRoot.top - node(upper).boundsInRoot.bottom) / pxPerDp

        /**
         * The top of [line] in px, where its column laid it out ([SemanticsNode.positionInRoot], read with no clipping).
         * [byTop] reads clipped bounds, and the app's screens draw in a scrolling column: a line wholly out of view has
         * bounds that clip to nothing and read as a top of 0, so [byTop] sorts it first. This reads it in its place.
         */
        fun laidOutTop(line: String): Float {
            val n = node(line)
            assertTrue(n.layoutInfo.isPlaced && n.size.height > 0, "the bed: \"$line\" is laid out and placed: ${n.size}")
            return n.positionInRoot.y
        }

        /** Presses the one control that reads [label]. */
        fun press(label: String) {
            val found = nodes(merged = true).filter { DrawnForReading.textOf(it) == label && it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(1, found.size, "one control reads \"$label\"; drawn: ${texts()}")
            assertNotNull(found.single().config.getOrNull(SemanticsActions.OnClick)?.action, "\"$label\" can be pressed").invoke()
        }

        /** The window leaves: paused, stopped and destroyed, its composition with it. */
        fun close() {
            controller.pause().stop().destroy()
            settle()
        }
    }

    private val paragraph = UiText.of(CopyKey.EDITOR_NOT_KEPT).shown()
    private val forgetLine = UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val signInLine = UiText.of(CopyKey.FIRST_SIGN_IN).shown()

    private fun Bed.endLine(): String = assertNotNull(lockEndLine(assertNotNull(api.snapshot.locked), signOutWayOutStands(api.snapshot)), "the bed: an end line").shown()

    @Test
    fun theLockScreenSaysTheEditorsLossUnderTheEndLineInPlainInkAndAboveTheFiveWrongLine() = walk { b ->
        b.endOverAnEditorHoldingWork()
        val end = b.endLine()
        val app = Drawn { TrustApp(b.m) }
        assertEquals(1, app.count(end), "the bed: the lock screen drew its end line: ${app.texts()}")
        app.node(paragraph)
        val scheme = assertNotNull(app.scheme, "the bed: the theme composed")
        val style = app.style(paragraph)
        assertEquals(scheme.onSurface, style.color, "the paragraph in the plain color, not the end line's quiet one")
        assertEquals(TextAlign.Start, style.textAlign, "start-aligned like the end line")
        val top = app.byTop()
        assertEquals(top.indexOf(end) + 1, top.indexOf(paragraph), "directly under the end line: $top")
        assertTrue(abs(app.gapDp(end, paragraph) - 8f) < 1.01f, "8 dp under the end line: ${app.gapDp(end, paragraph)}")
        assertEquals(1, b.reports[0], "drawn in front: reported shown once")
        app.close()

        // With the ask's lock after five wrong answers standing too: the end line, the paragraph, then that line.
        val asked = StandIns.rebuilt(b.api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val askLine = assertNotNull(askNoticeLine(asked.askNotice), "the bed: the ask's lock has a line").shown()
        val both = Drawn { LockScreen(b.m, asked, assertNotNull(asked.locked)) }
        assertEquals(1, both.count(askLine), "the bed: the ask's lock is drawn: ${both.texts()}")
        val order = both.byTop()
        val at = order.indexOf(end)
        assertTrue(at >= 0, "the bed: the end line is drawn: $order")
        assertEquals(listOf(end, paragraph, askLine), order.subList(at, minOf(at + 3, order.size)), "end line, then the paragraph, then the line after five wrong answers: $order")
        assertTrue(abs(both.gapDp(paragraph, askLine) - 8f) < 1.01f, "the line after five wrong answers, 8 dp under the paragraph: ${both.gapDp(paragraph, askLine)}")
        both.close()
    }

    @Test
    fun theParagraphIsReportedOnceAndNeitherTheOpenedCopyNorTheNextLockScreenSaysItAgain() = walk { b ->
        // The control, on a phone of its own: the same end, its lock screen never drawn, so never reported; the copy
        // opened after it says the editor's loss. An empty list below is then the report's doing.
        val unseen = bed()
        unseen.endOverAnEditorHoldingWork()
        assertEquals(VaultUnlockResult.DONE, unseen.m.done { unlock(assertNotNull(snapshot.locked, "the bed: locked"), strong) }, "the bed: the control's copy opens")
        val said = assertNotNull(unseen.m.content.value, "the bed: the control's content").state.editorEnds
        assertTrue(said.isNotEmpty(), "the bed: an end no screen reported is said by the next content (the control): $said")
        assertEquals(0, unseen.reports[0], "the bed: the control reported nothing")

        b.endOverAnEditorHoldingWork()
        val end = b.endLine()
        val first = Drawn { TrustApp(b.m) }
        // The positive control: this showing draws it, and the shared code hears it stood.
        first.node(paragraph)
        assertEquals(1, b.reports[0], "the first showing is reported")
        // The same showing drawn again: nothing more is reported.
        b.m.onSnapshot(b.api.snapshot)
        first.settle()
        first.node(paragraph)
        assertEquals(1, b.reports[0], "once per showing")
        first.close()

        // The copy opened: the account's content does not say the editor's loss a second time.
        assertEquals(VaultUnlockResult.DONE, b.m.done { unlock(assertNotNull(snapshot.locked, "the bed: locked"), strong) }, "the bed: the copy opens")
        val copy = assertNotNull(b.m.content.value, "the bed: the copy's content")
        assertTrue(copy.state.editorEnds.isEmpty(), "what the lock screen said is not said again by the content: ${copy.state.editorEnds}")

        // Locked again: the next lock screen says the end, never the editor's loss again.
        b.m.step { lock() }
        assertNotNull(b.api.snapshot.locked, "the bed: locked again")
        val next = Drawn { TrustApp(b.m) }
        assertEquals(1, next.count(end), "the bed: the next lock screen drew its end line: ${next.texts()}")
        assertEquals(0, next.count(paragraph), "the next lock screen does not say it again: ${next.texts()}")
        assertEquals(1, b.reports[0], "nothing more reported")
        next.close()
    }

    @Test
    fun drawnWhileTheAppIsInTheBackgroundNothingIsReportedUntilItComesBackThenOnce() = walk { b ->
        b.endOverAnEditorHoldingWork()
        // The app's own road to the background: nothing of it is in front from here.
        b.m.backgrounded()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: still the lock screen")
        assertTrue(assertNotNull(b.api.snapshot.locked, "the bed: the lock screen").editorNotKept, "the bed: the paragraph still stands")
        val app = Drawn { TrustApp(b.m) }
        // Drawn (the positive control), but under the cover: the person has not read it.
        app.node(paragraph)
        assertEquals(0, b.reports[0], "away: nothing reported while it stands unseen")
        // Back in front, the paragraph still standing: reported once.
        b.m.returnedToForeground()
        b.m.onSnapshot(b.api.snapshot)
        app.settle()
        app.node(paragraph)
        assertEquals(1, b.reports[0], "back in front: reported once")
        b.m.onSnapshot(b.api.snapshot)
        app.settle()
        assertEquals(1, b.reports[0], "and only once")
        app.close()
    }

    @Test
    fun aLockScreenThatSaidTheLossThenForgetThisServerAddsNoLineOnTheFirstScreen() = walk { b ->
        b.endOverAnEditorHoldingWork()
        val lock = Drawn { TrustApp(b.m) }
        lock.node(paragraph)
        lock.close()
        b.forget()
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        assertNull(first.editorNotKeptAtForget, "the lock screen said the loss: the forget's first screen does not say it again")
        val app = Drawn { TrustApp(b.m) }
        assertEquals(1, app.count(signInLine), "the bed: the first screen drew: ${app.texts()}")
        assertEquals(0, app.count(forgetLine), "no second telling: ${app.texts()}")
        app.close()
    }

    @Test
    fun forgetThisServerOverALockScreenNeverShownSaysTheLineOnTheFirstScreenUntilDismiss() = walk { b ->
        b.endOverAnEditorHoldingWork()
        // No screen drew the lock screen's paragraph (the app was not in front), so nothing reported it said.
        b.forget()
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        assertEquals(forgetLine, first.editorNotKeptAtForget, "the bed: the shared code hands the line")
        assertNull(first.notice, "the bed: no other notice")
        assertTrue(!first.sessionNotConfirmed, "the bed: no unconfirmed session's line")
        val app = Drawn { TrustApp(b.m) }
        assertEquals(1, app.count(signInLine), "the bed: the first screen drew: ${app.texts()}")
        app.node(forgetLine)
        val top = app.byTop()
        assertEquals(top.indexOf(forgetLine) + 1, top.indexOf(dismiss), "Dismiss directly under the line: $top")
        // Above the choices: the screen's buttons, and the sign-in line under them. The first screen's column scrolls,
        // and at the largest text it is taller than this window, so the sign-in line lies wholly out of view and byTop
        // reads it at the top. Each line is read where the column laid it out.
        val dismissAt = app.laidOutTop(dismiss)
        val choices = (firstRunChoices(first).map { it.label.shown() } + signInLine).associateWith { app.laidOutTop(it) }
        assertTrue(choices.values.all { dismissAt < it }, "the notice above the choices: Dismiss at $dismissAt, the choices at $choices")
        assertEquals(1, app.count(dismiss), "one Dismiss: ${app.texts()}")
        app.press(dismiss)
        b.m.onSnapshot(b.api.snapshot)
        app.settle()
        assertNull(assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry).editorNotKeptAtForget, "Dismiss clears it in the shared code")
        assertEquals(1, app.count(signInLine), "the first screen still drawn: ${app.texts()}")
        assertEquals(0, app.count(forgetLine), "Dismiss took the line away: ${app.texts()}")
        app.close()
    }

    @Test
    fun besideTheUnconfirmedSignOutNoticeTheLineIsItsSecondParagraphUnderOneDismiss() = walk { b ->
        b.endOverAnEditorHoldingWork()
        b.forget()
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        assertEquals(forgetLine, first.editorNotKeptAtForget, "the bed: the shared code hands the line")
        val beside = StandIns.rebuilt(first, "notice" to FirstRunNotice.SIGN_OUT_NOT_CONFIRMED)
        val notice = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()
        val s = b.api.snapshot
        val app = Drawn { FirstRunScreen(b.m, s, beside) }
        assertEquals(1, app.count(notice), "the bed: the notice is drawn: ${app.texts()}")
        app.node(forgetLine)
        val top = app.byTop()
        assertEquals(listOf(notice, forgetLine, dismiss), top.subList(top.indexOf(notice), minOf(top.indexOf(notice) + 3, top.size)), "the notice, its second paragraph, then Dismiss: $top")
        assertTrue(abs(app.gapDp(notice, forgetLine) - 8f) < 1.01f, "8 dp under the notice: ${app.gapDp(notice, forgetLine)}")
        assertEquals(1, app.count(dismiss), "one Dismiss under both: ${app.texts()}")
        app.close()
    }
}
