import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The views of a choice among several and of a box that is ticked.

/// A choice, with its second line: a row of its section. Where the row is one of several, the chosen one has a check
/// mark at the right, centred on the row's words, and the others have nothing there. Where the row is a lone on/off,
/// the right holds the system's switch tinted gold as a picture of the state, on or off, taking no touch and not read
/// on its own. The section draws the row's background; the view pads its own row, so that a tap anywhere on the row
/// chooses.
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
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                if row.onOff {
                    Toggle(isOn: Binding(get: { row.chosen }, set: { _ in })) {
                        EmptyView()
                    }
                    .labelsHidden()
                    .tint(Palette.gold)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                }
                if !row.onOff {
                    if row.chosen {
                        Image(systemName: "checkmark")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(Palette.goldText)
                            .accessibilityHidden(true)
                    }
                }
            }
            .padding(.vertical, RowLook.rowPadV)
            .padding(.horizontal, RowLook.rowPadH)
            .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
            .contentShape(Rectangle())
            .opacity(row.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!row.enabled)
        .accessibilityAddTraits(row.chosen ? .isSelected : [])
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// A row of its section with words and, at the right, the system's switch tinted gold as a picture of the state. The
/// whole row is one button: a tap anywhere on it hands the other state to the shared code, and the next list shows it.
/// The switch takes no touch and is not read on its own. The row carries no sign of being a step's acknowledgment, so
/// every tick shows the switch.
struct RowTickView: View {
    let row: IphoneRow.Tick
    let ctx: RowContext

    var body: some View {
        Button {
            RowNames.tick(row, on: !row.on)
        } label: {
            HStack(spacing: 12) {
                RowWords(text: row.label, font: .body, color: Palette.ink)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Toggle(isOn: Binding(get: { row.on }, set: { _ in })) {
                    EmptyView()
                }
                .labelsHidden()
                .tint(Palette.gold)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
            .padding(.vertical, RowLook.rowPadV)
            .padding(.horizontal, RowLook.rowPadH)
            .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
            .contentShape(Rectangle())
            .opacity(row.enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!row.enabled)
        .accessibilityAddTraits(row.on ? .isSelected : [])
        .accessibilityIdentifier(RowNames.id(row))
    }
}
