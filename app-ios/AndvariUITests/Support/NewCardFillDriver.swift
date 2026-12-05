import XCTest

/// The system-side setup the card fill tests need beyond SystemDriver's and NewFillingDriver's: Safari's setting for the
/// extension on the websites it is not set for by name, put back to Ask (a fresh simulator's own setting), so that a
/// test about a provider frame Safari keeps the extension out of does not depend on what an earlier test allowed.
extension UITestCase {
    /// What is on show while Safari's settings for the extension are looked at: whether Settings is in front, the row
    /// for other websites as it reads, and the labels of the first cells of the screen.
    func cardFillSettingsOnShow() -> String {
        let settings = settingsApp
        guard settings.state == .runningForeground else {
            return "on show: Settings not in front (state \(settings.state.rawValue)); \(newFillingOnShow())"
        }
        let other = settings.cells["Other Websites"]
        var parts = ["Settings in front"]
        parts.append(other.exists ? "the row for other websites reads \(other.label)" : "no row for other websites")
        let cells = settings.cells
        var labels: [String] = []
        for index in 0..<min(cells.count, 8) {
            labels.append(cells.element(boundBy: index).label)
        }
        parts.append("cells: " + (labels.isEmpty ? "none" : labels.joined(separator: " | ")))
        return "on show: " + parts.joined(separator: "; ")
    }

    /// Settings > Apps > Safari > Extensions > andvari > Other Websites: Ask, the way allowExtensionOnEveryWebsite goes
    /// there; nothing is tapped on the last screen when the row already reads Ask. True when the row reads Ask at the
    /// end; the run then knows every website is no longer allowed, so the next test that needs it allows it again.
    @discardableResult
    func askCardFillExtensionOnOtherWebsites() -> Bool {
        let settings = settingsApp
        let other = settings.cells["Other Websites"]
        step("settings-andvari-websites-for-ask") {
            settings.terminate()
            settings.launch()
            XCTAssertTrue(scrollToAndTap(labelled("Apps", in: settings), in: settings), "Settings has no Apps row; \(cardFillSettingsOnShow())")
            // Each screen slides in: a tap before it settles opens nothing.
            Thread.sleep(forTimeInterval: 1.5)
            let search = settings.searchFields.firstMatch
            if search.exists {
                search.tap()
                search.typeText("Safari")
                Thread.sleep(forTimeInterval: 1.5)
            }
            let row = settings.cells.matching(NSPredicate(format: "label BEGINSWITH 'Safari'")).firstMatch
            XCTAssertTrue(scrollToAndTap(row.exists ? row : labelled("Safari", in: settings), in: settings, swipes: 12), "Settings > Apps has no Safari row; \(cardFillSettingsOnShow())")
            Thread.sleep(forTimeInterval: 1.5)
            XCTAssertTrue(scrollToAndTap(labelled("Extensions", in: settings), in: settings, swipes: 10), "Safari's settings have no Extensions row; \(cardFillSettingsOnShow())")
            Thread.sleep(forTimeInterval: 1.5)
            let entry = settings.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH[c] 'andvari'")).firstMatch
            // A tap while the Extensions screen is still sliding in opens nothing: tap again until it opens.
            for _ in 0..<3 where !other.exists {
                XCTAssertTrue(scrollToAndTap(entry, in: settings, swipes: 4), "andvari is not listed under Safari's extensions; \(cardFillSettingsOnShow())")
                _ = waitUntil(4) { other.exists }
            }
            dumpTree(settings, as: "settings-andvari-websites-for-ask")
        }
        var asking = false
        step("other-websites-ask") {
            if !(other.exists && other.label.hasSuffix("Ask")) {
                XCTAssertTrue(scrollToAndTap(other, in: settings, swipes: 6), "andvari's settings have no Other Websites row; \(cardFillSettingsOnShow())")
                // The choices' screen is known by its three choices together, not by Ask alone.
                let ask = labelled("Ask", in: settings)
                let deny = labelled("Deny", in: settings)
                let allow = labelled("Allow", in: settings)
                if !waitUntil(8, { ask.exists && deny.exists && allow.exists }) {
                    dumpTree(settings, as: "settings-other-websites-no-ask")
                    XCTFail("Other Websites did not show its Ask, Deny and Allow choices within 8 s;\(cardFillSettingsOnShow())")
                    return
                }
                // The choices' screen slides in: a tap before it settles changes nothing.
                Thread.sleep(forTimeInterval: 1.5)
                dumpTree(settings, as: "settings-other-websites-for-ask")
                XCTAssertTrue(scrollToAndTap(ask, in: settings, swipes: 4), "Other Websites' Ask could not be tapped; \(cardFillSettingsOnShow())")
                Thread.sleep(forTimeInterval: 1)
                settings.navigationBars.buttons.firstMatch.tap()
            }
            asking = waitUntil(8) { other.exists && other.label.hasSuffix("Ask") }
            dumpTree(settings, as: "settings-other-websites-ask")
            XCTAssertTrue(asking, "Other Websites does not read Ask; \(cardFillSettingsOnShow())")
        }
        settings.terminate()
        if asking { SystemState.everyWebsiteAllowed = false }
        return asking
    }
}
