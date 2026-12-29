package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DrivePathWrapTest {
    @Test
    fun windowsDriveColonStaysWithTheBackslash() {
        val line = "Saved in C:\\Exports\\Backups"
        assertDrawnAndSpoken(line, "Saved in C:\u2060\\Exports\\Backups")
        val multiple = "Saved in c:\\one and D:\\two"
        assertDrawnAndSpoken(multiple, "Saved in c:\u2060\\one and D:\u2060\\two")
    }

    @Test
    fun linuxPathIsUnchanged() {
        val line = "Saved in /data/backups"
        assertDrawnAndSpoken(line, line)
    }

    @Test
    fun webAddressStillHasItsBreaks() {
        val line = "See https://example.com/backups"
        assertDrawnAndSpoken(line, "See https://\u200Bexample.\u200Bcom/\u200Bbackups")
        val both = "Saved in C:\\Exports; see https://example.com/backups"
        assertDrawnAndSpoken(both, "Saved in C:\u2060\\Exports; see https://\u200Bexample.\u200Bcom/\u200Bbackups")
    }

    @OptIn(InternalComposeUiApi::class)
    private fun assertDrawnAndSpoken(line: String, expected: String) {
        val owners = LinkedHashSet<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}
                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(400, 200), Dispatchers.Unconfined,
            object : ComposeSceneContext { override val platformContext: PlatformContext = platform },
            {},
        )
        try {
            scene.setContent { Say(UiText.Plain(line)) }
            val surface = Surface.makeRasterN32Premul(400, 200)
            repeat(6) {
                Snapshot.sendApplyNotifications()
                scene.render(surface.canvas.asComposeCanvas(), (it + 1) * 50_000_000L)
            }
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            val node = assertNotNull(owners.flatMap { nodes(it.unmergedRootSemanticsNode) }.firstOrNull {
                it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null
            })
            val layouts = ArrayList<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertEquals(expected, layouts.single().layoutInput.text.text)
            assertEquals(line, node.config[SemanticsProperties.Text].joinToString("") { it.text })
        } finally {
            scene.close()
        }
    }
}
