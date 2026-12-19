package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A drawn address may break only after a "/" or a "." (or right after "://"), never just before a ".", and no line of it
 * ends with one of its own "-": a line that ended "https://andvari-pass.com" over ".evil.example" would read as a whole
 * address of its own, and "andvari-" over "pass.com" reads as andvaripass.com. Only the drawn text carries the marks that
 * place those breaks (a zero-width space after a "/" or ".", a word joiner after a "-"); what is spoken is the address
 * itself, and nothing gains a description. Each place is drawn at three window widths in the light theme.
 */
class AddressBreaksTest {
    /** One place an address is drawn: what it is, the text its node holds, the address inside that text, the place. */
    private class Place(val where: String, val raw: String, val address: String, val content: @Composable () -> Unit)

    /** A window of [width] at density 1, light, that reads what it draws and what it says. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(width: Int, height: Int, content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                    owners += semanticsOwner
                }

                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                    owners -= semanticsOwner
                }

                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        init {
            scene.setContent {
                CompositionLocalProvider(LocalFocusLog provides ArrayList()) {
                    AndvariDesktopTheme(ThemeMode.Light) {
                        Surface { Column(Modifier.fillMaxSize()) { content() } }
                    }
                }
            }
            frames()
        }

        fun frames() = repeat(6) {
            Snapshot.sendApplyNotifications()
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        fun nodes(): List<SemanticsNode> = owners.flatMap { all(it.unmergedRootSemanticsNode) }

        /** Each node that draws text, with the layout it was drawn with. */
        fun drawn(): List<Pair<SemanticsNode, TextLayoutResult>> = nodes().mapNotNull { n ->
            val action = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return@mapNotNull null
            val out = ArrayList<TextLayoutResult>()
            if (action(out)) out.firstOrNull()?.let { n to it } else null
        }

        /** The first drawn text that reads [raw] once the break marks are dropped. */
        fun drawnAs(raw: String): Pair<SemanticsNode, TextLayoutResult>? = drawn().firstOrNull { it.second.layoutInput.text.text.bare() == raw }

        fun drawnLines(): List<String> = drawn().map { shown(it.second.layoutInput.text.text) }

        /** Presses the control drawn with exactly [words], or described with them (an icon); false when there is none. */
        fun press(words: String): Boolean {
            val b = nodes().firstOrNull { n ->
                n.config.getOrNull(SemanticsActions.OnClick) != null &&
                    all(n).any { text(it).bare() == words || it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> words in d } }
            } ?: return false
            val pressed = b.config[SemanticsActions.OnClick].action?.invoke() ?: false
            frames()
            return pressed
        }

        /** Saves what is drawn as [name].png in [PICTURES]. */
        fun save(name: String) {
            PICTURES.mkdirs()
            File(PICTURES, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        }

        fun close() = scene.close()
    }

    @Test
    fun theOriginBreakerMarksEachSharedAddressExactlyAsTheRuleSays() {
        for ((value, want) in VECTORS) assertEquals(want, canonical(value), "the rule itself gives ${shown(want)} for $value")
        val faults = VECTORS.mapNotNull { (value, want) ->
            val got = originBreaks(value)
            when {
                got.bare() != value -> "$value: without the marks it reads ${shown(got.bare())}"
                got != want -> "$value: drawn as ${shown(got)}, the rule gives ${shown(want)}"
                else -> null
            }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    @Test
    fun theTrustGateNeverEndsALineOfTheAddressBeforeADotOrOnAHyphen() = assertLineEnds(gate())

    @Test
    fun theInstanceNameNeverEndsALineOfTheAddressBeforeADotOrOnAHyphen() = assertLineEnds(instanceName())

    @Test
    fun theQuietInstanceLineNeverEndsALineOfTheAddressBeforeADotOrOnAHyphen() = assertLineEnds(quietInstance())

    @Test
    fun anAddressInsideASentenceNeverEndsALineBeforeADotOrOnAHyphen() = assertLineEnds(sentence())

    @Test
    fun anItemsWebsiteNeverEndsALineBeforeADotOrOnAHyphenAndItsPasswordCarriesNoMarks() {
        val faults = ArrayList<String>()
        val showWords = UiText.ph(Placeholder.ITEM_REVEAL).shown()
        val website = Place("the item's website", LOOKALIKE, LOOKALIKE) {}
        for (width in WIDTHS) {
            val api = FakeScenes.desktopAt(FakeScene.VAULTS)
            val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
            val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
            c.seed(vault, ItemDoc(type = "login", name = ITEM_NAME, login = LoginData(username = USERNAME, password = PASSWORD, uris = listOf(LOOKALIKE))))
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
            val w = Window(width, HEIGHT) { VaultItemsSection(m) }
            try {
                if (!w.press(ITEM_NAME)) {
                    faults += "at $width px: no row named $ITEM_NAME opens: ${w.drawnLines()}"
                    continue
                }
                faults += lineEndFaultsOf(w, website, width)
                w.save("item-website-${width}px")
                if (w.press(showWords) && api.snapshot.ask is AskState.Asking) {
                    api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
                    w.frames()
                }
                val pw = w.drawnAs(PASSWORD)
                when {
                    pw == null -> faults += "at $width px: the password is not drawn after Show: ${w.drawnLines()}"
                    pw.second.layoutInput.text.text != PASSWORD ->
                        faults += "at $width px: the password is drawn as ${shown(pw.second.layoutInput.text.text)}, with marks in it"
                }
            } finally {
                w.close()
            }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    @Test
    fun eachAddressIsSpokenAsItIsHeldWithNoDescriptionAdded() {
        val faults = ArrayList<String>()
        for (place in listOf(gate(), instanceName(), quietInstance(), sentence())) {
            val w = Window(WIDTHS.first(), HEIGHT, place.content)
            try {
                val hit = w.drawnAs(place.raw)
                if (hit == null) {
                    faults += "${place.where}: nothing drawn reads ${place.raw}: ${w.drawnLines()}"
                    continue
                }
                val (n, l) = hit
                val spoken = text(n)
                if (spoken != place.raw) faults += "${place.where}: spoken as ${shown(spoken)}, not as held"
                if (l.layoutInput.text.text.bare() != place.raw) faults += "${place.where}: the drawn text less its marks is not the value"
                val described = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                if (described.isNotEmpty()) faults += "${place.where}: a description was added: $described"
            } finally {
                w.close()
            }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    @Test
    fun aBreakJustBeforeADotIsSeenByTheLineEndCheck() {
        val drawn = beforeDot(LOOKALIKE)
        assertEquals(LOOKALIKE, drawn.bare(), "the contrast breaker adds marks only")
        val faults = ArrayList<String>()
        for (width in WIDTHS) {
            val w = Window(width, HEIGHT) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (size in CONTRAST_SIZES) {
                        Text(drawn, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontSize = size.sp))
                    }
                }
            }
            try {
                val layouts = w.drawn().map { it.second }.filter { it.layoutInput.text.text == drawn }
                val looks = layouts.filter { l -> linesOf(l).any { it.bare() == COMPLETE_LOOKING } }
                if (looks.isEmpty()) faults += "at $width px no size drew a line that reads $COMPLETE_LOOKING: ${layouts.map { l -> linesOf(l).map(::shown) }}"
                for (l in looks) {
                    if (lineEndFaults(l, 0, LOOKALIKE.length).isEmpty()) faults += "at $width px the check passes ${linesOf(l).map(::shown)}"
                }
            } finally {
                w.close()
            }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    private fun assertLineEnds(place: Place) {
        val faults = ArrayList<String>()
        for (width in WIDTHS) {
            val w = Window(width, HEIGHT, place.content)
            try {
                faults += lineEndFaultsOf(w, place, width)
                w.save("${place.where.removePrefix("the ").removePrefix("a ").replace(' ', '-')}-${width}px")
            } finally {
                w.close()
            }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    private fun lineEndFaultsOf(w: Window, place: Place, width: Int): List<String> {
        val l = w.drawnAs(place.raw)?.second ?: return listOf("${place.where} at $width px: nothing drawn reads ${place.raw}: ${w.drawnLines()}")
        val from = l.layoutInput.text.text.bare().indexOf(place.address)
        if (from < 0) return listOf("${place.where} at $width px: the address is not drawn whole")
        return lineEndFaults(l, from, from + place.address.length).map { "${place.where} at $width px: $it; drawn lines ${linesOf(l).map(::shown)}" }
    }

    private fun gate(): Place {
        val screen = assertIs<EntryScreen.TrustGate>(FakeScenes.desktopAt(FakeScene.GATE_DEVICE_LINK).snapshot.entry, "the trust gate is on show")
        val prompt = rebuilt(screen.prompt, "origin" to LOOKALIKE)
        return Place("the trust gate", LOOKALIKE, LOOKALIKE) { TrustGateBody(prompt) }
    }

    private fun lookalikeLabel() =
        rebuilt(assertNotNull(FakeScenes.desktopAt(FakeScene.VAULTS).snapshot.instance, "a signed-in snapshot has its server").label, "origin" to LOOKALIKE)

    private fun instanceName(): Place {
        val label = lookalikeLabel()
        return Place("the instance name", LOOKALIKE, LOOKALIKE) { InstanceName(label) }
    }

    private fun quietInstance(): Place {
        val label = lookalikeLabel()
        return Place("the quiet instance line", LOOKALIKE, LOOKALIKE) { QuietInstance(label) }
    }

    private fun sentence(): Place = Place("a sentence", SENTENCE, LOOKALIKE_PATH) { Say(UiText.Plain(SENTENCE)) }

    private companion object {
        /** A zero-width space: a place a line may break. */
        val Z = Char(0x200B)

        /** A word joiner: no line breaks on either side of it. */
        val J = Char(0x2060)

        /** A lookalike: its host starts with a whole other address, and one of its labels holds a "-". */
        const val LOOKALIKE = "https://andvari-pass.com.evil.example"
        const val LOOKALIKE_PATH = "$LOOKALIKE/login"
        const val SENTENCE = "Sign in at $LOOKALIKE_PATH now"
        const val COMPLETE_LOOKING = "https://andvari-pass.com"
        const val ITEM_NAME = "Aaa lookalike"
        const val USERNAME = "me"
        const val PASSWORD = "andvari-pass.com/x"
        const val HEIGHT = 2000
        val WIDTHS = listOf(300, 380, 480)
        val CONTRAST_SIZES = 8..48

        /** Where the pictures of the lookalike go: `<case>-<width>px.png`, light theme. */
        val PICTURES = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "address-breaks")

        /** Each shared address and how it is drawn: a scheme, a path, a package, a bare host, a trailing "/". */
        val VECTORS: List<Pair<String, String>> = listOf(
            LOOKALIKE to "https://" + Z + "andvari-" + J + "pass." + Z + "com." + Z + "evil." + Z + "example",
            "https://vault.andvaripass.com/l" to "https://" + Z + "vault." + Z + "andvaripass." + Z + "com/" + Z + "l",
            "com.andvari-pass.app" to "com." + Z + "andvari-" + J + "pass." + Z + "app",
            "vault.example.org" to "vault." + Z + "example." + Z + "org",
            "https://a.example/" to "https://" + Z + "a." + Z + "example/",
        )

        fun String.bare(): String = filterNot { it == Z || it == J }

        fun shown(s: String): String = s.replace(Z.toString(), "<ZWSP>").replace(J.toString(), "<WJ>")

        fun text(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

        fun linesOf(l: TextLayoutResult): List<String> {
            val d = l.layoutInput.text.text
            return (0 until l.lineCount).map { d.substring(l.getLineStart(it), l.getLineEnd(it)) }
        }

        /**
         * Each line of [l] but the last whose end falls inside the address (the text less its marks, [from] until [to]):
         * the address's part of that line ends with "/" or ".", or holds neither (a part too long to break anywhere); it
         * never ends with "-", and the next character is never a ".".
         */
        fun lineEndFaults(l: TextLayoutResult, from: Int, to: Int): List<String> {
            val all = l.layoutInput.text.text.bare()
            val lines = linesOf(l).map { it.bare() }
            val faults = ArrayList<String>()
            var start = 0
            for ((i, line) in lines.withIndex()) {
                val end = start + line.length
                if (i < lines.size - 1 && end > from && end < to) {
                    val part = line.substring(maxOf(from - start, 0))
                    val wholePart = part.none { it == '/' || it == '.' }
                    if (part.endsWith("-")) faults += "line $i ends with a hyphen: $part"
                    else if (!part.endsWith("/") && !part.endsWith(".") && !wholePart) faults += "line $i ends inside a label: $part"
                    if (all.getOrNull(end) == '.') faults += "line $i ends just before a dot: $part"
                }
                start = end
            }
            return faults
        }

        /** The rule's own breaker: a break right after "://", after each later "/" or "." but the last character, a joiner after each "-". */
        fun canonical(value: String): String {
            val at = value.indexOf("://")
            val s = if (at < 0) 0 else at + 3
            val out = StringBuilder(value.substring(0, s))
            if (s > 0) out.append(Z)
            for (i in s until value.length) {
                out.append(value[i])
                if ((value[i] == '/' || value[i] == '.') && i != value.length - 1) out.append(Z)
                if (value[i] == '-') out.append(J)
            }
            return out.toString()
        }

        /** The breaker this rule forbids: a break just BEFORE each "." and "/" after the scheme, and no joiner. */
        fun beforeDot(value: String): String {
            val at = value.indexOf("://")
            val s = if (at < 0) 0 else at + 3
            val out = StringBuilder(value.substring(0, s))
            for (i in s until value.length) {
                if (value[i] == '.' || value[i] == '/') out.append(Z)
                out.append(value[i])
            }
            return out.toString()
        }
    }
}
