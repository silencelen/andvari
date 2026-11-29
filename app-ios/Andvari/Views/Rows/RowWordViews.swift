#if DEBUG
import AndvariCore
import SwiftUI
import UIKit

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

/// A heading, heard as one by a screen reader. At large type a title that may shrink keeps to two lines.
struct RowTitleView: View {
    let row: IphoneRow.Title

    var body: some View {
        if row.shrinkAtLargeType {
            title
                .lineLimit(2)
                .minimumScaleFactor(0.5)
        } else {
            title
        }
    }

    private var title: some View {
        RowWords(text: row.text, font: row.small ? .title3.weight(.semibold) : .title2.weight(.semibold))
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Words in one of four looks.
struct RowLineView: View {
    let row: IphoneRow.Line

    var body: some View {
        RowWords(text: row.text, font: font, color: color)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier(RowNames.id(row))
    }

    private var font: Font {
        if row.look == RowNames.lookQuiet {
            return .footnote
        }
        if row.look == RowNames.lookMono {
            return .callout.monospaced()
        }
        return .body
    }

    private var color: Color {
        if row.look == RowNames.lookQuiet {
            return Palette.inkDim
        }
        if row.look == RowNames.lookError {
            return Palette.danger
        }
        return Palette.ink
    }
}

/// A moment, written after its label in the phone's own way of writing dates.
struct RowMomentView: View {
    let row: IphoneRow.Moment

    var body: some View {
        let moment = Date(timeIntervalSince1970: TimeInterval(row.atMs) / 1000)
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            Text(moment, format: .dateTime.year().month().day().hour().minute())
                .font(.subheadline)
                .foregroundStyle(Palette.ink)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Words set apart in a frame in the notice's tone, with its close and its own control inside the frame. A notice
/// that announces itself is spoken by a screen reader when it appears and when its words change.
struct RowNoticeView: View {
    let row: IphoneRow.Notice
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        let words = RowNames.words(row.text)
        VStack(alignment: .leading, spacing: 10) {
            RowWords(text: row.text, font: .callout, color: ink)
                .frame(maxWidth: .infinity, alignment: .leading)
            if row.dismiss != nil || row.action != nil {
                HStack(spacing: 16) {
                    if let action = row.action {
                        RowPressView(row: action, ctx: ctx, desk: desk)
                    }
                    if let dismiss = row.dismiss {
                        RowPressView(row: dismiss, ctx: ctx, desk: desk)
                    }
                }
            }
        }
        .padding(14)
        .background(fill, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(edge, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
        .onAppear {
            announce(words)
        }
        .onChange(of: words) { _, new in
            announce(new)
        }
    }

    private func announce(_ words: String) {
        if row.announce {
            UIAccessibility.post(notification: .announcement, argument: words)
        }
    }

    private var ink: Color {
        row.tone == RowNames.toneError ? Palette.danger : Palette.ink
    }

    private var fill: Color {
        if row.tone == RowNames.toneError {
            return Palette.danger.opacity(0.10)
        }
        if row.tone == RowNames.toneCaution {
            return Palette.gold.opacity(0.12)
        }
        return Palette.raised
    }

    private var edge: Color {
        if row.tone == RowNames.toneError {
            return Palette.danger.opacity(0.6)
        }
        if row.tone == RowNames.toneCaution {
            return Palette.gold.opacity(0.6)
        }
        return Palette.edge
    }
}

/// Something going on: a spinner beside the line, a bar over it, or the line alone.
struct RowWaitingView: View {
    let row: IphoneRow.Waiting

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if row.hasPercent {
                ProgressView(value: Double(min(max(row.percent, 0), 100)), total: 100)
                    .tint(Palette.gold)
                RowWords(text: row.text, font: .callout, color: Palette.inkDim)
            } else if row.spinner {
                HStack(spacing: 10) {
                    ProgressView()
                    RowWords(text: row.text, font: .callout, color: Palette.inkDim)
                }
            } else {
                RowWords(text: row.text, font: .callout, color: Palette.inkDim)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Groups of characters to read off or compare, in a fixed-width face, wrapped by the width, each with its number
/// where the row says so.
struct RowCodeView: View {
    let row: IphoneRow.Code

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            LazyVGrid(
                columns: [GridItem(.adaptive(minimum: row.large ? 120 : 84), spacing: 10, alignment: .leading)],
                alignment: .leading,
                spacing: 8
            ) {
                ForEach(Array(row.groups.enumerated()), id: \.offset) { pair in
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        if row.numbered {
                            Text(verbatim: String(pair.offset + 1))
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(Palette.inkFaint)
                        }
                        Text(verbatim: pair.element)
                            .font(row.large ? .title2.monospaced() : .body.monospaced())
                            .foregroundStyle(Palette.ink)
                            .lineLimit(1)
                            .minimumScaleFactor(0.5)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// The app's mark at the top of a first screen.
struct RowMarkView: View {
    let row: IphoneRow.Mark

    var body: some View {
        Brand()
            .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Space between two groups of rows.
struct RowGapView: View {
    let row: IphoneRow.Gap

    var body: some View {
        Color.clear
            .frame(height: 12)
            .accessibilityIdentifier(RowNames.id(row))
    }
}

/// A kind of row this build does not know: its class name and id on a marked line, so it is seen at once.
struct RowUnknownView: View {
    let row: IphoneRow

    var body: some View {
        Text(verbatim: String(describing: type(of: row)) + " " + RowNames.id(row))
            .font(.footnote.monospaced())
            .foregroundStyle(Palette.danger)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
            .overlay(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(Palette.danger, style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
            )
            .accessibilityIdentifier(RowNames.id(row))
    }
}
#endif
