package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.content.FakeVaultContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.assertNotNull

/**
 * The signed-in shell ([AccountShell]) over the fake's open vault, drawn in a phone's activity (Robolectric) with the
 * editor of a seeded login open, as the app draws it: the account's lines (its prompts among them) above the editor, and
 * the pages of their own (a link's, a comparison's) that replace the whole shell. Read as a screen reader reads it, the
 * windows over the page included, and pressed and typed into through each node's own actions. Every press, typing and
 * model call ([act]) runs the main thread's frames after it.
 */
internal class EditorUnderShell(before: (FakeAppApi, TrustModel) -> Unit = { _, _ -> }) {
    val api: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
    val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
    val bank: String
    private val controller = Robolectric.buildActivity(WordsActivity::class.java).setup()
    private val activity: WordsActivity = controller.get()
    private val zwsp: String = Char(0x200B).toString()

    init {
        m.onSnapshot(api.snapshot)
        bank = assertNotNull(api.fakeContent, "the rig: the vault's content")
            .seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
        m.onSnapshot(api.snapshot)
        before(api, m)
        m.onSnapshot(api.snapshot)
        val first = FirstVaultView(editKind = "login", editItem = bank)
        activity.setContent {
            CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity), LocalFirstVaultView provides first) {
                AndvariTheme {
                    Surface(Modifier.fillMaxSize()) {
                        val s by m.snapshots.collectAsState()
                        LaunchedEffect(s) { m.onSnapshot(s) }
                        s.account?.let { AccountShell(m, s, it) }
                    }
                }
            }
        }
        settle()
    }

    /** A link from another app, or anything else the model is told, then the frames after it. */
    fun act(block: () -> Unit) {
        block()
        m.onSnapshot(api.snapshot)
        settle()
    }

    fun close() {
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Runs the main thread's frames for about two seconds. */
    fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun ofThisActivity(c: android.content.Context?): Boolean {
        var at = c
        while (at != null) {
            if (at === activity) return true
            at = (at as? android.content.ContextWrapper)?.baseContext
        }
        return false
    }

    private fun roots(v: View): List<RootForTest> = buildList {
        if (v is RootForTest) add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
    }

    private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

    private fun nodes(): List<SemanticsNode> {
        val windows = runCatching {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
        }.getOrDefault(emptyList())
        return (listOf(activity.window.decorView) + windows).distinct().flatMap { roots(it) }.distinct()
            .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
    }

    private fun textOf(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "").trim().takeIf { it.isNotEmpty() }

    private fun asDrawn(text: String): String = text.replace(zwsp, "").trim()

    /** The texts drawn now (each trimmed), the windows over the page included. */
    fun lines(): List<String> = nodes().mapNotNull { textOf(it) }

    /** Whether [text] is drawn now. */
    fun shows(text: String): Boolean = asDrawn(text) in lines()

    private fun clickable(from: SemanticsNode?): SemanticsNode? {
        var n = from
        while (n != null) {
            if (n.config.getOrNull(SemanticsActions.OnClick) != null) return n
            n = n.parent
        }
        return null
    }

    /** Presses what draws [text] (its nearest node that takes a click); false when nothing does. */
    fun press(text: String): Boolean {
        val action = clickable(nodes().firstOrNull { textOf(it) == asDrawn(text) })?.config?.getOrNull(SemanticsActions.OnClick)?.action ?: return false
        return action().also { settle() }
    }

    /** Types [value] into the field labelled [label], through the field's own text action; false when none is. */
    fun type(label: String, value: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == asDrawn(label) }
        while (n != null) {
            val set = n.config.getOrNull(SemanticsActions.SetText)?.action
            if (set != null) return set(AnnotatedString(value)).also { settle() }
            n = n.parent
        }
        return false
    }

    /** What the field labelled [label] holds now; null when no field is labelled so. */
    fun typedIn(label: String): String? {
        var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == asDrawn(label) }
        while (n != null) {
            n.config.getOrNull(SemanticsProperties.EditableText)?.let { return it.text }
            n = n.parent
        }
        return null
    }
}
