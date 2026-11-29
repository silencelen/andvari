#if DEBUG
import AndvariCore
import SwiftUI

/// A button or a text link in one of five styles. It is drawn disabled while the row does not enable it, while it is
/// busy (a spinner stands in place of its label), and while one of the inputs it sends holds no text.
struct RowPressView: View {
    let row: IphoneRow.Press
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    var body: some View {
        Button {
            desk.press(row, shape: ctx.shape)
        } label: {
            VStack(spacing: 4) {
                ZStack {
                    RowWords(text: row.label, font: .body.weight(.semibold), color: ink)
                        .multilineTextAlignment(row.style == RowNames.styleChoice ? .leading : .center)
                        .opacity(row.busy ? 0 : 1)
                    if row.busy {
                        ProgressView()
                    }
                }
                if let under = row.under {
                    RowWords(text: under, font: .footnote, color: Palette.inkDim)
                        .multilineTextAlignment(row.style == RowNames.styleChoice ? .leading : .center)
                }
            }
            .frame(maxWidth: width, alignment: row.style == RowNames.styleChoice ? .leading : .center)
        }
        .buttonStyle(RowPressLook(style: row.style))
        .disabled(!desk.canPress(row, shape: ctx.shape))
        .accessibilityIdentifier(RowNames.id(row))
    }

    /// A text link is as wide as its words; every other press takes the width of the list.
    private var width: CGFloat? {
        row.style == RowNames.styleQuiet ? nil : CGFloat.infinity
    }

    private var ink: Color {
        if row.style == RowNames.styleMain || row.style == RowNames.styleDanger {
            return Palette.buttonInk
        }
        if row.style == RowNames.styleQuiet {
            return Palette.goldText
        }
        return Palette.ink
    }
}

/// How a press looks in its style: the gold button, the bordered one beside it, a text link, the danger button, and a
/// tall choice among equals.
struct RowPressLook: ButtonStyle {
    let style: IphonePressStyle

    func makeBody(configuration: Configuration) -> some View {
        RowPressBody(style: style, configuration: configuration)
    }
}

struct RowPressBody: View {
    let style: IphonePressStyle
    let configuration: ButtonStyleConfiguration
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        if style == RowNames.styleQuiet {
            configuration.label
                .padding(.vertical, 6)
                .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
        } else if style == RowNames.styleMain {
            configuration.label
                .padding(.vertical, 13)
                .padding(.horizontal, 12)
                .background(LinearGradient(colors: [Palette.goldHigh, Palette.goldLow], startPoint: .top, endPoint: .bottom), in: shape)
                .opacity(isEnabled ? (configuration.isPressed ? 0.85 : 1) : 0.5)
                .saturation(isEnabled ? 1 : 0.4)
        } else if style == RowNames.styleDanger {
            configuration.label
                .padding(.vertical, 13)
                .padding(.horizontal, 12)
                .background(Palette.danger, in: shape)
                .opacity(isEnabled ? (configuration.isPressed ? 0.85 : 1) : 0.5)
        } else if style == RowNames.styleChoice {
            configuration.label
                .padding(.vertical, 18)
                .padding(.horizontal, 16)
                .frame(minHeight: 64)
                .background(Palette.raised, in: shape)
                .overlay(shape.strokeBorder(Palette.edgeStrong, lineWidth: 1))
                .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.5)
        } else {
            configuration.label
                .padding(.vertical, 12)
                .padding(.horizontal, 12)
                .background(Palette.raised, in: shape)
                .overlay(shape.strokeBorder(Palette.edgeStrong, lineWidth: 1))
                .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.5)
        }
    }
}

/// The screen's way back, drawn in the bar where the iPhone draws one.
struct RowBackView: View {
    let row: IphoneRow.Back

    var body: some View {
        Button {
            RowNames.press(row.tap, typed: [:])
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "chevron.backward")
                    .font(.body.weight(.semibold))
                RowWords(text: row.label, font: .body, color: Palette.goldText)
            }
            .foregroundStyle(Palette.goldText)
        }
        .disabled(!row.enabled)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// One of several choices, with its second line, marked where it is the chosen one.
struct RowPickView: View {
    let row: IphoneRow.Pick

    var body: some View {
        Button {
            RowNames.press(row.tap, typed: [:])
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    RowWords(text: row.label, font: .body, color: Palette.ink)
                    if let detail = row.detail {
                        RowWords(text: detail, font: .footnote, color: Palette.inkDim)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: row.chosen ? "largecircle.fill.circle" : "circle")
                    .font(.title3)
                    .foregroundStyle(row.chosen ? Palette.gold : Palette.inkFaint)
            }
            .padding(14)
            .background(Palette.raised, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(row.chosen ? Palette.gold : Palette.edge, lineWidth: 1)
            )
            .opacity(row.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!row.enabled)
        .accessibilityAddTraits(row.chosen ? .isSelected : [])
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// A box with words. Its state is the shared code's: a press hands the new state there, and the next list shows it.
struct RowTickView: View {
    let row: IphoneRow.Tick
    let ctx: RowContext

    var body: some View {
        Button {
            RowNames.tick(ctx.screens, id: RowNames.id(row), on: !row.on)
        } label: {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: row.on ? "checkmark.square.fill" : "square")
                    .font(.title3)
                    .foregroundStyle(row.on ? Palette.gold : Palette.inkFaint)
                RowWords(text: row.label, font: .body, color: Palette.ink)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .opacity(row.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!row.enabled)
        .accessibilityAddTraits(row.on ? .isSelected : [])
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// The camera's control: its label over a marked stand-in. The camera, its permission and its preview come with the
/// screen that needs them; until then nothing is read and the reader is never called.
struct RowScanView: View {
    let row: IphoneRow.Scan

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            RowStandIn(symbol: "qrcode.viewfinder")
                .opacity(row.enabled ? 1 : 0.4)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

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
#endif
