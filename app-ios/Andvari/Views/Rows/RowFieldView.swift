import AndvariCore
import SwiftUI

// The view of one field of a page: its label over its value, and at the right its small presses.

/// The measures of a field's presses: the frame of the symbol, and the least tap area, which is Apple's least.
extension RowLook {
    static let fieldSymbol: CGFloat = 32
    static let fieldTap: CGFloat = 44
}

/// One field as a row of its section: the label in small dim words over the value, which wraps over as many lines as it
/// needs and is never cut. A value that the row marks fixed-width is drawn in the fixed-width face, and while it is
/// hidden its dots stand in that same face. While a value is hidden, a screen reader hears the row's spoken word in its
/// place, never the dots. At the right stand the row's own presses, each where the row has one: the eye,
/// which shows or hides the value, then the copy, which turns to a check while the value is on the clipboard. Each is a
/// symbol with a tap area of at least 44 points square, heard as the press's own words, and drawn at half strength
/// while it may not be pressed. The presses sit at the top of the row: level with a one-line field's words, beside the
/// first lines of a longer one. Only the presses take a tap. The section draws the row's background and padding. When
/// the copy turns to a check, the phone gives one light success haptic.
struct RowFieldView: View {
    let row: IphoneRow.Field
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    /// Raised each time the copy turns to a check; the haptic follows it.
    @State private var copies = 0

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 3) {
                RowWords(text: row.label, font: .footnote, color: Palette.inkDim)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier(RowNames.id(row))
                RowWords(text: row.value, font: valueFont, color: Palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .modifier(SpokenLabel(words: row.spoken.map { RowNames.words($0) }))
                    .accessibilityIdentifier(row.valueId)
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            if row.eyePress != nil || row.clipPress != nil {
                HStack(spacing: 0) {
                    if let eye = row.eyePress {
                        symbolPress(eye, symbol: row.masked ? "eye" : "eye.slash", color: Palette.goldText)
                    }
                    if let clip = row.clipPress {
                        symbolPress(clip, symbol: row.clipDone ? "checkmark" : "doc.on.doc", color: row.clipDone ? Palette.ok : Palette.goldText)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .sensoryFeedback(.success, trigger: copies)
        .onChange(of: row.clipDone) { _, now in
            if now {
                copies += 1
            }
        }
    }

    /// The value's face: fixed-width where the row asks it, hidden or shown; the dots of a hidden value stand in the
    /// face of the value.
    private var valueFont: Font {
        row.mono ? .body.monospaced() : .body
    }

    /// One of the row's presses as a symbol in a 32-point frame inside a tap area of at least 44 points square, with a
    /// spinner in its place while the press is busy. A screen reader hears the press's own words, not the symbol's name.
    private func symbolPress(_ press: IphoneRow.Press, symbol: String, color: Color) -> some View {
        let can = desk.canPress(press, shape: ctx.shape)
        return Button {
            desk.press(press, shape: ctx.shape)
        } label: {
            ZStack {
                Image(systemName: symbol)
                    .font(.body)
                    .foregroundStyle(color)
                    .opacity(press.busy ? 0 : 1)
                if press.busy {
                    ProgressView()
                }
            }
            .frame(minWidth: RowLook.fieldSymbol, minHeight: RowLook.fieldSymbol)
            .frame(minWidth: RowLook.fieldTap, minHeight: RowLook.fieldTap)
            .contentShape(Rectangle())
            .opacity(can ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!can)
        .accessibilityLabel(RowNames.words(press.label))
        .accessibilityIdentifier(RowNames.id(press))
    }
}

/// A screen reader's label for an element, set only where there are words for it; with none, the element is read as it
/// would be without this modifier.
private struct SpokenLabel: ViewModifier {
    let words: String?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let words {
            content.accessibilityLabel(words)
        } else {
            content
        }
    }
}
