package io.silencelen.andvari.app.trust

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The kit page's caution line, as the phone draws it: in the theme's own text colour (its onSurface, read from the
 * theme, never a fixed colour), semibold, at the body size, under the title and above the e-mail line, in the light
 * and the dark theme. The kit's screen is drawn on the app's own surface in the app's theme, and the line is read
 * from its own layout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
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

    /** Runs the main thread's frames for about two seconds. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun draw(dark: Boolean): Drawn {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_REVEAL)
        val entry = assertIs<EntryScreen.Kit>(api.snapshot.entry)
        val kit = entry.kit
        assertEquals(KitStep.REVEAL, kit.step, "bed: the kit's own page")
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        var ink: Color? = null
        var error: Color? = null
        var body: TextStyle? = null
        var root: RootForTest? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            root = LocalView.current as? RootForTest
            AndvariTheme {
                ink = MaterialTheme.colorScheme.onSurface
                error = MaterialTheme.colorScheme.error
                body = MaterialTheme.typography.bodyMedium
                // The app's own surface under the screen, as TrustApp draws it (TrustApp itself reads the build's
                // resources, which these unit tests do not carry).
                Surface(Modifier.fillMaxSize()) { EntryScreens(m, api.snapshot, entry) }
            }
        }
        settle()
        val nodes = assertNotNull(root, "the window composed").semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        fun says(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun tops(text: String) = nodes.filter { says(it) == text }.map { it.boundsInRoot.top }
        val words = UiText.of(CopyKey.KIT_KEEP_PRIVATE).shown()
        val caution = nodes.filter { says(it) == words }
        assertEquals(1, caution.size, "the caution line once on the page: ${nodes.map(::says)}")
        val layouts = ArrayList<TextLayoutResult>()
        val read = assertNotNull(caution.single().config.getOrNull(SemanticsActions.GetTextLayoutResult), "a laid-out line").action
        assertEquals(true, read?.invoke(layouts), "the line's layout was read")
        return Drawn(
            assertNotNull(ink), assertNotNull(error), assertNotNull(body), layouts.single(), caution.single().boundsInRoot.top,
            tops(UiText.of(CopyKey.KIT_TITLE).shown()), tops(kit.email),
        )
    }

    private fun checkTheLine(d: Drawn, theme: String) {
        val style = d.caution.layoutInput.style
        assertEquals(d.ink, style.color, "$theme: the theme's onSurface")
        assertNotEquals(d.error, style.color, "$theme: not the error colour")
        assertEquals(FontWeight.SemiBold, style.fontWeight, "$theme: semibold")
        assertEquals(d.body.fontSize, style.fontSize, "$theme: the body size")
        assertTrue(d.titleTops.any { it < d.cautionTop }, "$theme: under the title: ${d.titleTops} / ${d.cautionTop}")
        assertTrue(d.emailTops.any { it > d.cautionTop }, "$theme: above the e-mail line: ${d.emailTops} / ${d.cautionTop}")
    }

    @Test
    fun inTheLightThemeTheCautionLineIsInTheThemesTextColourSemiboldAtTheBodySize() {
        val d = draw(dark = false)
        checkTheLine(d, "light")
    }

    @Test
    fun inTheDarkThemeTheCautionLineIsInTheThemesTextColourSemiboldAtTheBodySize() {
        val light = draw(dark = false).ink
        val d = draw(dark = true)
        assertNotEquals(light, d.ink, "the dark theme was drawn")
        checkTheLine(d, "dark")
    }
}
