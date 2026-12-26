@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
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
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * With the list and an item side by side (1600 x 1000, the demo vault): a real pointer press and release on a list row,
 * sent through the window as a mouse sends it, then one Down with no Tab before it, moves the selection to the next row.
 */
class TwoPaneMousePressTest {
    @Test
    fun aPointerPressOnARowThenOneDownMovesTheSelectionToTheNextRow() {
        val w = MousePressWindow(1600, 1000)
        try {
            w.settle("the vault list") { l -> "Amazon" in l && "Google" in l }
            val pane = assertNotNull(w.bounds(LIST_PANE), "control: the list pane is drawn (a node tagged $LIST_PANE): ${w.shown()}")
            val rows = w.rows().filter { it.inside(pane) }
            val first = assertNotNull(rows.firstOrNull { it.name == "Amazon" }, "control: Amazon's row is in the list pane: ${rows.map { it.name }}")
            val next = assertNotNull(rows.filter { it.bounds.top > first.bounds.top }.minByOrNull { it.bounds.top }, "control: a row below Amazon's: ${rows.map { it.name }}")
            w.click(first.bounds.center)
            w.settle("the window after the pointer press on Amazon's row") { true }
            val afterPress = w.selectedRows()
            assertTrue("Amazon" in afterPress, "the pointer press selects Amazon's row: selected $afterPress; focused ${w.focused()}")
            w.press(Key.DirectionDown)
            w.settle("one Down after the pointer press") { true }
            val afterDown = w.selectedRows()
            assertTrue(
                next.name in afterDown && "Amazon" !in afterDown,
                "after a pointer press on Amazon's row and one Down with no Tab, the selection moved to ${next.name}: selected before Down $afterPress, after $afterDown; focused ${w.focused()}",
            )
        } finally {
            w.close()
        }
    }

    private companion object {
        const val LIST_PANE = "vault-list-pane"
    }
}

/** The demo vault's window, drawn off screen in the light theme, taking pointer and key events as a real window does. */
private class MousePressWindow(private val widthPx: Int, private val heightPx: Int) {
    val api: FakeDesktopAppApi = FakeDesktopAppApi().also { DemoVault.build(it) }
    val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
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
            AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    /** A clickable line: its first words and where it is drawn. */
    class Row(val name: String, val bounds: Rect) {
        fun inside(pane: Rect): Boolean =
            bounds.height > 0f && bounds.top >= pane.top - 1f && bounds.bottom <= pane.bottom + 1f &&
                bounds.left >= pane.left - 1f && bounds.right <= pane.right + 1f
    }

    fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    fun shown(): List<String> = nodes(merged = false)
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top to it } }
        .sortedBy { it.first }
        .map { it.second }

    fun bounds(tag: String): Rect? =
        nodes(merged = false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot

    fun rows(): List<Row> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.let { Row(it.text, n.boundsInRoot) } }
        .sortedBy { it.bounds.top }

    /** The first words of the clickable lines that report themselves selected. */
    fun selectedRows(): List<String> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Selected) == true }
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text }

    /** What reports the focus now: its words, or its tag, or "a node with no words". */
    fun focused(): List<String> = nodes(merged = false)
        .filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
        .map { n -> textOf(n) ?: n.config.getOrNull(SemanticsProperties.TestTag) ?: "a node with no words" }

    /** A mouse moved to [at], its primary button pressed there and released: pointer input through the scene. */
    fun click(at: Offset) {
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
    }

    fun press(key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }

    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shown() }, { scene.hasInvalidations() }, ready)

    fun close() = scene.close()

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
