package io.silencelen.andvari.app.trust

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The website row of an Android login's page, drawn and pressed as a person does. Per stored address the row has Copy,
 * named "Copy " and the row's label, which copies the address exactly as held; and Open, named "Open website", drawn
 * before Copy, which opens through vault health's one road: an address with a user name or password before its host
 * draws no Open and says why under the value; any other refused shape draws no Open and no reason; a bare host opens
 * with https in front; an http or https address opens as stored, in a Custom Tab. Copy stands in every case.
 *
 * Each login drawn here holds one web address, so its page has one website row: "in the row" is the page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ItemPageWebsiteRowTest {
    /** The row's label as drawn today. */
    private val website = UiText.ph(Placeholder.ITEM_ADDRESS).shown().trim()
    private val copyName = "Copy $website"
    private val openName = "Open website"

    /** The row's line where an address carries a user name or password before its host (its words are new). */
    private val wontOpen = "andvari won't open this address. It has a user name or password in front of the site's name, which can hide where it really goes."

    /** The marks a drawn wrap may add to an address: never part of what is copied. */
    private val wrapMarks: List<Char> = listOf(Char(0x200B), Char(0x2060), Char(0x00AD), Char(0xFEFF))

    /** Every activity a case drew: closed after the case, the main thread run dry, so nothing outlives it. */
    private val opened = mutableListOf<ActivityController<*>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
        // An open arms the excursion that lets the lock pass; no later case may start with it armed.
        ExternalExcursion.clear()
    }

    // W1: each refused shape draws no Open and no refusal line, and Copy still stands.

    @Test
    fun aJavascriptAddressDrawsCopyButNoOpen() = refusedDrawsCopyOnly("javascript:alert(1)")

    @Test
    fun aDataAddressDrawsCopyButNoOpen() = refusedDrawsCopyOnly("data:text/html,x")

    @Test
    fun aFileAddressDrawsCopyButNoOpen() = refusedDrawsCopyOnly("file:///etc/passwd")

    @Test
    fun anIntentAddressDrawsCopyButNoOpen() = refusedDrawsCopyOnly("intent://x#Intent;end")

    @Test
    fun aContentAddressDrawsCopyButNoOpen() = refusedDrawsCopyOnly("content://x")

    @Test
    fun anAddressWithABackslashDrawsCopyButNoOpen() = refusedDrawsCopyOnly("bank.example\\evil")

    @Test
    fun anAddressWithASpaceInItsHostDrawsCopyButNoOpen() = refusedDrawsCopyOnly("https://bank .example")

    @Test
    fun anAddressWithAControlCharacterDrawsCopyButNoOpen() = refusedDrawsCopyOnly("https://bank.example/" + Char(0x07))

    @Test
    fun anAddressWithARightToLeftOverrideDrawsCopyButNoOpen() = refusedDrawsCopyOnly("https://bank.example/" + Char(0x202E) + "lmth.exe")

    @Test
    fun anAddressStartingWithASlashDrawsCopyButNoOpen() = refusedDrawsCopyOnly("/path")

    @Test
    fun anAddressStartingWithTwoBackslashesDrawsCopyButNoOpen() = refusedDrawsCopyOnly("\\\\host")

    // W2: an address with a user name or password before its host draws no Open, and the refusal line once.

    @Test
    fun anAddressWithAUserNameBeforeTheHostDrawsTheRefusalLineAndNoOpen() = userInfoDrawsTheLine("https://bank.example@evil.example/")

    @Test
    fun anAddressWithAUserNameAndPasswordBeforeTheHostDrawsTheRefusalLineAndNoOpen() = userInfoDrawsTheLine("https://user:pw@bank.example/")

    // W3: a bare host opens with https in front.

    @Test
    fun aBareHostOpensWithHttpsInFront() {
        val p = Page("bank.example")
        assertTrue(p.press(openName), "Open is drawn and takes a press: ${p.lines()}")
        val sent = assertNotNull(p.started(), "the press hands the address to the Custom Tab")
        assertEquals(Intent.ACTION_VIEW, sent.action, "a Custom Tab is a view of the address")
        assertEquals("https://bank.example", sent.dataString)
    }

    // W4: an http address opens exactly as stored.

    @Test
    fun anHttpAddressOpensExactlyAsStored() {
        val p = Page("http://printer.lan/")
        assertTrue(p.press(openName), "Open is drawn and takes a press: ${p.lines()}")
        val sent = assertNotNull(p.started(), "the press hands the address to the Custom Tab")
        assertEquals(Intent.ACTION_VIEW, sent.action, "a Custom Tab is a view of the address")
        assertEquals("http://printer.lan/", sent.dataString)
    }

    // W5: Copy copies the address exactly as held, never the drawn text with its wrap marks.

    @Test
    fun copyCopiesALongAddressExactlyAsHeld() {
        val stored = "https://bank.example/accounts/statements/2026/december/summary-of-every-transfer-and-fee.html"
        assertTrue(stored.length >= 90, "the address is long enough to wrap at a phone's width")
        val p = Page(stored)
        assertTrue(p.press(copyName), "Copy is drawn and takes a press: ${p.lines()}")
        val copied = assertNotNull(p.copied(), "the press puts the address on the clipboard")
        for (mark in wrapMarks) assertFalse(mark in copied, "no U+%04X in what was copied".format(mark.code))
        assertEquals(stored, copied, "the clip is the stored address, byte for byte")
    }

    // W6: Open is drawn before Copy on the row, and each takes a touch of at least 48 dp square.

    @Test
    fun openIsLeftOfCopyAndBothAreBigEnoughToTouch() {
        val p = Page("https://bank.example/")
        val open = assertNotNull(p.button(openName), "Open is drawn: ${p.lines()}")
        val copy = assertNotNull(p.button(copyName), "Copy is drawn: ${p.lines()}")
        val o = open.boundsInRoot
        val c = copy.boundsInRoot
        assertTrue(o.right <= c.left, "Open ($o) is left of Copy ($c)")
        assertTrue(o.center.y in c.top..c.bottom, "Open ($o) and Copy ($c) are on one row")
        for ((name, n) in listOf(openName to open, copyName to copy)) {
            val min = 48f * n.layoutInfo.density.density - 1f
            assertTrue(n.layoutInfo.width >= min && n.layoutInfo.height >= min,
                "$name takes a touch of at least 48 dp square: ${n.layoutInfo.width} x ${n.layoutInfo.height} px at ${n.layoutInfo.density.density} px a dp")
        }
    }

    // W7: the page's source takes health's one road, shared and not copied.

    @Test
    fun theWebsiteRowCallsHealthsOpenRoad() {
        val code = websiteRowCode()
        for (call in listOf("carriesUserInfo(", "webAddress(", "openInCustomTab(")) {
            assertTrue(call in code, "the item page's website row calls $call ...):\n$code")
        }
    }

    @Test
    fun theOpenRoadIsDeclaredOnceAndNotPrivate() {
        for (name in listOf("openInCustomTab", "webAddress")) {
            val decl = Regex("""^.*\bfun\s+(?:[A-Za-z_][A-Za-z0-9_.<>]*\.)?$name\s*\(.*$""", RegexOption.MULTILINE)
            val found = mainSources().flatMap { f -> decl.findAll(f.readText()).map { f.name to it.value.trim() }.toList() }
            assertEquals(1, found.size, "one fun $name in the app's main source, shared by both screens: $found")
            val modifiers = found.single().second.substringBefore("fun ")
            assertFalse(Regex("""\bprivate\b""").containsMatchIn(modifiers), "fun $name is not private: ${found.single()}")
        }
    }

    private fun refusedDrawsCopyOnly(shape: String) {
        val p = Page(shape)
        assertNotNull(p.button(copyName), "Copy stands for ${shown(shape)}: ${p.lines()}")
        assertTrue(p.named(openName).isEmpty(), "no Open for ${shown(shape)}: ${p.lines()}")
        assertEquals(0, p.count(wontOpen), "no user-name refusal line for ${shown(shape)}: ${p.lines()}")
    }

    private fun userInfoDrawsTheLine(shape: String) {
        val p = Page(shape)
        assertNotNull(p.button(copyName), "Copy stands for ${shown(shape)}: ${p.lines()}")
        assertTrue(p.named(openName).isEmpty(), "no Open for ${shown(shape)}: ${p.lines()}")
        assertEquals(1, p.count(wontOpen), "the refusal line is drawn once for ${shown(shape)}: ${p.lines()}")
    }

    /** [s] with each control or formatting character written as its code, so a failure names the shape. */
    private fun shown(s: String): String = "\"" + s.map { ch ->
        if (ch.category == CharCategory.CONTROL || ch.category == CharCategory.FORMAT) "U+%04X".format(ch.code) else ch.toString()
    }.joinToString("") + "\""

    private val main = File("src/main")

    private fun mainSources(): List<File> = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** The text of top-level `fun [name]` in [src], to its closing brace at the line's start; null when there is none. */
    private fun bodyOf(src: String, name: String): String? {
        val at = Regex("""\bfun\s+(?:[A-Za-z_][A-Za-z0-9_.<>]*\.)?$name\s*\(""").find(src)?.range?.first ?: return null
        val end = src.indexOf("\n}", at).let { if (it < 0) src.length else it + 2 }
        return src.substring(at, end)
    }

    /**
     * The item page's website row as source: the statement of the page that draws `d.uris`, with its block, and the
     * bodies of the functions it calls (two calls deep) that the app's main source declares.
     */
    private fun websiteRowCode(): String {
        val vis = File(main, "kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()
        val page = assertNotNull(bodyOf(vis, "ItemDetailView"), "the item page is ItemDetailView in VaultItemsScreens.kt")
        val lines = page.lines()
        val first = lines.indexOfFirst { "d.uris" in it }
        assertTrue(first >= 0, "the item page draws its web addresses from d.uris")
        val indent = lines[first].takeWhile { it == ' ' }.length
        val block = mutableListOf(lines[first])
        var i = first + 1
        while (i < lines.size && (lines[i].isBlank() || lines[i].takeWhile { it == ' ' }.length > indent)) block += lines[i++]
        if (i < lines.size && lines[i].trim().startsWith("}")) block += lines[i]
        val sources = mainSources().map { it.readText() }
        val call = Regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
        val seen = mutableSetOf("ItemDetailView")
        val parts = mutableListOf(block.joinToString("\n"))
        var level = listOf(parts.single())
        repeat(2) {
            val names = level.flatMap { text -> call.findAll(text).map { it.groupValues[1] }.toList() }.filter { seen.add(it) }
            level = names.mapNotNull { n -> sources.firstNotNullOfOrNull { bodyOf(it, n) } }
            parts += level
        }
        return parts.joinToString("\n")
    }

    /**
     * The vault's items section over a fake vault holding one login, "Bank", whose one web address is [site], drawn in a
     * phone's activity (Robolectric) and opened on that login's page; read as a screen reader reads it and pressed
     * through each node's own click. Every press runs the main thread's frames after it.
     */
    private inner class Page(site: String) {
        private val fake = FakeVaultContent()
        private val id: String = fake.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", login = LoginData(username = "ana", password = "pw-fake", uris = listOf(site))),
        )
        private val activity: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().also { opened += it }.get()

        init {
            draw(EditorGenerateRig.model(fake), FirstVaultView(open = id))
            settle()
        }

        /** Draws the section over [m], opened on [first] (a function of its own, so the drawing takes [m] as it is). */
        private fun draw(m: TrustModel, first: FirstVaultView) {
            activity.setContent {
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity), LocalFirstVaultView provides first) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
                }
            }
        }

        /** Runs the main thread's frames for about two seconds. */
        fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        private fun nodes(): List<SemanticsNode> =
            roots(activity.window.decorView).flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }

        /** [text] as a reader hears it: no wrap marks, trimmed. */
        private fun plain(text: String): String = text.filterNot { it in wrapMarks }.trim()

        private fun textOf(n: SemanticsNode): String? =
            plain(n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }).takeIf { it.isNotEmpty() }

        /** The texts drawn now. */
        fun lines(): List<String> = nodes().mapNotNull { textOf(it) }

        /** How many times [text] is drawn now. */
        fun count(text: String): Int = lines().count { it == plain(text) }

        /** The nodes a screen reader names [name]: by their description, or by the words drawn on them. */
        fun named(name: String): List<SemanticsNode> = nodes().filter { n ->
            n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { plain(it) == name } || textOf(n) == name
        }

        private fun clickable(from: SemanticsNode?): SemanticsNode? {
            var n = from
            while (n != null) {
                if (n.config.getOrNull(SemanticsActions.OnClick) != null) return n
                n = n.parent
            }
            return null
        }

        /** The control that takes a tap on what is named [name]; null when none is drawn. */
        fun button(name: String): SemanticsNode? = named(name).firstNotNullOfOrNull { clickable(it) }

        /** Presses what is named [name]; false when nothing named so takes a tap. */
        fun press(name: String): Boolean {
            val action = button(name)?.config?.getOrNull(SemanticsActions.OnClick)?.action ?: return false
            return action().also { settle() }
        }

        /** What the press started: the Custom Tab's intent, as the activity sent it; null when nothing was started. */
        fun started(): Intent? = shadowOf(activity).nextStartedActivity

        /** What the clipboard holds as text; null when it holds nothing. */
        fun copied(): String? {
            settle()
            val clip = (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip ?: return null
            if (clip.itemCount == 0) return null
            return clip.getItemAt(0).text?.toString()
        }
    }
}
