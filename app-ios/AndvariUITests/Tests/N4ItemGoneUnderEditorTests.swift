import XCTest

/// Another device of the account deletes an item while its editor here holds a change nobody saved. The editor goes with
/// its item, and once it has gone, the vault's page says that what was typed was not kept. That line names nothing: the
/// item is no longer there to lend its name. The item is the test's own login, saved here first, and another device
/// deletes it by its name (tools/uitest-seed `item delete`). The deletion reaches the app by the server's push while the
/// editor stands. So the test first waits for the editor to go and for the vault list to stand, which shows that the
/// deletion arrived, and only then looks for the line.
///
/// That line waits while an older notice about lost work stands, and on the iPhone such a notice goes only with its
/// Close. A test that was cut off with unsaved work in an editor leaves one for the next start. So this test first closes
/// every notice that stands over the list.
final class N4ItemGoneUnderEditorTests: UITestCase {
    /// The line that says the typed work was not kept, as the app says it.
    private static let notKeptLine = "The item you were editing isn't available here anymore, so the changes you hadn't saved weren't kept."

    private lazy var stamp = newRunStamp()
    /// The test's own login, made here and deleted by another device: its name tells it apart from every other item.
    private lazy var itemName = "Gone " + stamp
    /// What the test types into the editor's name field.
    private lazy var typed = " typed " + stamp

    /// Whether the login was saved here and not yet deleted, so that the test's end deletes it.
    private var itemMade = false

    override func tearDown() {
        let undeleted = itemMade ? OtherDevice.deleteItem(named: itemName) : nil
        itemMade = false
        super.tearDown()
        if let error = undeleted {
            XCTFail("the test's login \(itemName) was not deleted at the test's end: \(error)")
        }
    }

    func test01_AnItemDeletedElsewhereUnderItsEditorSaysTheWorkWasNotKept() {
        launchNewScreens()
        reachNewVault()
        if !closeStandingNotices() { return }
        var root = ""
        step("01-the-tests-own-login") {
            if addNewLogin(named: itemName, user: "gone.user", password: "Gn4-Qx7") {
                itemMade = true
            }
        }
        if !itemMade { return }

        step("02-its-editor-with-a-change") {
            guard let itemId = openNewEntry(named: itemName), let editor = openNewItemEditor(itemId: itemId) else {
                XCTFail("no editor of the test's login \(itemName) to type into; on show: \(newScreenOnShow())")
                return
            }
            root = editor
            enter(typed, into: element(root + ".name"), what: "the editor's name field")
        }

        step("03-another-device-deletes-the-item") {
            if let error = OtherDevice.deleteItem(named: itemName) {
                XCTFail("another device of the account could not delete the test's login; the test site answered: \(error)")
                return
            }
            itemMade = false
            // Staged only once the app has it: the editor goes when its item is no longer there, onto the vault list.
            // A lock would take the editor too, so the list must stand, never the lock screen.
            let field = element(root + ".name")
            if !waitUntil(120, { !field.exists }) {
                dumpTree(app, as: "gone-editor-stayed")
                XCTFail("the deletion elsewhere did not reach the app within 120 s while the editor stood, so nothing was staged; on show: \(newScreenOnShow())")
                return
            }
            expectNewScreen(.vaultList, timeout: 30)
        }

        step("04-the-vault-says-the-typed-work-was-not-kept") {
            let line = app.descendants(matching: .any).matching(NSPredicate(
                format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "vault.", Self.notKeptLine
            )).firstMatch
            if !waitUntil(30, { line.exists }) {
                dumpTree(app, as: "gone-nothing-said")
                XCTFail("the editor went with its item, and nothing said that what was typed was not kept; on show: \(newScreenOnShow())")
                return
            }
            let said = line.label
            XCTAssertFalse(said.contains(itemName), "the line names the item, which is no longer there: \(said)")
            XCTAssertFalse(said.contains(typed.trimmingCharacters(in: .whitespaces)), "the line holds what was typed: \(said)")
        }
    }

    /// Closes the vault's own notices, one after another, until none stands over the list. False, with the test failed,
    /// where one stays or a fifth had to be closed.
    private func closeStandingNotices() -> Bool {
        let close = app.buttons.matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.contentNotice.", ".close"
        )).firstMatch
        for _ in 1...5 {
            if !waitUntil(3, { close.exists }) { return true }
            // Its id carries the notice's number, so the Close of the next notice has another id.
            let id = close.identifier
            pressNew(close, "the Close of a notice that stood before the test")
            if !waitUntil(15, { !self.element(id).exists }) {
                dumpTree(app, as: "gone-old-notice-stayed")
                XCTFail("a notice that stood before the test was still there 15 s after its Close, so nothing was staged; on show: \(newScreenOnShow())")
                return false
            }
        }
        dumpTree(app, as: "gone-old-notices-kept-coming")
        XCTFail("five notices stood over the vault list, one after another, so the test stopped there and nothing was staged; on show: \(newScreenOnShow())")
        return false
    }
}
