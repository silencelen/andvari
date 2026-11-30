import XCTest

/// The new engine's first screen, drawn by a Debug build started with `-AndvariNewEngine`. It needs no server and no
/// seeded account: a fresh install shows the first screen. The root draws the rows the shared code hands for the screen
/// on show; the first screen has no rows of its own yet, so its list is the one line of a screen not drawn, under an id
/// that holds the screen's class. When it fails, it prints what the app shows, so the job's log says why.
final class BridgeUITests: XCTestCase {
    private let app = XCUIApplication(bundleIdentifier: "com.silencelen.andvari")

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    func testNewEngineDrawsTheFirstScreen() {
        app.launchArguments = ["-AndvariNewEngine"]
        app.launch()

        let line = app.descendants(matching: .any).matching(identifier: "notDrawn.FirstRun").firstMatch
        guard line.waitForExistence(timeout: 60) else {
            XCTFail("no row of the first screen on the new root; \(describeScreen())")
            return
        }
    }

    /// Everything the app shows as text, printed in full, and the root's phase and reason lines in a short form for the
    /// failure's own message.
    private func describeScreen() -> String {
        print("BridgeUITests: the app's static texts:")
        for text in app.staticTexts.allElementsBoundByIndex {
            print("BridgeUITests:   [\(text.identifier)] \(text.label)")
        }
        print("BridgeUITests: the app's element tree:\n\(app.debugDescription)")
        // XCUIApplication.State: 1 not running (the app ended, a crash among others), 4 running in the foreground.
        return "app state: \(app.state.rawValue); phase: \(label(of: "new-root-phase")); not built: \(label(of: "new-root-not-built"))"
    }

    private func label(of identifier: String) -> String {
        let element = app.staticTexts[identifier]
        return element.exists ? "\"\(element.label)\"" : "absent"
    }
}
