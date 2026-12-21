import XCTest

/// A press above an editor that holds a change nobody saved, where the press would open a page of its own in the
/// editor's place: the editor's own question comes first. Keep editing keeps the editor with what was typed and opens
/// nothing; Leave closes the editor and opens the page. Two such presses stand above every page of the open vault:
/// Compare codes on the prompt of a contact who shows up under another key, pressed here over an item's editor, and
/// Finish on the offer of a move left unfinished, pressed here over a new item's editor.
///
/// Drawn over the demo vault of a Debug build (`-AndvariDemoVault`, beside `-AndvariDemoKeyChanged` or
/// `-AndvariDemoMoveUnfinished`, which stage the prompt or the offer; no server). The class has part 0 in
/// app-ios/uitest/parts.txt, so the pictures job runs it after the pages shown as sheets, in every run that names no
/// tests. Never run it by naming it: a run that names its tests sends them to the UI-test job, whose release framework
/// hands out no demo, and there every test of this class fails at its first check, whatever the app does.
final class N4NoticeOverEditorTests: UITestCase {
    /// The launch argument of a Debug build that draws over the demo vault, signed in and open.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// Beside it: the demo account's first contact shows up under another key.
    private static let keyChangedArgument = "-AndvariDemoKeyChanged"
    /// Beside it: a move of the demo's shared vault was left unfinished.
    private static let moveUnfinishedArgument = "-AndvariDemoMoveUnfinished"
    /// The demo's login whose editor is opened here.
    private static let demoLogin = "GitHub"

    /// What the test types into the editor's name field: its own, so that what the field holds tells it apart.
    private lazy var typedName = "Notice " + newRunStamp()

    /// Compare codes on the prompt of the contact under another key; its id holds the prompt's number.
    private var compareCodes: XCUIElement { idBetween("vault.above.prompts.key.", ".compare") }
    /// Finish on the offer of the move left unfinished; its id holds the offer's number.
    private var finishMove: XCUIElement { idBetween("vault.above.unfinishedMove.", ".finish") }
    /// The Close of the comparison of codes, which stands on that page whatever its step.
    private var comparisonClose: XCUIElement { element("vault.compare.close") }
    /// The title of the page of a move; its id holds the move's number.
    private var moveTitle: XCUIElement { idBetween("vault.move.", ".title") }
    /// The Close of the page of a move; its id holds the move's number.
    private var moveClose: XCUIElement { idBetween("vault.move.", ".close") }

    func test01_CompareCodesOverAnItemsEditorAsksFirst() {
        guard launchOverDemoVault(Self.keyChangedArgument) else { return }
        var root = ""
        step("01-an-items-editor-with-a-change") {
            require(compareCodes, "Compare codes on the prompt of the contact under another key, above the vault list")
            guard let itemId = openNewEntry(named: Self.demoLogin), let editor = openNewItemEditor(itemId: itemId) else {
                XCTFail("no editor of \(Self.demoLogin) to type into; on show: \(newScreenOnShow())")
                return
            }
            root = editor
            enter(typedName, into: element(root + ".name"), what: "the editor's name field")
        }

        step("02-compare-codes-asks-the-editors-question") {
            pressNew(compareCodes, "Compare codes on the prompt above the editor")
            let keep = newOverButton(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving", timeout: 30, anywhere: false, required: false)
            if keep == nil {
                failWithWhatThePressLeft(root: root, page: comparisonClose, pageName: "the comparison of codes", close: comparisonClose)
            }
        }

        step("03-keep-editing-keeps-the-editor-and-opens-nothing") {
            keepEditingKeeps(root: root, page: comparisonClose, pageName: "the comparison of codes")
        }

        step("04-leave-closes-the-editor-and-opens-the-comparison") {
            pressNew(compareCodes, "Compare codes on the prompt above the editor")
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
            require(comparisonClose, "the Close of the comparison of codes after Leave", timeout: 30)
            XCTAssertFalse(newEditorBack.exists, "the editor still stands under the comparison of codes after Leave")
        }
    }

    func test02_FinishOverANewItemsEditorAsksFirst() {
        guard launchOverDemoVault(Self.moveUnfinishedArgument) else { return }
        var root = ""
        step("01-a-new-items-editor-with-a-change") {
            require(finishMove, "Finish on the offer of the move left unfinished, above the vault list")
            guard let editor = openNewLoginForm() else {
                XCTFail("no new login's editor to type into; on show: \(newScreenOnShow())")
                return
            }
            root = editor
            enter(typedName, into: element(root + ".name"), what: "the new login's name field")
        }

        step("02-finish-asks-the-editors-question") {
            pressNew(finishMove, "Finish on the offer above the new login's editor")
            let keep = newOverButton(root + ".leave.keep", words: "Keep editing", "the no of the new login's question before leaving", timeout: 30, anywhere: false, required: false)
            if keep == nil {
                failWithWhatThePressLeft(root: root, page: moveTitle, pageName: "the page of the move", close: moveClose)
            }
        }

        step("03-keep-editing-keeps-the-editor-and-opens-nothing") {
            keepEditingKeeps(root: root, page: moveTitle, pageName: "the page of the move")
        }

        step("04-leave-closes-the-editor-and-opens-the-move") {
            pressNew(finishMove, "Finish on the offer above the new login's editor")
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the new login's question before leaving")
            require(moveTitle, "the title of the page of the move after Leave", timeout: 30)
            XCTAssertFalse(newEditorBack.exists, "the new login's editor still stands under the page of the move after Leave")
        }
    }

    /// A new process over the demo vault with [staged] beside it, in English; false, with the test failed, where its list
    /// does not come.
    private func launchOverDemoVault(_ staged: String) -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoVaultArgument, staged, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "notice-no-demo-list")
            XCTFail("no vault list came within 60 s of a launch over the demo vault (only a Debug build draws over it); on show: \(newScreenOnShow())")
            return false
        }
        return true
    }

    /// The first element whose id starts with [start] and ends with [end]: a row whose id holds a number in between.
    private func idBetween(_ start: String, _ end: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", start, end)).firstMatch
    }

    /// Keep editing: the editor stays with what was typed, and [page], which the press would open, does not come.
    private func keepEditingKeeps(root: String, page: XCUIElement, pageName: String) {
        pressNewOver(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving")
        let name = element(root + ".name")
        require(name, "the editor's name field after Keep editing")
        XCTAssertTrue(holdsTyped(name), "the editor's name field lost what was typed when Keep editing answered; it holds \(heldLength(name)) characters")
        XCTAssertFalse(waitUntil(5, { page.exists }), "\(pageName) came after Keep editing, which drops the press")
        XCTAssertTrue(newEditorBack.exists && holdsTyped(name), "the editor with what was typed did not stay after Keep editing; on show: \(newScreenOnShow())")
    }

    private func holdsTyped(_ field: XCUIElement) -> Bool {
        ((field.value as? String) ?? "").contains(typedName)
    }

    private func heldLength(_ field: XCUIElement) -> Int {
        ((field.value as? String) ?? "").count
    }

    /// The press came over the editor without the editor's question: what stood instead, and, where it was [page], what
    /// the editor held once that page was left by its [close], said in the test's failure.
    private func failWithWhatThePressLeft(root: String, page: XCUIElement, pageName: String, close: XCUIElement) {
        dumpTree(app, as: "no-editor-question-under-the-press")
        var seen = "\(pageName) did not come either; on show: \(newScreenOnShow())"
        if page.exists {
            seen = "\(pageName) stood over the editor instead"
            pressNew(close, "the Close of \(pageName)")
            let name = element(root + ".name")
            if waitUntil(10, { name.exists }) {
                seen += "; after its Close the editor stood again, its name field "
                    + (holdsTyped(name) ? "still holding what was typed" : "without what was typed (\(heldLength(name)) characters)")
            } else {
                seen += "; after its Close no editor stood: \(newScreenOnShow())"
            }
        }
        XCTFail("a press above an editor with a change nobody saved did not ask the editor's question before leaving; \(seen)")
    }
}
