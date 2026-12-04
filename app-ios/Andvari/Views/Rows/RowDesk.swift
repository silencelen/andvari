import AndvariCore
import SwiftUI

/// A file a press made, held until the system's sheet for saving a file has taken it.
struct RowFile {
    let data: Data
    let name: String
    /// The file of the shared code it was copied from, which is told what became of it.
    let made: IphoneFile
}

/// One typed text, with the list's key and the input's reset number it was typed under: it counts only while both are
/// still the list's, so a new screen or a reset forgets it at once, in the same pass that draws the new list.
struct RowTyped {
    let text: String
    let key: String
    let reset: Int32
}

/// An input whose start text was asked for: under this key, this id and this reset number it is never asked again.
struct RowAsked: Hashable {
    let key: String
    let id: String
    let reset: Int32
}

/// What the row views need to know of the whole list: every input with its reset number, every press by its id
/// (the rows inside a notice and an ask included), the inputs that start with a text, the way back drawn in the bar, and
/// the question drawn over the screen.
struct RowShape {
    let key: String
    let resets: [String: Int32]
    let presses: [String: IphoneRow.Press]
    /// The inputs that start with a text, by id.
    let starts: [String: IphoneRow.Input]
    let back: IphoneRow.Back?
    let over: IphoneRow.Ask?
    /// The key and every input with its reset number: it changes exactly when a typed text may have to be forgotten.
    let signature: String

    init(_ list: IphoneRowList) {
        var resets: [String: Int32] = [:]
        var presses: [String: IphoneRow.Press] = [:]
        var starts: [String: IphoneRow.Input] = [:]
        func walk(_ rows: [IphoneRow]) {
            for row in rows {
                switch row {
                case let input as IphoneRow.Input:
                    resets[RowNames.id(input)] = input.reset
                    if input.start != nil {
                        starts[RowNames.id(input)] = input
                    }
                case let press as IphoneRow.Press:
                    presses[RowNames.id(press)] = press
                case let notice as IphoneRow.Notice:
                    if let dismiss = notice.dismiss {
                        presses[RowNames.id(dismiss)] = dismiss
                    }
                    if let action = notice.action {
                        presses[RowNames.id(action)] = action
                    }
                case let ask as IphoneRow.Ask:
                    walk(ask.body)
                    presses[RowNames.id(ask.yes)] = ask.yes
                    presses[RowNames.id(ask.no)] = ask.no
                default:
                    break
                }
            }
        }
        walk(list.rows)
        var back: IphoneRow.Back?
        var over: IphoneRow.Ask?
        for row in list.rows {
            if back == nil, let found = row as? IphoneRow.Back {
                back = found
            }
            if over == nil, let found = row as? IphoneRow.Ask, found.over {
                over = found
            }
        }
        key = list.screenKey
        self.resets = resets
        self.presses = presses
        self.starts = starts
        self.back = back
        self.over = over
        signature = list.screenKey + "|" + resets.keys.sorted().map { "\($0)=\(resets[$0] ?? 0)" }.joined(separator: "|")
    }
}

/// A row with its id, for `ForEach`.
struct RowItem: Identifiable {
    let id: String
    let row: IphoneRow

    static func of(_ rows: [IphoneRow]) -> [RowItem] {
        rows.map { RowItem(id: RowNames.id($0), row: $0) }
    }
}

/// What every row view is handed: the list's shape, the shared code's screens (for a tick and an echo), and the
/// focus of the list's inputs.
struct RowContext {
    let shape: RowShape
    let screens: IphoneScreens
    let focus: FocusState<String?>.Binding
}

/// The text a person types into a list's inputs, by the input's id, which hidden fields are shown for now, and a file
/// waiting to be saved. Typed text lives here only: it reaches the shared code through an echoed input's change or
/// through a press that names the input in its `sends`, and is never printed or logged. Every call comes from a view,
/// on the main thread, as `IphoneModel` calls the shared code.
@MainActor
final class RowDesk: ObservableObject {
    @Published private var typed: [String: RowTyped] = [:]
    /// The starts already asked for; a start's answer lives in `typed` only.
    private var asked: Set<RowAsked> = []
    @Published private(set) var revealed: Set<String> = []
    private var revealedKey = ""
    @Published var fileToSave: RowFile?
    /// The file of a sheet that has just closed, kept until its end is told.
    var closedSaving: RowFile?
    /// The tap of the press that asks a file whose chooser is open; nil while none is.
    @Published var fileAsker: IphoneTap?
    /// The tap of a chooser that has just closed, kept until its answer takes it or the next chooser opens.
    var closedAsker: IphoneTap?
    /// The system's way of opening a web address, handed in by the list's view from its environment; nil until it is.
    var opener: OpenURLAction?

    /// Every list's desk that is alive now, held weakly: a desk goes from here when its list's view lets go of it.
    private static let alive = NSHashTable<RowDesk>.weakObjects()

    init() {
        RowDesk.alive.add(self)
    }

    /// The vault locked, its person signed out or the app went to the background: the sheet for saving a file of every
    /// list ends, its file is told it was not saved, and no desk keeps the file's bytes any more.
    static func endEverySaving() {
        for desk in alive.allObjects {
            desk.takeSaving()?.made.notSaved()
        }
    }

    /// The text of input `id`, or nothing where it was typed under another key or another reset number.
    func text(_ id: String, shape: RowShape) -> String {
        guard let entry = typed[id], let reset = shape.resets[id], entry.key == shape.key, entry.reset == reset else {
            return ""
        }
        return entry.text
    }

    func setText(_ text: String, id: String, shape: RowShape) {
        guard let reset = shape.resets[id] else { return }
        typed[id] = RowTyped(text: text, key: shape.key, reset: reset)
    }

    /// Forgets every text that no longer counts (another key, another reset number, an input the list no longer has),
    /// and every shown field the list no longer has; under a new key every field is hidden again. Then each input that
    /// starts with a text is asked for it once under its key and reset number; an answer becomes its typed text where
    /// none counts yet, and is forgotten as typed text is. A start text is not echoed.
    func keep(_ shape: RowShape) {
        typed = typed.filter { pair in
            pair.value.key == shape.key && shape.resets[pair.key] == pair.value.reset
        }
        asked = asked.filter { mark in
            mark.key == shape.key && shape.resets[mark.id] == mark.reset
        }
        for (id, input) in shape.starts {
            guard let reset = shape.resets[id] else { continue }
            let mark = RowAsked(key: shape.key, id: id, reset: reset)
            guard !asked.contains(mark) else { continue }
            asked.insert(mark)
            guard let started = RowNames.start(input) else { continue }
            if let entry = typed[id], entry.key == shape.key, entry.reset == reset {
                continue
            }
            typed[id] = RowTyped(text: started, key: shape.key, reset: reset)
        }
        if revealedKey != shape.key {
            revealed = []
            revealedKey = shape.key
        }
        revealed = revealed.filter { shape.resets[$0] != nil }
    }

    func isRevealed(_ id: String) -> Bool {
        revealed.contains(id)
    }

    func toggleRevealed(_ id: String) {
        if revealed.contains(id) {
            revealed.remove(id)
        } else {
            revealed.insert(id)
        }
    }

    /// Whether a press can be pressed now: the row enables it, it is not busy, and every input it sends holds text;
    /// an input in its `mayBeEmpty` never holds it back.
    func canPress(_ row: IphoneRow.Press, shape: RowShape) -> Bool {
        guard row.enabled, !row.busy else { return false }
        for id in row.sends where text(id, shape: shape).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return false
        }
        return true
    }

    /// A press with the texts of exactly its `sends` and its `mayBeEmpty`, the latter empty where nothing was typed. A press that returns a file asks the shared code for it and
    /// keeps it for the system's sheet for saving a file. A press that gives a clip asks the shared code for it and
    /// copies it with its own time; it keeps nothing. A press that asks a file opens the chooser for its tap. A press
    /// that opens an address asks the shared code for it at this tap and opens it; it keeps nothing.
    func press(_ row: IphoneRow.Press, shape: RowShape) {
        guard canPress(row, shape: shape) else { return }
        var given: [String: String] = [:]
        for id in row.sends {
            given[id] = text(id, shape: shape)
        }
        for id in row.mayBeEmpty {
            given[id] = text(id, shape: shape)
        }
        if row.asksFile {
            closedAsker = nil
            fileAsker = row.tap
        } else if row.opensAddress {
            if let address = row.tap.address(), let url = WebAddress.url(address) {
                opener?(url)
            }
        } else if row.givesClip {
            if let clip = RowNames.clip(row.tap) {
                Clipboard.copy(clip.text, goneAfter: clip.goneAfter)
            }
        } else if row.returnsFile {
            if let file = RowNames.file(row.tap, typed: given) {
                takeSaving()?.made.notSaved()
                fileToSave = file
            }
        } else {
            RowNames.press(row.tap, typed: given)
        }
    }

    /// The file a run of a press handed the list's form, taken once and kept for the system's sheet for saving a file;
    /// nothing where none waits for this list.
    func takeFile(_ list: IphoneRowList) {
        if let file = RowNames.takeFile(list) {
            takeSaving()?.made.notSaved()
            fileToSave = file
        }
    }

    /// The sheet for saving a file closed: its file is kept until its end is told. A second closing changes nothing.
    func closeSaving() {
        if let open = fileToSave {
            closedSaving = open
            fileToSave = nil
        }
    }

    /// The file whose end is to be told, whether its sheet has closed yet or not; afterwards neither place keeps it.
    func takeSaving() -> RowFile? {
        let saving = fileToSave ?? closedSaving
        closedSaving = nil
        if fileToSave != nil {
            fileToSave = nil
        }
        return saving
    }

    /// The chooser closed: its tap is kept for its answer, and no chooser is open. A second closing changes nothing.
    func closeAsker() {
        if let open = fileAsker {
            closedAsker = open
            fileAsker = nil
        }
    }

    /// The tap the chooser's answer goes to, whether the chooser has closed yet or not; afterwards neither is kept.
    func takeAsker() -> IphoneTap? {
        let asker = fileAsker ?? closedAsker
        closedAsker = nil
        if fileAsker != nil {
            fileAsker = nil
        }
        return asker
    }
}
