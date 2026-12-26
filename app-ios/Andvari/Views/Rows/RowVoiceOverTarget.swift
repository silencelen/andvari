import SwiftUI
import UIKit

/// Where VoiceOver goes when the page on show changes in place, in the root as in a sheet. A new page keeps the screen
/// reader's own way. A return to a page that a press left sends VoiceOver back to that press, which is then forgotten;
/// where that press is no longer drawn, the return keeps the screen reader's own way too. The pages left stand in the
/// order they were left, so a return several pages up forgets every page left after it as well. A change of phase (a
/// lock, a sign-out, the session's end) or of sheet forgets them all.
///
/// When a line VoiceOver has to meet (what the yes of a question would lose, how an import ended) comes up on the page
/// on show, VoiceOver is sent to it, whatever other such line already stands there. With VoiceOver on, no press counts
/// until the system reports VoiceOver on that line, so a second double-tap on the spot of the press that brought it up
/// does nothing. If the system does not report it, the line is said instead, and presses count again three seconds
/// after it came up (`Turn`). Nothing here draws or says anything.
struct RowVoiceOverTarget {
    /// Where VoiceOver is sent after a change of page.
    enum Answer: Equatable {
        /// The press with this id: the one that left the page now on show.
        case press(String)
        /// No press: the screen reader's own way.
        case noPress
    }

    /// A page on show: its list's screen key and page mark, and the key of the sheet it is drawn in (nil in the root).
    struct Page: Equatable {
        let key: String
        let mark: String
        let sheet: String?

        /// The phase the screen key starts with, before its first colon: a lock, a sign-out and the session's end each
        /// change it.
        var phase: Substring {
            key.prefix(while: { $0 != ":" })
        }
    }

    /// A page left by a press: the page's mark and the press's id.
    struct Opener: Equatable {
        let page: String
        let press: String
    }

    /// A line VoiceOver has to meet: the id it is drawn under, and the key of its appearance, which the shared code gives.
    struct Line: Equatable {
        let id: String
        let key: String
    }

    /// The page on show, and the lines on it that VoiceOver has to meet, in the page's order.
    struct Stand: Equatable {
        let page: Page
        let lines: [Line]
    }

    /// What is done, turn by turn, for a line that came up, as long as the system does not report VoiceOver on it.
    enum Turn: CaseIterable {
        /// VoiceOver is sent to the line, but not at once: when the press it stood on goes, VoiceOver moves by itself,
        /// and that move would undo an earlier one.
        case move
        /// VoiceOver is sent there once more.
        case moveAgain
        /// The line is said instead. No press counts yet.
        case say
        /// Presses count again.
        case letGo

        /// This turn is taken this many seconds after the line came up.
        var after: Double {
            switch self {
            case .move: return 0.5
            case .moveAgain: return 1.25
            case .say: return 2
            case .letGo: return 3
            }
        }
    }

    /// The pages left by a press, the first one left first.
    private(set) var openers: [Opener] = []
    /// The press pressed last, with the mark of the page it was pressed on, until the page changes or VoiceOver moves
    /// to another element of that page.
    private(set) var pressed: Opener?
    /// The line that came up last and that VoiceOver has not met yet; nil while none waits.
    private(set) var owed: Line?
    /// How many times a line has come up so far. A turn planned for one time does nothing once a line has come up
    /// again, even if it is the same line.
    private(set) var cameUp = 0

    /// A press with this id was pressed on the page with this mark.
    mutating func press(_ id: String, on page: String) {
        pressed = Opener(page: page, press: id)
    }

    /// VoiceOver moved to the press with this id, or to an element that is no press (nil), while the page with this mark
    /// stood: a press pressed on that page that VoiceOver then left is not what leaves the page. A focus lost with the
    /// page the press stood on changes nothing.
    mutating func heard(_ id: String?, on page: String) {
        if let last = pressed, last.page == page, last.press != id {
            pressed = nil
        }
    }

    /// The page on show changed from `before` to `now`, whose list holds the presses in `drawn`: where VoiceOver goes.
    mutating func change(from before: Page, to now: Page, drawn: Set<String>) -> Answer {
        let last = pressed
        pressed = nil
        if before.phase != now.phase || before.sheet != now.sheet {
            openers = []
            return .noPress
        }
        if let back = openers.lastIndex(where: { $0.page == now.mark }) {
            let press = openers[back].press
            openers.removeSubrange(back...)
            return drawn.contains(press) ? .press(press) : .noPress
        }
        if let last, last.page == before.mark {
            openers.append(last)
        }
        return .noPress
    }

    /// What stands on show changed from `before` to `now`: the line to send VoiceOver to, the first in `now` that did
    /// not stand in `before`, whatever stands above it. A line that comes back, or stands under a new key, is a new
    /// one. Nil where no line came up, and where the page is a new one: VoiceOver meets its lines in the page's own
    /// order. A line that still waits goes on waiting while it stands on that page, until another comes up.
    mutating func meets(from before: Stand, to now: Stand) -> Line? {
        guard now.page == before.page else {
            owed = nil
            return nil
        }
        if let line = now.lines.first(where: { !before.lines.contains($0) }) {
            owed = line
            cameUp += 1
            return line
        }
        if let line = owed, !now.lines.contains(line) {
            owed = nil
        }
        return nil
    }

    /// The system reports VoiceOver on the element with this identifier (nil: on one that has none). Where that is the
    /// line VoiceOver has to meet, the line is returned and waits no more; else nil.
    mutating func stands(on id: String?) -> Line? {
        guard let line = owed, line.id == id else { return nil }
        owed = nil
        return line
    }

    /// Whether the line that came up as the `time`th still waits for VoiceOver.
    func waits(_ time: Int) -> Bool {
        owed != nil && cameUp == time
    }

    /// The line that waits, if one does, waits no more, though VoiceOver was not reported on it.
    mutating func letGo() {
        owed = nil
    }

    /// Whether a press counts now: with VoiceOver on, none does while a line waits for it. A choice, a tick, an entry
    /// of a list and the way back are no presses: they go on answering.
    func pressCounts(voiceOver: Bool) -> Bool {
        !voiceOver || owed == nil
    }

    /// The accessibility identifier of `element`, the one the system says VoiceOver stands on; nil where it has none or
    /// doesn't tell. SwiftUI's own elements are of no public class, so such an element is asked only if it answers to
    /// that name.
    @MainActor
    static func identifier(of element: Any?) -> String? {
        if let named = element as? UIAccessibilityIdentification {
            return named.accessibilityIdentifier
        }
        let name = NSSelectorFromString("accessibilityIdentifier")
        guard let object = element as? NSObject, object.responds(to: name) else { return nil }
        return object.perform(name)?.takeUnretainedValue() as? String
    }
}

/// VoiceOver's focus on a press or on a line it has to meet, where the list's view keeps one: the element with this id
/// takes it when the list's view sends it there (`RowVoiceOverTarget`). Without a binding the element is drawn as it is.
struct RowSpokenFocus: ViewModifier {
    let focus: AccessibilityFocusState<String?>.Binding?
    let id: String

    @ViewBuilder
    func body(content: Content) -> some View {
        if let focus = focus {
            content.accessibilityFocused(focus, equals: id)
        } else {
            content
        }
    }
}
