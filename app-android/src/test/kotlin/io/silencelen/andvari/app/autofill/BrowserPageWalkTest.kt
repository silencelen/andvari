package io.silencelen.andvari.app.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The structure walk in a browser that hands its page over through the platform's compatibility mode (Edge and
 * Samsung Internet): the page arrives as a tree built from the browser's accessibility nodes, hung under the
 * browser's own deep view tree, under a node of the platform WebView's class, with no web domain and no HTML
 * details on the page's fields. The platform puts the page's domain on the browser's address bar only, which is a
 * native view beside the page, not above it.
 *
 * The walk is driven here over a plain tree (the platform's node cannot be built in a JVM test); the app reads the
 * platform's node through the same interface ([PlatformNode]).
 */
class BrowserPageWalkTest {
    private class Node(
        override val autofillId: String?,
        override val className: String? = null,
        override val webDomain: String? = null,
        override val webScheme: String? = null,
        override val htmlInfo: Any? = null,
        override val importantForAutofill: Int = 0,
        val children: List<Node> = emptyList(),
        val onChild: () -> Unit = {},
    ) : WalkNode<Node, String> {
        override val childCount: Int get() = children.size
        override fun getChildAt(index: Int): Node {
            onChild()
            return children[index]
        }
    }

    /** [levels] plain nodes, one inside the other, around [inner]; the outermost is returned. Bounded by [levels]. */
    private fun chain(prefix: String, levels: Int, inner: List<Node>, className: String? = null): Node {
        var level = inner
        for (k in levels downTo 1) level = listOf(Node("$prefix$k", className = className, children = level))
        return level.single()
    }

    private val nativeEditIds = listOf("1073741895", "1073741965", "1073741966", "1073741967")
    private val urlBarId = "1073741928"
    private val pageIds = listOf("0:i53", "0:i54")

    /**
     * Edge's shape: a native chain, a toolbar with the address bar (domain set by the platform) and four native edit
     * views, then the content view (WebView class) whose page puts the login form [pageDepth] levels down.
     */
    private fun edgeLike(pageDepth: Int): Node {
        val toolbar = Node(
            "toolbar",
            children = listOf(Node(urlBarId, webDomain = "login.example.com")) + nativeEditIds.map { Node(it) },
        )
        val form = pageIds.map { Node(it, className = "android.widget.EditText") }
        val page = chain("0:g", pageDepth, form)
        val content = Node("content", className = StructureParser.WEB_VIEW_CLASS, children = listOf(page))
        return chain("n", 14, listOf(toolbar, content))
    }

    /** Samsung Internet's shape: the same parts, a different native chain, the address bar under its own frame. */
    private fun samsungLike(pageDepth: Int): Node {
        val bar = chain("bar", 3, listOf(Node("location", webDomain = "login.example.com"), Node("s-native-edit")))
        val form = listOf(Node("7:i20"), Node("7:i21"))
        val page = chain("7:g", pageDepth, form)
        val content = Node("s-content", className = StructureParser.WEB_VIEW_CLASS, children = listOf(page))
        return chain("s", 18, listOf(bar, chain("s-frame", 4, listOf(content))))
    }

    private fun keptIds(root: Node, browser: Boolean, maxDepth: Int = StructureParser.MAX_DEPTH) =
        StructureParser.walkTree(listOf(root), browser, maxDepth).kept.map { it.id }

    @Test
    fun anEdgePageDeeperThanTheOldLimitIsReadAndEdgesOwnViewsAreLeftOut() {
        val ids = keptIds(edgeLike(pageDepth = 30), browser = true)
        assertTrue(ids.containsAll(pageIds), "the page's fields, more than 25 levels down, are read")
        assertTrue(nativeEditIds.none { it in ids }, "the browser's own edit views are never fields")
        assertFalse(urlBarId in ids, "the address bar carries the page's domain but is the browser's own view")
    }

    @Test
    fun underTheOldDepthTheSamePageGaveOnlyTheBrowsersOwnViews() {
        val ids = keptIds(edgeLike(pageDepth = 30), browser = false, maxDepth = 25)
        assertTrue(pageIds.none { it in ids }, "25 levels never reached the page")
        assertTrue(ids.containsAll(nativeEditIds), "only the browser's own views were left to answer for")
    }

    @Test
    fun aSamsungInternetPageIsReadTheSameWay() {
        val ids = keptIds(samsungLike(pageDepth = 40), browser = true)
        assertTrue(ids.containsAll(listOf("7:i20", "7:i21")), "the page's fields are read")
        assertFalse("s-native-edit" in ids, "the browser's own edit view is left out")
        assertFalse("location" in ids, "the address bar is left out")
    }

    @Test
    fun bothCompatibilityBrowsersAndSamsungsBetaAreKnownBrowsersAndAnAppIsNot() {
        for (p in listOf("com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta")) {
            assertTrue(StructureParser.isKnownBrowser(p), p)
        }
        assertFalse(StructureParser.isKnownBrowser("com.example.shop"))
    }

    @Test
    fun fieldsOfABrowsersPageAreMarkedAsPageFields() {
        val kept = StructureParser.walkTree(listOf(edgeLike(pageDepth = 30)), true).kept
        assertTrue(kept.filter { it.id in pageIds }.all { it.html }, "a page field is never taken for the browser's own login")
    }

    @Test
    fun aBrowserThatHandsOverHtmlFieldsKeepsThemAndTheirDomain() {
        val form = Node(
            "page", webDomain = "example.com", webScheme = "https",
            children = listOf(Node("p:1", htmlInfo = "input"), Node("p:2", htmlInfo = "input")),
        )
        val root = chain("c", 6, listOf(Node("native-edit"), form))
        val kept = StructureParser.walkTree(listOf(root), true).kept
        assertEquals(listOf("p:1", "p:2"), kept.map { it.id }, "the page's fields; the native edit view is left out")
        assertTrue(kept.all { it.domain == "example.com" && it.scheme == "https" && it.html })
    }

    @Test
    fun anAppThatIsNotABrowserKeepsItsOwnViewsAsBefore() {
        val root = chain("a", 5, listOf(Node("user"), Node("pass")))
        val kept = StructureParser.walkTree(listOf(root), false).kept
        assertTrue(kept.map { it.id }.containsAll(listOf("user", "pass")))
        assertTrue(kept.none { it.html }, "a native view is not a page field")
    }

    @Test
    fun theDepthLimitHoldsOnADeepChain() {
        val deepest = StructureParser.MAX_DEPTH + 200
        val root = chain("d", deepest, emptyList())
        val ids = keptIds(root, browser = false)
        assertEquals(StructureParser.MAX_DEPTH + 1, ids.size, "levels 0 to the limit are read, nothing below")
    }

    @Test
    fun theNodeCapHoldsOnAWideTree() {
        val leaves = (0 until StructureParser.MAX_NODES + 500).map { Node("leaf$it") }
        val walked = StructureParser.walkTree(listOf(Node("root", children = leaves)), false)
        assertEquals(StructureParser.MAX_NODES, walked.visited, "the walk stops at the cap")
        assertEquals(StructureParser.MAX_NODES, walked.kept.size)
        assertFalse("leaf${StructureParser.MAX_NODES + 499}" in walked.kept.map { it.id })
    }

    @Test
    fun theWalkAsksForNoChildPastTheCap() {
        var asked = 0
        val leaves = (0 until StructureParser.MAX_NODES + 500).map { Node("leaf$it") }
        val root = Node("root", children = leaves, onChild = { asked++ })
        val walked = StructureParser.walkTree(listOf(root), false)
        assertEquals(StructureParser.MAX_NODES, walked.visited)
        assertEquals(StructureParser.MAX_NODES - 1, asked, "one call for each child the budget reads, none past it")
    }

    @Test
    fun theNodeCapIsOneBudgetForEveryWindow() {
        val half = StructureParser.MAX_NODES / 2 + 100
        val windows = (0 until 3).map { w -> Node("w$w", children = (0 until half).map { Node("w$w-$it") }) }
        val walked = StructureParser.walkTree(windows, false)
        assertEquals(StructureParser.MAX_NODES, walked.visited)
        assertTrue(walked.kept.none { it.id.startsWith("w2") }, "the third window is past the cap")
    }

    @Test
    fun theCapAndDepthChosenAreTheOnesStated() {
        assertEquals(128, StructureParser.MAX_DEPTH)
        assertEquals(10_000, StructureParser.MAX_NODES)
    }
}
