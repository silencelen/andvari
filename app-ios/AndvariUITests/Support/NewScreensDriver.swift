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
    case itemPage
    case itemEditor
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
    var newTrustGateOrigin: XCUIElement { element("trustGate.origin") }
    var newTrustGateConfirm: XCUIElement { newElement(beginningWith: "trustGate.confirm.") }
    var newSignInOrigin: XCUIElement { element("signIn.origin") }
    var newSignInEmailField: XCUIElement { element("signIn.email") }
    var newSignInPasswordField: XCUIElement { element("signIn.password") }
    var newLockPasswordField: XCUIElement { element("lock.password") }
    var newVaultSearchField: XCUIElement { element("vault.search") }
    var newVaultLock: XCUIElement { element("vault.lock") }
    var newVaultSettingsPress: XCUIElement { element("vault.settings") }
    var newSettingsLock: XCUIElement { element("vault.settings.lock") }
    var newSettingsSignOut: XCUIElement { element("vault.settings.signOut") }
    /// What the engine said of the last answer on the screen on show, above the screen's own rows.
    var newSaidLine: XCUIElement { element("frame.said") }
    /// Any item of the vault list: an item's id ends with the item's own id, which the test does not know.
    var newVaultItem: XCUIElement { newElement(beginningWith: "vault.items.") }
    /// The way back of an item's page.
    var newItemBack: XCUIElement { element("vault.item.back") }
    /// The way back of an item's editor, a new item's or an existing one's: its id holds the editor's number.
    var newEditorBack: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "(identifier BEGINSWITH %@ OR identifier BEGINSWITH %@) AND identifier ENDSWITH %@",
            "vault.item.new.", "vault.item.edit.", ".back"
        )).firstMatch
    }

    /// The first element whose identifier begins with [prefix], whatever its type.
    func newElement(beginningWith prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix)).firstMatch
    }

    /// The vault list's entry of the item named [name]. Its id ends with the item's own id, so it is told by its label,
    /// which is the name, then the entry's second line: an item whose name only begins with [name] is not it.
    func newVaultEntry(named name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND (label == %@ OR label BEGINSWITH %@ OR label BEGINSWITH %@)",
            "vault.items.", name, name + ",", name + "\n"
        )).firstMatch
    }

    /// An origin as the new screens draw it, without the invisible marks that let a long one wrap at its dots and slashes.
    func withoutBreakMarks(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter { $0.value != 0x200B }))
    }

    /// A new app process on the new screens. Every launch carries the argument: a process started without it draws the
    /// old screens.
    func launchNewScreens() {
        app.launchArguments = [UITestCase.newScreensArgument]
        app.launch()
    }

    /// The app in front again, in the process that left, as the app switcher brings it back. A process that is no longer
    /// in the background, or an app that does not come to the front, fails the test: a new process opens locked whatever
    /// the one that left did, so it would prove nothing about leaving.
    @discardableResult
    func bringNewScreensBack(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let before = app.state
        if before != .runningBackground && before != .runningBackgroundSuspended {
            XCTFail("the app did not come back: its process was not in the background before it was activated (state \(before.rawValue)), and a new process proves nothing about the one that left", file: file, line: line)
            return false
        }
        app.activate()
        if !waitUntil(15, { self.app.state == .runningForeground }) {
            dumpTree(app, as: "not-back-in-front")
            XCTFail("the app did not come back to the front within 15 s of its activation (state \(app.state.rawValue))", file: file, line: line)
            return false
        }
        dismissLeftoverSystemSheets()
        return true
    }

    /// Which new screen is up, or nil while it is loading or showing something else. The vault list is told from the
    /// vault's other pages by its search field; an item's editor by its way back, an item's page by its own; every other
    /// page of the open vault has a Lock press of its own.
    func currentNewScreen() -> NewScreen? {
        if newVaultSearchField.exists { return .vaultList }
        if newEditorBack.exists { return .itemEditor }
        if newItemBack.exists { return .itemPage }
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
    /// down while the element is above the top fifth of the screen, up while it is below; one not built yet is taken to be
    /// further down, or further up where [unbuiltAbove]. Each drag waits for the element, not for a time.
    @discardableResult
    func reachNewRow(_ element: XCUIElement, tries: Int = 12, unbuiltAbove: Bool = false) -> Bool {
        let height = app.windows.firstMatch.frame.height
        let at = { (y: CGFloat) in self.app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)) }
        for _ in 0..<tries {
            if safelyHittable(element) { return true }
            let frame = element.exists ? (try? element.snapshot())?.frame : nil
            let above = frame.map { $0.midY < height * 0.2 } ?? unbuiltAbove
            if above {
                at(0.45).press(forDuration: 0.1, thenDragTo: at(0.75), withVelocity: .slow, thenHoldForDuration: 0.2)
            } else {
                at(0.7).press(forDuration: 0.1, thenDragTo: at(0.4), withVelocity: .slow, thenHoldForDuration: 0.2)
            }
            if waitUntil(2, { self.safelyHittable(element) }) { return true }
        }
        return safelyHittable(element)
    }

    /// Bring the vault list's entry [entry] where it can be tapped: the list builds its entries only near the screen, so
    /// one not built is looked for further down first, then further up.
    @discardableResult
    func reachNewEntry(_ entry: XCUIElement) -> Bool {
        reachNewRow(entry, tries: 10) || reachNewRow(entry, tries: 20, unbuiltAbove: true)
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

    /// The Trust Gate shows the origin exactly as it was typed.
    func expectNewTrustGateOrigin(file: StaticString = #filePath, line: UInt = #line) {
        let origin = newTrustGateOrigin
        require(origin, "the Trust Gate's origin", file: file, line: line)
        XCTAssertEqual(withoutBreakMarks(origin.label), Fixture.serverOrigin, "the Trust Gate must show the origin that was typed", file: file, line: line)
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

    /// Leave the item's editor on show by its own way back, and say yes to the question that asks before nothing is
    /// saved. The question's answers carry the editor's number, read from the way back's id.
    func leaveNewEditor(file: StaticString = #filePath, line: UInt = #line) {
        let back = newEditorBack
        require(back, "the editor's way back", file: file, line: line)
        let root = String(back.identifier.dropLast(".back".count))
        pressNew(back, "the editor's way back", file: file, line: line)
        pressNew(element(root + ".leave.yes"), "the yes of the editor's question before leaving", file: file, line: line)
    }

    /// From whichever new screen is up to the open vault list, by typing: the first screen, the sign-in's choice, the
    /// server's address, the Trust Gate, the sign-in, the lock screen, an item's editor or page (left by its own way
    /// back), or another page of the open vault (locked, then opened again). Each screen is acted on once and must then
    /// go; the road ends at the list with an item of the account in it.
    func reachNewVault(file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<10 {
            guard let screen = waitForNewScreen(file: file, line: line) else { return }
            switch screen {
            case .vaultList:
                settleOnNewVaultList(file: file, line: line)
                return
            case .itemEditor:
                leaveNewEditor(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the editor's question was answered", timeout: 30, file: file, line: line)
            case .itemPage:
                pressNew(newItemBack, "the item page's way back", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the item page's way back", timeout: 30, file: file, line: line)
            case .vaultOtherPage:
                pressNew(newVaultLock.exists ? newVaultLock : newSettingsLock, "the Lock press of the open vault", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the Lock press", timeout: 30, file: file, line: line)
            case .locked:
                typeNewUnlock(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the master password", timeout: 60, file: file, line: line)
            case .trustGate:
                expectNewTrustGateOrigin(file: file, line: line)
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

    /// From the open vault list to the first screen: Settings, its sign-out, and the yes of the question it opens. Where
    /// changes wait to be sent, that yes opens a second question, whose own yes signs out; a tap on it in its first second
    /// on show does nothing (the second touch of a double tap never confirms), so it is tapped until the question goes.
    func signOutOfNewVault(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line)
        require(newSettingsSignOut, "the sign-out press of Settings", timeout: 30, file: file, line: line)
        pressNew(newSettingsSignOut, "the sign-out press of Settings", file: file, line: line)
        pressNew(element("vault.settings.signOutAsk.yes.first"), "the yes of the sign-out's question", file: file, line: line)
        let second = element("vault.settings.signOutAsk.yes.second")
        if !waitUntil(60, { self.currentNewScreen() == .firstRun || second.exists }) {
            dumpTree(app, as: "not-signed-out")
            XCTFail("neither the first screen nor the sign-out's second question came within 60 s of the yes; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        for _ in 0..<5 {
            if !second.exists { break }
            pressNew(second, "the yes of the sign-out's second question", file: file, line: line)
            _ = waitUntil(5) { !second.exists }
        }
        expectNewScreen(.firstRun, timeout: 60, file: file, line: line)
    }

    /// The first screen, from whichever new screen is up: where the new screens are signed in, through the open vault
    /// and a sign-out.
    func reachNewFirstRun(file: StaticString = #filePath, line: UInt = #line) {
        guard let screen = waitForNewScreen(file: file, line: line) else { return }
        if screen == .firstRun { return }
        reachNewVault(file: file, line: line)
        signOutOfNewVault(file: file, line: line)
    }
}
