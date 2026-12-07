import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The view of a question drawn in place.

/// A question drawn in place: the question, the rows of its body, and its two answers. A question over the screen is
/// drawn by the list as the iPhone's own question instead.
struct RowAskView: View {
    let row: IphoneRow.Ask
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            RowWords(text: row.question, font: .headline, color: Palette.ink)
                .accessibilityAddTraits(.isHeader)
            ForEach(RowItem.of(row.body)) { item in
                RowView(row: item.row, ctx: ctx, desk: desk)
            }
            HStack(spacing: 12) {
                RowPressView(row: row.no, ctx: ctx, desk: desk)
                RowPressView(row: row.yes, ctx: ctx, desk: desk)
            }
        }
        .padding(14)
        .background(Palette.raised, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(Palette.edgeStrong, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}
