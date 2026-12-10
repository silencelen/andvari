package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The sign-in's server step, drawn, is titled with its own question under the brand head: it asks only which server
 * the account is on, so its title no longer reads as the email and master password step. The press that leads to it
 * on the sign-in choice keeps the email and master password words.
 */
class SignInServerStepTitleTest {
    private fun at(scene: FakeScene) = FakeScenes.desktopAt(scene).let { api -> api to TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }) }

    /** The texts [content] draws in a window of the desktop's width, top to bottom. */
    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private val emailAndPassword = UiText.of(CopyKey.SIGN_IN_PASSWORD).shown()

    @Test
    fun theServerStepIsTitledWithItsOwnQuestion() {
        val (api, m) = at(FakeScene.SIGN_IN_SERVER)
        val screen = assertIs<EntryScreen.SignInServer>(api.snapshot.entry)
        val lines = drawn { SignInServerScreen(m, api.snapshot, screen) }
        assertEquals(SERVER_STEP_TITLE, lines.first(), "the head's title, drawn first: $lines")
        assertFalse(emailAndPassword in lines, "the server step no longer says the password step's words: $lines")
    }

    @Test
    fun theSignInChoiceStillOffersTheEmailAndMasterPasswordWay() {
        val (api, m) = at(FakeScene.SIGN_IN_CHOICE)
        val screen = assertIs<EntryScreen.SignInChoice>(api.snapshot.entry)
        val lines = drawn { SignInChoiceScreen(m, api.snapshot, screen) }
        assertTrue(emailAndPassword in lines, "the press to the password sign-in: $lines")
        assertTrue(SERVER_STEP_TITLE !in lines, "the server step's question stays on its own step: $lines")
    }

    private companion object {
        const val SERVER_STEP_TITLE = "Which server is your account on?"
    }
}
