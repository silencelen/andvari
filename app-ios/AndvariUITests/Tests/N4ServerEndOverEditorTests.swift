import XCTest

/// The server ends the app's session while an item's editor holds a change nobody saved: another device of the account
/// removes the account's signed-in iPhone devices, this one among them (tools/uitest-seed `app-device revoke`). The server's push ends
/// the session while the editor stands. The app keeps its copy, so the lock screen comes, and its notice that the server
/// ended the session says, in a paragraph of its own, that what was typed was not kept. That paragraph names nothing.
/// The test first waits for the lock screen's notice, which shows the end arrived, and only then reads it.
/// At its end the account is signed in again, so the next class finds the app as every class does.
final class N4ServerEndOverEditorTests: UITestCase {
    /// The paragraph that says the typed work was not kept, as the app says it.
    private static let notKeptParagraph = "You were editing an item, and the changes you hadn't saved weren't kept."

    /// What the test types into the editor's name field: its own, so that a notice holding it is told apart.
    private lazy var typed = " typed " + newRunStamp()

    /// Whether the server was asked to end the session, so that the test's end signs in again.
    private var endAsked = false

    private var endNotice: XCUIElement { element("lock.end") }

    override func tearDown() {
        if endAsked {
            signInAgain()
        }
        endAsked = false
        super.tearDown()
    }

    func test01_TheServerEndingTheSessionUnderAnEditorSaysTheWorkWasNotKept() {
        launchNewScreens()
        reachNewVault()
        step("01-an-editor-with-a-change") {
            guard let itemId = openNewEntry(named: Fixture.secondItem), let root = openNewItemEditor(itemId: itemId) else {
                XCTFail("no editor of \(Fixture.secondItem) to type into; on show: \(newScreenOnShow())")
                return
            }
            enter(typed, into: element(root + ".name"), what: "the editor's name field")
        }

        step("02-another-device-removes-this-one") {
            endAsked = true
            if let error = OtherDevice.revokeAppDevice() {
                XCTFail("another device of the account could not remove this device; the test site answered: \(error)")
                return
            }
            // Staged only once the app has it: the end of the session brings the lock screen and its notice.
            if !waitUntil(120, { self.endNotice.exists }) {
                dumpTree(app, as: "server-end-no-notice")
                XCTFail("the server's end of the session did not reach the app within 120 s while the editor stood: no lock screen with its notice that the server ended the session, so nothing was staged; on show: \(newScreenOnShow())")
                return
            }
        }

        step("03-the-notice-says-the-typed-work-was-not-kept") {
            let said = words(of: endNotice)
            if !said.contains(Self.notKeptParagraph) {
                dumpTree(app, as: "server-end-nothing-said")
                XCTFail("the lock screen's notice that the server ended the session says nothing of the typed work that was not kept; it says: \(said)")
                return
            }
            XCTAssertFalse(said.contains(Fixture.secondItem), "the notice names the item whose typed work was not kept: \(said)")
            XCTAssertFalse(said.contains(typed.trimmingCharacters(in: .whitespaces)), "the notice holds what was typed: \(said)")
        }
    }

    /// Every word an element and the texts inside it say, one per line.
    private func words(of element: XCUIElement) -> String {
        let inner = element.descendants(matching: .staticText).allElementsBoundByIndex.map(\.label)
        return ([element.label] + inner).filter { !$0.isEmpty }.joined(separator: "\n")
    }

    /// After the server's end: the lock screen's Sign in again, then the vault as every class reaches it.
    private func signInAgain() {
        let again = element("lock.signInAgain")
        if waitUntil(10, { again.exists }) {
            pressNew(again, "the lock screen's Sign in again")
        }
        reachNewVault()
    }
}
