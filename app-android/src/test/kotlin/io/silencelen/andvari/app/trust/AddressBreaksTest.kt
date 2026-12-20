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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A drawn web address, host or app package breaks only right after a "/" or a "." (and right after "://"), never
 * before a ".", and never right after a "-": a lookalike such as https://andvari-pass.com.evil.example must never end a
 * line on "https://andvari-pass.com", which reads as a whole, trusted host. Only the drawn text carries the break
 * marks: what is read aloud is the value as held, with no description added, and a heading stays a heading.
 * Drawn on a phone 200, 260 and 320 dp wide with real text measurement, so lines wrap as they would on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w320dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddressBreaksTest {
    /** The words the Material library looks up are not compiled into this module's unit tests: an empty text here. */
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

    /** The fake app with [own] as its vault content. */
    private class WithContent(private val inner: FakeAppApi, private val own: VaultContent) : AppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /** [content] drawn [widthDp] wide at font scale 1 in the app's light theme. */
    private class Drawn(widthDp: Int, content: @Composable () -> Unit) {
        private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        init {
            activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 1f)) {
                    AndvariTheme {
                        CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                            Surface(Modifier.width(widthDp.dp).fillMaxHeight()) { content() }
                        }
                    }
                }
            }
            settle()
        }

        fun settle() = repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private val drawnWidthDp = widthDp

        /**
         * The drawing saved as [name].png under build/android-screens/address-breaks, so the breaks can be looked at:
         * the content view (not the window's decor, whose own dark window and title bar would paint over the theme),
         * cut to the drawn width and to just below the lowest drawn text.
         */
        fun picture(name: String) {
            val root = activity.findViewById<View>(android.R.id.content)
            val density = activity.resources.displayMetrics.density
            val width = (drawnWidthDp * density).toInt().coerceIn(1, root.width)
            val foot = nodes(merged = false).filter { textOf(it) != null }.maxOfOrNull { it.boundsInRoot.bottom } ?: root.height.toFloat()
            val height = (foot + 16 * density).toInt().coerceIn(1, root.height)
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(full)
            canvas.drawColor(android.graphics.Color.WHITE)
            root.draw(canvas)
            val image = Bitmap.createBitmap(full, 0, 0, width, height)
            val dir = File(System.getProperty("andvari.screens.dir") ?: "build/android-screens", "address-breaks")
            dir.mkdirs()
            File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        fun nodes(merged: Boolean): List<SemanticsNode> =
            roots(activity.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged) }

        fun texts(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

        fun textOf(n: SemanticsNode): String? = texts(n).joinToString(" ").takeIf { it.isNotBlank() }

        fun described(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

        fun lines(): List<String> = nodes(merged = false).mapNotNull { textOf(it) }

        /** Every drawn node whose text, break marks aside, is exactly [raw]. */
        fun all(raw: String): List<SemanticsNode> = nodes(merged = false).filter { n -> textOf(n)?.let { plain(it) == raw } == true }

        fun exactly(raw: String): SemanticsNode = assertNotNull(all(raw).firstOrNull(), "\"$raw\" is drawn: ${lines()}")

        /** Every drawn node whose text, break marks aside, starts with [prefix]. */
        fun startingWith(prefix: String): List<SemanticsNode> = nodes(merged = false).filter { n -> textOf(n)?.let { plain(it).startsWith(prefix) } == true }

        /** How [n]'s text is laid out where it is drawn. */
        fun layoutOf(n: SemanticsNode): TextLayoutResult {
            val results = ArrayList<TextLayoutResult>()
            val get = assertNotNull(n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"${textOf(n)}\" is laid-out text")
            assertTrue(get(results), "\"${textOf(n)}\" has its layout")
            return results.first()
        }

        /** Presses the first pressable stop whose text holds [part]; true when it took the press. */
        fun press(part: String): Boolean {
            val n = nodes(merged = true).firstOrNull { n ->
                n.config.getOrNull(SemanticsActions.OnClick) != null && texts(n).any { plain(it).contains(part) }
            } ?: return false
            val act = n.config.getOrNull(SemanticsActions.OnClick)?.action ?: return false
            val took = act()
            settle()
            return took
        }
    }

    private fun model(api: AppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A trust gate on [origin]; core alone makes one, so it is built through its constructor with plain stand-ins. */
    private fun gatePrompt(origin: String): TrustGatePrompt {
        val make = assertNotNull(
            TrustGatePrompt::class.java.declaredConstructors
                .filter { c -> c.parameterTypes.none { it.name == "kotlin.jvm.internal.DefaultConstructorMarker" } }
                .maxByOrNull { it.parameterCount },
            "the gate has a constructor",
        )
        assertEquals(String::class.java, make.parameterTypes[1], "the gate's second value is its origin")
        make.isAccessible = true
        val args = make.parameterTypes.mapIndexed { i, t -> if (i == 1) origin else standIn(t) }.toTypedArray()
        return make.newInstance(*args) as TrustGatePrompt
    }

    private fun standIn(t: Class<*>): Any? = when {
        t == Boolean::class.javaPrimitiveType -> false
        t == Int::class.javaPrimitiveType -> 0
        t == Long::class.javaPrimitiveType -> 0L
        t == String::class.java -> ""
        t.isEnum -> t.enumConstants.first()
        t == List::class.java -> emptyList<Any>()
        t == Set::class.java -> emptySet<Any>()
        t == Map::class.java -> emptyMap<Any, Any>()
        else -> null
    }

    /** A server's name and [origin], as core names an instance. */
    private fun label(origin: String): InstanceLabel {
        val make = InstanceLabel::class.java.getDeclaredConstructor(String::class.java, String::class.java, ServerKind::class.java, Boolean::class.javaPrimitiveType)
        make.isAccessible = true
        return make.newInstance(SERVER_NAME, origin, ServerKind.PRIVATE_SERVER, false)
    }

    /** The vault's items with one login whose website is [LOOKALIKE], opened on that login. */
    private fun website(widthDp: Int): Drawn {
        val c = FakeVaultContent()
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, LOGIN_NAME, "ada", "pw-1", LOOKALIKE)
        val m = model(WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c))
        val d = Drawn(widthDp) { VaultItemsSection(m, header = {}) {} }
        assertTrue(d.press(LOGIN_NAME), "the login opens: ${d.lines()}")
        return d
    }

    /**
     * The vault's items with a new password typed in an app with a long package, waiting to be saved. The capture
     * takes no package with a "-"; the helpers' own cases cover one.
     */
    private fun pendingAppSave(widthDp: Int): Drawn {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val c = FakeVaultContent(crypto, queue)
        runBlocking { c.readSaveQueue() }
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Water bill", "ada", "pw-a1", "androidapp://$LONG_APP")
        c.nowMs += 60_000
        ContentCapture.queue(queue, crypto, "androidapp://$LONG_APP", "ada", "pw-a2", c.nowMs, ContentCapture.AppAtSave(AppFillGate.Verdict.CONFIRM, "Water bill"))
        runBlocking { c.readSaveQueue() }
        val p = assertNotNull(c.state.pendingSaves.singleOrNull(), "one capture waits: ${c.state.pendingSaves}")
        assertNotNull(p.app, "the capture is an app's")
        assertEquals(LONG_APP, p.host, "the row's first line starts with the package")
        val m = model(WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c))
        return Drawn(widthDp) { VaultItemsSection(m, header = {}) {} }
    }

    /** [text] laid out as [like] was (the same face, size, density and fonts), [width] wide. */
    private fun measure(like: TextLayoutInput, text: String, width: Int): TextLayoutResult =
        TextMeasurer(like.fontFamilyResolver, like.density, like.layoutDirection).measure(
            text = AnnotatedString(text), style = like.style, overflow = like.overflow, softWrap = like.softWrap,
            maxLines = like.maxLines, constraints = Constraints(maxWidth = width),
        )

    /** Each laid-out line's text, with the zero-width marks and spaces at its end aside. */
    private fun drawnLines(laid: TextLayoutResult): List<String> = (0 until laid.lineCount).map { i ->
        laid.layoutInput.text.text.substring(laid.getLineStart(i), laid.getLineEnd(i)).trimEnd { it.isWhitespace() || it == Z || it == J }
    }

    /**
     * No line ends with "-", and every line but the last ends on "/" or ".", unless one part too long for a whole line
     * fills it (it then holds no "/" or "." of its own).
     */
    private fun breaksWell(lines: List<String>): Boolean =
        lines.none { it.endsWith("-") } &&
            lines.dropLast(1).all { it.endsWith("/") || it.endsWith(".") || it.none { c -> c == '/' || c == '.' } }

    /** Every node drawing exactly [raw] keeps all of it and breaks well, and wraps on the narrowest phone. */
    private fun linesEndWell(d: Drawn, raw: String, widthDp: Int, where: String) {
        val drawn = d.all(raw)
        assertTrue(drawn.isNotEmpty(), "$where: \"$raw\" is drawn at $widthDp dp: ${d.lines()}")
        for (n in drawn) {
            val laid = d.layoutOf(n)
            assertEquals(raw, plain(laid.layoutInput.text.text), "$where: the whole value is drawn")
            val lines = drawnLines(laid)
            if (widthDp == WIDTHS.first()) assertTrue(lines.size > 1, "$where wraps at $widthDp dp: $lines")
            // Only the lines that end inside the address: a sentence's own words after it break as words do.
            val text = laid.layoutInput.text.text
            val from = text.indexOf("http").coerceAtLeast(0)
            val to = text.indexOf(' ', from).let { if (it < 0) text.length else it }
            val ending = (0 until laid.lineCount).filter { laid.getLineEnd(it) < to }.map { lines[it] }
            assertTrue(breaksWell(ending + ""), "$where at $widthDp dp: $lines")
        }
    }

    /** [raw]'s node is read aloud as [raw] itself, and carries no description of its own. */
    private fun spokenAsHeld(d: Drawn, raw: String, where: String) {
        val n = d.exactly(raw)
        assertEquals(raw, d.textOf(n), "$where is read aloud as held")
        assertEquals(raw, plain(d.layoutOf(n).layoutInput.text.text), "$where: drawn minus the break marks is the value")
        assertEquals(emptyList<String>(), d.described(n), "$where carries no description of its own")
    }

    /** [address] with a break point BEFORE each "/" and "." after its scheme: the wrong side, for the contrast. */
    private fun breaksBeforeADot(address: String): String {
        val start = address.indexOf("://").let { if (it < 0) 0 else it + 3 }
        return buildString(address.length + 8) {
            append(address, 0, start)
            for (i in start until address.length) {
                val ch = address[i]
                if ((ch == '.' || ch == '/') && i > start) append(Z)
                append(ch)
            }
        }
    }

    // ---- the helpers ----

    @Test
    fun theHelpersBreakAfterEachSlashAndDotAndHoldEachHyphen() {
        assertEquals("Open $LOOKALIKE_DRAWN and $VAULT_PATH_DRAWN now", addressBreaks("Open $LOOKALIKE and $VAULT_PATH now"))
        assertEquals(HYPHEN_PACKAGE_DRAWN, packageBreaks(HYPHEN_PACKAGE))
        assertEquals(BARE_HOST_DRAWN, packageBreaks(BARE_HOST))
    }

    @Test
    fun theHelpersGiveTheInputBackOnceTheMarksAreTakenOut() {
        val sentence = "Open $LOOKALIKE and $VAULT_PATH now"
        assertEquals(sentence, plain(addressBreaks(sentence)))
        assertEquals(HYPHEN_PACKAGE, plain(packageBreaks(HYPHEN_PACKAGE)))
        assertEquals(BARE_HOST, plain(packageBreaks(BARE_HOST)))
        for ((raw, drawn) in listOf(LOOKALIKE to LOOKALIKE_DRAWN, VAULT_PATH to VAULT_PATH_DRAWN, HYPHEN_PACKAGE to HYPHEN_PACKAGE_DRAWN, BARE_HOST to BARE_HOST_DRAWN)) {
            assertEquals(raw, plain(drawn), "the expected breaks of $raw")
        }
    }

    // ---- where each drawn address ends its lines ----

    @Test
    fun theTrustGateOriginBreaksOnlyAfterASlashOrADot() {
        val prompt = gatePrompt(LOOKALIKE)
        for (w in WIDTHS) linesEndWell(Drawn(w) { Column { TrustGateBody(prompt) } }.also { it.picture("trust-gate-origin-${w}dp") }, LOOKALIKE, w, "the trust gate's origin")
    }

    @Test
    fun theServerNameOriginBreaksOnlyAfterASlashOrADot() {
        val l = label(LOOKALIKE)
        for (w in WIDTHS) linesEndWell(Drawn(w) { InstanceName(l) }.also { it.picture("server-name-${w}dp") }, LOOKALIKE, w, "the server name's origin line")
    }

    @Test
    fun anAddressInASentenceBreaksOnlyAfterASlashOrADot() {
        for (w in WIDTHS) linesEndWell(Drawn(w) { Column { Say(UiText.Plain(SENTENCE)) } }.also { it.picture("sentence-${w}dp") }, SENTENCE, w, "the sentence")
    }

    /**
     * An address row, drawn on its own (the page's own scrolling list gives its website node no layout here). The item
     * page's website row draws its address through the same two calls as this row: see the pin below.
     */
    @Test
    fun anItemsWebsiteBreaksOnlyAfterASlashOrADot() {
        for (w in WIDTHS) {
            val d = Drawn(w) { Column { LabelledValue(Placeholder.ITEM_ADDRESS, LOOKALIKE, address = true) } }.also { it.picture("item-website-${w}dp") }
            val held = d.all(LOOKALIKE)
            assertTrue(held.isNotEmpty(), "the item's website is drawn at $w dp: ${d.lines()}")
            for (n in held) {
                val laid = d.layoutOf(n)
                assertEquals(LOOKALIKE, plain(laid.layoutInput.text.text), "the item's website: the whole value is drawn")
                val lines = drawnLines(laid)
                if (w == WIDTHS.first()) assertTrue(lines.size > 1, "the item's website wraps at $w dp: $lines")
                assertTrue(breaksWell(lines), "the item's website at $w dp: $lines")
            }
        }
    }

    @Test
    fun theItemPageDrawsEachWebsiteThroughTheAddressRow() {
        val items = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()
        assertTrue(
            items.contains("d.uris.forEach { uri -> add { WebsiteRow(uri, clearSeconds) { copy(\"website\", uri) } } }"),
            "the item page draws each website as a website row",
        )
        val row = items.substringAfter("private fun WebsiteRow(", "").substringBefore("\n}\n")
        assertTrue(
            "val drawnSite = addressWrap(site)" in row && "Text(drawnSite, Modifier.weight(1f).heardWithoutBreakMarks(drawnSite))" in row,
            "the website row draws its address as an address row does: through addressWrap, heard without the break marks",
        )
    }

    @Test
    fun aPendingAppSavesPackageBreaksOnlyAfterADot() {
        for (w in WIDTHS) {
            val d = pendingAppSave(w)
            val rows = d.startingWith("$LONG_APP  ")
            assertTrue(rows.isNotEmpty(), "the pending save's first line is drawn at $w dp: ${d.lines()}")
            for (n in rows) {
                val laid = d.layoutOf(n)
                val text = laid.layoutInput.text.text
                val end = text.indexOf("  ").let { if (it < 0) text.length else it }
                // Every line that ends inside the package.
                val inside = (0 until laid.lineCount).filter { laid.getLineEnd(it) < end }.map { i ->
                    text.substring(laid.getLineStart(i), laid.getLineEnd(i)).trimEnd { it.isWhitespace() || it == Z || it == J }
                }
                assertTrue(inside.isNotEmpty(), "the package wraps at $w dp: ${drawnLines(laid)}")
                assertTrue(inside.none { it.endsWith("-") }, "no line of the package ends with \"-\" at $w dp: $inside")
                assertTrue(inside.all { it.endsWith(".") || it.none { c -> c == '.' } }, "each line of the package ends on \".\" at $w dp: $inside")
            }
        }
    }

    // ---- what is read aloud ----

    @Test
    fun theTrustGateOriginIsReadAloudAsHeld() {
        val prompt = gatePrompt(LOOKALIKE)
        spokenAsHeld(Drawn(WIDTHS.last()) { Column { TrustGateBody(prompt) } }, LOOKALIKE, "the trust gate's origin")
    }

    @Test
    fun theServerNameOriginIsReadAloudAsHeld() {
        val l = label(LOOKALIKE)
        spokenAsHeld(Drawn(WIDTHS.last()) { InstanceName(l) }, LOOKALIKE, "the server name's origin line")
    }

    @Test
    fun aSentenceAndATitleHoldingAnAddressAreReadAloudAsHeld() {
        val d = Drawn(WIDTHS.last()) { Column { Say(UiText.Plain(SENTENCE)); Title(UiText.Plain(LOOKALIKE)) } }
        spokenAsHeld(d, SENTENCE, "the sentence")
        spokenAsHeld(d, LOOKALIKE, "the title")
    }

    @Test
    fun anItemsWebsiteIsReadAloudAsHeld() {
        val d = website(WIDTHS.last())
        // What is read aloud needs no layout: the node's own text is the value as held, with no description beside it.
        val held = d.all(LOOKALIKE)
        assertTrue(held.isNotEmpty(), "the item's website is drawn: ${d.lines()}")
        for (n in held) {
            val heard = d.texts(n)
            assertEquals(listOf(LOOKALIKE), heard, "the item's website is read aloud as held")
            assertEquals(emptyList<String>(), d.described(n), "the item's website carries no description of its own")
        }
    }

    @Test
    fun aTitleHoldingAnAddressIsAsMuchAHeadingAsAPlainTitle() {
        val d = Drawn(WIDTHS.last()) { Column { Title(UiText.Plain(LOOKALIKE)); Title(UiText.Plain(PLAIN_TITLE)) } }
        val heading = { n: SemanticsNode -> n.config.getOrNull(SemanticsProperties.Heading) != null }
        assertEquals(heading(d.exactly(PLAIN_TITLE)), heading(d.exactly(LOOKALIKE)), "the address title keeps the plain title's role")
    }

    // ---- what is copied ----

    @Test
    fun aCopyOfTheServerNameOriginIsTheOriginAsHeld() {
        val l = label(LOOKALIKE)
        val received = ArrayList<String>()
        var copier: ClipboardManager? = null
        val d = Drawn(WIDTHS.last()) {
            val platform = LocalClipboardManager.current
            val recording = object : ClipboardManager by platform {
                override fun setText(annotatedString: AnnotatedString) {
                    received += annotatedString.text
                }
            }
            CompositionLocalProvider(LocalClipboardManager provides recording) {
                Column { InstanceName(l); CopyAsHeld { copier = LocalClipboardManager.current } }
            }
        }
        val drawn = d.layoutOf(d.exactly(LOOKALIKE)).layoutInput.text.text
        assertEquals(LOOKALIKE_DRAWN, drawn, "the server name's origin line draws the lookalike with its break marks")
        assertNotNull(copier, "the wrapper gives what it holds a clipboard").setText(AnnotatedString(drawn))
        assertEquals(listOf(LOOKALIKE), received, "the clipboard receives the origin as held")
    }

    @Test
    fun theServerSectionsSelectableOriginSitsInsideTheCopyWrapper() {
        val account = File("src/main/kotlin/io/silencelen/andvari/app/trust/AccountScreens.kt").readText()
        val selectable = account.split("SelectionContainer {").size - 1
        assertTrue(selectable > 0, "the server's origin can be selected")
        assertEquals(selectable, account.split("CopyAsHeld { SelectionContainer {").size - 1, "every selection there copies through the wrapper")
        assertTrue("CopyAsHeld { SelectionContainer { InstanceName(instance.label" in account, "the server's origin is selected inside the wrapper")
    }

    // ---- the contrast: the check sees the danger ----

    @Test
    fun aBreakBeforeEachDotWouldEndALineOnTheLookalikeHost() {
        val prompt = gatePrompt(LOOKALIKE)
        val l = label(LOOKALIKE)
        val seen = LinkedHashSet<String>()
        for (w in WIDTHS) {
            val d = Drawn(w) { Column { TrustGateBody(prompt); InstanceName(l); Say(UiText.Plain(SENTENCE)) } }
            for (n in d.all(LOOKALIKE) + d.all(SENTENCE)) {
                val input = d.layoutOf(n).layoutInput
                val px = input.density.density
                // Each style at every width from the narrowest phone to the widest, the three drawn widths among them.
                for (dp in WIDTHS.first()..WIDTHS.last()) {
                    seen += drawnLines(measure(input, breaksBeforeADot(LOOKALIKE), (dp * px).toInt())).map { plain(it) }
                }
            }
        }
        assertTrue("https://andvari-pass.com" in seen, "a break before a dot ends a line on the lookalike host: $seen")
    }

    companion object {
        val Z = Char(0x200B)
        val J = Char(0x2060)
        val WIDTHS = listOf(200, 260, 320)

        const val LOOKALIKE = "https://andvari-pass.com.evil.example"
        const val VAULT_PATH = "https://vault.andvaripass.com/l"
        const val HYPHEN_PACKAGE = "com.andvari-pass.app"
        const val BARE_HOST = "vault.example.org"
        val LOOKALIKE_DRAWN = "https://" + Z + "andvari-" + J + "pass." + Z + "com." + Z + "evil." + Z + "example"
        val VAULT_PATH_DRAWN = "https://" + Z + "vault." + Z + "andvaripass." + Z + "com/" + Z + "l"
        val HYPHEN_PACKAGE_DRAWN = "com." + Z + "andvari-" + J + "pass." + Z + "app"
        val BARE_HOST_DRAWN = "vault." + Z + "example." + Z + "org"

        const val SENTENCE = "Sign in at $LOOKALIKE/login to go on."
        const val LONG_APP = "com.andvarix.municipal.waterandpower.customerportal.northern"
        const val SERVER_NAME = "Quillfeather"
        const val LOGIN_NAME = "Lookalike login"
        const val PLAIN_TITLE = "Your vault"

        /** A drawn text with the break marks taken out. */
        fun plain(text: String): String = text.replace(Z.toString(), "").replace(J.toString(), "")
    }
}
