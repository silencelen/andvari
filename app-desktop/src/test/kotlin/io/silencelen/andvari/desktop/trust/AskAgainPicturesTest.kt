package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures of the ask before a secret is shown or copied, light and dark, from the fake app interface: the dialog for
 * a show, a copy and turning the setting off, after a wrong answer, during a wait (drawn from a hand-made state: the
 * fake never sets one), the Settings row on and off, and the lock screen's notice after the fifth wrong answer.
 * Written to `app-desktop/build/desktop-screens/ask-again/<theme>-<name>.png`. Nothing here compares images.
 */
class AskAgainPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "ask-again")

    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** Draws [content] at 1000 x 760; [must] and [focusedField] as in [drawAt]. */
    private fun draw(name: String, must: List<String> = emptyList(), focusedField: Boolean = false, content: @Composable () -> Unit) =
        drawAt(name, 1000, 760, must, focusedField, content)

    /** As [draw], and also at the narrow window's 480 x 600 (`<theme>-<name>-480x600.png`). */
    private fun drawAlsoNarrow(name: String, content: @Composable () -> Unit, must: List<String> = emptyList(), focusedField: Boolean = false) {
        draw(name, must, focusedField, content)
        drawAt("$name-480x600", 480, 600, must, focusedField, content)
    }

    /**
     * Draws [content] at [width] x [height] in each theme, in a focused window whose dialogs are layers of the same scene.
     * A picture is written only once the scene shows what it must and the ask's field holds the focus, so a scene that
     * stopped redrawing fails instead of leaving a stale picture: every word in [must] is a drawn text, and with
     * [focusedField] the one password field on the scene has the focus.
     */
    @OptIn(InternalComposeUiApi::class)
    private fun drawAt(
        name: String,
        width: Int,
        height: Int,
        must: List<String> = emptyList(),
        focusedField: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        outDir.mkdirs()
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val owners = LinkedHashSet<SemanticsOwner>()
            val platform = object : PlatformContext by PlatformContext.Empty {
                // A focused window of the picture's size, so that a dialog sits in its middle and takes the focus as in the app.
                override val windowInfo: WindowInfo = object : WindowInfo {
                    override val isWindowFocused: Boolean = true

                    @ExperimentalComposeUiApi
                    override val containerSize: IntSize = IntSize(width, height)
                }

                override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                        owners += semanticsOwner
                    }

                    override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                        owners -= semanticsOwner
                    }

                    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                }
            }
            val scene = CanvasLayersComposeScene(
                Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
                object : ComposeSceneContext {
                    override val platformContext: PlatformContext = platform
                },
                {},
            )
            try {
                scene.setContent { AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { content() } } } }
                val surface = SkiaSurface.makeRasterN32Premul(width, height)
                var t = 0L
                repeat(4) {
                    t += 50_000_000L
                    surface.canvas.clear(0)
                    scene.render(surface.canvas.asComposeCanvas(), t)
                }
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t + 50_000_000L)
                val png = assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes
                val nodes = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                val texts = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                for (word in must) assertTrue(word in texts, "$name (${mode.storeValue}): \"$word\" is drawn: $texts")
                if (focusedField) {
                    val fields = nodes.filter { SemanticsProperties.Password in it.config }
                    val focusedInstead = nodes.filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map { n ->
                        "node ${n.id} " + (n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
                    }
                    assertTrue(
                        fields.size == 1 && fields.single().config.getOrNull(SemanticsProperties.Focused) == true,
                        "$name (${mode.storeValue}): the one password field holds the focus; password fields: ${fields.size}, " +
                            "focused instead: $focusedInstead",
                    )
                }
                File(outDir, "${mode.storeValue}-$name.png").writeBytes(png)
            } finally {
                scene.close()
            }
        }
    }

    private fun app(m: TrustModel): @Composable () -> Unit = { TrustApp(m, null, "log") }

    @Test
    fun theAskIsDrawnInEachOfItsStates() {
        val (show, ms) = at()
        show.useSecret("item-1", SecretUse.SHOW) {}
        ms.onSnapshot(show.snapshot)
        drawAlsoNarrow("ask-show", app(ms), listOf(UiText.ph(Placeholder.ASK_TITLE_SHOW).shown(), UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()), focusedField = true)

        val (copy, mc) = at()
        copy.useSecret("item-1", SecretUse.CLIPBOARD_COPY) {}
        mc.onSnapshot(copy.snapshot)
        draw("ask-copy", listOf(UiText.ph(Placeholder.ASK_TITLE_COPY).shown(), UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()), focusedField = true, content = app(mc))

        val (off, mo) = at()
        mo.setAskAgain(false)
        mo.onSnapshot(off.snapshot)
        draw("ask-setting-off", listOf(assertNotNull(askTitleFor(SecretUse.SETTING_OFF, false)).shown(), UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()), focusedField = true, content = app(mo))

        val (wrong, mw) = at()
        wrong.useSecret("item-1", SecretUse.SHOW) {}
        mw.answerAsk("pw-bad".toCharArray())
        mw.onSnapshot(wrong.snapshot)
        assertTrue(mw.askWrongShown(wrong.snapshot))
        draw("ask-wrong", listOf(UiText.ph(Placeholder.ASK_WRONG_ANSWER).shown(), UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()), focusedField = true, content = app(mw))

        draw("ask-wait", listOf(UiText.ph(Placeholder.ASK_TITLE_SHOW).shown(), UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()), focusedField = true) {
            AskPasswordDialog(SecretUse.SHOW, true, System.currentTimeMillis() + 12_000L, onCancel = {}) {}
        }

        val (on, mOn) = at()
        draw("setting-row-on") { Column(Modifier.padding(24.dp)) { SectionCard { AskAgainSetting(mOn, on.snapshot) } } }

        val (offRow, mOff) = at()
        mOff.setAskAgain(false)
        mOff.answerAsk(FakeScenes.PASSWORD.toCharArray())
        assertEquals(false, offRow.snapshot.askAgainOn)
        draw("setting-row-off") { Column(Modifier.padding(24.dp)) { SectionCard { AskAgainSetting(mOff, offRow.snapshot) } } }

        val (locked, ml) = at()
        locked.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) { ml.answerAsk("pw-bad".toCharArray()) }
        ml.onSnapshot(locked.snapshot)
        assertEquals(AppPhase.LOCKED, locked.snapshot.phase)
        drawAlsoNarrow("locked-notice", app(ml))
    }
}
