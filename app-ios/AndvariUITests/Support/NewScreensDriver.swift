import XCTest

/// The screens of the new engine's root, as the tests tell them apart: each by the id of a row the shared code builds
/// for that screen and for no other. The rows of the open vault's list stand under one scroll view, so a row below the
/// screen is still found; only the list's items are built as they come near the screen.
enum NewScreen: String {
    case firstRun
    case signInChoice
    case serverAddress
    case trustGate
    case signIn
    case locked
    case vaultList
    case vaultOtherPage
}

/// The new screens' twins of the helpers in AppDriver.swift: start the app on the new screens, tell which one is on
/// show, and reach the open vault list from any of them with the job's server and account. The new screens keep their
/// own storage, apart from the old screens' storage, so what an old test did to its own side never decides where these
/// helpers start, and the other way round.
extension UITestCase {
    /// What a Debug build is started with to draw the new engine's screens instead of the old ones.
    static var newScreensArgument: String { "-AndvariNewEngine" }

    var newFirstRunSignIn: XCUIElement { element("firstRun.signIn") }
    var newSignInChoicePasswordPress: XCUIElement { element("signInChoice.password") }
    var newServerAddressField: XCUIElement { element("signInServer.address") }
    var newServerConnect: XCUIElement { element("signInServer.connect") }
    var newTrustGateConfirm: XCUIElement { newElement(beginningWith: "trustGate.confirm.") }
    var newSignInEmailField: XCUIElement { element("signIn.email") }
    var newSignInPasswordField: XCUIElement { element("signIn.password") }
    var newLockPasswordField: XCUIElement { element("lock.password") }
    var newVaultSearchField: XCUIElement { element("vault.search") }
    var newVaultLock: XCUIElement { element("vault.lock") }
    var newSettingsLock: XCUIElement { element("vault.settings.lock") }
    /// Any item of the vault list: an item's id ends with the item's own id, which the test does not know.
    var newVaultItem: XCUIElement { newElement(beginningWith: "vault.items.") }

    /// The first element whose identifier begins with [prefix], whatever its type.
    func newElement(beginningWith prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix)).firstMatch
    }

    /// A new app process on the new screens. Every launch carries the argument: a process started without it draws the
    /// old screens.
    func launchNewScreens() {
        app.launchArguments = [UITestCase.newScreensArgument]
        app.launch()
    }

    /// The app in front again, in the process it has; a process iOS ended in the background starts again, on the new
    /// screens.
    func bringNewScreensForward() {
        app.activate()
        if !waitUntil(15, { self.app.state == .runningForeground }) {
            launchNewScreens()
        }
        dismissLeftoverSystemSheets()
    }

    /// Which new screen is up, or nil while it is loading or showing something else. The vault list is told from the
    /// vault's other pages by its search field; every other page of the open vault has a Lock press of its own.
    func currentNewScreen() -> NewScreen? {
        if newVaultSearchField.exists { return .vaultList }
        if newVaultLock.exists || newSettingsLock.exists { return .vaultOtherPage }
        if newLockPasswordField.exists { return .locked }
        if newTrustGateConfirm.exists { return .trustGate }
        if newSignInPasswordField.exists { return .signIn }
        if newServerAddressField.exists { return .serverAddress }
        if newSignInChoicePasswordPress.exists { return .signInChoice }
        if newFirstRunSignIn.exists { return .firstRun }
        return nil
    }

    /// What is on show, for a failure's message: a new screen by name, else an old screen (the app was started without
    /// the argument), else that the app is not in front, else that none of the known screens is up.
    func newScreenOnShow() -> String {
        if let screen = currentNewScreen() { return "the new screen " + screen.rawValue }
        if let old = currentScreen() { return "the old screen " + old.rawValue + " (the app runs without " + UITestCase.newScreensArgument + ")" }
        if app.state != .runningForeground { return "no screen of the app, which is not in front (state \(app.state.rawValue))" }
        return "none of the known screens"
    }

    /// Wait for any of the new screens. Where none comes, the app is started again once (a page an earlier test left
    /// half-done goes with its process), and then the test fails, saying what was on show.
    @discardableResult
    func waitForNewScreen(_ timeout: TimeInterval = 60, file: StaticString = #filePath, line: UInt = #line) -> NewScreen? {
        var seen: NewScreen?
        let look: () -> Bool = {
            seen = self.currentNewScreen()
            return seen != nil
        }
        let first = min(20, timeout)
        if waitUntil(first, look) { return seen }
        dumpTree(app, as: "no-new-screen-so-relaunched")
        app.terminate()
        launchNewScreens()
        if waitUntil(max(timeout - first, 20), look) { return seen }
        dumpTree(app, as: "no-new-screen")
        XCTFail("none of the new screens came within \(Int(timeout)) s, nor after the app was started again; on show: \(newScreenOnShow())", file: file, line: line)
        return nil
    }

    func expectNewScreen(_ wanted: NewScreen, timeout: TimeInterval = 60, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { self.currentNewScreen() == wanted }) {
            dumpTree(app, as: "not-new-" + wanted.rawValue)
            XCTFail("expected the new screen \(wanted.rawValue) within \(Int(timeout)) s; on show: \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// Wait until [screen] has gone, after what moves on from it; a screen that stays fails the test.
    func waitToLeaveNewScreen(_ screen: NewScreen, after what: String, timeout: TimeInterval, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { self.currentNewScreen() != screen }) {
            dumpTree(app, as: "stayed-new-" + screen.rawValue)
            XCTFail("the new screen \(screen.rawValue) stayed on show \(Int(timeout)) s after \(what)", file: file, line: line)
        }
    }

    /// Bring [element] of the new root's list where it can be tapped: the list is dragged a third of a screen at a time,
    /// down while the element is above the top fifth of the screen, up otherwise (below, or not built yet), and each
    /// drag waits for the element, not for a time.
    @discardableResult
    func reachNewRow(_ element: XCUIElement, tries: Int = 12) -> Bool {
        let height = app.windows.firstMatch.frame.height
        let at = { (y: CGFloat) in self.app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)) }
        for _ in 0..<tries {
            if safelyHittable(element) { return true }
            let frame = element.exists ? (try? element.snapshot())?.frame : nil
            if let frame = frame, frame.midY < height * 0.2 {
                at(0.45).press(forDuration: 0.1, thenDragTo: at(0.75), withVelocity: .slow, thenHoldForDuration: 0.2)
            } else {
                at(0.7).press(forDuration: 0.1, thenDragTo: at(0.4), withVelocity: .slow, thenHoldForDuration: 0.2)
            }
            if waitUntil(2, { self.safelyHittable(element) }) { return true }
        }
        return safelyHittable(element)
    }

    /// Tap a press of the new screens: once it is there, brought where it can be tapped, and enabled.
    func pressNew(_ press: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        require(press, what, file: file, line: line)
        if !reachNewRow(press) {
            dumpTree(app, as: "unreachable-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) could not be brought where it can be tapped; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        if !waitUntil(20, { press.exists && press.isEnabled }) {
            dumpTree(app, as: "disabled-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) stayed disabled for 20 s; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        press.tap()
    }

    /// Type the job's server into the sign-in's address field and press Connect. The field has no return key of its
    /// own, so the press is tapped.
    func chooseNewServer(file: StaticString = #filePath, line: UInt = #line) {
        let field = newServerAddressField
        require(field, "the server's address field", file: file, line: line)
        clearField(field)
        enter(Fixture.serverOrigin, into: field, what: "the server's address field", file: file, line: line)
        pressNew(newServerConnect, "the server's Connect press", file: file, line: line)
    }

    /// The job's account on the sign-in screen. The password field's return key presses the sign-in.
    func typeNewSignIn(file: StaticString = #filePath, line: UInt = #line) {
        let email = newSignInEmailField
        let password = newSignInPasswordField
        require(email, "the sign-in's email field", file: file, line: line)
        clearField(email)
        enter(Fixture.email, into: email, what: "the sign-in's email field", file: file, line: line)
        clearField(password)
        enter(Fixture.password + "\n", into: password, what: "the sign-in's password field", file: file, line: line)
    }

    /// The master password on the lock screen. The field's return key presses the unlock.
    func typeNewUnlock(file: StaticString = #filePath, line: UInt = #line) {
        let field = newLockPasswordField
        require(field, "the lock screen's password field", file: file, line: line)
        clearField(field)
        enter(Fixture.password + "\n", into: field, what: "the lock screen's password field", file: file, line: line)
    }

    /// From whichever new screen is up to the open vault list, by typing: the first screen, the sign-in's choice, the
    /// server's address, the Trust Gate, the sign-in, the lock screen, or a page of the open vault other than its list
    /// (locked, then opened again). Each screen is acted on once and must then go; the road ends at the list with an
    /// item of the account in it.
    func reachNewVault(file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<10 {
            guard let screen = waitForNewScreen(file: file, line: line) else { return }
            switch screen {
            case .vaultList:
                settleOnNewVaultList(file: file, line: line)
                return
            case .vaultOtherPage:
                pressNew(newVaultLock.exists ? newVaultLock : newSettingsLock, "the Lock press of the open vault", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the Lock press", timeout: 30, file: file, line: line)
            case .locked:
                typeNewUnlock(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the master password", timeout: 60, file: file, line: line)
            case .trustGate:
                pressNew(newTrustGateConfirm, "the Trust Gate's confirm press", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the Trust Gate's confirm press", timeout: 60, file: file, line: line)
            case .signIn:
                typeNewSignIn(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the sign-in", timeout: 60, file: file, line: line)
            case .serverAddress:
                chooseNewServer(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the server's Connect press", timeout: 60, file: file, line: line)
            case .signInChoice:
                pressNew(newSignInChoicePasswordPress, "the sign-in's choice of email and password", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the choice of email and password", timeout: 20, file: file, line: line)
            case .firstRun:
                pressNew(newFirstRunSignIn, "the first screen's sign-in press", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the first screen's sign-in press", timeout: 20, file: file, line: line)
            }
        }
        dumpTree(app, as: "new-vault-not-reached")
        XCTFail("the open vault list was not reached in ten screens; on show: \(newScreenOnShow())", file: file, line: line)
    }

    /// The vault list just opened, with an item of the account in it. Items are built as they come near the screen,
    /// so where none is there once the list has had its time, the list is dragged towards them.
    func settleOnNewVaultList(file: StaticString = #filePath, line: UInt = #line) {
        let item = newVaultItem
        if !waitUntil(30, { item.exists }) {
            reachNewRow(item)
        }
        if !item.exists {
            dumpTree(app, as: "new-vault-no-item")
            XCTFail("no item of the account in the new vault list; on show: \(newScreenOnShow())", file: file, line: line)
        }
    }
}
