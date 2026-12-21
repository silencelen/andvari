import XCTest

/// A link opened while an item's editor holds a change nobody saved. The link waits behind the editor's own question
/// before leaving: Keep editing drops the link and keeps the editor with what was typed; Leave closes the editor and
/// opens the link's page. Over the vault list, with nothing to lose, the same link opens its page at once, which shows
/// that a link handed to the app reaches it at all. The link is a connect link that a second account makes on the job's
/// server (tools/uitest-seed `connect-link`); it is a capability, never printed, and revoked when the test ends.
final class N4LinkOverEditorTests: UITestCase {
    /// Whether a link was made for this test, so that its end revokes it.
    private var linkMade = false

    /// What the test types into the editor's name field: its own, so that what the field holds tells it apart.
    private lazy var typedName = " link " + newRunStamp()

    private var linkPageConnect: XCUIElement { element("vault.opened.connect") }
    private var linkPageCancel: XCUIElement { element("vault.opened.out") }

    override func tearDown() {
        let unrevoked = linkMade ? OtherDevice.revokeConnectLink() : nil
        linkMade = false
        super.tearDown()
        if let error = unrevoked {
            XCTFail("the test's connect link was not revoked: \(error)")
        }
    }

    func test01_ALinkWaitsBehindTheEditorsQuestionBeforeLeaving() {
        launchNewScreens()
        reachNewVault()
        guard let link = madeLink() else { return }

        step("01-a-link-over-the-list-opens-its-page") {
            app.open(link)
            if !waitUntil(30, { self.linkPageConnect.exists }) {
                dumpTree(app, as: "no-link-page-over-the-list")
                XCTFail("a link handed to the app over the vault list opened no page within 30 s, so the app was not given the link or did not open it; on show: \(newScreenOnShow())")
                return
            }
            pressNew(linkPageCancel, "the Cancel of the link's page")
            expectNewScreen(.vaultList)
        }

        var root = ""
        step("02-an-editor-with-a-change") {
            guard let itemId = openNewEntry(named: Fixture.secondItem), let editor = openNewItemEditor(itemId: itemId) else {
                XCTFail("no editor of \(Fixture.secondItem) to type into; on show: \(newScreenOnShow())")
                return
            }
            root = editor
            enter(typedName, into: element(root + ".name"), what: "the editor's name field")
        }

        step("03-the-link-asks-the-editors-question") {
            app.open(link)
            let keep = newOverButton(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving", timeout: 30, anywhere: false, required: false)
            if keep == nil {
                failWithWhatTheLinkLeft(root: root)
            }
        }

        step("04-keep-editing-keeps-the-editor-and-drops-the-link") {
            pressNewOver(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving")
            let name = element(root + ".name")
            require(name, "the editor's name field after Keep editing")
            XCTAssertTrue(holdsTyped(name), "the editor's name field lost what was typed when Keep editing answered the link; it holds \(heldLength(name)) characters")
            XCTAssertFalse(waitUntil(5, { self.linkPageConnect.exists }), "the link's page came after Keep editing, which drops the link")
            XCTAssertTrue(newEditorBack.exists && holdsTyped(name), "the editor with what was typed did not stay after Keep editing; on show: \(newScreenOnShow())")
        }

        step("05-leave-closes-the-editor-and-opens-the-link") {
            app.open(link)
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
            require(linkPageConnect, "the Connect of the link's page after Leave", timeout: 30)
            XCTAssertFalse(newEditorBack.exists, "the editor still stands under the link's page after Leave")
            pressNew(linkPageCancel, "the Cancel of the link's page")
        }
    }

    /// The connect link for this test, made by a second account; nil, with the test failed, where it was not made.
    private func madeLink() -> URL? {
        let made = OtherDevice.connectLink()
        guard let text = made.link else {
            XCTFail("no connect link was made for the test: \(made.error ?? "no answer")")
            return nil
        }
        linkMade = true
        guard let url = URL(string: text) else {
            XCTFail("the connect link made for the test is no address the test can hand to the app")
            return nil
        }
        return url
    }

    private func holdsTyped(_ field: XCUIElement) -> Bool {
        ((field.value as? String) ?? "").contains(typedName)
    }

    private func heldLength(_ field: XCUIElement) -> Int {
        ((field.value as? String) ?? "").count
    }

    /// The link came over the editor without the editor's question: what stood instead, and, where it was the link's
    /// page, what the editor held once that page was left by its Cancel, said in the test's failure.
    private func failWithWhatTheLinkLeft(root: String) {
        dumpTree(app, as: "no-editor-question-under-the-link")
        var seen = "the link's page did not come either; on show: \(newScreenOnShow())"
        if linkPageConnect.exists {
            seen = "the link's page stood over the editor instead"
            pressNew(linkPageCancel, "the Cancel of the link's page")
            let name = element(root + ".name")
            if waitUntil(10, { name.exists }) {
                seen += "; after its Cancel the editor stood again, its name field "
                    + (holdsTyped(name) ? "still holding what was typed" : "without what was typed (\(heldLength(name)) characters)")
            } else {
                seen += "; after its Cancel no editor stood: \(newScreenOnShow())"
            }
        }
        XCTFail("a link opened over an editor with a change nobody saved did not ask the editor's question before leaving; \(seen)")
    }
}
