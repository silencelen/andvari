import XCTest

/// Checks that a link handed to the app over the vault list opens its page. XCUIApplication.open(_:) hands the link over
/// by launching the app, and that locks an open vault, as any trip away from the app does: the link waits behind the lock
/// screen, and its page opens after the unlock. In the simulator every link arrives this way, so none can reach an item's
/// editor with a change in it. That side is proven in core: the editor's question before it leaves, and what it does with
/// a link, in IphoneLinkOverEditorTest and IphoneLinkOverEditorAnswersTest, and what a lock does with unsaved work in
/// EditorLockCutTest. The link is a connect link that a second account makes with tools/uitest-seed `connect-link` on the
/// job's own loopback server, so it opens nothing outside this machine; it lasts an hour, and the test revokes it when it
/// ends. XCTest's own log names the link as it hands it over; the test itself never prints it.
final class N4LinkOverEditorTests: UITestCase {
    /// Whether a link was made for this test, so that its end revokes it.
    private var linkMade = false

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

    func test01_ALinkHandedToTheAppOpensItsPage() {
        launchNewScreens()
        reachNewVault()
        guard let link = madeLink() else { return }

        step("01-a-link-over-the-list-opens-its-page") {
            // Handing the link over launches the app, which locks the vault first, so the page opens after the unlock.
            // Where no lock comes, the page opens at once.
            app.open(link)
            if !waitUntil(30, { self.linkPageConnect.exists || self.currentNewScreen() == .locked }) {
                dumpTree(app, as: "no-link-page-or-lock-over-the-list")
                XCTFail("a link handed to the app over the vault list showed neither its page nor the lock screen within 30 s; on show: \(newScreenOnShow())")
                return
            }
            if currentNewScreen() == .locked {
                typeNewUnlock()
                if !waitUntil(30, { self.linkPageConnect.exists }) {
                    dumpTree(app, as: "no-link-page-after-the-unlock")
                    XCTFail("a link handed to the app over the vault list met the lock screen, and its page did not show within 30 s of the unlock; on show: \(newScreenOnShow())")
                    return
                }
            }
            pressNew(linkPageCancel, "the Cancel of the link's page")
            expectNewScreen(.vaultList)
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
}
