#if DEBUG
import AndvariCore
import SwiftUI

/// One row that holds an ordered list of entries, however long, in a lazy stack: only the entries near the screen are
/// built, so hundreds of entries cost no more than a screenful. Each entry is a button with its title and, where there
/// is one, its detail under it; an entry that is not enabled is drawn faded and cannot be tapped. An entry is told apart
/// by its row's id and its own id, never by where it stands: that is its identity in the stack and its accessibility
/// identifier, `<row id>.<entry id>`, so a list built again with entries added, taken away or moved keeps each entry's
/// identity and its tap. Debug builds only, behind `NewEngineSwitch`.
struct RowManyView: View {
    let row: IphoneRow.Many

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 8) {
            ForEach(RowManyItem.of(row)) { item in
                RowEntryView(entry: item.entry, identifier: item.id)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// An entry with its identity: the row's id and the entry's own id, joined by a full stop.
struct RowManyItem: Identifiable {
    let id: String
    let entry: IphoneEntry

    static func of(_ row: IphoneRow.Many) -> [RowManyItem] {
        let rowId = RowNames.id(row)
        return row.entries.map { RowManyItem(id: rowId + "." + $0.id, entry: $0) }
    }
}

/// One entry of a long list: its title, its detail under it where there is one, in the look of a pick without its
/// circle. A tap hands the entry's own tap to the shared code with no texts.
struct RowEntryView: View {
    let entry: IphoneEntry
    let identifier: String

    var body: some View {
        Button {
            RowNames.press(entry.tap, typed: [:])
        } label: {
            VStack(alignment: .leading, spacing: 3) {
                RowWords(text: entry.title, font: .body, color: Palette.ink)
                if let detail = entry.detail {
                    RowWords(text: detail, font: .footnote, color: Palette.inkDim)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Palette.raised, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(Palette.edge, lineWidth: 1)
            )
            .opacity(entry.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!entry.enabled)
        .accessibilityIdentifier(identifier)
    }
}
#endif
