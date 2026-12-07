package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Where the item's tile is drawn, and what the rows no longer say: the vault list's rows, the trash's rows and the
 * shared vault's row in Sharing draw the one tile; no item row says its kind in words, while a shared vault's name
 * still shows on its rows; screen readers read the row's name, never the tile.
 */
class ItemTilePlacesTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun body(text: String, fn: String): String {
        val start = text.indexOf(fn)
        assertTrue(start >= 0, "$fn is gone")
        val end = Regex("""\n(@Composable|internal fun|private fun|fun |/\*\*)""").find(text, start + fn.length)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    @Test
    fun theVaultListsRowsDrawTheTile() {
        val card = body(src("VaultHome.kt"), "internal fun ItemCard(")
        assertTrue("ItemTile(tileMark(item.type, item.name))" in card)
        assertFalse("FontFamily.Serif" in card, "no bare letter beside the tile")
    }

    @Test
    fun theTrashsRowsDrawTheSameTile() {
        assertTrue("ItemTile(tileMark(t.type, t.name))" in body(src("VaultItemsScreens.kt"), "private fun TrashView("))
    }

    @Test
    fun sharingsVaultRowDrawsTheSameTile() {
        val head = body(src("VaultScreens.kt"), "private fun SharedVaultRowHead(")
        assertTrue("ItemTile(TileMark.Letter(vaultRowMark(v)))" in head)
        assertFalse("FontFamily.Serif" in head, "no bare letter beside the tile")
    }

    @Test
    fun noRowSaysItsKindWhileTheSharedVaultsNameStays() {
        val home = src("VaultHome.kt")
        val card = body(home, "internal fun ItemCard(")
        assertFalse("kindWords(" in card, "no kind word at the row's end")
        assertTrue("sharedVaultMark(item)?.let" in card, "the shared vault's name stays")
        assertFalse("kindWords(" in body(home, "internal fun rowSecondLine("), "no kind word as the second line")
    }

    @Test
    fun theTileIsDrawnAsTheOneTileOfEveryApp() {
        val tile = body(src("ItemTile.kt"), "internal fun ItemTile(")
        for (part in listOf(
            "Brush.radialGradient(listOf(colors.glyphHi, colors.glyphLo)", "0.3f", "border(1.dp, colors.edgeStrong",
            "FontFamily.Serif", "FontWeight.SemiBold", "size * 0.46f", "colors.goldBright",
            "Icons.Default.CreditCard", "size * 0.40f", "Icons.Default.Description", "size * 0.42f",
        )) assertTrue(part in tile, part)
    }

    @Test
    fun screenReadersReadTheRowsNameNotTheTile() {
        val tile = body(src("ItemTile.kt"), "internal fun ItemTile(")
        assertTrue(".clearAndSetSemantics {}" in tile, "the tile is hidden from screen readers")
        assertFalse("contentDescription = \"" in tile, "the tile's symbols have no spoken name of their own")
        val card = body(src("VaultHome.kt"), "internal fun ItemCard(")
        assertTrue("Text(item.name, " in card, "the row's name is read")
    }
}
