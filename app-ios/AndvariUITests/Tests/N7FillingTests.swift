import XCTest

/// andvari as part of iOS on the new engine's screens: the AutoFill provider in Settings and Safari's offers and fills,
/// beside the old screens' own tests. The app-side steps (the open vault, quick unlock on) are on the new screens; the
/// steps outside the app (Settings, Safari, the keyboard, Face ID) go through the same helpers as the old tests. Each
/// test brings the app's state it needs itself, whatever the one before left. A step the simulator cannot do is a skip
/// with the reason, never a pass.
final class N7FillingTests: UITestCase {
    /// Turn andvari on as an AutoFill provider in Settings, the only place iOS lets it be turned on.
    func test01_TheProviderIsTurnedOnInSettings() throws {
        step("app-ready") {
            prepareNewAppForFilling()
        }
        var found = false
        step("autofill-settings") {
            found = openAutoFillSettings()
        }
        if !found {
            try skip("The simulator's Settings app has no AutoFill & Passwords screen to turn a provider on in.")
        }
        step("andvari-switch-on") {
            let toggle = autoFillProviderSwitch
            if !waitUntil(20, { toggle.exists }) {
                dumpTree(settingsApp, as: "no-provider-switch")
                XCTFail("the andvari switch under AutoFill From did not appear within 20 s; \(newProviderSwitchOnShow())")
                return
            }
            if !isOn(toggle) {
                flip(toggle)
                Thread.sleep(forTimeInterval: 2)
                shot("after-flip")
                dumpTree(settingsApp, as: "settings-after-flip")
                answerSystemAlerts()
            }
            XCTAssertTrue(waitUntil(5) { self.isOn(self.autoFillProviderSwitch) }, "the andvari switch did not stay on; \(newProviderSwitchOnShow())")
        }
        step("suggestions-published") {
            settingsApp.terminate()
            relaunchNewAndUnlock()
            SystemState.providerEnabled = true
        }
    }

    /// Safari on the https test site: the keyboard offers the seeded login, Face ID, and both fields are filled.
    func test02_SafarisOfferFillsTheSeededLoginAfterAFace() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        step("page-with-username-focused") {
            if !openUntilFillOffered(Fixture.siteOrigin + "/login.html", heading: "Sign in", field: "Username") {
                dumpEverything("username-focused")
                XCTFail("Safari did not offer andvari's login for \(Fixture.siteHost) in three tries; \(newFillingOnShow())")
            }
        }
        let username = webField("Username")
        step("offer-names-site-login-and-andvari") {
            requireInFilling(fillOfferButton, "Safari's offer to fill from andvari")
            let text = containing("saved in", in: safari).label
            XCTAssertTrue(text.contains(Fixture.siteHost) && text.contains(Fixture.siteUser) && text.contains("andvari"), "the offer reads: \(text); \(newFillingOnShow())")
        }
        step("fill-tapped") {
            closeSafariTips()
            fillOfferButton.tap()
            Thread.sleep(forTimeInterval: 1.5)
            dumpEverything("fill-tapped")
        }
        step("filled") {
            // A first-run tip of Safari's can take the first tap; the offer is then still there.
            if self.safelyHittable(fillOfferButton) {
                fillOfferButton.tap()
            }
            // Safari may submit the form the moment it fills it: the test site's page then shows a digest of each field
            // that came with a value. Either those are the seeded login's, or the fields hold it.
            let submitted = safari.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Digest:'")).firstMatch
            XCTAssertTrue(
                matchFaceUntil(25) { submitted.exists || (username.exists && (username.value as? String) == Fixture.siteUser) },
                "the username was not filled, it holds \(String(describing: username.exists ? username.value : nil)); \(newFillingOnShow())"
            )
            if submitted.exists {
                let expected = "Digest: password=\(Fixture.digest(Fixture.sitePassword)), username=\(Fixture.digest(Fixture.siteUser))"
                XCTAssertEqual(submitted.label, expected, "Safari submitted something else than the seeded login; \(newFillingOnShow())")
            } else {
                let passwordField = safari.webViews.secureTextFields["Password"]
                XCTAssertFalse(((passwordField.value as? String) ?? "").isEmpty, "the password was not filled; \(newFillingOnShow())")
            }
        }
    }

    /// The password list: the key button above the keyboard opens andvari's own sheet, Face ID, the list with this
    /// site's logins, and a tap on one fills.
    func test03_TheKeyButtonsListFillsTheChosenLogin() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        step("page") {
            openInSafari(Fixture.siteOrigin + "/login.html", heading: "Sign in")
        }
        let username = webField("Username")
        step("username-focused") {
            requireInFilling(username, "the page's username field")
            focus(username, heading: "Sign in")
        }
        step("offer-closed") {
            closeFillOffer()
            if !safari.keyboards.firstMatch.exists {
                username.tap()
                Thread.sleep(forTimeInterval: 2)
                closeFillOffer()
            }
            XCTAssertTrue(waitUntil(5) { self.safari.keyboards.firstMatch.exists }, "no keyboard after the offer was closed; \(newFillingOnShow())")
        }
        step("passwords-key") {
            let key = safari.buttons["Passwords"]
            requireInFilling(key, "the Passwords key above the keyboard", timeout: 5)
            key.tap()
        }
        step("andvari-chosen") {
            // With two providers on, iOS asks which one's list to open.
            chooseAndvariProvider(in: safari)
            dumpEverything("after-choosing-andvari")
        }
        // The list is known by its header for this site, which stands only when a login matches the site, and
        // by the seeded second login of this site, a row only andvari's list holds.
        var row: XCUIElement?
        step("list-after-face-id") {
            let header = "For this site"
            let shown = matchFaceUntil(25) {
                let headed = self.labelled(header, in: self.safari).exists || self.labelled(header, in: self.springboard).exists
                if !headed { return false }
                row = [self.safari, self.springboard].map { self.labelled(Fixture.secondItem, in: $0) }.first { $0.exists }
                return row != nil
            }
            dumpEverything("list")
            XCTAssertTrue(shown, "andvari's list did not appear with its header for this site and the second login under it; \(newFillingOnShow())")
        }
        step("row-fills") {
            guard let row else {
                XCTFail("the list does not show the second login for this site; \(newFillingOnShow())")
                return
            }
            row.tap()
            XCTAssertTrue(waitUntil(15) { (username.value as? String) == Fixture.secondUser }, "the chosen login was not filled, the field holds \(String(describing: username.value)); \(newFillingOnShow())")
        }
    }

    /// The one-time code field: iOS offers andvari's code for this site and fills six digits.
    func test04_TheOneTimeCodeIsOfferedAndFilled() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        step("page") {
            openInSafari(Fixture.siteOrigin + "/totp.html", heading: "One-time code")
        }
        let code = webField("Verification code")
        step("code-focused") {
            requireInFilling(code, "the page's code field")
            focus(code, heading: "One-time code")
            dumpEverything("code-focused")
        }
        step("code-offered-by-andvari") {
            let suggestion = safari.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] 'code' AND label CONTAINS[c] 'andvari'")).firstMatch
            requireInFilling(suggestion, "andvari's code above the keyboard", timeout: 8)
            suggestion.tap()
        }
        step("code-filled-and-right") {
            // Safari submits a form once its code is filled, so the page that follows is where the code is read.
            let shown = safari.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Code: '")).firstMatch
            XCTAssertTrue(matchFaceUntil(30) { shown.exists }, "no code reached the site; \(newFillingOnShow())")
            let filled = String(shown.label.dropFirst("Code: ".count))
            XCTAssertTrue(expectedOneTimeCodes().contains(filled), "the site received \(filled), which is not the code for the seeded key now; \(newFillingOnShow())")
        }
    }

    /// A plain-http page is offered the login saved as http and not the https site's.
    func test05_APlainHttpPageIsOfferedOnlyTheHttpLogin() throws {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        step("page") {
            openInSafari(Fixture.httpOrigin + "/login.html", heading: "Sign in")
        }
        let username = webField("Username")
        step("username-focused") {
            requireInFilling(username, "the page's username field")
            focus(username, heading: "Sign in")
            Thread.sleep(forTimeInterval: 2)
            dumpEverything("http-username-focused")
        }
        let offer = containing("saved in", in: safari)
        step("https-login-not-offered") {
            XCTAssertTrue(safari.webViews.staticTexts["Sign in"].exists, "the Sign in heading of the plain-http page is not on show, so the check of what the page is offered proves nothing; \(newFillingOnShow())")
            XCTAssertFalse(offer.exists && offer.label.contains("“\(Fixture.siteUser)”"), "the https site's login was offered on a plain-http page; \(newFillingOnShow())")
        }
        if !offer.exists && !safari.buttons["Passwords"].exists {
            try skip("Safari in the iOS \(systemVersion.major).\(systemVersion.minor) simulator offers nothing from an AutoFill provider on a plain-http page: no offer sheet and no Passwords key above the keyboard (see the screenshot). The login saved for the http address is in the system's store like the others, so the rule that only it is offered here cannot be shown either way.")
        }
        step("the-http-login-is-offered") {
            XCTAssertTrue(offer.exists && offer.label.contains("“bob”"), "the login saved for the http address was not the one offered; \(newFillingOnShow())")
        }
    }
}
