package io.silencelen.andvari.app.trust

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.LocalTileColors
import kotlin.math.hypot

/** What an item's tile shows: a letter (a login's, a shared vault's), or the symbol of a card or of a note. */
internal sealed interface TileMark {
    data class Letter(val text: String) : TileMark
    data object Card : TileMark
    data object Note : TileMark
}

/** The tile's side, as on the desktop; the web vault's is 38 px. */
internal val ITEM_TILE_SIZE = 38.dp

/** The plate's corner radius, as a share of its side. */
internal const val ITEM_TILE_RADIUS = 0.25f

/** The mark of a name that is empty. */
internal const val EMPTY_NAME_MARK = "·"

/**
 * An item's tile: a card's symbol, a note's symbol, and for a login (or an item whose kind is not known) its name's
 * first letter upper-cased, a dot for an empty name.
 */
internal fun tileMark(type: String?, name: String?): TileMark = when (type) {
    "card" -> TileMark.Card
    "note" -> TileMark.Note
    else -> TileMark.Letter(name?.trim()?.firstOrNull()?.uppercase() ?: EMPTY_NAME_MARK)
}

/**
 * The one tile every app draws beside an item: a rounded square lit from its upper left (a radial gradient from 30 % /
 * 30 %, the theme's glyph-hi to glyph-lo), a thin border, and the mark in the bright gold. Decoration only: screen
 * readers skip it and read the row's name.
 */
@Composable
internal fun ItemTile(mark: TileMark, size: Dp = ITEM_TILE_SIZE) {
    val colors = LocalTileColors.current
    val shape = RoundedCornerShape(size * ITEM_TILE_RADIUS)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(listOf(colors.glyphHi, colors.glyphLo),
                        center = Offset(this.size.width * 0.3f, this.size.height * 0.3f),
                        // As the web's circle: it reaches the farthest corner.
                        radius = hypot(this.size.width * 0.7f, this.size.height * 0.7f),
                    ),
                )
            }
            .border(1.dp, colors.edgeStrong, shape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        when (mark) {
            is TileMark.Letter -> Text(
                mark.text,
                color = colors.goldBright,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                // In proportion to the tile at every font size: the tile itself does not grow with the font.
                fontSize = with(LocalDensity.current) { (size * 0.46f).toSp() },
                maxLines = 1,
            )
            TileMark.Card -> Icon(Icons.Default.CreditCard, null, tint = colors.goldBright, modifier = Modifier.size(size * 0.40f))
            TileMark.Note -> Icon(Icons.Default.Description, null, tint = colors.goldBright, modifier = Modifier.size(size * 0.42f))
        }
    }
}
