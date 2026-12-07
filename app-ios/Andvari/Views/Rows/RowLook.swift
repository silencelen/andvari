import AndvariCore
import SwiftUI
import UIKit

// The shared pieces of the row views: the words of a text, the stand-in frame, and the measures of a page of rows.

/// A text of the shared code, drawn as its words. Words that are not approved yet are drawn italic in the mark's gold,
/// as the phone draws them, so they read as unfinished; the shared code has already bracketed them.
struct RowWords: View {
    let text: IphoneText
    var font: Font = .body
    var color: Color = Palette.ink

    var body: some View {
        if RowNames.isPlaceholder(text) {
            Text(verbatim: RowNames.words(text))
                .font(font)
                .italic()
                .foregroundStyle(Palette.goldText)
        } else {
            Text(verbatim: RowNames.words(text))
                .font(font)
                .foregroundStyle(color)
        }
    }
}

/// A control this build draws only as a stand-in: a dashed frame around a symbol, so that it is seen to be one.
struct RowStandIn: View {
    let symbol: String

    var body: some View {
        Image(systemName: symbol)
            .font(.title2)
            .foregroundStyle(Palette.inkFaint)
            .frame(maxWidth: .infinity, minHeight: 56)
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(Palette.goldText, style: StrokeStyle(lineWidth: 1, dash: [5, 4]))
            )
    }
}

/// The measures of a page of rows, in points: sections, the rows inside them and the space between.
enum RowLook {
    /// The corner radius of a section and of a button.
    static let radius: CGFloat = 10
    /// The space at each side of a section.
    static let sideMargin: CGFloat = 16
    /// The least height of a row inside a section.
    static let rowMinHeight: CGFloat = 44
    /// A row's padding above and below, and at its sides.
    static let rowPadV: CGFloat = 12
    static let rowPadH: CGFloat = 16
    /// The space between two sections, and between a section's header and its rows.
    static let sectionGap: CGFloat = 24
    static let headerGap: CGFloat = 8
    /// Where the hairline between two rows starts, from the section's left edge; with a tile before the words.
    static let hairlineInset: CGFloat = 16
    static let hairlineInsetAfterTile: CGFloat = 60
}
