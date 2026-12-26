package io.silencelen.andvari.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * In the light theme a card is the page's lighter surface with a hairline. The theme gives each card its look: in light,
 * the plate is the light surface (FBF8F1, the iPhone's raised and the web's light raised) where it was E9E1CF, barely
 * darker than the page, and the edge is a 1 dp line in the light outlineVariant (E0D8C5); in dark, the plate is
 * Material's filled-card plate and there is no edge, as before. The shared card colours take the theme's plate, every
 * Compose card in the app passes `border = andvariCardEdge()`, and the Password health tiles take the shared plate too.
 * The colour schemes keep their tokens, so the Android and desktop schemes stay the same. Read from the sources, as
 * LightTextColoursTest reads the schemes and CardInkTest finds the cards.
 */
class LightCardsTest {
    private val theme = File("src/main/kotlin/io/silencelen/andvari/app/Theme.kt").readText()
    private val light = theme.substringAfter("private val AndvariLight = lightColorScheme(", "").substringBefore("\n)\n")
    private val dark = theme.substringAfter("private val AndvariDark = darkColorScheme(", "").substringBefore("\n)\n")

    /** The role [name] in [scheme] as `name = value`, without its comment, or a line that says it is not there. */
    private fun role(scheme: String, name: String): String =
        Regex("""(?<!\w)$name\s*=\s*([^,/\n]+)""").find(scheme)?.let { "$name = ${it.groupValues[1].trim()}" }
            ?: "no $name in the scheme"

    @Test
    fun lightCardsAreThePagesLighterSurface() {
        assertTrue(LIGHT_PLATE.containsMatchIn(theme), "the light card look's plate is AndvariLight.surface")
        assertEquals("surface = Color(0xFFFBF8F1)", role(light, "surface"), "AndvariLight's surface, the light card plate")
        assertTrue(PLATE_READ.containsMatchIn(theme), "andvariCardColors takes its container colour from LocalCardLook.current.plate")
    }

    @Test
    fun theSchemesKeepTheirCardTokens() {
        assertEquals("surfaceContainerHighest = Color(0xFF2E2820)", role(dark, "surfaceContainerHighest"), "AndvariDark's filled-card plate")
        assertEquals("outlineVariant = Edge", role(dark, "outlineVariant"), "AndvariDark's outlineVariant")
        assertEquals(
            "surfaceContainerHighest = Color(0xFFE9E1CF)", role(light, "surfaceContainerHighest"),
            "AndvariLight keeps its token, so the Android and desktop schemes stay the same",
        )
    }

    @Test
    fun everyCardHasTheLightHairline() {
        val root = File("src/main/kotlin")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
        val cards = ArrayList<String>()
        val lacking = ArrayList<String>()
        for (f in files) {
            val text = f.readText()
            val name = f.relativeTo(root).path.removePrefix("io/silencelen/andvari/app/")
            for (m in CARD_CALL.findAll(text)) {
                val at = "$name:${lineOf(text, m.range.first)}"
                cards += at
                if (!passes(text, m, EDGE)) lacking += at
            }
        }
        assertTrue(lacking.isEmpty(), "every Compose card passes $EDGE; ${lacking.size} of ${cards.size} do not: $lacking")
        assertTrue(cards.size >= CARDS_WHEN_WRITTEN, "the scan found ${cards.size} cards, fewer than the $CARDS_WHEN_WRITTEN there were: $cards")
    }

    @Test
    fun theHairlineIsLightOnly() {
        assertTrue(EDGE_READ.containsMatchIn(theme), "andvariCardEdge(): BorderStroke? returns LocalCardLook.current.edge")
        assertTrue(LIGHT_LOOK.containsMatchIn(theme), "the light card look: AndvariLight.surface, BorderStroke(1.dp, AndvariLight.outlineVariant)")
        assertTrue(DARK_LOOK.containsMatchIn(theme), "the dark card look: Color.Unspecified (Material's plate), no edge")
        val provider = theme.substringAfter("fun AndvariTheme(", "").substringBefore("\n}\n")
        assertTrue(LOOK_PROVIDED.containsMatchIn(provider), "AndvariTheme provides LocalCardLook: DarkCardLook when dark, LightCardLook when light")
        assertEquals("outlineVariant = Color(0xFFE0D8C5)", role(light, "outlineVariant"), "AndvariLight's outlineVariant, the hairline's colour")
    }

    @Test
    fun theHealthTilesTakeTheSharedPlate() {
        val text = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultHealthScreens.kt").readText()
        val found = CARD_CALL.findAll(text).toList()
        assertEquals(1, found.size, "VaultHealthScreens.kt draws one card, the health tiles")
        assertTrue(passes(text, found[0], SHARED_PLATE), "the health tiles card passes $SHARED_PLATE")
    }

    private companion object {
        /** CardInkTest's Material card call: filled, elevated or outlined, short or full name; `FillRow.Card(` is not one. */
        val CARD_CALL = Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?(Outlined|Elevated)?Card\s*[({]""")

        /** The Compose cards in app-android/src/main/kotlin when this test was written; a scan that finds fewer is broken. */
        const val CARDS_WHEN_WRITTEN = 22

        /** The argument that gives a card its edge. */
        const val EDGE = "border = andvariCardEdge()"

        /** The argument that gives a card the shared colours. */
        const val SHARED_PLATE = "colors = andvariCardColors()"

        private const val BORDER = """(?:androidx\.compose\.foundation\.)?BorderStroke"""

        /** The light card look, up to its plate: the light surface. */
        val LIGHT_PLATE = Regex("""LightCardLook(?:\s*:\s*CardLook)?\s*=\s*CardLook\(\s*(?:plate\s*=\s*)?AndvariLight\.surface\s*,""")

        /** The whole light card look: the light surface and a 1 dp line in the light outlineVariant. */
        val LIGHT_LOOK = Regex(
            """LightCardLook(?:\s*:\s*CardLook)?\s*=\s*CardLook\(\s*(?:plate\s*=\s*)?AndvariLight\.surface\s*,\s*(?:edge\s*=\s*)?$BORDER\(\s*1\.dp\s*,\s*AndvariLight\.outlineVariant\s*\)\s*,?\s*\)""",
        )

        /** The dark card look: Material's filled-card plate, kept by an unspecified colour, and no edge. */
        val DARK_LOOK = Regex("""DarkCardLook(?:\s*:\s*CardLook)?\s*=\s*CardLook\(\s*(?:plate\s*=\s*)?Color\.Unspecified\s*,\s*(?:edge\s*=\s*)?null\s*,?\s*\)""")

        /** AndvariTheme's choice of card look. */
        val LOOK_PROVIDED = Regex("""LocalCardLook\s+provides\s+if\s*\(\s*dark\s*\)\s*DarkCardLook\s+else\s+LightCardLook""")

        /** andvariCardColors' container colour, the theme's plate by default. */
        val PLATE_READ = Regex("""fun\s+andvariCardColors\(\s*containerColor\s*:\s*Color\s*=\s*LocalCardLook\.current\.plate\s*,""")

        /** andvariCardEdge() returning the theme's edge. */
        val EDGE_READ = Regex(
            """fun\s+andvariCardEdge\(\s*\)\s*:\s*$BORDER\?\s*(?:=\s*LocalCardLook\.current\.edge|\{\s*return\s+LocalCardLook\.current\.edge\s*\})""",
        )

        fun lineOf(text: String, at: Int): Int = text.substring(0, at).count { it == '\n' } + 1

        /** True when the card call [m] in [text] has [argument] among its own arguments, outside every inner bracket. */
        fun passes(text: String, m: MatchResult, argument: String): Boolean =
            text[m.range.last] == '(' && topLevelParts(argumentsAt(text, m.range.last)).any { flat(it) == argument }

        /** The text between the bracket that opens at [open] and the one that closes it. */
        fun argumentsAt(text: String, open: Int): String {
            var depth = 0
            for (i in open until text.length) {
                when (text[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return text.substring(open + 1, i)
                }
            }
            return text.substring(open + 1)
        }

        /** [args] cut at each comma that stands outside every bracket. */
        fun topLevelParts(args: String): List<String> {
            val parts = ArrayList<String>()
            var depth = 0
            var start = 0
            for (i in args.indices) {
                when (args[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> depth--
                    ',' -> if (depth == 0) {
                        parts += args.substring(start, i)
                        start = i + 1
                    }
                }
            }
            parts += args.substring(start)
            return parts
        }

        /** [s] on one line, its runs of white space made one space, trimmed. */
        fun flat(s: String): String = s.replace(Regex("""\s+"""), " ").trim()
    }
}
