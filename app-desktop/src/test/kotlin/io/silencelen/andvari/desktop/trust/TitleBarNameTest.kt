package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The signed-in window's title bar shows the drawn name, not text in a serif: at the title style's size,
 * without the rune, in the bar's own text color, read as "andvari" once by a screen reader, and
 * drawn smaller (whole, in proportion) where the icons leave it less than its natural width. Everything is read from
 * the window as it is laid out: the semantics nodes' bounds and the drawn pixels, at the window's floor width of 480 dp
 * and under it.
 */
class TitleBarNameTest {
    /** What one drawn window said about its title bar. */
    private class Bar(
        val width: Int,
        val names: List<SemanticsNode>,
        val mergedNames: List<SemanticsNode>,
        val icons: List<Rect>,
        val bitmap: Bitmap,
        /** Read while the window was still open: a node's bounds are zero once its scene is closed. */
        val name: Rect,
    )

    @OptIn(InternalComposeUiApi::class)
    private fun draw(width: Int, mode: ThemeMode = ThemeMode.Dark, operator: Boolean = false): Bar {
        val api = FakeDesktopAppApi()
        val me = api.script.publicInstance.addAccount("jordan@example.com", "a made-up master password")
        me.isOperator = operator
        me.addVault("Home", RoleInVault.OWNER)
        api.script.signedInAs(me)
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
            Density(1f), LayoutDirection.Ltr, IntSize(width, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext { override val platformContext: PlatformContext = platform }, {},
        )
        scene.setContent {
            AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(m, null, "log") } } }
        }
        val surface = SkiaSurface.makeRasterN32Premul(width, HEIGHT)
        try {
            var t = 0L
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            fun nodes(merged: Boolean) = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }
            fun says(n: SemanticsNode) =
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "andvari" } ||
                    n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "andvari" }
            val icons = nodes(merged = true)
                .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.boundsInRoot.width.toInt() == BAR_ICON.value.toInt() && it.boundsInRoot.top < BAR_BAND }
                .map { it.boundsInRoot }
                .sortedBy { it.left }
            val mergedNames = nodes(merged = true).filter(::says)
            return Bar(width, nodes(merged = false).filter(::says), mergedNames, icons, Bitmap.makeFromImage(surface.makeImageSnapshot()), mergedNames.single().boundsInRoot)
        } finally {
            scene.close()
        }
    }

    /** The drawing's box at the title's 22 sp and a density of 1: 0.98 of the em tall, 3017 : 980 wide. */
    private val naturalHeight = 22f * 0.98f
    private val naturalWidth = naturalHeight * ASPECT

    private fun checkTheName(bar: Bar, iconCount: Int) {
        val b = bar.name
        val icons = bar.icons
        val room = max(0f, bar.width - 24f - iconCount * BAR_ICON.value)
        // Where the icons alone are wider than the bar, the ones past its edge have no bounds left to read.
        if (room > 0f) assertEquals(iconCount, icons.size, "the bar's icons at ${bar.width}: $icons") else assertTrue(icons.size in 1..iconCount, "$icons")
        // It takes the room the icons leave, up to its natural width, and no more: the icons stay where they were.
        assertTrue(b.width <= naturalWidth + 0.5f && b.width <= room + 0.5f, "width ${b.width} within the room $room and the natural $naturalWidth at ${bar.width}")
        assertTrue(b.width >= min(naturalWidth, room) - 1f, "width ${b.width} is what the room $room allows at ${bar.width}: name $b icons $icons")
        icons.forEachIndexed { i, r -> assertEquals(12f + i * BAR_ICON.value + room, r.left, 0.5f, "icon $i is where it is with no name at ${bar.width}") }
        // Inside the bar, clear of every icon.
        assertTrue(b.left >= 0f && b.top >= 0f && b.bottom <= BAR_BAND, "the name is in the bar: $b")
        for (r in icons) assertTrue(b.right <= r.left + 0.5f, "the name $b does not reach the icon $r at ${bar.width}")
        // Whole and in proportion: the box keeps the drawing's, and the drawing's ink fills it from end to end.
        // (The box is the room by the full height where the room is short: the drawing is fitted inside it, so the
        // proportion is read from the drawn ink below, not from the box.)
        if (b.width >= 24f) {
            val bg = bar.bitmap.getColor(0, 0)
            var minX = Int.MAX_VALUE; var maxX = -1
            var minY = Int.MAX_VALUE; var maxY = -1
            for (y in b.top.toInt() until b.bottom.toInt()) for (x in b.left.toInt() until b.right.toInt()) {
                val c = bar.bitmap.getColor(x, y)
                if (abs(((c shr 16) and 255) - ((bg shr 16) and 255)) + abs(((c shr 8) and 255) - ((bg shr 8) and 255)) + abs((c and 255) - (bg and 255)) > 96) {
                    minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                }
            }
            if (maxX >= 0) {
                val inkW = (maxX - minX + 1).toFloat()
                val inkH = (maxY - minY + 1).toFloat()
                assertTrue(abs(inkW - inkH * INK_ASPECT) <= inkW * 0.1f + 2f, "the drawing keeps its proportions: ink $inkW x $inkH at ${bar.width}")
            }
            val slack = b.width * 0.06f + 1.5f
            assertTrue(maxX >= 0 && minX <= b.left + slack && maxX >= b.right - slack, "the drawing reaches both ends of its box: $minX..$maxX in $b at ${bar.width}")
            assertTrue(minX >= b.left - 1f && maxX <= b.right + 1f, "the drawing stays inside its box: $minX..$maxX in $b at ${bar.width}")
        }
    }

    // a / b: little room. 7 icons at the floor and under it, and the console's 8th (the operator account).

    @Test
    fun theNameFillsItsNaturalWidthAtTheFloorAndLeavesTheIconsWhereTheyWere() {
        for (op in listOf(false, true)) {
            val bar = draw(480, operator = op)
            checkTheName(bar, if (op) 8 else 7)
            assertEquals(naturalWidth, bar.name.width, 1f, "room enough: the natural width")
            assertEquals(naturalHeight, bar.name.height, 1f)
            // At the start of its slot, after the bar's 12 dp padding.
            assertEquals(12f, bar.name.left, 0.5f)
        }
    }

    @Test
    fun theNameIsDrawnSmallerWholeAndInProportionWhereTheIconsLeaveItLessRoom() {
        for (w in listOf(420, 400, 380, 360, 340)) checkTheName(draw(w), 7)
        for (w in listOf(440, 420, 400, 380)) checkTheName(draw(w, operator = true), 8)
        // Where there is less room than natural it really is smaller.
        assertTrue(draw(360).name.width < naturalWidth - 20f)
    }

    @Test
    fun underAWidthWhereTheIconsAloneFillTheBarTheNameStillOverlapsNothing() {
        for (w in listOf(320, 300, 280)) checkTheName(draw(w), 7)
        for (w in listOf(360, 320, 300)) checkTheName(draw(w, operator = true), 8)
    }

    // c: light and dark. The name's own pixels are the text color (bone on dark, ink on light), in both.

    @Test
    fun theNameTakesTheBarsTextColorInTheDarkAndInTheLightTheme() {
        for ((mode, ink, other) in listOf(Triple(ThemeMode.Dark, Color(0xFFEDE4D0), Color(0xFF2C2517)), Triple(ThemeMode.Light, Color(0xFF2C2517), Color(0xFFEDE4D0)))) {
            val bar = draw(480, mode)
            val b = bar.name
            var n = 0; var wrong = 0
            for (y in b.top.toInt() until b.bottom.toInt()) for (x in b.left.toInt() until b.right.toInt()) {
                val c = bar.bitmap.getColor(x, y)
                if (c == ink.toArgb()) n++
                if (c == other.toArgb()) wrong++
            }
            assertTrue(n > 60, "$mode: the name is drawn in the text color ($n pixels)")
            assertEquals(0, wrong, "$mode: none of the other theme's text color")
        }
    }

    // d: a screen reader reads "andvari" once.

    @Test
    fun aScreenReaderReadsAndvariExactlyOnceOnTheBar() {
        for (mode in listOf(ThemeMode.Dark, ThemeMode.Light)) {
            val bar = draw(480, mode)
            assertEquals(1, bar.names.size, "one node says it (unmerged): ${bar.names.map { it.config }}")
            assertEquals(1, bar.mergedNames.size, "one node says it (merged)")
            val node = bar.names.single()
            assertEquals(listOf("andvari"), node.config.getOrNull(SemanticsProperties.ContentDescription), "the drawing is the one that says it")
            assertTrue(node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty(), "no text node repeats it")
        }
    }

    // e: nothing else moved.

    @Test
    fun theOtherPlacesThatShowTheNameAsTextOrDrawingAreAsTheyWere() {
        val account = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/AccountScreens.kt").readText()
        val bar = account.substringAfter("private fun SignedInTopBar(").substringBefore("/** A toolbar icon")
        assertFalse(bar.contains("Text(\"andvari\""), "the bar draws the name")
        assertTrue(bar.contains("Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Wordmark(MaterialTheme.typography.titleLarge.fontSize) }"))
        assertFalse(bar.contains("BrandRune") || bar.contains("SigilMark"), "no rune in the bar")
        // The dialog's title and the sign-in's head keep what they had.
        assertTrue(File("src/main/kotlin/io/silencelen/andvari/desktop/trust/AboutDialog.kt").readText().contains("title = { Text(\"About andvari\") }"))
    }

    private companion object {
        const val HEIGHT = 720
        const val ASPECT = 3017f / 980f
        /** The ink of the drawing at its natural size is 66 x 16 pixels (its viewport has room above and below the letters). */
        const val INK_ASPECT = 66f / 16f
        /** The bar's height: a 44 dp icon and 8 dp above and below. */
        const val BAR_BAND = 60f
    }
}
