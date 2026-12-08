package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * In a browser that hands its page over through the platform's compatibility mode, no frame reports its own address,
 * so the page's frames can be told apart only by the structure. A card or a login fills only fields the structure
 * places in the top document (no frame node between the field and the page's root). A field inside a nested frame
 * gets nothing, whatever its frame claims. Where the frames cannot be told (the browser is not one whose structure is
 * known to show its frames, or a page field sits outside the page's root), the page fills nothing at all.
 */
class BrowserFrameTest {
    private class Node(
        override val autofillId: String?,
        override val className: String? = null,
        override val webDomain: String? = null,
        override val htmlTag: String? = null,
        val children: List<Node> = emptyList(),
    ) : WalkNode<Node, String> {
        override val webScheme: String? = null
        override val htmlInfo: Any? get() = htmlTag
        override val importantForAutofill: Int = 0
        override val childCount: Int get() = children.size
        override fun getChildAt(index: Int): Node = children[index]
    }

    /** [levels] plain nodes, one inside the other, around [inner]. Bounded by [levels]. */
    private fun chain(prefix: String, levels: Int, inner: List<Node>): Node {
        var level = inner
        for (k in levels downTo 1) level = listOf(Node("$prefix$k", children = level))
        return level.single()
    }

    private val topCard = listOf("pan", "exp", "csc")
    private val frameCard = listOf("if-pan", "if-csc")

    /** A compatibility-mode page: the browser's views, the page's root, top card fields, and [frame] beside them. */
    private fun page(frame: Node?, extra: List<Node> = emptyList()): Node {
        val top = chain("g", 8, topCard.map { Node(it, className = "android.widget.EditText") } + listOfNotNull(frame))
        val content = Node("content", className = StructureParser.WEB_VIEW_CLASS, children = listOf(top))
        return chain("n", 14, listOf(Node("url-bar", webDomain = "shop.example.com"), content) + extra)
    }

    private fun frameCardFields() = frameCard.map { Node(it, className = "android.widget.EditText") }

    /** A nested document, as Chromium's accessibility tree shows one: another root of the WebView class. */
    private fun nestedDocument() = Node("frame-doc", className = StructureParser.WEB_VIEW_CLASS, children = listOf(chain("f", 3, frameCardFields())))

    /** The ids of the test's input fields (the walk keeps every node with an id; the parser drops the unclassified). */
    private val inputs = topCard + frameCard + listOf("s:user", "p:pan", "blank", "user", "pass", "stray")

    private fun kept(root: Node, framesShown: Boolean, compat: Boolean = true): List<String> {
        val walked = StructureParser.walkTree(listOf(root), true, compat = compat).kept
        return StructureParser.fillableFrames(walked, framesShown).map { it.id }.filter { it in inputs }
    }

    private val visa = VaultItem(
        "c1", "", 0L, 0L,
        ItemDoc(type = "card", name = "Visa", card = CardData(cardholderName = "Card Holder", number = "4242424242424242", expMonth = "07", expYear = "2031", securityCode = "987", postalCode = "90210")),
    )

    private fun kindOf(id: String): FieldKind = when {
        id.endsWith("pan") -> FieldKind.CC_NUMBER
        id.endsWith("exp") -> FieldKind.CC_EXP
        else -> FieldKind.CC_CSC
    }

    /** The parsed card form of a trusted Edge, from the fields the walk leaves to fill. */
    private fun cardForm(ids: List<String>, focused: String) = FormOf(
        fields = emptyList(),
        appPackage = "com.microsoft.emmx",
        ccFields = ids.map { FieldOf(it, kindOf(it), null, autofillType = 1, isHtml = true) },
        formKind = FormKind.CARD,
        focusedId = focused,
    )

    @Test
    fun aCardFieldInAnIframeBesideATopPageCardFieldGetsNothingWhileTheTopOneFills() {
        val walked = StructureParser.walkTree(listOf(page(nestedDocument())), true, compat = true).kept
        assertTrue(walked.filter { it.id in frameCard }.all { it.frame == FrameAt.NESTED }, "the frame's fields are seen inside a frame")
        assertTrue(walked.filter { it.id in topCard }.all { it.frame == FrameAt.TOP })

        val ids = kept(page(nestedDocument()), framesShown = true)
        assertEquals(topCard, ids, "only the top document's fields are left to fill")
        val values = assertNotNull(FillPlan.cardResult(visa, cardForm(ids, focused = "pan")))
        assertEquals(topCard, values.map { it.first }, "the card fills the top page's fields")
        assertEquals(CardFill.Value.Text("4242424242424242"), values.first().second)
        assertNull(FillPlan.cardResult(visa, cardForm(ids, focused = "if-pan")), "a focus in the frame gets no card")
    }

    @Test
    fun anIframeElementIsAFrameAsWell() {
        val iframe = Node("iframe", htmlTag = "IFRAME", children = frameCardFields())
        assertEquals(topCard, kept(page(iframe), framesShown = true))
    }

    @Test
    fun theIframeFieldGetsNothingEvenWhenItsOwnHtmlClaimsTheTopHost() {
        val claims = Node("iframe", webDomain = "shop.example.com", htmlTag = "iframe", children = frameCard.map { Node(it, htmlTag = "input") })
        assertEquals(topCard, kept(page(claims), framesShown = true))
        val plainClaim = Node("frame-node", webDomain = "shop.example.com", children = frameCard.map { Node(it, htmlTag = "input") })
        assertEquals(topCard, kept(page(plainClaim), framesShown = true), "a node that reports an address of its own is a frame")
    }

    @Test
    fun aStructureWhoseFramesCannotBeToldFillsNothing() {
        assertEquals(emptyList(), kept(page(nestedDocument()), framesShown = false), "a browser not known to show its frames")
        assertEquals(emptyList(), kept(page(null), framesShown = false), "even a page with no frame in sight")
        val outside = Node("stray", htmlTag = "input")
        assertEquals(emptyList(), kept(page(null, extra = listOf(outside)), framesShown = true), "a page field outside the page's root")
    }

    @Test
    fun noCompatibilityBrowserIsTakenToShowItsFramesUntilItsStructureDoes() {
        for (p in StructureParser.COMPAT_BROWSERS) assertTrue(!StructureParser.framesShownBy(p), p)
    }

    @Test
    fun theCompatibilityBrowsersAreTheOnesTheServiceDeclares() {
        val xml = File("src/main/res/xml/autofill_service.xml").readText()
        val declared = Regex("compatibility-package android:name=\"([^\"]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()
        assertEquals(declared, StructureParser.COMPAT_BROWSERS)
    }

    @Test
    fun aBrowserThatReportsEachFramesAddressKeepsItsFramesAsBefore() {
        val pay = Node("pay", webDomain = "pay.example.net", children = listOf(Node("p:pan", htmlTag = "input")))
        val shop = Node("shop", webDomain = "shop.example.com", children = listOf(Node("s:user", htmlTag = "input"), pay))
        val root = chain("c", 5, listOf(Node("native-edit"), shop))
        assertEquals(listOf("s:user", "p:pan"), kept(root, framesShown = false, compat = false), "each frame keeps its own address")
        val noAddress = chain("c", 5, listOf(Node("blank", htmlTag = "input")))
        assertEquals(emptyList(), kept(noAddress, framesShown = false, compat = false), "a page field with no frame address gets nothing")
    }

    @Test
    fun anAppThatIsNotABrowserIsUnchanged() {
        val root = chain("a", 5, listOf(Node("user"), Node("pass")))
        val walked = StructureParser.walkTree(listOf(root), false).kept
        assertEquals(walked.map { it.id }, StructureParser.fillableFrames(walked, framesShown = false).map { it.id })
        assertTrue(walked.map { it.id }.containsAll(listOf("user", "pass")))
    }
}
