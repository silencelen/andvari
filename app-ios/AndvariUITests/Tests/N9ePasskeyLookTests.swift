import XCTest

/// What Safari and the system show when a web page asks for a passkey, on the test site's passkey.html, and that each
/// call the page makes is recorded and leaves nothing open. The app is never opened and no ceremony is completed. The
/// page writes its facts on a line of their own, and each call's answer on one line once the call ends (`create: ` or
/// `get: `, then ok or the error's name and message). The test asserts that the page loaded and has the passkey API;
/// that each press brings the call's answer line or something outside the page within 15 s; that what came up closes
/// with one of the usual closing presses; and that once it has, the page has written the call's answer line, nothing
/// new stands outside the page in Safari or in springboard, and the page stands in Safari, in front. What the system
/// shows and what each call answered are recorded, not asserted: the page's facts, each call's answer, and the trees of
/// Safari and of the home screen's process while a sheet may be up.
final class N9ePasskeyLookTests: UITestCase {
    private static let page = Fixture.siteOrigin + "/passkey.html"
    private static let heading = "Passkey look"
    /// The usual names of the press that closes a system sheet without going on, matched exactly: the system's passkey
    /// sheet, which springboard draws over the page, names its own close press in lower case.
    private static let closeNames = ["Cancel", "Close", "close", "Not Now"]

    override func tearDown() {
        // No Safari window and no sheet over it is left for the class after this one.
        safari.terminate()
        XCUIDevice.shared.press(.home)
        super.tearDown()
    }

    func test01_APagesPasskeyCallsAreRecordedAndLeaveNothingOpen() {
        let browser = safari
        step("passkey-page") {
            openInSafari(N9ePasskeyLookTests.page, heading: N9ePasskeyLookTests.heading)
            XCTAssertTrue(browser.webViews.staticTexts[N9ePasskeyLookTests.heading].exists, "the passkey page did not show its heading")
            let facts = pageLine(startingWith: "facts: ")
            let line = waitWithoutAnswering(10, { facts.exists }) ? facts.label : "no facts line within 10 s"
            XCTContext.runActivity(named: "passkey-page " + line) { _ in }
            XCTAssertTrue(line.contains("\"PublicKeyCredential\":true"), "the page has no PublicKeyCredential; \(line)")
        }
        step("passkey-create") {
            look(pressing: "Create a passkey", answer: "create: ", name: "passkey-create")
        }
        step("passkey-sign-in") {
            look(pressing: "Sign in with a passkey", answer: "get: ", name: "passkey-sign-in")
        }
    }

    // MARK: - Helpers

    /// The page's line that starts with [prefix].
    private func pageLine(startingWith prefix: String) -> XCUIElement {
        safari.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    /// As waitUntil, but without answering the system's alerts: what comes up here is recorded, not closed.
    private func waitWithoutAnswering(_ timeout: TimeInterval, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while !condition() {
            if Date() >= deadline { return false }
            Thread.sleep(forTimeInterval: 0.5)
        }
        return true
    }

    /// The type and label of every element of [application] outside its web views and its status bar, from one
    /// snapshot: a sheet the system puts over the page shows here, the page's own lines and the clock do not.
    private func labelsOutsidePage(_ application: XCUIApplication) -> Set<String> {
        guard let root = try? application.snapshot() else { return [] }
        var labels = Set<String>()
        var pending: [XCUIElementSnapshot] = [root]
        var visited = 0
        while let next = pending.popLast(), visited < 4000 {
            visited += 1
            if next.elementType == .webView || next.elementType == .statusBar { continue }
            if !next.label.isEmpty { labels.insert("\(next.elementType.rawValue) \(next.label)") }
            pending.append(contentsOf: next.children)
        }
        return labels
    }

    /// What stands outside the page in Safari and in springboard now and was not there in the two earlier sets.
    private func labelsAdded(_ browser: XCUIApplication, _ beforePage: Set<String>, _ board: XCUIApplication, _ beforeBoard: Set<String>) -> [String] {
        labelsOutsidePage(browser).subtracting(beforePage).union(labelsOutsidePage(board).subtracting(beforeBoard)).sorted()
    }

    /// Presses the first closing name that was not there before, tried once; returns its name and place when it went away.
    private func pressClosing(_ places: [(XCUIApplication, Set<String>, String)]) -> String? {
        for (application, before, place) in places {
            for label in N9ePasskeyLookTests.closeNames {
                let candidate = application.buttons.matching(NSPredicate(format: "label == %@", label)).firstMatch
                if before.contains("\(XCUIElement.ElementType.button.rawValue) \(label)") || !candidate.exists { continue }
                tapWhereItIs(candidate, in: application)
                return waitWithoutAnswering(5, { !candidate.exists }) ? label + " in " + place : nil
            }
        }
        return nil
    }

    /// Press one of the page's buttons, record what follows, then close whatever came up with a new press of one of the
    /// usual closing names in Safari or in springboard, and assert what the call left. The page writes the call's
    /// answer line (`create: ` or `get: `) only once the call ends, and clears it at each press; while the system's
    /// sheet stands, the call has not ended. So: the press brings the answer line or something outside the page within
    /// 15 s; what came up closes with a closing press; and once it has, or where nothing came up, the answer line
    /// stands, nothing new stands outside the page, and the page stands in Safari, in front. A press that brings
    /// neither, or something that no closing press closes, fails the test after a picture of the screen; the tear-down
    /// closes Safari and what stands over it.
    private func look(pressing title: String, answer prefix: String, name: String) {
        let browser = safari
        let board = springboard
        let button = browser.webViews.buttons[title]
        if !waitWithoutAnswering(5, { button.exists }) {
            dumpTree(browser, as: name + "-no-button")
            shot(name + "-no-button")
            XCTFail("\(name): the page's button \(title) is not on show")
            return
        }
        let beforePage = labelsOutsidePage(browser)
        let beforeBoard = labelsOutsidePage(board)
        tapWhereItIs(button, in: browser)
        let answer = pageLine(startingWith: prefix)
        let cameUp = waitWithoutAnswering(15) { answer.exists || !self.labelsAdded(browser, beforePage, board, beforeBoard).isEmpty }
        // A sheet still coming up is given a moment, so that the trees hold it whole.
        Thread.sleep(forTimeInterval: 1.5)
        dumpTree(browser, as: name + "-safari")
        dumpTree(board, as: name + "-springboard")
        let line = answer.exists ? answer.label : "no answer line within 15 s"
        let onShow = labelsAdded(browser, beforePage, board, beforeBoard)
        XCTContext.runActivity(named: name + " " + line + "; new on show: " + onShow.joined(separator: " | ")) { _ in }
        if !cameUp {
            shot(name + "-nothing")
            XCTFail("\(name): the press of \(title) brought neither the page's answer line nor anything outside the page within 15 s, so the call was not recorded")
            return
        }

        // The first closing press that was not there before the button was pressed, tried once.
        let places: [(XCUIApplication, Set<String>, String)] = [(browser, beforePage, "safari"), (board, beforeBoard, "springboard")]
        if let closedWith = pressClosing(places) {
            XCTContext.runActivity(named: name + " closed with " + closedWith) { _ in }
        } else if !onShow.isEmpty || !labelsAdded(browser, beforePage, board, beforeBoard).isEmpty {
            shot(name + "-left-open")
            XCTFail("\(name): what came up after the press of \(title) did not close with any of \(N9ePasskeyLookTests.closeNames.joined(separator: ", ")), so it was left open; new on show: \(onShow.joined(separator: " | "))")
            return
        } else {
            XCTContext.runActivity(named: name + " nothing came up to close") { _ in }
        }

        // What the call left: its answer on the page, nothing new outside the page, and the page in front.
        let recorded = waitWithoutAnswering(10) { answer.exists }
        let cleared = waitWithoutAnswering(5) { self.labelsAdded(browser, beforePage, board, beforeBoard).isEmpty }
        let left = labelsAdded(browser, beforePage, board, beforeBoard)
        let pageInFront = browser.state == .runningForeground && browser.webViews.staticTexts[N9ePasskeyLookTests.heading].exists
        let answered = recorded ? answer.label : "no answer line"
        XCTContext.runActivity(named: name + " after the close: " + answered + "; still on show: " + left.joined(separator: " | ")) { _ in }
        shot(name + "-after")
        XCTAssertTrue(recorded, "\(name): the page wrote no line of the call's answer (one that starts with \"\(prefix)\") within 10 s of the close, so the call was not recorded")
        XCTAssertTrue(cleared, "\(name): something new still stands outside the page after the close: \(left.joined(separator: " | "))")
        XCTAssertTrue(pageInFront, "\(name): the page does not stand in Safari, in front, after the close (Safari's state \(browser.state.rawValue))")
    }
}
