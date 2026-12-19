package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password, taken with no editor open, whose save the content answers "not done" with no
 * words: the answer was lost, and the end is the content's to tell. The phone's drawn vault screens show nothing for it:
 * no page step, no editor holding the password the offer made, and no words of a failure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class OfferLostAnswerSaysNothingOnThePageTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()

    /** The page step a save that reached the server draws over the login's detail. */
    private val savedStep = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD_SAVED).shown()

    /** The words a failed offer is said with when it has none of its own. */
    private val wentWrong = Contained.wentWrongText

    /** Every activity a case drew. */
    private val opened = mutableListOf<ActivityController<*>>()

    /** Closes every activity the case drew and runs the main thread dry, so nothing the drawing started outlives the case. */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * [inner] as the screen sees it, but a login's save answers "not done" with no words and writes nothing, as a save
     * whose answer was lost: each such save is counted in [saves]. Each password the content makes is kept in [made].
     * Every other call is passed through.
     */
    private class LosesTheAnswer(private val inner: VaultContent) : VaultContent by inner {
        var saves = 0
        val made = ArrayList<String>()

        override fun generatePassword(settings: GeneratorSettings): String = inner.generatePassword(settings).also { made += it }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            saves++
            return ActionResult.NotDone(null)
        }
    }

    /** The fake app with [own] as its open vault's content. */
    private class Own(private val inner: FakeAppApi, private val own: VaultContent) : AppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /** The open vault of the fake app with one login, X, drawn on a phone as the app draws it, its content [lost]. */
    private inner class Open {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))
        val lost = LosesTheAnswer(fake)
        val m = TrustModel(Own(api, lost), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        // A WordsActivity: a window the screens open reads the library's words from the activity.
        private val activity: ComponentActivity = Robolectric.buildActivity(WordsActivity::class.java).setup().also { opened += it }.get()

        init {
            activity.setContent {
                val open by m.content.collectAsState()
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity)) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { if (open != null) VaultItemsSection(m, header = {}) {} } }
                }
            }
            settle()
        }

        /** Lets the frames run, then lays the drawing out, as the phone does before it draws: a screen that came in meanwhile is placed. */
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        fun settle() {
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            allRoots().forEach { it.measureAndLayoutForTest() }
            repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            allRoots().forEach { it.measureAndLayoutForTest() }
        }

        /** The drawings of every window this activity has on show: its own, and a dialog's over it. */
        private fun allRoots(): List<RootForTest> {
            fun ofThisActivity(c: android.content.Context?): Boolean {
                var at = c
                while (at != null) {
                    if (at === activity) return true
                    at = (at as? android.content.ContextWrapper)?.baseContext
                }
                return false
            }
            val windows = runCatching {
                val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
                val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
                views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
            }.getOrDefault(emptyList())
            return (listOf(activity.window.decorView) + windows).distinct().flatMap { roots(it) }.distinct()
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        /** The nodes laid out now, top to bottom. */
        private fun nodes(): List<SemanticsNode> = allRoots().flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }

        private fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.replace(Char(0x200B).toString(), "").trim().takeIf { it.isNotEmpty() }

        /** The texts drawn now, top to bottom, each field's value among them. */
        fun lines(): List<String> {
            settle()
            return nodes().mapNotNull(::textOf)
        }

        private fun click(from: SemanticsNode?): Boolean {
            var n = from
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /** Presses what draws [text], as a tap does; false when nothing does. */
        fun press(text: String): Boolean {
            settle()
            return click(nodes().lastOrNull { textOf(it) == text })
        }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
            settle()
        }
    }

    @Test
    fun anOfferWhoseSaveIsAnsweredNotDoneWithNoWordsShowsNothingOnThePage() {
        val o = Open()
        assertFalse(save in o.lines(), "control: no editor is open: ${o.lines()}")
        o.offerForX()
        assertTrue(newPassword in o.lines(), "control: the offer is on show: ${o.lines()}")
        assertTrue(o.press(newPassword), "control: the offer takes the press")
        assertEquals(1, o.lost.saves, "rig: the offer's save was called once")
        assertEquals(X_PW, o.fake.revealSecret(o.x, io.silencelen.andvari.core.app.SecretField.PASSWORD), "rig: the stored password is unchanged")
        val made = assertNotNull(o.lost.made.lastOrNull(), "control: the offer made a password")
        val shown = o.lines()
        assertTrue(
            save !in shown && shown.none { made in it } && wentWrong !in shown && savedStep !in shown,
            "the page shows nothing for the lost answer: no step, no editor holding the made password, no failure words: $shown",
        )
    }
}

/** The offered login's name. */
private const val X = "Bank X1"

/** The offered login's password before the offer: a seeded secret of seven characters. */
private const val X_PW = "xpw4417"
