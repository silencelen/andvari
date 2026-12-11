import AndvariCore
import SwiftUI
import UIKit
@testable import Andvari

/// Where the tests of the secret fields meet the app. Each entry's body is a call into the app that keeps what the
/// entry says it means; when the app's names change, only these bodies change. Nothing else in the tests of the secret
/// fields names a view of the app.
@MainActor
enum SecretFieldSeam {
    /// The field the row view (RowInputView) draws for an input of ONE line of [kind]: [eye] as the shared code built
    /// the row, [revealed] as the person left the eye (false: never pressed, or pressed twice). Bound to [text].
    ///
    /// It must be the very view RowInputView draws, reached through the type or function RowInputView itself uses for
    /// it, never a copy of its choice: the source guard of the secret fields (core's JVM tests) checks that this body
    /// names no SwiftUI TextField or SecureField and calls a view or function of the app that RowInputView calls too.
    /// The row's focus, return key, font and accessibility label may be given any fixed value here; none of them may
    /// change the keyboard's traits.
    static func oneLineField(kind: IphoneInputKind, eye: Bool, revealed: Bool, text: Binding<String>) -> AnyView {
        // RowInputView draws RowLineField for every input of one line; here it has no screen's focus, the return key
        // ends, and the identifier and label are fixed, none of which sets a keyboard trait.
        AnyView(RowLineField(kind: kind, eye: eye, revealed: revealed, text: text, identifier: "secret-field-probe", label: "probe"))
    }

    /// The field the row view draws for an input of MANY lines (an item's notes) of [kind], bound to [text]: the same
    /// view RowInputView draws for `row.lines`.
    static func manyLineField(kind: IphoneInputKind, text: Binding<String>) -> AnyView {
        // Today RowInputView draws the app's hardened editor for every input of many lines, whatever its kind.
        AnyView(SecretTextEditor(text: text, monospaced: false, identifier: "secret-field-probe", label: "probe"))
    }

    /// The shared code's kind PLAIN, which RowNames has no accessor for (a card's postal code is of this kind).
    static var kindPlain: IphoneInputKind {
        IphoneInputKind.plain
        // Other likely spelling: IphoneInputKind.plain_
    }
}
