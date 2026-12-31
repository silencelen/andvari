package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
class ListBoxScrollBarTest {
    private class Picture(mode: ThemeMode, rows: Int) : AutoCloseable {
        private val surface = SkiaSurface.makeRasterN32Premul(320, 260)
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(320, 260), Dispatchers.Unconfined,
            object : ComposeSceneContext { override val platformContext = PlatformContext.Empty }, {},
        )
        private var time = 0L
        var outline = 0
        var hover = 0

        init {
            scene.setContent {
                AndvariDesktopTheme(mode) {
                    outline = MaterialTheme.colorScheme.outline.toArgb()
                    hover = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
                    Surface {
                        Column(Modifier.fillMaxSize()) {
                            SectionCard {
                                ListBox(200.dp) {
                                    repeat(rows) { Text("Device ${it + 1}", Modifier.height(40.dp)) }
                                }
                            }
                        }
                    }
                }
            }
            frames(4)
        }

        private fun frames(count: Int) {
            Snapshot.sendApplyNotifications()
            repeat(count) {
                time += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), time)
                Snapshot.sendApplyNotifications()
            }
        }

        fun pointAtBar() {
            scene.sendPointerEvent(PointerEventType.Move, Offset(300f, 50f))
            frames(30)
        }

        fun pixels(): Bitmap {
            val bitmap = Bitmap()
            bitmap.allocN32Pixels(320, 260)
            surface.readPixels(bitmap, 0, 0)
            return bitmap
        }

        override fun close() {
            scene.close()
            surface.close()
        }
    }

    private fun contrast(a: Int, b: Int): Double {
        fun luminance(rgb: Int): Double {
            fun channel(shift: Int): Double {
                val c = ((rgb shr shift) and 0xff) / 255.0
                return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val (lighter, darker) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun checkBar(mode: ThemeMode, hovered: Boolean) {
        Picture(mode, 10).use { picture ->
            if (hovered) picture.pointAtBar()
            val pixels = picture.pixels()
            val bar = pixels.getColor(300, 50)
            val card = pixels.getColor(280, 50)
            val ratio = contrast(bar, card)
            assertTrue(ratio >= 3.0, "$mode hovered=$hovered: scrollbar contrast is $ratio")
            assertEquals(if (hovered) picture.hover else picture.outline, bar, "$mode hovered=$hovered: scrollbar color")
        }
    }

    @Test fun lightAtRest() = checkBar(ThemeMode.Light, false)
    @Test fun lightHovered() = checkBar(ThemeMode.Light, true)
    @Test fun darkAtRest() = checkBar(ThemeMode.Dark, false)
    @Test fun darkHovered() = checkBar(ThemeMode.Dark, true)

    @Test
    fun aListThatFitsHasNoBar() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            Picture(mode, 1).use { picture ->
                picture.pointAtBar()
                val pixels = picture.pixels()
                for (y in 20..210) {
                    assertEquals(pixels.getColor(280, y), pixels.getColor(300, y), "$mode: unexpected bar at y=$y")
                }
            }
        }
    }
}
