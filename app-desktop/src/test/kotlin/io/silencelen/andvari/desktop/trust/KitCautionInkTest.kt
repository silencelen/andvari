package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The kit page's caution line, as the window draws it: in the theme's own text colour (its onSurface, read from the
 * theme, never a fixed colour), semibold, at the body size, under the title and above the e-mail line, in the light
 * and the dark theme. Read from the laid-out line itself.
 */
class KitCautionInkTest {
    private class Drawn(
        val ink: Color,
        val error: Color,
        val body: TextStyle,
        val caution: TextLayoutResult,
        val cautionTop: Float,
        val titleTops: List<Float>,
        val emailTops: List<Float>,
    )

    @OptIn(InternalComposeUiApi::class)
    private fun draw(mode: ThemeMode): Drawn {
        val api = FakeScenes.desktopAt(FakeScene.KIT_REVEAL)
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.REVEAL, kit.step, "bed: the kit's own page")
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val owners = LinkedHashSet<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}
                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext { override val platformContext: PlatformContext = platform }, {},
        )
        var ink: Color? = null
        var error: Color? = null
        var body: TextStyle? = null
        scene.setContent {
            AndvariDesktopTheme(mode) {
                ink = MaterialTheme.colorScheme.onSurface
                error = MaterialTheme.colorScheme.error
                body = MaterialTheme.typography.bodyMedium
                Surface { Column(Modifier.fillMaxSize()) { TrustApp(m, null, "log") } }
            }
        }
        val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        try {
            var t = 0L
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            val nodes = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            fun says(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            fun tops(text: String) = nodes.filter { says(it) == text }.map { it.boundsInRoot.top }
            val words = UiText.of(CopyKey.KIT_KEEP_PRIVATE).shown()
            val caution = nodes.filter { says(it) == words }
            assertEquals(1, caution.size, "$mode: the caution line once on the page: ${nodes.map(::says)}")
            val layouts = ArrayList<TextLayoutResult>()
            val read = assertNotNull(caution.single().config.getOrNull(SemanticsActions.GetTextLayoutResult), "$mode: a laid-out line").action
            assertEquals(true, read?.invoke(layouts), "$mode: the line's layout was read")
            return Drawn(
                assertNotNull(ink), assertNotNull(error), assertNotNull(body), layouts.single(), caution.single().boundsInRoot.top,
                tops(UiText.of(CopyKey.KIT_TITLE).shown()), tops(kit.email),
            )
        } finally {
            scene.close()
        }
    }

    @Test
    fun theCautionLineIsInTheThemesTextColourSemiboldAtTheBodySizeInBothThemes() {
        val inks = HashSet<Color>()
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val d = draw(mode)
            val style = d.caution.layoutInput.style
            assertEquals(d.ink, style.color, "$mode: the theme's onSurface")
            assertNotEquals(d.error, style.color, "$mode: not the error colour")
            assertEquals(FontWeight.SemiBold, style.fontWeight, "$mode: semibold")
            assertEquals(d.body.fontSize, style.fontSize, "$mode: the body size")
            inks += d.ink
        }
        assertEquals(2, inks.size, "both themes were drawn")
    }

    @Test
    fun theCautionLineStaysUnderTheTitleAndAboveTheEmailLine() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val d = draw(mode)
            assertTrue(d.titleTops.any { it < d.cautionTop }, "$mode: under the title: ${d.titleTops} / ${d.cautionTop}")
            assertTrue(d.emailTops.any { it > d.cautionTop }, "$mode: above the e-mail line: ${d.emailTops} / ${d.cautionTop}")
        }
    }

    private companion object {
        const val WIDTH = 480
        const val HEIGHT = 1400
    }
}
