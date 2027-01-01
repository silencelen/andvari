#if DEBUG
import AndvariCore
import Combine
import SwiftUI
import UIKit

/// Other forms of the rows' typed fields, in a Debug build alone, for the one UI test class that writes down what the phone
/// shows over each (N9xFieldFormsTests). The app takes a form where it is started with that form's argument, and several
/// where it is started with several. Started with none, every field is the one a Release build draws, and a Release build
/// compiles none of this.
///
/// - `-AndvariFieldA`: a field for a secret holds no text any more as it leaves its window.
/// - `-AndvariFieldA2`: the same, and the field, empty by then, is no longer a secure entry.
/// - `-AndvariFieldB`: an email address and a username have no content type.
/// - `-AndvariFieldB2`: the same, and the plain keyboard.
/// - `-AndvariFieldB3`: an email address and a username have the content type of a web address.
/// - `-AndvariFieldD`: a field for a secret is emptied once the model's new rows no longer have its input, before any of
///   those rows is drawn.
///
/// No form takes what was typed from a page that stays. The text lives in the rows' desk (`RowDesk`), no form writes there,
/// and a field that comes back to a window shows the desk's text again.
enum FieldForms {
    private static let all = ["A", "A2", "B", "B2", "B3", "D"]
    /// The forms this start asked for, in the order above.
    static let on = all.filter { ProcessInfo.processInfo.arguments.contains("-AndvariField" + $0) }

    /// The keys of an email address and of a username under the forms asked for. Every other kind keeps its own.
    static func change(_ keys: inout RowKeys, for kind: IphoneInputKind) {
        guard kind == RowNames.kindEmail || kind == RowNames.kindUsername else { return }
        if on.contains("B") || on.contains("B2") {
            keys.content = nil
        }
        if on.contains("B2") {
            keys.keyboard = .default
        }
        if on.contains("B3") {
            keys.content = .URL
        }
    }

    /// The fields for a secret that are alive, for the form D.
    @MainActor private static let fields = NSHashTable<FormedField>.weakObjects()

    /// The field for a secret: the plain one, unless a form asked for changes it.
    @MainActor
    static func secretField() -> UITextField {
        guard on.contains("A") || on.contains("A2") || on.contains("D") else { return UITextField() }
        let field = FormedField()
        fields.add(field)
        return field
    }

    /// The model changed, and nothing of the change is drawn yet. Under the form D, every field for a secret whose input the
    /// new rows no longer have is emptied now. An input that stays keeps its text, whatever else of the page changed.
    @MainActor
    static func modelChanged(_ screens: IphoneScreens) {
        guard on.contains("D") else { return }
        let inputs = RowShape(RowNames.rows(screens)).resets
        for field in fields.allObjects where field.window != nil && field.hasText {
            if let id = field.accessibilityIdentifier, inputs[id] != nil { continue }
            field.empty()
            FieldFormCount.shared.early += 1
        }
        FieldFormCount.shared.say()
    }
}

/// The field for a secret under the forms A, A2 and D. It counts how it leaves its window, for the root's line
/// (`FieldFormLine`).
final class FormedField: UITextField {
    /// The view it was last drawn from, whose text is the desk's (`SecretTextField.updateUIView`).
    var drawn: SecretTextField?

    override func willMove(toWindow next: UIWindow?) {
        if next == nil && window != nil {
            FieldFormCount.shared.left += 1
            if hasText {
                FieldFormCount.shared.withText += 1
            }
            if FieldForms.on.contains("A") || FieldForms.on.contains("A2") {
                empty()
            }
            FieldFormCount.shared.say()
        }
        super.willMove(toWindow: next)
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard window != nil, let drawn else { return }
        if isSecureTextEntry != drawn.secure {
            isSecureTextEntry = drawn.secure
        }
        if text != drawn.text {
            text = drawn.text
        }
    }

    /// The text goes first: the field is a secure entry as long as it holds one character. A text set here is no typing, so
    /// the desk hears nothing of it.
    func empty() {
        text = ""
        if FieldForms.on.contains("A2") {
            isSecureTextEntry = false
        }
    }
}

/// What the forms did so far in this process, in numbers: never a text, nor how long one was.
@MainActor
final class FieldFormCount: ObservableObject {
    static let shared = FieldFormCount()

    /// The fields for a secret that left their window, those of them that held text until then, and those that the form D
    /// emptied before.
    var left = 0
    var withText = 0
    var early = 0
    @Published private(set) var line = ""

    private init() {
        line = words
    }

    private var words: String {
        FieldForms.on.joined(separator: "+") + " left \(left) with-text \(withText) early \(early)"
    }

    /// The line follows the numbers a moment later: a field can leave its window while SwiftUI updates its views.
    func say() {
        DispatchQueue.main.async {
            self.line = self.words
        }
    }
}

/// The forms this start asked for and their numbers, in the root beside the engine's phase. Nothing where it asked for none.
struct FieldFormLine: View {
    @ObservedObject private var count = FieldFormCount.shared

    var body: some View {
        if !FieldForms.on.isEmpty {
            Text(verbatim: count.line)
                .font(.footnote.monospaced())
                .accessibilityIdentifier("new-root-fields")
        }
    }
}
#endif
