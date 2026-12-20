@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures of the desktop's first screen after a sign-out its server did not confirm, with its one-time notice, drawn
 * from the fake app interface with no server: light and dark in a middle window (1100 x 800), and light in the narrow
 * window (480 x 600). Every run writes them under `app-desktop/build/desktop-screens/sign-out-not-confirmed/<light|dark>/`,
 * named by the window's size in pixels (`1100x800-first-run-sign-out-not-confirmed.png`), each with `<name>.lines.tsv`
 * beside it listing every line of text inside the picture, top first. They are for looking at; what the notice says and
 * that Dismiss takes it away is [SignOutNotConfirmedNoticeDesktopTest]'s to check.
 */
class SignOutNotConfirmedPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "sign-out-not-confirmed")

    @Test
    fun theLightThemeDrawsTheNoticeInAMiddleWindow() {
        draw(ThemeMode.Light, "light", 1100, 800)
    }

    @Test
    fun theDarkThemeDrawsTheNoticeInAMiddleWindow() {
        draw(ThemeMode.Dark, "dark", 1100, 800)
    }

    @Test
    fun theLightThemeDrawsTheNoticeInTheNarrowWindow() {
        draw(ThemeMode.Light, "light", 480, 600)
    }

    /** Draws the first screen in [mode] in a window of [width] x [height] pixels; the picture is written before any check. */
    private fun draw(mode: ThemeMode, theme: String, width: Int, height: Int) {
        val window = NoticeWindow(mode, width, height)
        try {
            val lines = window.draw(File(outDir, theme), "${width}x$height-first-run-sign-out-not-confirmed")
            val notice = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()
            val dismiss = UiText.ph(Placeholder.DISMISS).shown()
            assertTrue(lines.any { it == notice }, "the notice is inside the window: $lines")
            assertTrue(lines.any { it == dismiss }, "Dismiss is inside the window: $lines")
        } finally {
            window.close()
        }
    }
}

/**
 * The app's window at the first screen after a sign-out its server did not confirm, drawn off screen in [mode] in a
 * window of [widthPx] x [heightPx] pixels; the scene is built as [LookWindow]'s is, so the lines drawn can be read.
 */
private class NoticeWindow(mode: ThemeMode, private val widthPx: Int, private val heightPx: Int) {
    private val api = FakeScenes.desktopAt(FakeScene.FIRST_RUN_SIGN_OUT_NOT_CONFIRMED)
    private val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val platform = object : PlatformContext by PlatformContext.Empty {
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
    private val scene = CanvasLayersComposeScene(
        Density(1f),
        LayoutDirection.Ltr,
        IntSize(widthPx, heightPx),
        Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L

    init {
        scene.setContent {
            AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    /** A few frames, so the screen is laid out and drawn. */
    private fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    /** Draws the window into `<dir>/<name>.png` and its lines into `<dir>/<name>.lines.tsv`, and gives the lines. */
    fun draw(dir: File, name: String): List<String> {
        frames()
        dir.mkdirs()
        File(dir, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        val lines = shownNow()
        File(dir, "$name.lines.tsv").writeText(
            lines.joinToString("") { (top, text) -> "$top\t${if (AWAITING_MARK in text) "AWAITING" else "final"}\t${text.replace('\n', ' ')}\n" },
        )
        return lines.map { it.second }
    }

    fun close() = scene.close()

    /** Every line of text inside the window now, top first, with its top in pixels. */
    private fun shownNow(): List<Pair<Int, String>> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top.toInt() to it } }
        .sortedBy { it.first }

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}

/** The mark the app draws before a line still waiting for its words (U+27E6), written by its code point. */
private val AWAITING_MARK = Char(0x27E6).toString()
