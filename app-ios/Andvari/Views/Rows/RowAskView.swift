import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The view of a question drawn in place.

/// A question drawn in place, as the content of its section: the question, the rows of its body, and its two answers,
/// one under the other, each at least a row high. The section draws the background and the padding. A question over
/// the screen is drawn by the list as the iPhone's own question instead, except one that asks for a sheet, which the
/// sheet draws with this view.
struct RowAskView: View {
    let row: IphoneRow.Ask
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            RowWords(text: row.question, font: .headline, color: Palette.ink)
                .multilineTextAlignment(.leading)
                .accessibilityAddTraits(.isHeader)
            ForEach(RowItem.of(row.body)) { item in
                RowView(row: item.row, ctx: ctx, desk: desk)
            }
            VStack(alignment: .leading, spacing: 8) {
                RowPressView(row: row.yes, ctx: ctx, desk: desk)
                    .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
                RowPressView(row: row.no, ctx: ctx, desk: desk)
                    .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}
