package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.client.ItemCheck
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The vault list's login rows stay quiet: a row keeps its name and its second line and draws no health line. A login
 * whose password is in a breach, weak or reused carries one small dot at the row's right edge, in the error colour,
 * that a screen reader hears as "Password: " and the cases that apply (breach, weak, reused, in that order). A login
 * with none of them has no dot. The item's own view keeps its full health line.
 *
 * The whole signed-in window is drawn over a believable vault from the fake app interface (no server): the demo
 * vault's logins, plus a login whose password only a breach check finds and two that share a weak breached password.
 */
class QuietRowsTest {
    private companion object {
        const val WIDTH = 1600
        const val HEIGHT = 2400
        const val EMAIL = "jordan@example.com"
        const val HOME = "Home"
        const val MASTER = "a made-up master password for the test"
        const val DAY = 86_400_000L

        /** Amazon and Spotify share it: a reused pair. */
        const val SHARED = "Demo-Shared-Pinecone-Harbor-24"

        /** Strong and unique; only the breach check marks it. */
        const val BREACHED_ONLY = "Demo-Forum-Velvet-Comet-62"

        /** Weak, shared by two logins, and in the breach corpus. */
        const val ALL_THREE = "password1"

        val HEALTH_WORDS = listOf("Password strength", "Also used by", "Seen in", "Last used")

        /** The vault as the demo pictures hold it, with the extra logins above, synced once and breach-checked. */
        fun seed(api: FakeDesktopAppApi): FakeVaultContent {
            val me = api.script.publicInstance.addAccount(EMAIL, MASTER)
            me.nameHere = "Jordan"
            val alex = me.addContact("Alex", compared = true)
            val sam = me.addContact("Sam", compared = true)
            val home = me.addVault(HOME, RoleInVault.OWNER)
            home.addMember("Alex", RoleInVault.WRITER, alex)
            home.addMember("Sam", RoleInVault.READER, sam)
            home.itemCount = 3
            api.script.signedInAs(me)
            val c = requireNotNull(api.fakeContent) { "the vault did not open" }
            c.addSharedVault(home.vaultId, HOME, VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED, FakeVaultContent.Owner.Me)
            val personal = FakeVaultContent.PERSONAL_VAULT_ID
            val now = 1_800_000_000_000L

            fun login(vault: String, name: String, user: String, password: String, uri: String, changedDaysAgo: Int, checkedDaysAgo: Int?) {
                val check = checkedDaysAgo?.let { ItemCheck(at = now - it * DAY, result = "ok", okAt = now - it * DAY) }
                val id = c.seed(vault, ItemDoc(type = "login", name = name, favorite = false, login =LoginData(username = user, password = password, uris = listOf(uri)), check = check))
                c.setUpdatedAt(id, now - changedDaysAgo * DAY)
            }
            login(personal, "Google", EMAIL, "Demo-Google-Lantern-Quartz-58", "https://accounts.google.com", 210, 14)
            login(personal, "Amazon", EMAIL, SHARED, "https://www.amazon.com", 720, 430)
            login(personal, "Spotify", EMAIL, SHARED, "https://accounts.spotify.com", 500, 250)
            login(personal, "GitHub", "jordan-example", "Demo-GitHub-Copper-Meadow-71", "https://github.com", 95, 21)
            login(personal, "PayPal", EMAIL, "paypal123", "https://www.paypal.com", 900, null)
            login(personal, "Forum", "jordan-example", BREACHED_ONLY, "https://forum.example.com", 200, 30)
            login(personal, "Router", "admin", ALL_THREE, "https://router.example.com", 800, null)
            login(personal, "Printer", "admin", ALL_THREE, "https://printer.example.com", 800, null)
            login(home.vaultId, "Netflix", "home@example.com", "Demo-Home-Movie-Night-33", "https://www.netflix.com", 300, 40)
            login(home.vaultId, "Disney+", "home@example.com", "Demo-Home-Castle-Rocket-19", "https://www.disneyplus.com", 160, 33)
            fun ok(r: ActionResult) = check(r == ActionResult.Ok) { "the fake refused: $r" }
            runBlocking {
                ok(c.saveCard(null, CardInput("Everyday Visa", "Jordan", "4242424242424242", "08", "29", "", "", "", false), personal))
                ok(c.saveNote(null, NoteInput("Home Wi-Fi", "Network: JordanHome-Demo", false), personal))
                ok(c.saveNote(null, NoteInput("Alarm code", "Demo code: 0000 (not a real code)", false), home.vaultId))
            }
            ok(runBlocking { c.syncQuietly() })
            c.addBreachedPassword(BREACHED_ONLY)
            c.addBreachedPassword(ALL_THREE)
            runBlocking {
                c.openHealth()
                ok(c.checkBreaches())
            }
            // The check keeps its verdicts for this unlock; the window opens on the list, not on the Health page.
            c.closeHealth()
            return c
        }

        fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        fun inside(a: Rect, b: Rect) = a.left >= b.left - 0.5f && a.right <= b.right + 0.5f && a.top >= b.top - 0.5f && a.bottom <= b.bottom + 0.5f

        fun close(a: Color, b: Color) = abs(a.red - b.red) <= 3f / 255f && abs(a.green - b.green) <= 3f / 255f && abs(a.blue - b.blue) <= 3f / 255f
    }

    /** The signed-in window over the vault above, drawn at 1 px per dp, with the window's size given to its platform. */
    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private class Window(mode: ThemeMode, val width: Int = WIDTH, val height: Int = HEIGHT) : AutoCloseable {
        val api = FakeDesktopAppApi()
        val c: FakeVaultContent = seed(api)
        private val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        private val owners = LinkedHashSet<SemanticsOwner>()
        var error: Color = Color.Unspecified
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val windowInfo: WindowInfo = object : WindowInfo {
                override val isWindowFocused: Boolean = true

                @ExperimentalComposeUiApi
                override val containerSize: IntSize = IntSize(width, height)
            }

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
                AndvariDesktopTheme(mode) {
                    error = MaterialTheme.colorScheme.error
                    Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } }
                }
            }
            frames()
        }

        fun frames() = repeat(4) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

        fun texts(): List<String> = nodes(merged = false)
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < height && b.bottom > 0f } }
            .mapNotNull { textOf(it) }

        fun settle(what: String, ready: (List<String>) -> Boolean) = Settle.screen(what, ::frames, { texts() }, { scene.hasInvalidations() }, ready)

        /** The list row (the clickable card) that shows [name] as its name. */
        fun row(name: String): SemanticsNode = nodes(merged = true)
            .firstOrNull { n -> n.config.getOrNull(SemanticsActions.OnClick) != null && n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }
            ?: fail("no list row named $name; the window shows ${texts()}")

        /** Every node inside [row] whose description starts "Password:", with that description. */
        fun described(row: SemanticsNode): List<Pair<SemanticsNode, String>> = nodes(merged = false)
            .filter { inside(it.boundsInRoot, row.boundsInRoot) }
            .flatMap { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map { n to it } }
            .filter { it.second.startsWith("Password:") }

        /** The text nodes inside [row]. */
        fun textNodesIn(row: SemanticsNode): List<SemanticsNode> = nodes(merged = false)
            .filter { inside(it.boundsInRoot, row.boundsInRoot) && textOf(it) != null }

        /** What the dot should say for the login named [name], from the fake's own health values; null for none. */
        fun spoken(name: String): String? {
            val id = c.state.items.first { it.name == name }.itemId
            val h = c.itemHealth()[id] ?: return null
            val parts = listOfNotNull("seen in a breach".takeIf { (h.breaches ?: 0L) > 0L }, "weak".takeIf { h.weak }, "reused".takeIf { h.reused > 0 })
            return if (parts.isEmpty()) null else "Password: " + parts.joinToString(", ")
        }

        fun values(name: String): String {
            val h = c.itemHealth()[c.state.items.first { it.name == name }.itemId] ?: return "$name: no health line"
            return "$name: strength ${h.strength}, weak ${h.weak}, reused ${h.reused}, breaches ${h.breaches}"
        }

        fun pixel(x: Int, y: Int): Color = surface.makeImageSnapshot().toComposeImageBitmap().toPixelMap()[x, y]

        /** The window as drawn, saved as a PNG to [file]. */
        fun savePng(file: File) {
            file.parentFile.mkdirs()
            val data = assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG), "the picture of the window encodes")
            file.writeBytes(data.bytes)
        }

        override fun close() = scene.close()
    }

    @Test
    fun noListRowDrawsTheHealthLine() = Window(ThemeMode.Dark).use { w ->
        w.row("PayPal")
        w.row("Amazon")
        val merged = w.nodes(merged = true)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            .filter { t -> HEALTH_WORDS.any { it in t } }
        val unmerged = w.nodes(merged = false).mapNotNull { textOf(it) }.filter { t -> HEALTH_WORDS.any { it in t } }
        assertTrue(merged.isEmpty() && unmerged.isEmpty(), "health words drawn on the list: merged rows $merged; unmerged nodes $unmerged")
    }

    @Test
    fun aWeakLoginsRowHasOneDotThatSaysSo() = Window(ThemeMode.Dark).use { w ->
        val want = assertNotNull(w.spoken("PayPal"), "the fake gives PayPal no case: ${w.values("PayPal")}")
        assertTrue("weak" in want, "the fake does not count PayPal weak: ${w.values("PayPal")}")
        val found = w.described(w.row("PayPal")).map { it.second }
        assertTrue(found == listOf(want), "PayPal's row (${w.values("PayPal")}): wanted one node described \"$want\", found $found")
    }

    @Test
    fun aReusedLoginsDotSaysReused() = Window(ThemeMode.Dark).use { w ->
        val want = assertNotNull(w.spoken("Amazon"), "the fake gives Amazon no case: ${w.values("Amazon")}")
        assertTrue("reused" in want, "the fake does not count Amazon reused: ${w.values("Amazon")}")
        val found = w.described(w.row("Amazon")).map { it.second }
        assertTrue(found == listOf(want), "Amazon's row (${w.values("Amazon")}): wanted one node described \"$want\", found $found")
    }

    @Test
    fun aBreachedLoginsDotSaysTheBreachFirst() = Window(ThemeMode.Dark).use { w ->
        val want = assertNotNull(w.spoken("Forum"), "the fake gives Forum no case: ${w.values("Forum")}")
        assertEquals("Password: seen in a breach", want, "the fake's values for Forum: ${w.values("Forum")}")
        val found = w.described(w.row("Forum")).map { it.second }
        assertTrue(found.size == 1 && found.single().startsWith("Password: seen in a breach"), "Forum's row (${w.values("Forum")}): wanted one node described \"$want\", found $found")
    }

    @Test
    fun aLoginWithAllThreeSaysAllThreeInOrder() = Window(ThemeMode.Dark).use { w ->
        val want = "Password: seen in a breach, weak, reused"
        assertEquals(want, w.spoken("Router"), "the fake's values for Router: ${w.values("Router")}")
        val found = w.described(w.row("Router")).map { it.second }
        assertTrue(found == listOf(want), "Router's row (${w.values("Router")}): wanted one node described \"$want\", found $found")
    }

    @Test
    fun aLoginWithNoneHasNoDot() = Window(ThemeMode.Dark).use { w ->
        assertNull(w.spoken("Google"), "the fake gives Google a case: ${w.values("Google")}")
        val found = w.described(w.row("Google")).map { it.second }
        assertTrue(found.isEmpty(), "Google's row (${w.values("Google")}): wanted no node described \"Password: ...\", found $found")
        // The same reading finds the dot where there is one, so the empty answer above is not a blind one.
        val control = w.described(w.row("PayPal")).map { it.second }
        assertTrue(control.size == 1, "PayPal's row in the same window (${w.values("PayPal")}): wanted one node described \"Password: ...\", found $control")
    }

    @Test
    fun theDotIsEightDpInTheErrorColourAtTheRowsRightEdge() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) Window(mode).use { w ->
            val row = w.row("PayPal")
            val dots = w.described(row)
            assertEquals(1, dots.size, "$mode: PayPal's row has ${dots.size} nodes described \"Password: ...\": ${dots.map { it.second }}")
            val dot = dots.single().first.boundsInRoot
            val r = row.boundsInRoot
            assertTrue(abs(dot.width - 8f) <= 0.5f && abs(dot.height - 8f) <= 0.5f, "$mode: the dot is ${dot.width} x ${dot.height} px at 1 px per dp")
            val last = assertNotNull(w.textNodesIn(row).maxByOrNull { it.boundsInRoot.right }, "$mode: no text in PayPal's row").boundsInRoot
            assertTrue(dot.left >= last.right, "$mode: the dot (left ${dot.left}) is not to the right of the row's last text (right ${last.right})")
            val gap = r.right - dot.right
            assertTrue(gap >= 0f && gap <= 15f, "$mode: the dot's right edge ${dot.right} is $gap px from the row's right edge ${r.right}, not within its padding")
            assertTrue(abs(dot.center.y - r.center.y) <= 1f, "$mode: the dot's centre ${dot.center.y}, the row's ${r.center.y}")
            val px = w.pixel(dot.center.x.toInt(), dot.center.y.toInt())
            assertTrue(close(px, w.error), "$mode: the dot's centre pixel is $px, the theme's error colour ${w.error}")
        }
    }

    @Test
    fun theItemsOwnViewKeepsItsHealthLine() = Window(ThemeMode.Dark, width = 900).use { w ->
        assertNotNull(w.row("PayPal").config[SemanticsActions.OnClick].action).invoke()
        val back = UiText.ph(Placeholder.BACK).shown()
        w.settle("PayPal open in place of the list") { back in it && "PayPal" in it && "Amazon" !in it }
        val shown = w.texts()
        assertTrue(shown.any { it.startsWith("Password strength") }, "PayPal's own view draws no \"Password strength\" line: $shown")
    }

    @Test
    fun aNotesRowIsItsNameAlone() = Window(ThemeMode.Dark).use { w ->
        val row = w.row("Alarm code")
        val texts = w.textNodesIn(row)
        val name = assertNotNull(texts.firstOrNull { textOf(it) == "Alarm code" }, "Alarm code's row draws its name: ${texts.map { textOf(it) }}").boundsInRoot
        val under = texts.filter { it.boundsInRoot.top >= name.bottom - 1f && abs(it.boundsInRoot.left - name.left) <= 1f }.map { textOf(it) }
        assertTrue(under.isEmpty(), "Alarm code's row draws a line under its name: $under")
    }

    /**
     * Pictures to look at, no assertions of their own: the whole window over the demo vault in one column, in the light
     * and the dark theme, with PayPal (weak), Amazon (reused), Forum (in a breach) and Router (all three) in the list,
     * saved to build/desktop-screens/quiet-rows/<light|dark>-<w>x<h>.png.
     */
    @Test
    fun picturesOfTheListWithItsDotsInBothThemes() {
        val dir = File("build/desktop-screens/quiet-rows")
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) Window(mode, 900, 1800).use { w ->
            w.settle("the list with PayPal, Amazon, Forum and Router in view") { l -> listOf("PayPal", "Amazon", "Forum", "Router").all { it in l } }
            w.savePng(File(dir, "${if (mode == ThemeMode.Dark) "dark" else "light"}-900x1800.png"))
        }
    }

    @Test
    fun theFourWordsAreKeys() {
        val text = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/UiText.kt").readText()
        val keys = listOf("ROW_HEALTH_DOT" to "Password: {0}", "ROW_HEALTH_BREACHED" to "seen in a breach", "ROW_HEALTH_WEAK" to "weak", "ROW_HEALTH_REUSED" to "reused")
        val missing = keys.filter { (key, words) -> !Regex("\\b" + Regex.escape(key) + "\\(\"(?:[^\"\\\\]|\\\\.)*\", words = " + Regex.escape("\"$words\"") + "\\)").containsMatchIn(text) }
        val near = text.lines().filter { "ROW_HEALTH" in it }.map { it.trim() }
        assertTrue(missing.isEmpty(), "UiText.kt lacks ${missing.map { "${it.first} \"${it.second}\"" }}; its ROW_HEALTH lines: $near")
    }
}
