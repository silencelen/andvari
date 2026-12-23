import XCTest

/// The Safari web extension beside the new engine's screens: turned on in Settings, and its popup in Safari, which
/// unlocks with Face ID, lists this site's logins and the vault's cards, fills a chosen login, and asks before it
/// fills a login saved for another site. The app-side steps (the open vault, quick unlock on, andvari on as the
/// AutoFill provider) are on the new screens; the steps outside the app (Settings, Safari, the popup, Face ID) go
/// through the same helpers as the old tests. Each test brings the state it needs itself, whatever the one before left.
final class N9bSafariExtensionTests: UITestCase {
    /// Settings > Apps > Safari > Extensions: turn the andvari web extension on, as a person does.
    func test01_TheExtensionIsTurnedOnInSettings() {
        enableSafariExtension()
    }

    /// The extension's popup in Safari: Face ID once it has painted, this site's logins listed for it, a tap fills,
    /// and the unlock outlives the popup: opened again at once, it lists without Face ID.
    func test02_ThePopupListsThisSitesLoginsFillsAndStaysUnlocked() {
        step("provider-and-extension-on") {
            requireNewAutoFillProvider()
            requireSafariExtension()
        }
        step("page") {
            openInSafari(Fixture.siteOrigin + "/login.html", heading: "Sign in")
        }
        let row = popupLoginRow(Fixture.siteItem, Fixture.siteUser)
        step("popup-lists-this-sites-login") {
            if !openPopup(until: { row.exists }) {
                let shown = newSafariExtOnShow()
                XCTFail("the popup listed no login for this site after Face ID; \(shown). The popup says: \(popupDetails())")
                return
            }
            XCTAssertTrue(listedForThisSite(row), "\(Fixture.siteItem) is not listed under this site's heading: row \(row.frame), headings \(popupHeading("This site").frame) and \(popupHeading("All logins").frame); \(newSafariExtOnShow())")
            XCTAssertTrue(listedForThisSite(popupLoginRow(Fixture.secondItem, Fixture.secondUser)), "\(Fixture.secondItem) is not listed under this site's heading; \(newSafariExtOnShow())")
            XCTAssertFalse(listedForThisSite(popupLoginRow(Fixture.httpItem, "bob")), "a login for another site is listed under this site's heading; \(newSafariExtOnShow())")
        }
        step("fill-from-popup") {
            row.tap()
            // The row opens the login; its Fill button is further down the sheet, and a tap scrolls to it.
            let fill = safari.webViews.buttons.matching(NSPredicate(format: "label == 'Fill' OR label BEGINSWITH 'Fill '")).firstMatch
            requireSafariExtInPopup(fill, "the Fill button of the login in the popup", timeout: 8)
            fill.tap()
            let username = webField("Username")
            if !matchFaceUntil(25, { (username.value as? String) == Fixture.siteUser }) {
                let shown = newSafariExtOnShow()
                XCTFail("the popup did not fill the page, the field holds \(String(describing: username.value)); \(shown). The popup says: \(popupDetails())")
            }
        }
        step("unlock-outlives-the-popup") {
            // No face is shown this time: a list that needs Face ID again does not appear.
            let listed = openPopup(until: { row.exists }, timeout: 12, showFace: false)
            if !listed {
                let shown = newSafariExtOnShow()
                let details = popupDetails()
                _ = matchFaceUntil(20) { row.exists }
                XCTFail("opened again within 90 s of the unlock, the popup asked for Face ID again; \(shown). The popup says: \(details)")
            }
        }
        step("popup-closed") {
            closePopup()
        }
    }

    /// The popup lists the vault's cards, and the popup sits in the middle of its sheet: its page's root fills the
    /// sheet's width, and a card's row is centred in it.
    func test03_ThePopupListsCardsAndIsCentred() {
        step("provider-and-extension-on") {
            requireNewAutoFillProvider()
            requireSafariExtension()
        }
        step("page") {
            openInSafari(Fixture.siteOrigin + "/login.html", heading: "Sign in")
        }
        let card = safari.webViews.staticTexts[Fixture.cardItem]
        step("popup-lists-the-card") {
            let row = popupLoginRow(Fixture.siteItem, Fixture.siteUser)
            if !openPopup(until: { row.exists }) {
                let shown = newSafariExtOnShow()
                XCTFail("the popup did not unlock; \(shown). The popup says: \(popupDetails())")
                return
            }
            XCTAssertTrue(popupHeading("Cards").exists, "the popup has no heading for cards; \(newSafariExtOnShow())")
            for _ in 0..<3 where !(self.safelyHittable(card)) { popupWebView.swipeUp() }
            XCTAssertTrue(card.exists, "the popup does not list the seeded card; \(newSafariExtOnShow())")
            XCTAssertTrue(safari.webViews.staticTexts["Visa ending in 1111"].exists, "the card's row does not say its network and last four; \(newSafariExtOnShow())")
        }
        step("centred") {
            let window = safari.windows.firstMatch.frame
            let sheet = popupWebView.frame
            dumpTree(safari, as: "popup-layout")
            XCTAssertEqual(sheet.midX, window.midX, accuracy: 3, "the popup's sheet is not centred on the screen: \(sheet) in \(window); \(newSafariExtOnShow())")
            guard let root = popupRoot() else {
                XCTFail("the popup page's root element was not found; \(newSafariExtOnShow())")
                return
            }
            XCTAssertEqual(root.frame.midX, sheet.midX, accuracy: 3, "the popup page's root is not centred in its sheet: \(root.frame) in \(sheet)")
            XCTAssertGreaterThanOrEqual(root.frame.width, sheet.width - 6, "the popup page's root does not fill its sheet: \(root.frame) in \(sheet)")
            guard let box = popupRowBox(Fixture.cardItem) else {
                XCTFail("the card's row was not found; \(newSafariExtOnShow())")
                return
            }
            XCTAssertEqual(box.frame.midX, sheet.midX, accuracy: 3, "the card's row is not centred in the sheet: \(box.frame) in \(sheet)")
        }
        step("popup-closed") {
            closePopup()
        }
    }

    /// A login saved for one site, chosen in the popup on another: nothing is filled until a second tap on a
    /// confirmation that names both sites.
    func test04_AFillAcrossSitesAsksFirst() {
        step("provider-and-extension-on") {
            requireNewAutoFillProvider()
            requireSafariExtension()
        }
        step("other-site") {
            openInSafari(Fixture.otherOrigin + "/login.html", heading: "Sign in")
        }
        let row = popupLoginRow(Fixture.siteItem, Fixture.siteUser)
        step("popup-lists-it-for-another-site") {
            if !openPopup(until: { row.exists }) {
                let shown = newSafariExtOnShow()
                XCTFail("the popup did not unlock; \(shown). The popup says: \(popupDetails())")
                return
            }
            XCTAssertFalse(listedForThisSite(row), "a login for \(Fixture.siteHost) is listed under this site's heading on \(Fixture.otherHost); \(newSafariExtOnShow())")
        }
        let username = webField("Username")
        // The question is one box whose label is its whole sentence, both hosts in order; its own texts hold each host in pieces.
        let warning = safari.webViews.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "This login is saved for \(Fixture.siteHost). You are on \(Fixture.otherHost). Fill it here only if you trust this page.")).firstMatch
        step("confirmation-names-both-sites") {
            row.tap()
            // The row opens the login; its Fill button is further down the sheet, and a tap scrolls to it.
            let fill = safari.webViews.buttons.matching(NSPredicate(format: "label == 'Fill' OR label BEGINSWITH 'Fill '")).firstMatch
            requireSafariExtInPopup(fill, "the Fill button of the login in the popup", timeout: 8)
            fill.tap()
            if !waitUntil(8, { warning.exists }) {
                dumpTree(safari, as: "no-cross-site-confirmation")
                let boxes = popupWebView.descendants(matching: .other).matching(NSPredicate(format: "label != ''"))
                var labels: [String] = []
                for index in 0..<min(boxes.count, 12) {
                    let label = boxes.element(boundBy: index).label
                    if !labels.contains(label) { labels.append(label) }
                }
                let seen = labels.isEmpty ? "none" : labels.joined(separator: " | ")
                XCTFail("no confirmation naming \(Fixture.siteHost) and \(Fixture.otherHost) appeared; the popup's labelled boxes: \(seen); \(newSafariExtOnShow())")
            }
            XCTAssertTrue(((username.value as? String) ?? "").isEmpty, "the page was filled before the confirmation was answered; \(newSafariExtOnShow())")
        }
        step("filled-after-the-second-tap") {
            let confirm = safari.webViews.buttons["Fill on \(Fixture.otherHost)"]
            requireSafariExtInPopup(confirm, "the confirmation's press to fill on \(Fixture.otherHost)", timeout: 5)
            confirm.tap()
            XCTAssertTrue(matchFaceUntil(25) { (username.value as? String) == Fixture.siteUser }, "the confirmed fill did not reach the page, the field holds \(String(describing: username.value)); \(newSafariExtOnShow())")
        }
        step("popup-closed") {
            closePopup()
        }
    }
}
