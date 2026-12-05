import XCTest

/// What the Safari web extension's tests on the new screens need besides the helpers that exist. The app-side setup is
/// the new screens' own (requireNewAutoFillProvider, NewFillingDriver.swift); Settings, Safari, the extension's popup
/// and Face ID go through SystemDriver's helpers as they are, none of which looks at the app's screens. Added here is
/// only what a failure says: what Safari, the popup and the app had on show.
extension UITestCase {
    /// What is on show while a test works with the extension's popup: whether Safari is in front, whether the popup is
    /// open, which of its list headings stand, the labels of its first buttons (a login's row reads its name, then its
    /// username), what the page's username field holds, and the app's own screen.
    func newSafariExtOnShow() -> String {
        var parts: [String] = []
        let browser = safari
        if browser.state == .runningForeground {
            parts.append("Safari in front")
            let popup = popupWebView
            if popup.exists {
                parts.append("popup open")
                var headings: [String] = []
                for prefix in ["This site", "All logins", "Cards"] {
                    let heading = popupHeading(prefix)
                    if heading.exists { headings.append(heading.label) }
                }
                parts.append("popup headings: " + (headings.isEmpty ? "none" : headings.joined(separator: " | ")))
                let buttons = popup.buttons
                var labels: [String] = []
                for index in 0..<min(buttons.count, 8) {
                    let label = buttons.element(boundBy: index).label
                    if !label.isEmpty { labels.append(label) }
                }
                parts.append("popup buttons: " + (labels.isEmpty ? "none" : labels.joined(separator: " | ")))
            } else {
                parts.append("popup not open")
            }
            let username = webField("Username")
            parts.append(username.exists ? "the page's username field holds \(String(describing: username.value))" : "no username field on the page")
        } else {
            parts.append("Safari not in front (state \(browser.state.rawValue))")
        }
        parts.append("the app: " + newScreenOnShow())
        return "on show: " + parts.joined(separator: "; ")
    }

    /// Wait for [element] of Safari's page or the extension's popup; where it does not come, the test fails saying
    /// what was on show.
    func requireSafariExtInPopup(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 20, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { element.exists }) {
            dumpEverything("missing-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) did not appear within \(Int(timeout)) s; \(newSafariExtOnShow())", file: file, line: line)
        }
    }
}
