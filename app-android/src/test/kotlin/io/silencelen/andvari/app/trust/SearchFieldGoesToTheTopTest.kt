package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.content.FakeVaultContent
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The vault list's search field, once it takes the keyboard, stands at the top of the list, so the field and the first
 * results show in the room the keyboard leaves, however tall the cards above the field are. The keyboard itself is not
 * drawn here: the list is given the height a phone leaves above it, and the list's own scroll position says where the
 * field stands (the field is the first thing in the list's first row after the cards above it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class SearchFieldGoesToTheTopTest {
    /**
     * This module's unit tests carry no compiled resources, so the words the Material library looks up for the text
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

    private class Shown(val c: FakeVaultContent, val list: LazyListState, val focus: FocusManager, val density: Float, val root: RootForTest) {
        /** The id of the first row the list shows under the field. */
        fun firstResult(): String = listView(c.state.items, ListControls(), c.state.vaults).first().itemId
    }

    /** The vault list with [cards] cards of [CARD] dp above the field, in [ROOM] dp of height, over [items] logins. */
    private fun shown(cards: Int, items: Int = 30): Shown {
        val c = FakeVaultContent()
        repeat(items) { c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank ${it + 1}", "u${it + 1}", "pw", "https://b${it + 1}.example") }
        val list = LazyListState()
        var focus: FocusManager? = null
        var root: RootForTest? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            focus = LocalFocusManager.current
            root = LocalView.current as? RootForTest
            val state by c.states.collectAsState()
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                MaterialTheme {
                    Box(Modifier.fillMaxWidth().height(ROOM.dp)) {
                        VaultList(
                            c, state, ListControls(), {},
                            header = { repeat(cards) { Box(Modifier.fillMaxWidth().height(CARD.dp)) } },
                            footer = {},
                            listState = list,
                            onOpen = {},
                        )
                    }
                }
            }
        }
        settle()
        return Shown(c, list, assertNotNull(focus, "the window composed"), activity.resources.displayMetrics.density, assertNotNull(root, "the window has a root to read"))
    }

    /** Runs the main thread's frames for about two seconds: long enough for any scroll the list makes to end. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** Puts the keyboard's focus on the search field, the list's first thing that takes it, and lets the list settle. */
    private fun Shown.focusTheField() {
        assertTrue(focus.moveFocus(FocusDirection.Next), "the search field took the focus")
        settle()
    }

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @Test
    fun withSeveralCardsAboveTheFieldTheFocusedFieldStandsAtTheListsTopAndTheFirstResultShows() {
        val s = shown(cards = 5)
        s.focusTheField()
        val cardsHeight = 5 * CARD * s.density
        assertEquals(0, s.list.firstVisibleItemIndex, "the list still starts in the row that holds the field")
        assertTrue(
            abs(s.list.firstVisibleItemScrollOffset - cardsHeight) <= 2 * s.density,
            "the cards are scrolled away and the field is first: offset ${s.list.firstVisibleItemScrollOffset}, cards $cardsHeight",
        )
        val first = assertNotNull(s.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.firstResult() }, "the first result is in view")
        assertTrue(first.offset + first.size <= s.list.layoutInfo.viewportEndOffset, "the first result shows whole above the keyboard")
    }

    @Test
    fun withNoCardsAboveTheFieldFocusingItMovesNothing() {
        val s = shown(cards = 0)
        assertEquals(0, s.list.firstVisibleItemIndex)
        assertEquals(0, s.list.firstVisibleItemScrollOffset)
        s.focusTheField()
        // The same scroll position reads see the list move after the same focus when cards stand above the field:
        // withSeveralCardsAboveTheFieldTheFocusedFieldStandsAtTheListsTopAndTheFirstResultShows.
        assertEquals(0, s.list.firstVisibleItemIndex, "the list did not move")
        assertEquals(0, s.list.firstVisibleItemScrollOffset, "the list did not move")
        assertNotNull(s.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.firstResult() }, "the first result is in view")
        ComposeLiveness.assertLive("withNoCardsAboveTheFieldFocusingItMovesNothing")
    }

    @Test
    fun typingInTheFocusedFieldLeavesTheListWhereItStands() {
        val s = shown(cards = 5)
        s.focusTheField()
        val index = s.list.firstVisibleItemIndex
        val offset = s.list.firstVisibleItemScrollOffset
        // Every row still matches, so the list keeps room enough to stay where it stood.
        listOf("B", "Ba", "Ban").forEach { query ->
            s.c.setQuery(query)
            settle()
        }
        assertTrue(
            s.root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Ban" },
            "the field shows the typed words, so the window drew after the keys",
        )
        assertEquals(index, s.list.firstVisibleItemIndex, "no jump at a key")
        // The same scroll position reads see the list move after a focus with cards above the field:
        // withSeveralCardsAboveTheFieldTheFocusedFieldStandsAtTheListsTopAndTheFirstResultShows.
        assertEquals(offset, s.list.firstVisibleItemScrollOffset, "no jump at a key")
        ComposeLiveness.assertLive("typingInTheFocusedFieldLeavesTheListWhereItStands")
    }

    private companion object {
        /** The height of each card above the field, in dp. */
        const val CARD = 150

        /** About what a phone leaves above the keyboard for the list, in dp. */
        const val ROOM = 320
    }
}
