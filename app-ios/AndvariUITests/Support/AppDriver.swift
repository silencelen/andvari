import XCTest

/// The screens of the app, as the tests tell them apart.
enum AppScreen: String {
    case chooseServer
    case welcome
    case unlock
    case vault
}

extension UITestCase {
    var serverField: XCUIElement { app.textFields["field.server"] }
    var emailField: XCUIElement { app.textFields["field.email"] }
    var masterPasswordField: XCUIElement { app.secureTextFields["field.master-password"] }
    var unlockButton: XCUIElement { app.buttons["button.unlock"] }
    var signInButton: XCUIElement { app.buttons["button.sign-in"] }
    var settingsButton: XCUIElement { app.buttons["vault.settings"] }
    var quickUnlockSwitch: XCUIElement { app.switches["settings.quick-unlock"] }

    func vaultRow(_ name: String) -> XCUIElement { element("vault.item." + name) }

    /// Which screen is up, or nil while it is loading or showing something else.
    func currentScreen() -> AppScreen? {
        if settingsButton.exists { return .vault }
        if unlockButton.exists { return .unlock }
        if signInButton.exists { return .welcome }
        if serverField.exists { return .chooseServer }
        return nil
    }

    /// One of the app's screens, waited for up to [timeout]. Where none comes, the test fails at [file] and [line] with
    /// the app's state, and says that its process is gone where it is ([goneProcessWords]): a new start would hide a
    /// crash or a hang. Only a caller that names why a new start is expected
    /// ([relaunchExpected]), as where an earlier test that stopped halfway may have left a sheet over the screen, has the
    /// app started again after 20 s; it comes up locked.
    @discardableResult
    func waitForScreen(_ timeout: TimeInterval = 60, relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) -> AppScreen {
        var seen: AppScreen?
        let search = app.searchFields.firstMatch
        let look: () -> Bool = {
            seen = self.currentScreen()
            // A search left open (an earlier test's) hides the vault's bar, and with it every mark of the screen.
            if seen == nil && self.safelyHittable(search) { self.endSearch() }
            return seen != nil
        }
        guard let relaunchExpected else {
            if !waitUntil(timeout, look) {
                dumpTree(app, as: "no-screen")
                // One read of the state, for the number shown and for the words of a process that is gone.
                let state = app.state
                let gone = goneProcessWords(state).map { "; " + $0 } ?? ""
                XCTFail("the app showed none of its screens within \(Int(timeout)) s (state \(state.rawValue))\(gone); a new start here would hide a crash or a hang", file: file, line: line)
            }
            return seen ?? .chooseServer
        }
        let first = min(20, timeout)
        if waitUntil(first, look) { return seen ?? .chooseServer }
        dumpTree(app, as: "no-screen-so-relaunched")
        print("A new start of the app, as expected here: \(relaunchExpected)")
        app.terminate()
        app.launch()
        if !waitUntil(max(timeout - first, 20), look) {
            dumpTree(app, as: "no-screen")
            let state = app.state
            let gone = goneProcessWords(state).map { "; " + $0 } ?? ""
            XCTFail("the app showed none of its screens within \(Int(timeout)) s, nor after it was started again (state \(state.rawValue))\(gone)", file: file, line: line)
        }
        return seen ?? .chooseServer
    }

    func expectScreen(_ wanted: AppScreen, timeout: TimeInterval = 60, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { currentScreen() == wanted }) {
            dumpTree(app, as: "not-" + wanted.rawValue)
            XCTFail("expected the \(wanted.rawValue) screen, found \(currentScreen()?.rawValue ?? "none of the known screens")", file: file, line: line)
        }
    }

    /// A new app process. Its first screen is never the unlocked vault.
    func launchApp() {
        app.launch()
    }

    /// The app in front again, in the process it has: what a person does from the app switcher. It comes back
    /// locked, because the vault locks whenever the app leaves the screen. The process is read first: activate() starts
    /// an app that is not running, so a process that is gone fails the test at once (`failGoneBeforeBroughtBack`).
    /// Where it does not come to the front within 15 s, the test fails too (`failNotBackInFront`): a new start would
    /// hide a crash or a hang. Only a caller that names why a new start is expected ([relaunchExpected]) has a new
    /// process start in either case.
    func bringAppForward(relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) {
        let before = app.state
        if !appProcessStands(before) {
            guard let relaunchExpected else {
                failGoneBeforeBroughtBack(before, file: file, line: line)
                return
            }
            print("A new start of the app, as expected here: \(relaunchExpected)")
            app.launch()
            dismissLeftoverSystemSheets()
            return
        }
        app.activate()
        if !waitUntil(15, { self.app.state == .runningForeground }) {
            guard let relaunchExpected else {
                failNotBackInFront(file: file, line: line)
                return
            }
            print("A new start of the app, as expected here: \(relaunchExpected)")
            app.launch()
        }
        dismissLeftoverSystemSheets()
    }

    /// Whether the app's process stands, in front or in the background, as read before it is brought back: activate()
    /// starts an app that is not running, with its last launch arguments, so only this read tells a new process from
    /// the one that left.
    func appProcessStands(_ state: XCUIApplication.State) -> Bool {
        state == .runningForeground || state == .runningBackground || state == .runningBackgroundSuspended
    }

    /// The words a failure adds for an app whose process is gone: it crashed, was killed, or was ended by iOS in the
    /// background. nil where [state], read as the failure is made, is one in which the process stands
    /// ([appProcessStands]), so the words go only where it does not stand at that moment: uitest/summarize.py classes
    /// a failed try whose message says "crashed" as a crash or a timeout.
    func goneProcessWords(_ state: XCUIApplication.State) -> String? {
        appProcessStands(state) ? nil : "its process is gone: it crashed, was killed, or iOS ended it in the background"
    }

    /// The failure of an app whose process was gone before it was brought back, with the tree kept: it crashed, was
    /// killed, or was ended by iOS in the background, and activate() would have started a new one unseen.
    func failGoneBeforeBroughtBack(_ state: XCUIApplication.State, file: StaticString = #filePath, line: UInt = #line) {
        dumpTree(app, as: "gone-before-brought-back")
        XCTFail("the app's process was gone before it was brought back (state \(state.rawValue)): it crashed, was killed, or iOS ended it in the background; activate() would start a new one unseen", file: file, line: line)
    }

    /// The failure of an app that did not come back to the front within 15 s of its activate(), with the tree kept: a
    /// process that is gone (in any state in which it does not stand, a state XCTest cannot tell included) crashed, was
    /// killed, or was ended by iOS in the background; one that still runs is stuck.
    func failNotBackInFront(file: StaticString = #filePath, line: UInt = #line) {
        let state = app.state
        dumpTree(app, as: "not-back-in-front")
        let why = goneProcessWords(state) ?? "it still runs, but did not come to the front: it is stuck"
        XCTFail("the app did not come back to the front within 15 s (state \(state.rawValue)): \(why); a new start here would hide which", file: file, line: line)
    }

    /// iOS asks which provider's list to open when two are on: choose andvari, and make sure the choice took. A tap
    /// while the chooser is still sliding in is lost, so it is tried again. A tap on the keyboard's Passwords key made
    /// while the keyboard's bar was still settling is taken as nothing: where neither the chooser comes nor anything
    /// covers the key, the key is tapped once more, once it can be tapped and Safari has settled. Where the chooser
    /// never comes, Safari and the system's own screen are dumped beside the app, as the chooser is the system's.
    func chooseAndvariProvider(in application: XCUIApplication) {
        let chooser = application.buttons["andvari"]
        let key = application.buttons["Passwords"]
        if !waitUntil(4, { chooser.exists }) && key.exists {
            _ = waitUntil(5) { self.safelyHittable(key) }
            Thread.sleep(forTimeInterval: 2)
            if !chooser.exists && safelyHittable(key) {
                print("chooseAndvariProvider: no chooser and the Passwords key still stands; the key is tapped once more")
                tapWhereItIs(key, in: application)
            }
        }
        if !waitUntil(8, { chooser.exists }) {
            let name = "missing-andvari-in-the-provider-chooser"
            dumpTree(app, as: name)
            if safari.state == .runningForeground {
                dumpEverything(name)
            } else {
                dumpTree(springboard, as: name + "-springboard")
            }
            XCTFail("andvari in the provider chooser did not appear within 8 s")
            return
        }
        for _ in 0..<3 {
            Thread.sleep(forTimeInterval: 0.8)
            tapWhereItIs(chooser, in: application)
            if waitUntil(4, { !chooser.exists }) { return }
        }
        dumpTree(application, as: "provider-chooser-stayed")
        XCTFail("the provider chooser did not take the choice of andvari")
    }

    /// Choose the job's server and pass the Trust Gate.
    func chooseServer() {
        enter(Fixture.serverOrigin + "\n", into: serverField, what: "the server field")
        let origin = element("gate.origin")
        require(origin, "the Trust Gate")
        XCTAssertEqual(origin.value as? String, Fixture.serverOrigin, "the Trust Gate must show the origin that was typed")
        app.buttons["button.connect"].tap()
        expectScreen(.welcome)
    }

    func typeSignIn() {
        enter(Fixture.email, into: emailField, what: "the email field")
        enter(Fixture.password + "\n", into: masterPasswordField, what: "the master password field")
    }

    func typeUnlock() {
        require(masterPasswordField, "the master password field")
        clearField(masterPasswordField)
        enter(Fixture.password + "\n", into: masterPasswordField, what: "the master password field")
    }

    /// From wherever the app is after a launch to the unlocked vault, by typing: the path of someone without Face ID.
    func reachVault() {
        switch waitForScreen() {
        case .chooseServer:
            chooseServer()
            typeSignIn()
        case .welcome:
            typeSignIn()
        case .unlock:
            typeUnlock()
        case .vault:
            break
        }
        expectScreen(.vault, timeout: 60)
        settleOnVaultList()
    }

    /// The vault list just opened, with the personal-vault question answered when this device is asked it, and the
    /// seeded login in the list. The question is asked first: after a sign-in on a device that has not confirmed its
    /// personal vault (the first one, or again after an account deletion left the app as a fresh install), it heads
    /// the list, and with the account's other vaults offered beside it, it fills the first screen. The rows are then
    /// below it and not yet built, so the seeded login is looked for once the question has gone.
    func settleOnVaultList(file: StaticString = #filePath, line: UInt = #line) {
        let row = vaultRow(Fixture.siteItem)
        _ = waitUntil(30) { row.exists || self.personalVaultNotice.exists }
        confirmPersonalVaultIfAsked()
        if !waitUntil(15, { row.exists }) {
            // A list that is not at its top (an earlier screen scrolled it) has the login above: back to the top.
            app.swipeDown()
            app.swipeDown()
        }
        require(row, "the seeded login in the list", timeout: 20, file: file, line: line)
    }

    /// Open an item's detail from the vault list, scrolling the list to its row.
    func openItem(_ name: String) {
        let row = vaultRow(name)
        // From the top of the list, where the rows the test looks for are built first.
        if !row.exists { app.swipeDown(); app.swipeDown() }
        if !scrollToComfort(row) {
            dumpTree(app, as: "no-row-\(name)")
            XCTFail("the row of \(name) could not be brought on screen")
        }
        row.tap()
        require(element("detail.username"), "the detail of \(name)")
    }

    /// Search the vault list for [text]; the rows that stay are the matches.
    func searchVault(_ text: String) {
        let search = app.searchFields.firstMatch
        if !search.exists { app.swipeDown() }
        enter(text, into: search, what: "the search field")
    }

    /// Leave the search, whichever way this iOS offers it: the round close button beside iOS 26's search bar, or an
    /// older Cancel. The clear-text button inside the field only empties it: the search stays open, with its keyboard,
    /// and the vault's bar stays hidden.
    func endSearch() {
        let close = app.buttons.matching(NSPredicate(format: "label == 'close' OR label == 'Close' OR label == 'Cancel'")).firstMatch
        if self.safelyHittable(close) {
            close.tap()
        } else {
            let keyboardDone = app.keyboards.buttons.matching(NSPredicate(format: "label == 'search' OR label == 'Search' OR label == 'done' OR label == 'Done'")).firstMatch
            if app.keyboards.firstMatch.exists && keyboardDone.exists && keyboardDone.isEnabled { keyboardDone.tap() }
        }
        _ = waitUntil(5) { !self.app.keyboards.firstMatch.exists }
    }

    /// A vault row whose text (name, then username) contains [text].
    func vaultRowContaining(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'vault.item.' AND label CONTAINS %@", text)).firstMatch
    }

    /// The "Saved … from AutoFill" list and every "Logins not saved yet" row with its reason, for a failure message.
    func saveListsSummary() -> String {
        var parts: [String] = []
        let applied = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Saved ' AND label ENDSWITH ' from AutoFill'")).firstMatch
        parts.append(applied.exists ? applied.label : "no saved list")
        for cell in app.cells.containing(.button, identifier: "pending.save").allElementsBoundByIndex.prefix(5) {
            parts.append("not saved: " + cell.staticTexts.allElementsBoundByIndex.map(\.label).joined(separator: " / "))
        }
        return parts.joined(separator: "; ")
    }

    // MARK: - The personal vault

    /// The notice a device shows until it has confirmed the account's personal vault. The seeding tool enrolled the
    /// account elsewhere, so this simulator is always such a device after it signs in.
    var personalVaultNotice: XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Confirm your personal vault on this device' OR label BEGINSWITH 'The server says your personal vault is'")).firstMatch
    }

    /// Its one answer: "Use Personal", offered once the app has looked up who else holds the vault.
    var usePersonalVaultButton: XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Use '")).firstMatch
    }

    /// Confirm the personal vault when the device asks, as a person would: new items have nowhere to go until then.
    func confirmPersonalVaultIfAsked() {
        guard waitUntil(4, { self.personalVaultNotice.exists }) else { return }
        require(usePersonalVaultButton, "the notice's Use button", timeout: 20)
        // iOS can offer to save the password just typed, over the notice: that is answered first.
        _ = waitUntil(10) { self.safelyHittable(self.usePersonalVaultButton) }
        usePersonalVaultButton.tap()
        if !waitUntil(15, { !self.personalVaultNotice.exists }) {
            dumpTree(app, as: "personal-vault-still-asked")
            XCTFail("the personal-vault notice stayed after Use")
        }
    }

    func openSettings() {
        settingsButton.tap()
        // Its Done is always at the top; the sheet is longer than the screen, and a list only holds the rows near it.
        require(element("settings.done"), "the settings sheet")
    }

    /// A control further down the settings sheet, scrolled to.
    func settingsControl(_ identifier: String, _ what: String) -> XCUIElement {
        let control = element(identifier)
        if !scrollToComfort(control) {
            dumpTree(app, as: "no-settings-control")
            XCTFail("\(what) could not be brought on screen")
        }
        return control
    }

    /// Sign out from the vault through Settings.
    func signOutFromVault() {
        openSettings()
        settingsControl("settings.sign-out", "Sign out in Settings").tap()
        confirmSignOut()
    }

    func confirmSignOut() {
        // The confirmation repeats the title of the button that raised it; the dialog's own has no identifier.
        let confirm = app.buttons.matching(NSPredicate(format: "label == 'Sign out' AND identifier == ''")).firstMatch
        if !waitUntil(8, { self.safelyHittable(confirm) }) {
            dumpTree(app, as: "no-sign-out-confirmation")
            XCTFail("the sign-out confirmation did not appear")
        }
        confirm.tap()
        expectScreen(.welcome)
    }

    /// The switch's own control: a tap on the middle of a labelled row does not always reach it.
    func setQuickUnlockSwitch(_ on: Bool) {
        let toggle = quickUnlockSwitch
        require(toggle, "the Face ID switch")
        guard isOn(toggle) != on else { return }
        flip(toggle)
    }

    func isOn(_ toggle: XCUIElement) -> Bool {
        (toggle.value as? String) == "1"
    }

    /// Show a matching face for a while, for a prompt whose end the tests cannot see directly.
    func matchFace(for seconds: TimeInterval) {
        let deadline = Date().addingTimeInterval(seconds)
        Thread.sleep(forTimeInterval: 1.5)
        while Date() < deadline {
            answerSystemAlerts()
            Biometrics.match()
            Thread.sleep(forTimeInterval: 1.5)
        }
    }

    /// Show the simulator a matching face until [done], as a person would keep looking at the phone.
    @discardableResult
    func matchFaceUntil(_ timeout: TimeInterval = 20, _ done: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        Thread.sleep(forTimeInterval: 1.5)
        while Date() < deadline {
            if done() { return true }
            answerSystemAlerts()
            Biometrics.match()
            Thread.sleep(forTimeInterval: 1.5)
        }
        return done()
    }
}
