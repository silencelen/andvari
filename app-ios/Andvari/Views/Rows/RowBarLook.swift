import AndvariCore
import SwiftUI

// The page's bar: a page reached by Back shows its title in the bar's middle instead of in the page.

/// Which title row of a page stands in the bar.
enum RowBar {
    /// The page's first title that is not small, on a page whose way back is drawn in the bar; none on a page without
    /// one, whose titles all stay in the page. A small title is a section's header and never moves.
    static func title(_ rows: [IphoneRow], shape: RowShape) -> IphoneRow.Title? {
        guard shape.back != nil else { return nil }
        for row in rows {
            if let title = row as? IphoneRow.Title, !title.small {
                return title
            }
        }
        return nil
    }
}

/// The title in the bar's middle: one line, cut at its end, in the serif of the bar's titles. It keeps the title row's
/// id, its words as its label and its header trait, so it is found and heard as the row was; the row itself is left out
/// of the page, so a screen reader meets it once.
struct RowBarTitleView: View {
    let row: IphoneRow.Title

    var body: some View {
        RowWords(text: row.text, font: .system(.headline, design: .serif).weight(.semibold))
            .lineLimit(1)
            .truncationMode(.tail)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier(RowNames.id(row))
    }
}
