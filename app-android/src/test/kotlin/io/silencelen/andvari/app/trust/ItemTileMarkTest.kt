package io.silencelen.andvari.app.trust

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** What an item's tile shows: a login's letter (a dot for an empty name), a card's symbol, a note's symbol. */
class ItemTileMarkTest {
    @Test
    fun aLoginShowsItsNamesFirstLetterUpperCased() {
        assertEquals(TileMark.Letter("B"), tileMark("login", "bank"))
        assertEquals(TileMark.Letter("G"), tileMark("login", "  github"))
    }

    @Test
    fun aLoginWithAnEmptyNameShowsADot() {
        assertEquals(TileMark.Letter("·"), tileMark("login", ""))
        assertEquals(TileMark.Letter("·"), tileMark("login", "   "))
        // A trash row whose kind and name could not be read draws the same dot.
        assertEquals(TileMark.Letter("·"), tileMark(null, null))
    }

    @Test
    fun aCardShowsTheCardSymbol() {
        assertEquals(TileMark.Card, tileMark("card", "Everyday Visa"))
        assertEquals(TileMark.Card, tileMark("card", ""))
    }

    @Test
    fun aNoteShowsTheNoteSymbol() {
        assertEquals(TileMark.Note, tileMark("note", "Diary"))
        assertEquals(TileMark.Note, tileMark("note", ""))
    }

    @Test
    fun theTileIsThirtyEightDpWithAQuarterRound() {
        assertEquals(38.dp, ITEM_TILE_SIZE)
        assertEquals(true, ITEM_TILE_RADIUS in 0.24f..0.26f)
    }
}
