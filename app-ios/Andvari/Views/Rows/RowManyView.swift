import AndvariCore
import SwiftUI

/// One row that holds an ordered list of entries, however long, in a lazy stack: only the entries near the screen are
/// built, so hundreds of entries cost no more than a screenful. The entries are rows of the section the row stands in,
/// with a hairline between two of them. Each entry is a button with its title and, where there is one, its detail under
/// it; an entry that is not enabled is drawn faded and cannot be tapped. An entry is told apart by its row's id and its
/// own id, never by where it stands: that is its identity in the stack and its accessibility identifier,
/// `<row id>.<entry id>`, so a list built again with entries added, taken away or moved keeps each entry's identity and
/// its tap.
struct RowManyView: View {
    let row: IphoneRow.Many

    var body: some View {
        let tiled = RowSections.isItemList(row)
        LazyVStack(alignment: .leading, spacing: 0) {
            ForEach(RowManyItem.of(row)) { item in
                RowEntryView(entry: item.entry, identifier: item.id, tiled: tiled)
                    .overlay(alignment: .top) {
                        if !item.first {
                            Rectangle()
                                .fill(Palette.edge)
                                .frame(height: RowLook.sectionHairline)
                                .padding(.leading, tiled ? RowLook.hairlineInsetAfterTile : RowLook.hairlineInset)
                                .accessibilityHidden(true)
                        }
                    }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// An entry with its identity: the row's id and the entry's own id, joined by a full stop; and whether it is the list's
/// first entry, which has no hairline above it.
struct RowManyItem: Identifiable {
    let id: String
    let entry: IphoneEntry
    let first: Bool

    static func of(_ row: IphoneRow.Many) -> [RowManyItem] {
        let rowId = RowNames.id(row)
        return row.entries.enumerated().map { index, entry in
            RowManyItem(id: rowId + "." + entry.id, entry: entry, first: index == 0)
        }
    }
}

/// One entry of a long list, a row with the padding and the least height of a row. In the vault's item list it is the
/// item's row: the item's tile, then its name and, where there is one, its second line in a monospaced type, cut in the
/// middle where it is too long; that line (a username, an address, a card's mask) is an id as a whole, breaks only
/// where no character is added, and keeps a card's mask of bullets and last four digits together. Each of the two
/// takes one line, and up to two at the accessibility text sizes, where the tile is level with the top of the name. In
/// another list: its title, its detail under it where there is one (plain words), and a chevron at the right. A tap hands the entry's own tap to the shared code with no texts. Where the entry has spoken words, a
/// screen reader hears them in place of its second line.
struct RowEntryView: View {
    let entry: IphoneEntry
    let identifier: String
    var tiled: Bool = false
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Button {
            RowNames.press(entry.tap, typed: [:])
        } label: {
            HStack(alignment: tiled && typeSize.isAccessibilitySize ? .top : .center, spacing: RowLook.entryTileGap) {
                if tiled {
                    // An entry carries no kind yet, so the tile shows the title's initial.
                    ItemGlyph(name: RowNames.words(entry.title), type: "")
                }
                words
                    .frame(maxWidth: .infinity, alignment: .leading)
                if !tiled {
                    Image(systemName: "chevron.forward")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Palette.inkFaint)
                        .accessibilityHidden(true)
                }
            }
            .padding(.vertical, RowLook.rowPadV)
            .padding(.horizontal, RowLook.rowPadH)
            .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight, alignment: .leading)
            .contentShape(Rectangle())
            .opacity(entry.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!entry.enabled)
        .accessibilityIdentifier(identifier)
    }

    @ViewBuilder private var words: some View {
        if tiled {
            VStack(alignment: .leading, spacing: RowLook.entryLineGap) {
                RowWords(text: entry.title, font: .body.weight(.semibold), color: Palette.ink)
                    .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                if let detail = entry.detail {
                    RowIdWords(text: detail, face: IdFace(style: .footnote, mono: true), font: .footnote.monospaced(), color: Palette.inkDim, whole: true, spoken: entry.spoken.map { RowNames.words($0) })
                        .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                        .truncationMode(.middle)
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 3) {
                RowWords(text: entry.title, font: .body, color: Palette.ink)
                if let detail = entry.detail {
                    RowWords(text: detail, font: .footnote, color: Palette.inkDim)
                        .modifier(SpokenLabel(words: entry.spoken.map { RowNames.words($0) }))
                }
            }
        }
    }
}
