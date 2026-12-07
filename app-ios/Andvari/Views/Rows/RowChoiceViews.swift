import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The views of a choice among several and of a box that is ticked.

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
            RowNames.tick(row, on: !row.on)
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
