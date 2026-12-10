package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sign-in's server step, drawn, is titled with its own question: it asks only which server the account is on, so
 * its title no longer reads as the email and master password step. The step after it, before an email is typed, keeps
 * the email and master password title.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class SignInServerStepTitleTest {
    /**
     * This module's unit tests carry no compiled resources, so the words the Material library looks up for a text
     * field's semantics are not found under Robolectric: here such a lookup answers an empty text.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** The texts [content] draws on the phone, top to bottom. */
    private fun drawn(content: @Composable () -> Unit): List<String> {
        var root: RootForTest? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            root = LocalView.current as? RootForTest
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) { MaterialTheme { content() } }
        }
        repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        return assertNotNull(root, "the window composed").semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .filter { it.boundsInRoot.width > 0f && it.boundsInRoot.height > 0f }
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() } }
    }

    private val emailAndPassword = UiText.of(CopyKey.SIGN_IN_PASSWORD).shown()

    @Test
    fun theServerStepIsTitledWithItsOwnQuestion() {
        val (api, m) = at(FakeScene.SIGN_IN_SERVER)
        val screen = assertIs<EntryScreen.SignInServer>(api.snapshot.entry)
        val lines = drawn { SignInServerScreen(m, api.snapshot, screen) }
        assertEquals(SERVER_STEP_TITLE, lines.first(), "the title, drawn first: $lines")
        assertFalse(emailAndPassword in lines, "the server step no longer says the next step's title: $lines")
    }

    @Test
    fun thePasswordStepKeepsTheEmailAndMasterPasswordTitle() {
        val (api, m) = at(FakeScene.SIGN_IN)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        val lines = drawn { SignInScreen(m, api.snapshot, screen) }
        assertEquals(emailAndPassword, lines.first(), "the title before an email is typed: $lines")
        assertTrue(SERVER_STEP_TITLE !in lines, "the server step's question stays on its own step: $lines")
    }

    private companion object {
        const val SERVER_STEP_TITLE = "Which server is your account on?"
    }
}
