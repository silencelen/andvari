import AndvariCore
import SwiftUI
import UIKit

/// The keyboard, the autofill hint and what the keyboard may learn, by the input's kind.
struct RowKeys {
    var keyboard: UIKeyboardType = .default
    var content: UITextContentType?
    var capitals: TextInputAutocapitalization = .sentences
    var noCorrection = false

    init(_ kind: IphoneInputKind) {
        if kind == RowNames.kindName {
            content = .name
            capitals = .words
        } else if kind == RowNames.kindEmail {
            keyboard = .emailAddress
            content = .emailAddress
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindUsername {
            keyboard = .emailAddress
            content = .username
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindAddress {
            keyboard = .URL
            content = .URL
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNumber {
            keyboard = .numberPad
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindOneTimeCode {
            keyboard = .asciiCapable
            content = .oneTimeCode
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindPassword {
            keyboard = .asciiCapable
            content = .password
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNewPassword {
            keyboard = .asciiCapable
            content = .newPassword
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNoLearn {
            // Shown as typed, yet a secret: no correction, no suggestions, no autofill hint.
            keyboard = .asciiCapable
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindSearch {
            // A name to find is kept as typed: site and product names are often not in the dictionary.
            capitals = .never
            noCorrection = true
        }
    }

    /// A password kind is typed into a hidden field.
    static func isHidden(_ kind: IphoneInputKind) -> Bool {
        kind == RowNames.kindPassword || kind == RowNames.kindNewPassword
    }
}

/// One line of typed text under its label. The text lives in the desk only, under the input's id; an echoed input
/// hands each change to the shared code (never a secret kind's). A hidden field shows an eye where the row says so.
/// The return key moves to the input it names or presses the press it names. An input of many lines is never hidden
/// and has no eye.
struct RowInputView: View {
    let row: IphoneRow.Input
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    var body: some View {
        let id = RowNames.id(row)
        let hidden = !row.lines && (row.eye || RowKeys.isHidden(row.kind)) && !desk.isRevealed(id)
        VStack(alignment: .leading, spacing: 6) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            HStack(spacing: 8) {
                field(id: id, hidden: hidden)
                    .padding(.vertical, 11)
                if row.eye && !row.lines {
                    Button {
                        desk.toggleRevealed(id)
                    } label: {
                        Image(systemName: desk.isRevealed(id) ? "eye.slash" : "eye")
                            .foregroundStyle(Palette.inkDim)
                            .frame(minWidth: RowLook.fieldSymbol, minHeight: RowLook.fieldSymbol)
                            .frame(minWidth: RowLook.fieldTap, minHeight: RowLook.fieldTap)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .modifier(SpokenLabel(words: (desk.isRevealed(id) ? row.eyeHide : row.eyeShow).map { RowNames.words($0) }))
                    .accessibilityIdentifier(id + ".eye")
                }
            }
            .padding(.horizontal, 12)
            .background(Palette.input, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                // The border goes round the field and its eye, gold while the page's focus is on this input.
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(ctx.focus.wrappedValue == id ? Palette.goldText : Palette.inputEdge, lineWidth: 1)
            )
            if row.strength {
                // The shared code judges the typed text on every change; the text itself stays in the desk.
                let lines = IphoneStrengthLines.shared.lines(typed: desk.text(id, shape: ctx.shape))
                if !lines.isEmpty {
                    VStack(alignment: .leading, spacing: 2) {
                        ForEach(lines.indices, id: \.self) { i in
                            RowWords(text: lines[i].text, font: .footnote, color: strengthInk(lines[i].tone))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier(id + ".strength")
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The ink of a strength line in its tone: the error tone as a line of the error look, a caution in gold.
    private func strengthInk(_ tone: IphoneTone) -> Color {
        if tone == RowNames.toneError {
            return Palette.danger
        }
        if tone == RowNames.toneCaution {
            return Palette.goldText
        }
        return Palette.inkDim
    }

    /// The field of the input: for an input of many lines, the app's field for a secret of several lines, which lets
    /// the keyboard learn nothing and whose return key makes a new line. A field of one line draws nothing inside
    /// while it is empty and carries the row's label for VoiceOver only.
    @ViewBuilder
    private func field(id: String, hidden: Bool) -> some View {
        let keys = RowKeys(row.kind)
        let text = binding(id: id)
        let words = Text(verbatim: RowNames.words(row.label))
        if row.lines {
            SecretTextEditor(text: text, monospaced: row.mono, identifier: id, label: RowNames.words(row.label))
                .frame(minHeight: 96)
        } else if hidden {
            SecureField("", text: text)
                .accessibilityLabel(words)
                .modifier(RowFieldLook(id: id, row: row, keys: keys, ctx: ctx, desk: desk))
        } else {
            TextField("", text: text)
                .accessibilityLabel(words)
                .modifier(RowFieldLook(id: id, row: row, keys: keys, ctx: ctx, desk: desk))
        }
    }

    private func binding(id: String) -> Binding<String> {
        let shape = ctx.shape
        let row = self.row
        let echo = row.echo && !RowNames.isSecret(row.kind)
        let hub = self.desk
        let screens = ctx.screens
        return Binding(
            get: { hub.text(id, shape: shape) },
            set: { new in
                // Typing happens in the keyboard, outside the window the touch watcher sees: count it as use here.
                screens.model.touched()
                hub.setText(new, id: id, shape: shape)
                if echo {
                    RowNames.typed(row, text: new)
                }
            }
        )
    }
}

/// What a text field and a hidden field of an input share: the keyboard of its kind, the fixed-width face where the
/// row asks for it, the focus, and the return key.
struct RowFieldLook: ViewModifier {
    let id: String
    let row: IphoneRow.Input
    let keys: RowKeys
    let ctx: RowContext
    let desk: RowDesk

    func body(content: Content) -> some View {
        content
            .font(row.mono ? .body.monospaced() : .body)
            .foregroundStyle(Palette.ink)
            .keyboardType(keys.keyboard)
            .textContentType(keys.content)
            .textInputAutocapitalization(keys.capitals)
            .autocorrectionDisabled(keys.noCorrection)
            .focused(ctx.focus, equals: id)
            .submitLabel(submit)
            .onSubmit {
                returned()
            }
            .accessibilityIdentifier(id)
    }

    private var submit: SubmitLabel {
        guard let target = row.returnKey else { return .done }
        return ctx.shape.presses[target] != nil ? .go : .next
    }

    private func returned() {
        guard let target = row.returnKey else { return }
        if ctx.shape.resets[target] != nil {
            ctx.focus.wrappedValue = target
        } else if let press = ctx.shape.presses[target] {
            desk.press(press, shape: ctx.shape)
        }
    }
}
