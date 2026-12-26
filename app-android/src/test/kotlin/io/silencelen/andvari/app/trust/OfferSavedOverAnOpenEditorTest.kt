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
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password whose save ends Ok while the login's own editor, opened before the offer, is
 * on show, on the phone's drawn vault screens. The login's page cannot stand under that editor, so the app sets no page
 * step for the save: its end is said once, in core's approved words for a saved offer, above whichever vault screen is
 * on show, with its Close. It stands there until its Close, and is said again neither after it, nor on a screen drawn
 * again, nor at the next unlock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class OfferSavedOverAnOpenEditorTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val arrow = UiText.ph(Placeholder.BACK_TO_VAULT).shown()
    private val discard = UiText.ph(Placeholder.ITEM_DISCARD).shown()
    private val close = UiText.ph(Placeholder.CLOSE).shown()

    /** The page step a save with no editor on show draws over the login's detail. */
    private val savedStep = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD_SAVED).shown()

    /** The approved words for this end, from core, as the screen must draw them. */
    private val said = ContentCopy.offerEnd(LockCutKind.OFFER_SAVED, X)

    /** Every activity a case drew. */
    private val opened = mutableListOf<ActivityController<*>>()

    /** Closes every activity the case drew and runs the main thread dry, so nothing the drawing started outlives the case. */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * The fake app with [own] as its open vault's content while [first] is the content open; the content a later unlock
     * opens is a new one, as the app's is, and is handed on as it is.
     */
    private class Follows(private val inner: FakeAppApi, private val first: FakeVaultContent, private val own: VaultContent) : AppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { if (inner.fakeContent === first) own else it }
    }

    /**
     * The open vault of the fake app with one login, X, drawn on a phone as the app draws it: only while the vault is
     * open. Every login save made under the first unlock is watched ([EditorGenerateRig.Watched]).
     */
    private inner class Open {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))
        val watched = EditorGenerateRig.Watched(fake, ArrayList())
        val m = TrustModel(Follows(api, fake, watched), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        // A WordsActivity: the editor's Cancel asks in a dialog, a window that reads the library's words from the activity.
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

        /** Presses the page bar's back arrow, found by its spoken name; false when none is drawn. */
        fun pressArrow(): Boolean {
            settle()
            return click(nodes().firstOrNull { arrow in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
        }

        /** Presses the Close drawn nearest under the line [line]; false when there is none. */
        fun pressCloseUnder(line: String): Boolean {
            settle()
            val all = nodes()
            val at = all.indexOfFirst { textOf(it) == line }
            if (at < 0) return false
            return click(all.drop(at + 1).firstOrNull { textOf(it) == close })
        }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
            settle()
        }

        /** A lock, as the app is told of it, then the next unlock. */
        fun lockAndUnlock() {
            api.lock()
            m.onSnapshot(api.snapshot)
            settle()
            assertFalse(save in lines() || X in lines(), "control: the lock took the vault's screens away: ${lines()}")
            runBlocking { api.unlock(assertNotNull(api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
            m.onSnapshot(api.snapshot)
            settle()
        }
    }

    /** X's row pressed, then its Edit: X's editor open, before any offer. */
    private fun Open.editorOfX() {
        assertTrue(press(X), "control: X's row opens it: ${lines()}")
        assertTrue(press(edit), "control: Edit takes the press: ${lines()}")
        assertTrue(save in lines(), "control: X's editor is open: ${lines()}")
    }

    /** The offer for X taken while X's editor stands under vault health; its save made, Ok, and not waiting on this phone. */
    private fun Open.offerTakenOverXsEditor() {
        editorOfX()
        offerForX()
        assertTrue(newPassword in lines(), "control: the offer is on show: ${lines()}")
        assertTrue(press(newPassword), "control: the offer takes the press")
        val s = assertNotNull(watched.saves.singleOrNull(), "control: the offer made one save: ${watched.saves.size}")
        assertEquals(ActionResult.Ok, s.result, "control: the offer's save ended Ok")
        assertNotEquals(ContentNoticeKind.QUEUED, s.noticeKind, "control: the save reached the server, it does not wait")
        assertTrue(save in lines(), "control: X's editor is on show again: ${lines()}")
    }

    /** The open editor closed by the page bar's back arrow (and its Discard, where it asks). */
    private fun Open.leaveTheEditor() {
        assertTrue(pressArrow(), "control: the bar's back arrow takes the press: ${lines()}")
        if (discard in lines()) assertTrue(press(discard), "control: Discard takes the press: ${lines()}")
        assertFalse(save in lines(), "control: the editor is closed: ${lines()}")
    }

    @Test
    fun anOfferSavedUnderTheLoginsOpenEditorIsSaidOnceAboveTheScreenOnShowUntilItsClose() {
        val o = Open()
        o.offerTakenOverXsEditor()
        val over = o.lines()
        assertEquals(1, over.count { it == said }, "the offer's end is said once, above X's open editor: $over")
        val field = over.indexOfFirst { X in it && it != said }
        assertTrue(field >= 0 && over.indexOf(said) < field, "it stands above the editor, before its field holding X's name: $over")
        o.leaveTheEditor()
        val detail = o.lines()
        assertEquals(1, detail.count { it == said }, "it still stands over X's detail once the editor is left: $detail")
        assertFalse(savedStep in detail, "no page step is set for that save: $detail")
        assertTrue(o.pressArrow(), "control: the bar's back arrow goes to the list: ${o.lines()}")
        val list = o.lines()
        assertTrue(edit !in list && X in list, "control: the list is on show: $list")
        assertEquals(1, list.count { it == said }, "it still stands over the list, the next screen on show: $list")
        assertTrue(o.pressCloseUnder(said), "its Close takes the press: $list")
        assertFalse(said in o.lines(), "its Close takes it away: ${o.lines()}")
        assertTrue(o.press(X), "control: X's row opens it again: ${o.lines()}")
        val again = o.lines()
        assertFalse(said in again || savedStep in again, "nothing of it is said again on the next screen drawn: $again")
        o.lockAndUnlock()
        val unlocked = o.lines()
        assertTrue(X in unlocked && save !in unlocked, "control: the vault is open again on its list: $unlocked")
        assertFalse(said in unlocked, "nor at the next unlock: $unlocked")
    }

    @Test
    fun anOfferSavedUnderTheLoginsOpenEditorIsSaidBeforeALockAndNotAgainAtTheNextUnlock() {
        val o = Open()
        o.offerTakenOverXsEditor()
        val over = o.lines()
        assertEquals(1, over.count { it == said }, "the offer's end is said once, above X's open editor, before any lock: $over")
        o.lockAndUnlock()
        val unlocked = o.lines()
        assertTrue(X in unlocked && save !in unlocked, "control: the vault is open again on its list: $unlocked")
        assertFalse(said in unlocked || savedStep in unlocked, "the lock that came first takes it, and the next unlock says nothing of it: $unlocked")
    }
}

/** The offered login's name: what the approved words name. */
private const val X = "Bank X1"

/** The offered login's password before the offer: a seeded secret of seven characters. */
private const val X_PW = "xpw4417"
