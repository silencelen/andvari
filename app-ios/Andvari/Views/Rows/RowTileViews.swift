import AndvariCore
import SwiftUI

// Counts drawn as tiles: lines that carry a tile and stand one after another, drawn as one grid.

/// The measures of a grid of tiles, in points.
extension RowLook {
    /// The least width of a column of the grid, and the space between two tiles, across and down.
    static let tileMinWidth: CGFloat = 92
    static let tileGap: CGFloat = 8
    /// A tile's padding at its sides, and above and below.
    static let tilePadH: CGFloat = 12
    static let tilePadV: CGFloat = 10
}

/// Lines that carry a tile, drawn as one grid of their tiles: as many columns as the page's width holds, each at least
/// the least width of a column. The grid has only the page's side margin, as a section does. Each tile keeps its row's
/// id, the same at every drawing: what the reader scrolls a row to by.
struct RowTileGrid: View {
    let items: [RowItem]

    var body: some View {
        LazyVGrid(
            columns: [GridItem(.adaptive(minimum: RowLook.tileMinWidth), spacing: RowLook.tileGap)],
            alignment: .leading,
            spacing: RowLook.tileGap
        ) {
            ForEach(items) { item in
                if let line = item.row as? IphoneRow.Line {
                    RowTileView(row: line)
                        .id(item.id)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// One count as a tile on the raised colour: its number in the count's tone, its words under it and, where one
/// qualifies the number, the hint under those; the words and the hint take two lines each. A screen reader meets the
/// tile as one element that says the line's own words, and the tile carries the line's id. A line without a tile draws
/// nothing here. The tiles of one row of the grid end together, each with its contents at its top.
struct RowTileView: View {
    let row: IphoneRow.Line

    var body: some View {
        if let tile = row.tile {
            drawn(tile)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(RowNames.words(row.text))
                .accessibilityIdentifier(RowNames.id(row))
        }
    }

    private func drawn(_ tile: IphoneTile) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: tile.value)
                .font(.title2.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(color(tile.tone))
            RowWords(text: tile.words, font: .footnote, color: Palette.inkDim)
                .lineLimit(2)
            if let hint = tile.hint {
                Text(verbatim: hint)
                    .font(.caption)
                    .foregroundStyle(Palette.inkDim)
                    .lineLimit(2)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(.horizontal, RowLook.tilePadH)
        .padding(.vertical, RowLook.tilePadV)
        .background(Palette.raised, in: RoundedRectangle(cornerRadius: RowLook.radius, style: .continuous))
    }

    /// The colour of a count's number: bad in the danger colour, good in the colour of a good state, not known yet dim,
    /// and neutral in the ink of every word.
    private func color(_ tone: IphoneTileTone) -> Color {
        if tone == RowNames.tileBad {
            return Palette.danger
        }
        if tone == RowNames.tileGood {
            return Palette.ok
        }
        if tone == RowNames.tileUnknown {
            return Palette.inkDim
        }
        return Palette.ink
    }
}
