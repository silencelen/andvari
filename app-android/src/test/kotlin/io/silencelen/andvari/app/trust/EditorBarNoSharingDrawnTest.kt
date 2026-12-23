package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * While an editor is on show the vault's own top bar is not: the editor's page bar stands in its place, so no press opens
 * the Sharing page, from which the Links page takes a scanned or pasted invite. Drawn over the fake as the vault's section
 * draws it. Each check that Sharing is absent reads the same frame as checks that the editor, with its typing, IS drawn:
 * only the steps after the first frame draw those, so a page that stopped redrawing fails them instead of passing the
 * absence by drawing nothing new. The control draws the same section with no editor and opens Sharing at its press.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EditorBarNoSharingDrawnTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    private val itemName = "Held login"
    private val sharingWord = UiText.ph(Placeholder.SHARING).shown()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val editWord = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val backWord = UiText.ph(Placeholder.BACK_TO_VAULT).shown()

    private class World(val fake: FakeAppApi, val m: TrustModel, val id: String) {
        lateinit var activity: ComponentActivity

        /** Every page the section asked to go to. */
        val pages = ArrayList<SignedInPage>()
    }

    /** Every window this test drew. */
    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The vault open over the fake with a login in it, drawn as the vault's section draws it, first as [first] says. */
    private fun world(first: (String) -> FirstVaultView?): World {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, itemName, "me", "pw-held-1", "https://held.example")
        val m = TrustModel(fake, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(fake.snapshot)
        val w = World(fake, m, id)
        val view = first(id)
        val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        opened += drawn
        w.activity = drawn.get()
        w.activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(w.activity)) {
                MaterialTheme {
                    CompositionLocalProvider(LocalFirstVaultView provides view) {
                        VaultItemsSection(m, header = {}, go = { w.pages += it })
                    }
                }
            }
        }
        idle()
        return w
    }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun World.nodes(): List<SemanticsNode> {
        idle()
        val root = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun texts(nodes: List<SemanticsNode>): List<String> = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun edited(nodes: List<SemanticsNode>): List<String> = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

    private fun spoken(nodes: List<SemanticsNode>): List<String> = nodes.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun World.pressAt(node: SemanticsNode?): Boolean {
        var n = node
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    private fun World.press(text: String): Boolean =
        pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

    /** Types [value] into the field labelled [label] (its label's text, or the words it is read out by), as typing does. */
    private fun World.type(label: String, value: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } || label in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        while (n != null) {
            val set = n.config.getOrNull(SemanticsActions.SetText)
            if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** The nodes of [frame] that are Sharing's press, by the words it is read out by or shows. */
    private fun sharingIn(frame: List<SemanticsNode>): List<SemanticsNode> = frame.filter { n ->
        sharingWord in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == sharingWord }
    }

    /**
     * One frame over an editor holding [typed]: the editor IS drawn in it (the field holds the typing, its Save and its
     * page bar's way back stand), and Sharing is not; then a press of every node read out as Sharing opens nothing.
     */
    private fun World.noSharingOverTheEditor(typed: String) {
        val frame = nodes()
        assertTrue(typed in edited(frame), "the editor holds the typing in this frame: ${edited(frame)}")
        assertTrue(saveWord in texts(frame), "the editor's Save is drawn in this frame: ${texts(frame)}")
        assertTrue(backWord in spoken(frame), "the editor's page bar is drawn in this frame: ${spoken(frame)}")
        // Red if the editor's page bar no longer stands in place of the vault's bar (VaultItemsSection's top bar): the
        // vault's bar, and its Sharing, are drawn over the editor.
        assertTrue(sharingIn(frame).isEmpty(), "no Sharing over the editor: ${spoken(frame)} ${texts(frame)}")
        for (n in sharingIn(frame)) pressAt(n)
        assertEquals(emptyList<SignedInPage>(), pages, "nothing opened the Sharing page")
    }

    /** The control: with no editor, the vault's bar draws Sharing, and its press opens the Sharing page. */
    @Test
    fun withNoEditorTheVaultsBarOpensSharing() {
        val w = world { null }
        val frame = w.nodes()
        assertTrue(itemName in texts(frame), "the list is drawn: ${texts(frame)}")
        assertFalse(saveWord in texts(frame), "no editor: ${texts(frame)}")
        val sharing = sharingIn(frame)
        assertTrue(sharing.isNotEmpty(), "the vault's bar draws Sharing: ${spoken(frame)}")
        assertTrue(w.pressAt(sharing.first()), "Sharing is a press")
        assertEquals(listOf(SignedInPage.SHARING), w.pages, "its press opens the Sharing page")
    }

    /** Attack: the vault's bar, with Sharing, drawn over an item's editor holding typing. */
    @Test
    fun overAnItemsEditorHoldingTypingNoPressOpensSharing() {
        val w = world { FirstVaultView(open = it) }
        assertTrue(w.press(editWord), "the item's Edit is drawn: ${texts(w.nodes())}")
        assertTrue(w.type(nameLabel, "$itemName 2"), "the editor's name field is drawn")
        w.noSharingOverTheEditor("$itemName 2")
    }

    /** Attack: the vault's bar, with Sharing, drawn over a new item's editor holding typing. */
    @Test
    fun overANewItemsEditorHoldingTypingNoPressOpensSharing() {
        val w = world { FirstVaultView(editKind = "login") }
        assertTrue(w.type(nameLabel, "Fresh login"), "the new item's name field is drawn: ${texts(w.nodes())}")
        w.noSharingOverTheEditor("Fresh login")
    }
}
