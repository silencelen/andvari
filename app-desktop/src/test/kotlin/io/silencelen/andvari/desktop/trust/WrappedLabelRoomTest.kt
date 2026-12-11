package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A field whose label wraps keeps the label clear of what stands above it, as a one-line label is, in a narrow window:
 * the card editor reached as a person reaches it (the card's row, then Edit), and two of the shared fields stacked at
 * the width the expiry month's field has there. A field whose label is one line keeps its place exactly as before,
 * except beside a taller one in a row of fields: there the boxes share one top edge.
 *
 * Every run also draws the card editor at 360 × 640, light and dark, to
 * `app-desktop/build/desktop-screens/wrapped-label/editor-edit-card-<theme>-360x640.png`.
 */
class WrappedLabelRoomTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "wrapped-label")

    /**
     * A text field as drawn: its label's words and edges, its own place's top and its box's bottom, and its left edge and
     * width, in pixels.
     */
    private class Drawn(val label: String, val labelTop: Float, val labelHeight: Float, val top: Float, val bottom: Float, val left: Float = 0f, val width: Float = 0f)

    /** A window of [width] × [height] pixels at density 1, with a way to read what it shows and to press it. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(val width: Int, val height: Int, content: @Composable () -> Unit) {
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
            scene.setContent(content)
            frames()
        }

        fun frames() = repeat(4) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        fun png(file: File) {
            file.parentFile.mkdirs()
            file.writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        }

        /** Presses the control whose words hold [words], as a click does. */
        fun press(words: String) {
            val node = owners.toList().flatMap { o -> all(o.rootSemanticsNode) }
                .firstOrNull { n -> n.config.getOrNull(SemanticsActions.OnClick) != null && n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { words in it.text } }
            assertNotNull(assertNotNull(node, "a control with \"$words\"").config[SemanticsActions.OnClick].action).invoke()
            frames()
        }

        fun fields(): List<Drawn> = owners.toList().flatMap { fieldsUnder(it.unmergedRootSemanticsNode) }.sortedBy { it.top }

        /**
         * The lowest row of ink inside [f]'s box, 6 px clear of its border: for a value of digits, the line they stand
         * on. Read from the bottom up, so a label reaching into the box from its top edge is never the answer.
         */
        fun inkBottom(f: Drawn): Int {
            val bmp = Bitmap.makeFromImage(surface.makeImageSnapshot())
            val x0 = f.left.toInt() + 6
            val x1 = (f.left + f.width).toInt() - 6
            val y1 = f.bottom.toInt() - 6
            val paper = bmp.getColor(x1, y1)
            fun ink(c: Int) = listOf(16, 8, 0).sumOf { s -> abs((c shr s and 0xff) - (paper shr s and 0xff)) } > 120
            return assertNotNull((y1 downTo f.top.toInt()).firstOrNull { y -> (x0..x1).any { x -> ink(bmp.getColor(x, y)) } }, "ink in \"${f.label}\"'s box")
        }

        fun close() = scene.close()
    }

    @Test
    fun inANarrowWindowTheExpiryMonthAndYearBoxesShareOneTopEdgeAndTheWrappedLabelClearsTheCardNumber() {
        for (theme in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val api = FakeScenes.desktopAt(FakeScene.VAULTS)
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
            val c = assertNotNull(m.content.value, "the vault is open")
            val v = c.vaultsForNewItems().first { it.personal }.vaultId
            assertEquals(ActionResult.Ok, runBlocking { c.saveCard(null, CardInput("Everyday card", "Ada Lovelace", "4111111111111111", "07", "31", "123", "94110", "", false), v) })
            val w = Window(360, 640) { AndvariDesktopTheme(theme) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(m, null, "log") } } } }
            try {
                w.press("Everyday card")
                w.press(UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown())
                // Drawn before the checks, so a run that fails them still leaves the picture to look at.
                w.png(File(outDir, "editor-edit-card-${theme.name.lowercase()}-360x640.png"))
                val fields = w.fields()
                fun field(p: Placeholder) = UiText.ph(p).shown().let { words -> assertNotNull(fields.firstOrNull { it.label.startsWith(words) }, "a field labelled $words among ${fields.map { it.label }}") }
                val month = field(Placeholder.ITEM_EXP_MONTH)
                val year = field(Placeholder.ITEM_EXP_YEAR)
                val number = field(Placeholder.ITEM_CARD_NUMBER)
                val holder = field(Placeholder.ITEM_CARDHOLDER)
                println("wrapped in the card editor at 360 px: " + fields.filter { it.labelHeight > year.labelHeight * 1.5f }.joinToString { "${it.label} (${(it.labelHeight / year.labelHeight).toInt()} lines)" })
                assertTrue(month.labelHeight > year.labelHeight * 1.5f, "the expiry month's label wraps here: ${month.labelHeight} px against ${year.labelHeight} px")
                assertTrue(month.labelTop >= number.bottom, "the month's label (top ${month.labelTop}) does not reach the card number's box (bottom ${number.bottom})")
                // Side by side, the two boxes share one top edge: the month's taller label sets the room, and the
                // year's box moves down to match. Both values stand on one line.
                assertTrue(abs(month.top - year.top) <= 0.5f, "the month's box (top ${month.top}) and the year's (top ${year.top}) share one top edge")
                assertTrue(abs(month.bottom - year.bottom) <= 0.5f, "the month's box (bottom ${month.bottom}) and the year's (bottom ${year.bottom}) end on one line")
                assertEquals(w.inkBottom(month), w.inkBottom(year), "the month's value and the year's stand on one line")
                // The year's one-line label still sits on its own box's edge, as any one-line label does.
                assertTrue(abs((year.labelTop - year.top) - (holder.labelTop - holder.top)) <= 0.5f, "the year's label sits on its box's edge: ${year.labelTop - year.top} against ${holder.labelTop - holder.top}")
                // One-line labels above: their fields keep their places, the fields' own spacing (4 each) apart.
                assertTrue(abs(number.top - holder.bottom - 8f) <= 0.5f, "the card number's field keeps its place: ${number.top - holder.bottom}")
                assertTrue(year.top - number.bottom >= 8f + CARD_WARNING_SLOT.value - 0.5f, "the year's field stays under the number's warning slot: ${year.top - number.bottom}")
                // The row's top is exact: under the number's warning slot, the fields' own spacing (4 each), then the
                // month's room once: half of its label's height past one line, rounded up, as labelRoom adds it.
                val room = ceil((month.labelHeight - holder.labelHeight) / 2f)
                val rowTop = number.bottom + 8f + CARD_WARNING_SLOT.value + room
                fun atRowTop(top: Float) = abs(top - rowTop) <= 0.5f
                assertTrue(atRowTop(year.top), "the year's field stands ${year.top - number.bottom} px under the number's box: 8 + ${CARD_WARNING_SLOT.value} + the month's room $room")
                assertTrue(atRowTop(month.top), "the month's field stands ${month.top - number.bottom} px under the number's box: 8 + ${CARD_WARNING_SLOT.value} + the month's room $room")
                // The same check refuses a row whose room is counted twice: a stand-in top one room lower.
                assertTrue(room >= 1f && !atRowTop(year.top + room), "a room of $room px counted twice is caught")
            } finally {
                w.close()
            }
        }
    }

    @Test
    fun aWrappedLabelStandsAsClearOfTheFieldAboveAsAOneLineLabelDoes() {
        // Three fields at the width the expiry month's field has in a 360 px window: one-line, one-line, wrapped.
        val w = Window(400, 600) {
            AndvariDesktopTheme(ThemeMode.Light) {
                Surface {
                    Column(Modifier.width(160.dp)) {
                        Field(UiText.ph(Placeholder.ITEM_EXP_YEAR), "31") {}
                        Field(UiText.ph(Placeholder.ITEM_NAME), "Everyday card") {}
                        Field(UiText.ph(Placeholder.ITEM_EXP_MONTH), "07") {}
                    }
                }
            }
        }
        try {
            val (year, name, month) = w.fields().also { assertEquals(3, it.size, "three fields: ${it.map { f -> f.label }}") }
            assertTrue(name.labelHeight < year.labelHeight * 1.5f, "the name's label is one line here")
            assertTrue(month.labelHeight > year.labelHeight * 1.5f, "the expiry month's label wraps here")
            val oneLineClear = name.labelTop - year.bottom
            assertTrue(abs(name.top - year.bottom - 8f) <= 0.5f, "a one-line label's field keeps its place: ${name.top - year.bottom}")
            assertTrue(
                month.labelTop >= name.bottom + oneLineClear - 1f,
                "the wrapped label stands ${month.labelTop - name.bottom} px under the field above; a one-line label stands $oneLineClear px",
            )
        } finally {
            w.close()
        }
    }

    /**
     * Every label the app gives a shared field, each in the field that carries it, under a one-line field: at the width
     * a field has in a 360 px window (the page's 16 at each side) and at the width of one of two fields side by side
     * there. Each stands as clear of the field above as the first one-line label does.
     */
    @Test
    fun everyLabelOfASharedFieldStandsClearInANarrowWindow() {
        val plain = listOf(
            Placeholder.ITEM_USERNAME, Placeholder.ITEM_ADDRESS, Placeholder.ITEM_CARDHOLDER, Placeholder.ITEM_EXP_MONTH, Placeholder.ITEM_EXP_YEAR,
            Placeholder.ITEM_POSTAL_CODE, Placeholder.ITEM_NOTES, Placeholder.CODE_FIELD, Placeholder.COMPARE_THEIR_CODE, Placeholder.DELETION_TYPE_EMAIL,
            Placeholder.DISPLAY_NAME_FIELD, Placeholder.EMAIL_FIELD, Placeholder.KIT_GROUPS_FIELD, Placeholder.KIT_TEXT_FIELD, Placeholder.LINK_FIELD,
            Placeholder.LINK_NAME_FIELD, Placeholder.OP_CARD_NAME, Placeholder.OP_CARD_ORIGIN, Placeholder.OP_FULFIL_ANSWER,
            Placeholder.OP_POLICY_ACCESS_TTL, Placeholder.OP_POLICY_ATTACHMENT, Placeholder.OP_POLICY_AUTO_LOCK, Placeholder.OP_POLICY_CAP,
            Placeholder.OP_POLICY_CLIPBOARD, Placeholder.OP_POLICY_ITEM_ATTACHMENTS, Placeholder.OP_POLICY_KDF_MEM, Placeholder.OP_POLICY_KDF_OPS,
            Placeholder.OP_POLICY_REFRESH_TTL, Placeholder.OP_QUOTA_BYTES, Placeholder.OP_QUOTA_BYTES_DEFAULT, Placeholder.OP_QUOTA_ITEMS,
            Placeholder.OP_QUOTA_ITEMS_DEFAULT, Placeholder.OP_QUOTA_LINKS, Placeholder.OP_QUOTA_LINKS_DEFAULT, Placeholder.OP_QUOTA_VAULTS,
            Placeholder.OP_QUOTA_VAULTS_DEFAULT, Placeholder.OP_RECOVERY_FP, Placeholder.OP_ROTATION_STATEMENT, Placeholder.OP_STEP_SERVER_ADDRESS,
            Placeholder.SERVER_ADDRESS_FIELD, Placeholder.TWO_STEP_CODE_FIELD, Placeholder.VAULT_NAME_FIELD, Placeholder.KIT_GROUP_FIELD,
        )
        val masked = listOf(
            Placeholder.ASK_PASSWORD_FIELD, Placeholder.EXPORT_PASSPHRASE, Placeholder.EXPORT_PASSPHRASE_AGAIN, Placeholder.ITEM_CARD_CODE,
            Placeholder.ITEM_PASSWORD, Placeholder.ITEM_TOTP, Placeholder.NEW_PASSWORD_AGAIN_FIELD, Placeholder.NEW_PASSWORD_FIELD,
            Placeholder.PASSWORD_FIELD, Placeholder.ITEM_CARD_NUMBER,
        )
        for (width in listOf(328, 160)) {
            val w = Window(400, 6000) {
                AndvariDesktopTheme(ThemeMode.Light) {
                    Surface {
                        Column(Modifier.width(width.dp)) {
                            Field(UiText.ph(Placeholder.ITEM_NAME), "a") {}
                            for (p in plain) Field(UiText.ph(p), "a") {}
                            for (p in masked) SecretField(UiText.ph(p), "a") {}
                        }
                    }
                }
            }
            try {
                val fields = w.fields()
                assertEquals(1 + plain.size + masked.size, fields.size, "every field drawn: ${fields.map { it.label }}")
                val oneLine = fields.first().labelHeight
                println("wrapped at $width px: " + fields.filter { it.labelHeight > oneLine * 1.5f }.joinToString { "${it.label} (${(it.labelHeight / oneLine).toInt()} lines)" })
                val clear = fields[1].labelTop - fields[0].bottom
                assertTrue(abs(fields[1].top - fields[0].bottom - 8f) <= 0.5f, "a one-line label's field keeps its place")
                for ((above, f) in fields.zipWithNext()) {
                    assertTrue(f.labelTop >= above.bottom + clear - 1f, "\"${f.label}\" stands ${f.labelTop - above.bottom} px under \"${above.label}\"'s box at $width px; a one-line label stands $clear px")
                }
            } finally {
                w.close()
            }
        }
    }

    private companion object {
        fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        fun words(n: SemanticsNode): String? = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }

        fun labelOf(n: SemanticsNode): SemanticsNode? = n.children.firstNotNullOfOrNull { c -> if (words(c) != null) c else labelOf(c) }

        /** Every text field under [n], each with the first line of text inside it (its label). */
        fun fieldsUnder(n: SemanticsNode): List<Drawn> {
            if (n.config.getOrNull(SemanticsProperties.EditableText) != null) {
                val label = labelOf(n) ?: return emptyList()
                return listOf(Drawn(assertNotNull(words(label)), label.positionInRoot.y, label.size.height.toFloat(), n.positionInRoot.y, n.positionInRoot.y + n.size.height, n.positionInRoot.x, n.size.width.toFloat()))
            }
            return n.children.flatMap { fieldsUnder(it) }
        }
    }
}
