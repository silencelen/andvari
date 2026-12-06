import XCTest

/// What Safari and the system show when a web page asks for a passkey, on the test site's passkey.html. The app is never
/// opened and no ceremony is completed: the test asserts only that the page loaded and has the passkey API, and records
/// everything else (the page's facts, each call's answer, the trees of Safari and of the home screen's process while a
/// sheet may be up). Whatever the system shows or refuses, the test passes and closes what came up.
final class N9ePasskeyLookTests: UITestCase {
    private static let page = Fixture.siteOrigin + "/passkey.html"
    private static let heading = "Passkey look"
    /// The usual names of the press that closes a system sheet without going on.
    private static let closeNames = ["Cancel", "Close", "Not Now"]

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
            look(pressing: "Create a passkey", answer: "create: ", name: "passkey-create", reopen: true)
        }
        step("passkey-sign-in") {
            look(pressing: "Sign in with a passkey", answer: "get: ", name: "passkey-sign-in", reopen: false)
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

    /// Press one of the page's buttons, record what follows, then close whatever came up: a new press of one of the
    /// usual closing names in Safari or in springboard, else the home button (and the page again when [reopen]).
    private func look(pressing title: String, answer prefix: String, name: String, reopen: Bool) {
        let browser = safari
        let board = springboard
        let button = browser.webViews.buttons[title]
        if !waitWithoutAnswering(5, { button.exists }) {
            dumpTree(browser, as: name + "-no-button")
            XCTContext.runActivity(named: name + " the page's button is not on show") { _ in }
            return
        }
        let beforePage = labelsOutsidePage(browser)
        let beforeBoard = labelsOutsidePage(board)
        tapWhereItIs(button, in: browser)
        let answer = pageLine(startingWith: prefix)
        _ = waitWithoutAnswering(15) { answer.exists || !self.labelsAdded(browser, beforePage, board, beforeBoard).isEmpty }
        // A sheet still coming up is given a moment, so that the trees hold it whole.
        Thread.sleep(forTimeInterval: 1.5)
        dumpTree(browser, as: name + "-safari")
        dumpTree(board, as: name + "-springboard")
        let line = answer.exists ? answer.label : "no answer line within 15 s"
        let onShow = labelsAdded(browser, beforePage, board, beforeBoard)
        XCTContext.runActivity(named: name + " " + line + "; new on show: " + onShow.joined(separator: " | ")) { _ in }

        // The first closing press that was not there before the button was pressed, tried once.
        let places: [(XCUIApplication, Set<String>, String)] = [(browser, beforePage, "safari"), (board, beforeBoard, "springboard")]
        let closedWith = pressClosing(places)
        if let closedWith = closedWith {
            XCTContext.runActivity(named: name + " closed with " + closedWith) { _ in }
            if reopen && !browser.webViews.buttons[title].exists {
                openInSafari(N9ePasskeyLookTests.page, heading: N9ePasskeyLookTests.heading)
            }
        } else if !onShow.isEmpty || !answer.exists || !labelsAdded(browser, beforePage, board, beforeBoard).isEmpty {
            XCTContext.runActivity(named: name + " closed with the home button") { _ in }
            XCUIDevice.shared.press(.home)
            Thread.sleep(forTimeInterval: 1)
            if reopen {
                openInSafari(N9ePasskeyLookTests.page, heading: N9ePasskeyLookTests.heading)
            }
        } else {
            XCTContext.runActivity(named: name + " nothing came up to close") { _ in }
        }
        shot(name + "-after")
    }
}
