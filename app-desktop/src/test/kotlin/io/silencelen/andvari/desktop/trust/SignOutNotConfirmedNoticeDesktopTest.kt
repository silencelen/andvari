package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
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
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * The desktop's first screen after the person's own sign-out that its server did not confirm, drawn in a window from
 * the fake: its one-time notice says so in the approved words, with Dismiss under it. Dismiss, pressed as a click on it
 * does, takes the notice away, read in the app's state after the press.
 */
class SignOutNotConfirmedNoticeDesktopTest {
    private companion object {
        /** The notice's approved words, copied as they are. */
        const val WORDS = "You're signed out, but andvari couldn't confirm that your server ended this device's sign-in, so it may stay signed in until it runs out. To end it now, open Settings → Your devices on another of your devices, find this device, and choose Sign this device out."
        const val WIDTH = 1100
        const val HEIGHT = 800
    }

    /** The fake at the first screen after a sign-out its server did not confirm, reached by the scene's name, with the desktop's model over it. */
    private fun firstScreen(): Triple<FakeDesktopAppApi, TrustModel, EntryScreen.FirstRun> {
        val scene = assertNotNull(
            FakeScene.entries.firstOrNull { it.name == "FIRST_RUN_SIGN_OUT_NOT_CONFIRMED" },
            "the fake has a scene for the first screen after a sign-out its server did not confirm",
        )
        val api = FakeScenes.desktopAt(scene)
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        val screen = assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
        assertEquals("SIGN_OUT_NOT_CONFIRMED", screen.notice?.name, "the first screen's notice is the unconfirmed sign-out's")
        return Triple(api, model, screen)
    }

    @Test
    fun theFirstScreenDrawsTheApprovedWordsForASignOutItsServerDidNotConfirm() {
        val (api, model, screen) = firstScreen()
        val s = api.snapshot
        val window = Window { EntryScreens(model, s, screen) }
        try {
            assertEquals(1, window.texts().count { it == WORDS }, "the notice is drawn once, in the approved words: ${window.texts()}")
        } finally {
            window.close()
        }
    }

    @Test
    fun dismissTakesTheNoticeAway() {
        val (api, model, screen) = firstScreen()
        val s = api.snapshot
        val dismiss = UiText.ph(Placeholder.DISMISS).shown()
        val window = Window { EntryScreens(model, s, screen) }
        try {
            assertEquals(1, window.texts().count { it == WORDS }, "the notice stands before Dismiss: ${window.texts()}")
            assertEquals(1, window.texts().count { it == dismiss }, "one Dismiss is drawn: ${window.texts()}")
            assertEquals(true, window.press(dismiss), "Dismiss is pressed where it is drawn")
        } finally {
            window.close()
        }
        val after = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "Dismiss keeps the first screen")
        assertNull(after.notice, "Dismiss took the notice away")
    }

    /** The app's window at [WIDTH] x [HEIGHT], light: read as a screen reader reads it, and pressed at its controls. */
    @OptIn(InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    private class Window(content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L

        /** The window's own queue: what its effects start runs after the frame is drawn, as on the window's event thread. */
        private val queued = ArrayDeque<Runnable>()
        private val events = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.addLast(block)
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), events,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val windowInfo: WindowInfo = object : WindowInfo {
                        override val isWindowFocused: Boolean = true
                        override val containerSize: IntSize = IntSize(WIDTH, HEIGHT)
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
            },
            {},
        )

        init {
            scene.setContent { AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { content() } } } }
        }

        /** Draws [frames] frames, 50 ms apart. */
        private fun frames(frames: Int) {
            Snapshot.sendApplyNotifications()
            repeat(frames) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
                var ran = 0
                while (queued.isNotEmpty() && ran++ < 1000) queued.removeFirst().run()
                Snapshot.sendApplyNotifications()
            }
        }

        /** The nodes drawn inside the window. */
        private fun nodes(): List<SemanticsNode> {
            frames(3)
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }.filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
        }

        /** The texts drawn inside the window. */
        fun texts(): List<String> = nodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

        /** Presses what draws [text], as a click on it does. */
        fun press(text: String): Boolean {
            var n = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { frames(3) }
                n = n.parent
            }
            return false
        }

        fun close() = scene.close()
    }
}
