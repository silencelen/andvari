import SwiftUI
import UIKit
import XCTest

// The rig of the tests of the secret fields: a text a field is bound to, a field shown in a window of its own, the
// UIKit view under it, and typing into it one character at a time. It names no view of the app (SecretFieldSeam does).

/// The text a field is bound to, as RowDesk holds an input's text: every change the field makes lands here.
final class BoundText {
    private(set) var value = ""
    private(set) var changes = 0

    var binding: Binding<String> {
        Binding(
            get: { self.value },
            set: { new in
                self.value = new
                self.changes += 1
            }
        )
    }
}

/// A SwiftUI view in a window of its own on the test host's scene, laid out and on screen, so that its text field is
/// a real UIKit field that can hold the keyboard.
@MainActor
final class HostedField {
    private let window: UIWindow
    private let host: UIHostingController<AnyView>

    init(_ view: AnyView) {
        let frame = CGRect(x: 0, y: 0, width: 390, height: 844)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window = UIWindow(windowScene: scene)
        } else {
            window = UIWindow(frame: frame)
        }
        window.frame = frame
        host = UIHostingController(rootView: AnyView(view.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)))
        window.rootViewController = host
        window.makeKeyAndVisible()
        settle(0.3)
    }

    /// Lays the view out and lets the main run loop turn for [seconds], so SwiftUI makes and updates its UIKit views.
    func settle(_ seconds: TimeInterval = 0.1) {
        host.view.setNeedsLayout()
        host.view.layoutIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(seconds))
    }

    /// The one-line UIKit field under the view; nil where there is none.
    var textField: UITextField? { HostedField.first(UITextField.self, in: host.view) }

    /// The many-line UIKit view under the view; nil where there is none.
    var textView: UITextView? { HostedField.first(UITextView.self, in: host.view) }

    /// How many one-line UIKit fields and many-line UIKit views the view holds.
    var inputCount: Int { HostedField.count(in: host.view) }

    /// Types [text] into [input] one character at a time through its own insertion path (UIKeyInput.insertText, the
    /// path a key of the keyboard takes), the field holding the keyboard. False where the field would not take it.
    func type(_ text: String, into input: UIView & UITextInput) -> Bool {
        guard input.becomeFirstResponder() else { return false }
        settle()
        for character in text {
            input.insertText(String(character))
            settle(0.02)
        }
        settle()
        return true
    }

    func close() {
        window.endEditing(true)
        settle(0.05)
        window.isHidden = true
        window.rootViewController = nil
    }

    private static func first<T: UIView>(_ type: T.Type, in view: UIView) -> T? {
        if let hit = view as? T { return hit }
        for sub in view.subviews {
            if let hit = first(type, in: sub) { return hit }
        }
        return nil
    }

    private static func count(in view: UIView) -> Int {
        let own = (view is UITextField || view is UITextView) ? 1 : 0
        return view.subviews.reduce(own) { $0 + count(in: $1) }
    }
}

/// The texts typed into every field, each into a field of its own. Plain ASCII on purpose: each is what a person
/// types, and the saved value must be exactly these bytes. A keyboard with smart punctuation turns the apostrophe into
/// U+2019, the straight double quotes into U+201C and U+201D and the double hyphen into a dash (U+2014); a field that
/// trims or squeezes spaces loses the two spaces or the trailing one.
enum TypedProbes {
    static let all = [
        "it's--ok \"x\" -- y",
        "a  b",
        "ok ",
    ]

    /// The bytes of [text] as hex, for a failure's message: two texts that look alike on screen differ here.
    static func hex(_ text: String) -> String {
        text.utf8.map { String(format: "%02x", $0) }.joined(separator: " ")
    }
}
