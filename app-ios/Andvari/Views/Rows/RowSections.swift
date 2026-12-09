import AndvariCore
import SwiftUI

// A page of rows cut into sections: rows that read as content stand together on one raised, rounded background with a
// hairline between two rows, and the other rows stand alone between them. Lines that carry a tile and stand one after
// another are drawn as one grid of their tiles.

/// The measures of a page of rows that the sections add.
extension RowLook {
    /// The space above a page's first section, under the bar, and below its last, above the home indicator.
    static let pageTop: CGFloat = 8
    static let pageBottom: CGFloat = 32
    /// The space above and below a row that stands alone on a clear background.
    static let standAloneGap: CGFloat = 12
    /// The thickness of the hairline between two rows of a section: one pixel of a two-times screen.
    static let sectionHairline: CGFloat = 0.5
    /// The space between an entry's tile and its words, and between the entry's two lines.
    static let entryTileGap: CGFloat = 12
    static let entryLineGap: CGFloat = 2
}

/// Where each row of a page stands, and the vault's item list, told by its row's id.
enum RowSections {
    /// The id of the list of entries that is the vault's item list: its entries lead with an item's tile.
    static let itemList = "vault.items"

    /// Whether a list of entries is the vault's item list.
    static func isItemList(_ row: IphoneRow.Many) -> Bool {
        RowNames.id(row) == itemList
    }

    /// Where a row stands on its page.
    enum Place {
        /// One row of the section that is open.
        case inSection
        /// A section of its own with this one row.
        case ownSection
        /// The header of a new section.
        case header
        /// Alone, with only the page's side margin.
        case alone
        /// The space between two sections.
        case gap
        /// A tile of the grid that is open: a line that carries one.
        case tile
        /// Drawn elsewhere, in the bar or over the screen: not in the page.
        case elsewhere
    }

    static func place(_ row: IphoneRow, shape: RowShape) -> Place {
        switch row {
        case let r as IphoneRow.Title:
            return r.small ? .header : .alone
        case is IphoneRow.Gap:
            return .gap
        case let r as IphoneRow.Line:
            return r.tile != nil ? .tile : .inSection
        case is IphoneRow.Moment, is IphoneRow.Pick, is IphoneRow.Tick, is IphoneRow.Input,
             is IphoneRow.Code, is IphoneRow.Many, is IphoneRow.Field:
            return .inSection
        case let r as IphoneRow.Press:
            // A press of the list's own rows that the bar draws; a press that says the bar but stands inside another row
            // is drawn in the page as a row, so nothing is lost.
            if shape.inBar(r) {
                return .elsewhere
            }
            switch RowPressKind.of(r) {
            case .danger:
                return .ownSection
            case .choice, .quietRow, .quietRowDanger:
                return .inSection
            case .main, .second, .quietLink:
                return .alone
            }
        case let r as IphoneRow.Back:
            if let drawn = shape.back, drawn === r {
                return .elsewhere
            }
            return .alone
        case let r as IphoneRow.Ask:
            if let drawn = shape.over, drawn === r {
                return .elsewhere
            }
            // A question that asks for a sheet is drawn only in its sheet.
            if let drawn = shape.sheet, drawn === r {
                return .elsewhere
            }
            return .ownSection
        default:
            return .alone
        }
    }

    /// The rows of a page cut into blocks, top to bottom. A gap row and a title row start a new section: a small title is
    /// the header above the section's rows, a large one stands alone as a heading. A row that stands alone ends the
    /// section before it, so the rows after it start another. A danger press is a section of its own, under the header
    /// that opened it where no row came between. A question drawn in place is a section of its own too, so the rows after it start another. Lines that carry a tile and stand one after another are one grid of
    /// their tiles: the first ends the section before it, as a row that stands alone does, and the grid ends at the first
    /// row that is not one. The title the bar shows is left out of the page, but the section or the grid before it still
    /// ends where it stood. Each block knows the space above it.
    static func blocks(_ rows: [IphoneRow], shape: RowShape) -> [RowBlock] {
        let inBar = RowBar.title(rows, shape: shape)
        var made: [RowBlock] = []
        var header: RowItem?
        var open: [RowItem] = []
        var grid: [RowItem] = []
        func closeGrid() {
            if !grid.isEmpty {
                made.append(RowBlock(id: "tiles." + grid[0].id, kind: .tiles(grid)))
            }
            grid = []
        }
        func close() {
            if header != nil || !open.isEmpty {
                let rowsOfSection = open.enumerated().map { index, item in
                    RowSectionRow(item: item, first: index == 0, inset: RowSections.inset(before: item.row))
                }
                let first = header?.id ?? open.first?.id ?? ""
                made.append(RowBlock(id: "section." + first, kind: .section(header: header, rows: rowsOfSection)))
            }
            header = nil
            open = []
        }
        for item in RowItem.of(rows) {
            if let inBar, item.row === inBar {
                closeGrid()
                close()
                continue
            }
            let placed = place(item.row, shape: shape)
            if placed != .tile {
                closeGrid()
            }
            switch placed {
            case .elsewhere:
                break
            case .inSection:
                open.append(item)
            case .ownSection:
                if !open.isEmpty {
                    close()
                }
                open.append(item)
                close()
            case .header:
                close()
                header = item
            case .alone:
                close()
                made.append(RowBlock(id: "alone." + item.id, kind: .alone(item)))
            case .gap:
                close()
                made.append(RowBlock(id: "gap." + item.id, kind: .gap(item)))
            case .tile:
                close()
                grid.append(item)
            }
        }
        closeGrid()
        close()
        var index = 1
        while index < made.count {
            made[index].above = space(after: made[index - 1], before: made[index])
            index += 1
        }
        return made
    }

    /// The space between two blocks: none beside a gap, which is the space itself; a section's gap between two sections,
    /// where a grid of tiles counts as a section; a header's gap under a header with no rows of its own; and the space of
    /// a row that stands alone otherwise.
    static func space(after previous: RowBlock, before next: RowBlock) -> CGFloat {
        if previous.isGap || next.isGap {
            return 0
        }
        if previous.isSection && next.isSection {
            return RowLook.sectionGap
        }
        if previous.isHeaderOnly {
            return RowLook.headerGap
        }
        return RowLook.standAloneGap
    }

    /// Where the hairline above a row starts: after the tile where the row's first entry has one.
    static func inset(before row: IphoneRow) -> CGFloat {
        if let many = row as? IphoneRow.Many, isItemList(many) {
            return RowLook.hairlineInsetAfterTile
        }
        return RowLook.hairlineInset
    }
}

/// One block of a page of rows, with the space above it.
struct RowBlock: Identifiable {
    enum Kind {
        /// Rows drawn together on one raised, rounded background, under the header that opened them where there is one.
        case section(header: RowItem?, rows: [RowSectionRow])
        /// A row that stands alone, with only the page's side margin.
        case alone(RowItem)
        /// The space a gap row opens between two sections.
        case gap(RowItem)
        /// Lines that carry a tile, drawn as one grid of their tiles with only the page's side margin.
        case tiles([RowItem])
    }

    let id: String
    let kind: Kind
    var above: CGFloat = 0

    var isGap: Bool {
        if case .gap = kind {
            return true
        }
        return false
    }

    /// A section, or a grid of tiles, which has the space of a section above and under it.
    var isSection: Bool {
        if case .section = kind {
            return true
        }
        if case .tiles = kind {
            return true
        }
        return false
    }

    var isHeaderOnly: Bool {
        if case .section(let header, let rows) = kind {
            return header != nil && rows.isEmpty
        }
        return false
    }
}

/// A row of a section: whether it is the section's first, which has no hairline above it, and where the hairline above
/// it starts.
struct RowSectionRow: Identifiable {
    let item: RowItem
    let first: Bool
    let inset: CGFloat

    var id: String {
        item.id
    }
}

/// One block of a page: a section, a row that stands alone, the space of a gap, or a grid of tiles. A text link that
/// stands alone is centred in the width of the page; the link itself keeps the width of its words, so its tap area does
/// not grow.
struct RowBlockView: View {
    let block: RowBlock
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        switch block.kind {
        case .section(let header, let rows):
            RowSectionView(header: header, rows: rows, ctx: ctx, desk: desk)
        case .alone(let item):
            if let r = item.row as? IphoneRow.Press, RowPressKind.of(r) == .quietLink {
                RowView(row: item.row, ctx: ctx, desk: desk)
                    .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
                    .id(item.id)
            } else {
                RowView(row: item.row, ctx: ctx, desk: desk)
                    .id(item.id)
            }
        case .gap(let item):
            RowView(row: item.row, ctx: ctx, desk: desk)
                .frame(height: RowLook.sectionGap)
                .id(item.id)
        case .tiles(let items):
            RowTileGrid(items: items)
        }
    }
}

/// A section: its header where it has one, then its rows on one raised, rounded background, with a hairline between two
/// rows. Each row gets the padding and the least height of a row; a list of entries pads its own entries, and a press
/// pads itself.
struct RowSectionView: View {
    let header: RowItem?
    let rows: [RowSectionRow]
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        VStack(alignment: .leading, spacing: RowLook.headerGap) {
            if let header {
                RowView(row: header.row, ctx: ctx, desk: desk)
                    .padding(.horizontal, RowLook.rowPadH)
                    .id(header.id)
            }
            if !rows.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(rows) { row in
                        RowInSectionView(row: row, ctx: ctx, desk: desk)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Palette.raised, in: RoundedRectangle(cornerRadius: RowLook.radius, style: .continuous))
            }
        }
    }
}

/// One row inside a section, with the hairline above it unless it is the section's first.
struct RowInSectionView: View {
    let row: RowSectionRow
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        content
            .overlay(alignment: .top) {
                if !row.first {
                    Rectangle()
                        .fill(Palette.edge)
                        .frame(height: RowLook.sectionHairline)
                        .padding(.leading, row.inset)
                        .accessibilityHidden(true)
                }
            }
            .id(row.id)
    }

    /// A list of entries pads its own entries, and a press, a choice and a tick pad themselves so that a tap anywhere on
    /// their row reaches them; every other row gets the row's padding and least height here.
    @ViewBuilder private var content: some View {
        if row.item.row is IphoneRow.Many || row.item.row is IphoneRow.Press || row.item.row is IphoneRow.Pick || row.item.row is IphoneRow.Tick {
            RowView(row: row.item.row, ctx: ctx, desk: desk)
        } else {
            RowView(row: row.item.row, ctx: ctx, desk: desk)
                .padding(.vertical, RowLook.rowPadV)
                .padding(.horizontal, RowLook.rowPadH)
                .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight, alignment: .leading)
        }
    }
}
