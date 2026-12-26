package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import com.silencelen.andvari.R
import io.silencelen.andvari.app.MainActivity
import io.silencelen.andvari.app.MainThreadWatch
import io.silencelen.andvari.app.trust.AndroidKeyWrap
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.app.trust.askTitleFor
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretUse
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The in-app ask in a rebuilt main window. The real MainActivity is opened over the open vault (the model put in through
 * TrustSeam by the fill windows' rig, [FillConfirmRig]); the ask to turn Ask Again off is put on show by the real engine
 * through the model, over the drawn window; then the window is rebuilt as a configuration change rebuilds it (the
 * runner's recreate(): its state saved, the window destroyed, a new MainActivity created from that state, started and
 * resumed; then made visible and given window focus). The rebuilt window composes the ask's dialog in its first frame.
 * Nothing dies, the ask's field is shown, and the field holds the focus.
 *
 * Deaths are the module's main-thread watch's ([MainThreadWatch]): it is asserted on, and no death is taken from it, at
 * each step; any death left at the end fails the test through the watch itself. Presence first: the ask is proved drawn,
 * before and after the rebuild, before nothing-died is asserted, and the case ends with the rig's liveness probe.
 *
 * The build's own resource values are not compiled into this module's unit tests, and the main window reads two of them:
 * each MainActivity of this test answers them through [BuildValuesResources], set as its resources before its onCreate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [M3cStringsShadow::class])
class InAppAskRebuiltWindowTest {
    private val fc = FillConfirmRig()
    private val api get() = fc.api

    private val wrapField = TrustSeam::class.java.getDeclaredField("wrap").also { it.isAccessible = true }
    private var wrapBefore: Any? = null

    private val resourcesField = ContextThemeWrapper::class.java.getDeclaredField("mResources").also { it.isAccessible = true }

    /** Each MainActivity, before its onCreate: its resources answer the build's own values. */
    private val buildValues = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity is MainActivity) resourcesField.set(activity, BuildValuesResources(activity.resources))
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    @Before
    fun setUp() {
        assertTrue(MainThreadWatch.watching, "rig: the module's main-thread watch is on")
        fc.setUp()
        RuntimeEnvironment.getApplication().registerActivityLifecycleCallbacks(buildValues)
        // The rig puts the model in through TrustSeam, not the platform key MainActivity attaches itself to: the real
        // one (it only holds the activity until a prompt is asked for), put back as found after the case.
        wrapBefore = wrapField.get(TrustSeam)
        wrapField.set(TrustSeam, AndroidKeyWrap(fc.ctx.applicationContext))
        assertNotNull(api.content, "rig: the vault is open")
        assertNothingDied("rig: the set-up")
    }

    @After
    fun tearDown() {
        try {
            fc.tearDown()
        } finally {
            wrapField.set(TrustSeam, wrapBefore)
            RuntimeEnvironment.getApplication().unregisterActivityLifecycleCallbacks(buildValues)
        }
    }

    // ---- Deaths ----

    /** An exception for a failure's message: its class, its message, and the first place in the app it passed. */
    private fun describe(e: Throwable): String {
        val at = e.stackTrace.firstOrNull { it.className.startsWith("io.silencelen.andvari") } ?: e.stackTrace.firstOrNull()
        return "${e.javaClass.name}: ${e.message} (at $at)"
    }

    /** The watch is on and holds no death: on a phone, each uncaught exception on the main thread kills the app. */
    private fun assertNothingDied(case: String) {
        assertTrue(MainThreadWatch.watching, "$case: the main-thread watch is still on")
        val taken = MainThreadWatch.takeDeaths()
        assertEquals(emptyList<String>(), taken.map { describe(it) }, "$case: the app died, an uncaught exception reached the main thread")
    }

    /** Runs [check]; a failure's message also names every death the watch holds, so a red says what killed the app. */
    private fun <T> naming(check: () -> T): T = try {
        check()
    } catch (e: AssertionError) {
        throw AssertionError("${e.message} [uncaught on the main thread: ${MainThreadWatch.takeDeaths().map { describe(it) }}]", e)
    }

    // ---- The ask ----

    private fun textOf(n: SemanticsNode): String =
        if (SemanticsProperties.Text in n.config) n.config[SemanticsProperties.Text].joinToString("") { it.text } else ""

    /** The dialog's one text field, which is a masked field: the ask's field, shown. */
    private fun askField(case: String, nodes: List<SemanticsNode>): SemanticsNode {
        val fields = nodes.filter { SemanticsActions.SetText in it.config }
        val field = fields.singleOrNull() ?: fail("$case: ${fields.size} text fields in the ask's dialog, not one")
        assertTrue(SemanticsProperties.Password in field.config, "$case: the dialog's field is masked (SemanticsProperties.Password)")
        return field
    }

    /** The ask's field holds the focus: the field's own node says Focused, true. */
    private fun assertFieldHoldsFocus(case: String, dialog: Dialog) {
        val nodes = fc.askNodes(case, dialog)
        val field = askField(case, nodes)
        val focused = nodes.filter { SemanticsProperties.Focused in it.config && it.config[SemanticsProperties.Focused] }
        assertTrue(SemanticsProperties.Focused in field.config, "$case: the ask's field carries a focus state (SemanticsProperties.Focused)")
        assertTrue(
            field.config[SemanticsProperties.Focused],
            "$case: the ask's field holds the focus (focused nodes: ${focused.map { "#${it.id} '${textOf(it)}'" }})",
        )
    }

    /** The ask to turn Ask Again off, put on show by the real engine through the model; by master password. */
    private fun raiseInAppAsk(case: String): AskState.Asking {
        fc.model.setAskAgain(false)
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "$case: turning Ask Again off put the ask on show")
        assertEquals(SecretUse.SETTING_OFF, asking.use, "$case: the ask is the one to turn Ask Again off")
        assertEquals(AskMethod.PASSWORD, asking.method, "$case: the ask is by master password")
        return asking
    }

    /** The in-app ask's dialog: showing, drawing the title of [asking] and one masked field. */
    private fun assertInAppAskDrawn(case: String, asking: AskState.Asking): Dialog {
        val dialog = assertNotNull(fc.showingDialog(), "$case: the ask's dialog is showing (ask ${api.snapshot.ask})")
        val nodes = fc.askNodes(case, dialog)
        val title = assertNotNull(askTitleFor(asking.use, asking.turnsOnFingerprint, asking.forExport), "rig: the ask has a title").shown().toString()
        assertTrue(nodes.any { textOf(it) == title }, "$case: the dialog draws the ask's title \"$title\" (drew ${nodes.map { textOf(it) }.filter { it.isNotEmpty() }})")
        askField(case, nodes)
        return dialog
    }

    // ---- The case ----

    @Test
    fun theInAppAskInARebuiltMainWindowKillsNothingShowsTheFieldAndTheFieldHoldsTheFocus() {
        val case = "in-app ask, main window rebuilt"
        assertNull(api.snapshot.ask, "rig: no ask is on show before the window is drawn")
        val c = Robolectric.buildActivity(MainActivity::class.java).create()
        fc.launched += c
        assertIs<BuildValuesResources>(c.get().resources, "rig: the main window answers the build's own values")
        c.start().resume().visible().windowFocusChanged(true)
        fc.frame()
        fc.idle()
        assertFalse(c.get().isFinishing, "$case: the main window stands")
        assertNothingDied("$case, the main window drawn")

        // Presence first: the ask is on show, and drawn, before the rebuild.
        val asking = raiseInAppAsk(case)
        fc.frame()
        fc.frame()
        val before = naming { assertInAppAskDrawn("$case, before the rebuild", asking) }
        assertNothingDied("$case, before the rebuild")

        val first = c.get()
        c.recreate()
        c.visible().windowFocusChanged(true)
        fc.frame()
        fc.idle()
        naming { assertNotSame(first, c.get(), "$case: the window was rebuilt, a new MainActivity") }
        naming { assertTrue(first.isDestroyed, "$case: the first window is destroyed") }
        assertIs<BuildValuesResources>(c.get().resources, "rig: the rebuilt window answers the build's own values")
        val dialog = naming { assertInAppAskDrawn(case, asking) }
        naming { assertNotSame(before, dialog, "$case: the dialog drawn is the rebuilt window's own") }
        assertNothingDied(case)
        fc.frame()
        naming { assertFieldHoldsFocus(case, dialog) }
        assertIs<AskState.Asking>(api.snapshot.ask, "$case: the ask still stands")
        assertFalse(c.get().isFinishing, "$case: the rebuilt window still stands")
        assertNothingDied(case)
        fc.assertComposeLive(case)
        assertNothingDied("$case, after the last frame")
    }
}

/**
 * A window's resources, answering what the main window reads that this module's unit tests lack, as the other drawn
 * tests of the app do: the passkey switch reads as the value the build under test generated for it, the debug build's
 * under the debug tests and the release build's under the release tests (its resource values file, which the test task
 * names); the drawn name of the vault's top bar is a blank picture of one pixel; a word the
 * Material library looks up that no shadow answers is an empty text. Every other read is the window's own resources'.
 */
@Suppress("DEPRECATION")
internal class BuildValuesResources(base: Resources) : Resources(base.assets, base.displayMetrics, base.configuration) {
    override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
    override fun getString(id: Int): String = getText(id).toString()

    override fun getBoolean(id: Int): Boolean =
        if (id == R.bool.passkeys_switch) buildsPasskeySwitch() else super.getBoolean(id)

    override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
        if (id != R.drawable.andvari_wordmark) return super.getValue(id, outValue, resolveRefs)
        outValue.type = TypedValue.TYPE_STRING
        outValue.string = "res/drawable/andvari_wordmark.png"
    }

    override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable =
        if (id == R.drawable.andvari_wordmark) BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) else super.getDrawable(id, theme)

    private companion object {
        fun buildsPasskeySwitch(): Boolean {
            val path = assertNotNull(System.getProperty("andvari.testedResValues"), "the test task names the tested build's resource values")
            val value = Regex("""<bool name="passkeys_switch">(true|false)</bool>""").find(File(path).readText())?.groupValues?.get(1)
            return assertNotNull(value, "the tested build's resource values hold the passkey switch").toBooleanStrict()
        }
    }
}
