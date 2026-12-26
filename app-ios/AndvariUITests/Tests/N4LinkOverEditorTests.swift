import XCTest

/// Checks that a link handed to the app over the vault list opens its page. XCUIApplication.open(_:) hands the link over
/// by launching the app, and that locks an open vault, as any trip away from the app does: the link waits behind the lock
/// screen, and its page opens after the unlock. In the simulator every link arrives this way, so none can reach an item's
/// editor with a change in it. That side is proven in core: the editor's question before it leaves, and what it does with
/// a link, in IphoneLinkOverEditorTest and IphoneLinkOverEditorAnswersTest, and what a lock does with unsaved work in
/// EditorLockCutTest. The link is a connect link that a second account makes with tools/uitest-seed `connect-link` on the
/// job's own loopback server, so it opens nothing outside this machine; it lasts an hour, and the test revokes it when it
/// ends. XCTest's own log names the link as it hands it over; the test itself never prints it.
///
/// The link is made while the app waits over the list, by a server call that can take up to 320 s. Where the app's
/// process is gone, open(_:) starts a new one: a crash or a kill in that wait would come back as a new process at the
/// lock screen, which the hand-over would take for its own lock. So the hand-over first checks that the app's process
/// still runs, and test02 proves that check: it ends the app where test01 waits for its link, and the hand-over must
/// fail.
final class N4LinkOverEditorTests: UITestCase {
    /// The start of the failure line for a hand-over to an app whose process is gone; test02's matcher looks for it.
    private static let goneBeforeTheHandOver = "the app's process was gone before the link was handed over"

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
            guard openLinkOverTheList(link) else { return }
            pressNew(linkPageCancel, "the Cancel of the link's page")
            expectNewScreen(.vaultList)
        }
    }

    /// The hand-over fails when the app's process ended while its link was made: it does not open the link's page in a
    /// new process. The app is ended where test01 waits for its link, as a crash or a kill there would end it. Only the
    /// hand-over's own failure over a gone process is expected; any other failure counts as it always would. The test
    /// ends with the app closed on purpose.
    func test02_TheHandOverFailsWhenTheAppEndedWhileItsLinkWasMade() {
        launchNewScreens()
        reachNewVault()
        letTheAppEndClosed(because: "it ends the app while the link is made, to prove that the hand-over then fails")
        app.terminate()
        guard let link = madeLink() else { return }

        step("01-the-hand-over-fails-when-the-app-ended-while-its-link-was-made") {
            let gone = XCTExpectedFailure.Options()
            gone.issueMatcher = { issue in issue.compactDescription.contains(N4LinkOverEditorTests.goneBeforeTheHandOver) }
            let opened = XCTExpectFailure("the hand-over fails when the app's process ended while its link was made", options: gone) {
                openLinkOverTheList(link)
            }
            XCTAssertFalse(opened, "the link was handed over to an app whose process ended while the link was made: open(_:) started a new one, and the link's page opened in it")
        }
    }

    /// The link handed to the app over the vault list, and its page waited for, behind the lock screen where one comes.
    /// First the app's own process must still run, the one that waited over the list while the link was made: where
    /// that process is gone, open(_:) starts a new one, which opens at the lock screen, and this would take that for
    /// the hand-over's own lock. That failure says "crashed", which uitest/summarize.py classes as a crash or a
    /// timeout, so a retry that passes cannot hide it. False, with the test failed, where the process was gone or the
    /// page did not show.
    private func openLinkOverTheList(_ link: URL) -> Bool {
        let before = app.state
        if !appProcessStands(before) {
            XCTFail("\(N4LinkOverEditorTests.goneBeforeTheHandOver) (state \(before.rawValue)): it crashed, was killed, or iOS ended it in the background while the link was made; open(_:) would silently start a new one")
            return false
        }
        // Handing the link over launches the app, which locks the vault first, so the page opens after the unlock.
        // Where no lock comes, the page opens at once.
        app.open(link)
        if !waitUntil(30, { self.linkPageConnect.exists || self.currentNewScreen() == .locked }) {
            dumpTree(app, as: "no-link-page-or-lock-over-the-list")
            XCTFail("a link handed to the app over the vault list showed neither its page nor the lock screen within 30 s; on show: \(newScreenOnShow())")
            return false
        }
        if currentNewScreen() == .locked {
            typeNewUnlock()
            if !waitUntil(30, { self.linkPageConnect.exists }) {
                dumpTree(app, as: "no-link-page-after-the-unlock")
                XCTFail("a link handed to the app over the vault list met the lock screen, and its page did not show within 30 s of the unlock; on show: \(newScreenOnShow())")
                return false
            }
        }
        return true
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
