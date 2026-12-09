package io.silencelen.andvari.app.autofill

import android.view.View
import io.silencelen.andvari.core.client.autofill.FieldSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A field the person cannot see on the page gets no value and is not read into a save: it must be at least 4 by 4 dp
 * (its pixel size divided by the screen's density) and lie at least in part inside its page's visible area (the
 * outermost web view or page node above it with a size, with every scroll offset on the way taken into account).
 * Sizes and positions are the structure's, in pixels, each position relative to its parent.
 */
class TinyAndOffViewFieldsTest {
    private class Node(
        override val autofillId: String?,
        override val className: String? = null,
        override val webDomain: String? = null,
        override val htmlInfo: Any? = null,
        override val left: Int = 0,
        override val top: Int = 0,
        override val scrollX: Int = 0,
        override val scrollY: Int = 0,
        override val width: Int = 300,
        override val height: Int = 40,
        override val visibility: Int = View.VISIBLE,
        val children: List<Node> = emptyList(),
    ) : WalkNode<Node, String> {
        override val webScheme: String? = null
        override val importantForAutofill: Int = 0
        override val childCount: Int get() = children.size
        override fun getChildAt(index: Int): Node = children[index]
    }

    private val html = Any()

    /** An app's page in a web view of 1000 by 800 pixels, scrolled down by [scrolled], holding [fields]. */
    private fun page(fields: List<Node>, scrolled: Int = 0): Node = Node(
        "window", width = 1080, height = 2000,
        children = listOf(Node("web", className = StructureParser.WEB_VIEW_CLASS, top = 200, width = 1000, height = 800, scrollY = scrolled, children = fields)),
    )

    private fun shown(root: Node, density: Float = 1f): Set<String> =
        StructureParser.walkTree<Node, String>(listOf(root), browser = false, density = density).kept.filter { it.shown }.map { it.id }.toSet()

    /** The fill targets of an app ([browser] false: a web view inside an app) or of a browser, less the page's own nodes. */
    private fun targets(root: Node, density: Float = 1f, browser: Boolean = false): List<String> =
        StructureParser.fillTargets(StructureParser.walkTree<Node, String>(listOf(root), browser = browser, density = density).kept, framesShown = false)
            .map { it.id }.filter { it !in setOf("window", "web", "content") }

    @Test
    fun aFieldUnderFourByFourDpIsNoTarget() {
        val root = page(
            listOf(
                Node("one", htmlInfo = html, width = 1, height = 1),
                Node("three", htmlInfo = html, width = 3, height = 3),
                Node("flat", htmlInfo = html, width = 300, height = 3),
                Node("four", htmlInfo = html, width = 4, height = 4),
                Node("field", htmlInfo = html),
            ),
        )
        assertEquals(setOf("four", "field"), shown(root) - setOf("window", "web"))
        assertEquals(listOf("four", "field"), targets(root).filter { it != "web" })
    }

    @Test
    fun theSizeIsMeasuredInDpThroughTheDensity() {
        // At a density of 2.5, 4 dp are 10 pixels: 9 by 9 pixels is under it, 10 by 10 is not.
        val root = page(listOf(Node("nine", htmlInfo = html, width = 9, height = 9), Node("ten", htmlInfo = html, width = 10, height = 10)))
        assertEquals(setOf("ten"), shown(root, density = 2.5f) - setOf("window", "web"))
        // The same fields at a density of 1: both are 4 dp or more.
        assertEquals(setOf("nine", "ten"), shown(root, density = 1f) - setOf("window", "web"))
    }

    @Test
    fun aFieldScrolledOutOfThePageIsNoTarget() {
        // The web view shows its content from 2000 to 2800 pixels down.
        val root = page(
            listOf(
                Node("above", htmlInfo = html, top = 100),
                Node("in-view", htmlInfo = html, top = 2100),
                Node("below", htmlInfo = html, top = 3000),
                Node("left-out", htmlInfo = html, top = 2100, left = -500),
                Node("right-out", htmlInfo = html, top = 2100, left = 1000),
            ),
            scrolled = 2000,
        )
        assertEquals(listOf("in-view"), targets(root).filter { it != "web" })
    }

    @Test
    fun aFieldPartlyInViewCountsAsInside() {
        // Any overlap with the visible area counts: 20 of the 40 pixels show at the top edge, 1 pixel at the bottom.
        val root = page(
            listOf(
                Node("half-top", htmlInfo = html, top = 1980),
                Node("pixel-bottom", htmlInfo = html, top = 2799),
                Node("just-above", htmlInfo = html, top = 1960),
                Node("just-below", htmlInfo = html, top = 2800),
            ),
            scrolled = 2000,
        )
        assertEquals(listOf("half-top", "pixel-bottom"), targets(root).filter { it != "web" })
    }

    @Test
    fun zeroHeightWrappersStillFill() {
        // Real pages put fields in wrappers the structure gives no size; a wrapper is no page area and hides nothing.
        val wrapper = Node(
            "wrap", htmlInfo = html, width = 1000, height = 0,
            children = listOf(Node("inner", htmlInfo = html, height = 0, width = 0, children = listOf(Node("user", htmlInfo = html, top = 10), Node("pass", htmlInfo = html, top = 60)))),
        )
        assertEquals(listOf("user", "pass"), targets(page(listOf(wrapper))).filter { it in setOf("user", "pass", "wrap", "inner") })
    }

    @Test
    fun aBrowsersPageNodeIsTheVisibleArea() {
        // A browser hands its page as a node with the page's address and size, its fields placed inside it.
        val root = Node(
            "content", webDomain = "shop.example.com", htmlInfo = html, width = 1080, height = 1600,
            children = listOf(Node("user", htmlInfo = html, top = 300), Node("off", htmlInfo = html, top = 1700), Node("dot", htmlInfo = html, top = 400, width = 2, height = 2)),
        )
        assertEquals(listOf("user"), targets(root, browser = true))
    }

    @Test
    fun theSavePathReadsOnlyTheFieldsThatFill() {
        val root = page(
            listOf(
                Node("tiny", htmlInfo = html, width = 3, height = 3),
                Node("off", htmlInfo = html, top = 100),
                Node("user", htmlInfo = html, top = 2100),
                Node("pass", htmlInfo = html, top = 2160),
            ),
            scrolled = 2000,
        )
        assertEquals(listOf("user", "pass"), SaveExtractor.readable<Node, String>(listOf(root), density = 1f).map { it.id }.filter { it !in setOf("window", "web") })
        // The tiny and the scrolled-off password boxes hold values the page set; only the shown password is captured.
        val values = mapOf("tiny" to "pw-t1", "off" to "pw-o1", "user" to "u-a1", "pass" to "pw-a1")
        val hints = mapOf("tiny" to "password", "off" to "password", "user" to "username", "pass" to "password")
        val fields = SaveExtractor.readable<Node, String>(listOf(root), density = 1f).filter { it.id in values }.map {
            SaveField(FieldSignal(hints = listOf(hints.getValue(it.id))), values.getValue(it.id), it.domain, it.scheme, isNewPassword = false, html = true)
        }
        val saved = SaveExtractor.extract(fields, "com.example.shop")
        assertEquals("u-a1", saved.username)
        assertEquals("pw-a1", saved.password)
        // With the shown password box empty, nothing hidden stands in for it.
        val empty = SaveExtractor.extract(fields.map { if (it.value == "pw-a1") SaveField(it.signal, null, it.domain, it.scheme, false, true) else it }, "com.example.shop")
        assertNull(empty.password)
    }

    @Test
    fun aHiddenPasswordThePageFilledIsNotCaptured() {
        // A sign-in screen with a shown user name and a password box the page hid and filled itself.
        val root = Node(
            "window", width = 1080, height = 2000,
            children = listOf(Node("user", top = 100), Node("planted", top = 160, visibility = View.INVISIBLE), Node("gone-box", top = 220, visibility = View.GONE, children = listOf(Node("planted-below")))),
        )
        val values = mapOf("user" to "u-a1", "planted" to "pw-p1", "planted-below" to "pw-p2")
        val hints = mapOf("user" to "username", "planted" to "password", "planted-below" to "password")
        val fields = SaveExtractor.readable<Node, String>(listOf(root), density = 1f).filter { it.id in values }.map {
            SaveField(FieldSignal(hints = listOf(hints.getValue(it.id))), values.getValue(it.id), it.domain, it.scheme, isNewPassword = false)
        }
        assertEquals(listOf("user"), fields.map { f -> values.entries.first { it.value == f.value }.key })
        val saved = SaveExtractor.extract(fields, "com.example.shop")
        assertNull(saved.password, "no password was typed where the person could see it")
        assertEquals("u-a1", saved.username)
    }
}
