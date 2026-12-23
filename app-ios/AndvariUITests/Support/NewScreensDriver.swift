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

/// What the drags of one reach saw of the element they bring: the drag after which the element, there before that drag,
/// was gone, and what stood on show in its place. Nil while it stayed.
final class NewReachTrail {
    var left: String?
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
    /// The sign-in's quiet line of the server it signs in to, heard as "Server, " and the server's full origin.
    var newSignInOrigin: XCUIElement { element("signIn.naming.server") }
    var newSignInEmailField: XCUIElement { element("signIn.email") }
    var newSignInPasswordField: XCUIElement { element("signIn.password") }
    /// The sign-in's second step, while two-step sign-in is on: the field for the code from an authenticator app and the
    /// press that sends it. The step is no screen of its own (the password field has gone, the screen is the sign-in's).
    var newSignInCodeField: XCUIElement { element("signIn.code") }
    var newSignInCodeSend: XCUIElement { element("signIn.codeSend") }
    var newLockPasswordField: XCUIElement { element("lock.password") }
    /// The vault list's search: the system's search field under the bar, the only one on the list's screen.
    var newVaultSearchField: XCUIElement { app.searchFields.firstMatch }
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

    /// Which new screen is up, or nil while it is loading or showing something else. A sheet's screen is told before the
    /// page under it: that page stays in the tree under the sheet, frozen, with every element disabled. So an item's
    /// editor, told by its way back, and Settings, told by its title, come first, and the vault list counts only while
    /// its search field is there and enabled. The vault list is told from the vault's other pages by that field; a card's
    /// page of Settings, which has neither Settings' title nor a Lock, by its Back, looked for only once the list does not
    /// stand; an item's page by its own way back; every other page of the open vault has a Lock press of its own.
    func currentNewScreen() -> NewScreen? {
        if newEditorBack.exists { return .itemEditor }
        if newSettingsTitle.exists { return .vaultOtherPage }
        if newVaultListStands { return .vaultList }
        if newSettingsCardBack != nil { return .vaultOtherPage }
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

    /// For a screen that holds still, the same answer as `currentNewScreen() == .vaultList`: the list stands, and neither
    /// an item's editor nor Settings is up. It asks in another order, the list first. Each question is a query of the
    /// whole tree; on the lock screen the list's search field is not there, so a look costs one question, where
    /// currentNewScreen asks one per screen up to the lock's. A loop that waits behind the lock for the list asks that
    /// much less of an app that is slow to answer.
    var newVaultListOnTop: Bool {
        newVaultListStands && !newEditorBack.exists && !newSettingsTitle.exists
    }

    /// Whether the vault list stands on show and takes input: its search field is there and enabled. A frozen list under
    /// a sheet keeps its field in the tree, disabled. The field is read from one snapshot, so one that goes between the
    /// look and the read answers false instead of failing the test.
    var newVaultListStands: Bool {
        guard newVaultSearchField.exists, let field = try? newVaultSearchField.snapshot() else { return false }
        return field.isEnabled
    }

    /// What is on show, for a failure's message: where the app's process is gone, read first, that it is gone
    /// ([goneProcessWords]); else a new screen by name, else an old screen (the app was started without the argument),
    /// else that the app is not in front, else that none of the known screens is up.
    func newScreenOnShow() -> String {
        let state = app.state
        if let gone = goneProcessWords(state) { return "no screen of the app, which is not in front (state \(state.rawValue)): \(gone)" }
        if let screen = currentNewScreen() { return "the new screen " + screen.rawValue }
        if let old = currentScreen() { return "the old screen " + old.rawValue + " (the app runs without " + UITestCase.newScreensArgument + ")" }
        if app.state != .runningForeground { return "no screen of the app, which is not in front (state \(app.state.rawValue))" }
        if newSignInCodeField.exists { return "the sign-in's code step (two-step sign-in is on for the account)" }
        return "none of the known screens"
    }

    /// Wait for any of the new screens, for up to [timeout]. Where none comes, the test fails, saying what is on show, and
    /// the app is not started again: a new start would hide a crash or a hang behind a fresh process. Only a caller whose
    /// recovery is a new start says why in [relaunchExpected]: there, where none has come within 20 s, the app is started
    /// again once (a page an earlier test left half-done goes with its process), and the test fails only where none comes
    /// after that either. The sign-in's code step is told apart and never answered by a new start: it is answered by
    /// [answerNewSignInCode].
    @discardableResult
    func waitForNewScreen(_ timeout: TimeInterval = 60, relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) -> NewScreen? {
        var seen: NewScreen?
        var askedForCode = false
        let look: () -> Bool = {
            seen = self.currentNewScreen()
            askedForCode = seen == nil && self.newSignInCodeField.exists
            return seen != nil || askedForCode
        }
        guard let reason = relaunchExpected else {
            if waitUntil(timeout, look) {
                return askedForCode ? answerNewSignInCode(file: file, line: line) : seen
            }
            dumpTree(app, as: "no-new-screen")
            XCTFail("none of the new screens came within \(Int(timeout)) s, and the app is not started again here: a new start would hide a crash or a hang; on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        let first = min(20, timeout)
        if waitUntil(first, look) {
            return askedForCode ? answerNewSignInCode(file: file, line: line) : seen
        }
        dumpTree(app, as: "no-new-screen-so-relaunched")
        print("waitForNewScreen: none of the new screens came within \(Int(first)) s, so the app is started again, as its caller expects: \(reason)")
        app.terminate()
        launchNewScreens()
        if waitUntil(max(timeout - first, 20), look) {
            return askedForCode ? answerNewSignInCode(file: file, line: line) : seen
        }
        dumpTree(app, as: "no-new-screen")
        XCTFail("none of the new screens came within \(Int(timeout)) s, nor after the app was started again; on show: \(newScreenOnShow())", file: file, line: line)
        return nil
    }

    /// The sign-in's code step is up: two-step sign-in is on for the account all tests share. Where a test left the
    /// record of its setup's key ([TwoStepLeftOn]), the code made from that key at the start of a fresh 30-second step is
    /// typed and sent, once, and the screen that follows is returned; nil after a failure. With no record the test fails
    /// at once, and the app is not started again: every new sign-in would meet the same step, and each one counts on the
    /// server's sign-in back-off for the account's address.
    func answerNewSignInCode(file: StaticString = #filePath, line: UInt = #line) -> NewScreen? {
        guard let key = TwoStepLeftOn.key else {
            dumpTree(app, as: "sign-in-asks-for-a-code")
            XCTFail("the sign-in asks for a code from an authenticator app: two-step sign-in is on for the account all tests share, and no test left the key of its setup, so a test that turned it on was stopped before it could turn it off", file: file, line: line)
            return nil
        }
        let field = newSignInCodeField
        let press = newSignInCodeSend
        if !waitUntil(30, { field.exists && press.exists }) {
            dumpTree(app, as: "no-sign-in-code-send")
            XCTFail("the sign-in's code field and its Sign in press did not both stand within 30 s; on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        // Made at the start of a fresh step, as on the two-step card: the typing and the press take seconds of their own.
        Thread.sleep(forTimeInterval: Double(Authenticator.secondsLeft + 1))
        guard let code = Authenticator.code(base32: key) else {
            XCTFail("no code can be made from the recorded setup's key (\(key.count) characters)", file: file, line: line)
            return nil
        }
        clearField(field)
        enter(code, into: field, what: "the sign-in's code field", file: file, line: line)
        pressNew(press, "the sign-in's Sign in press after the code", file: file, line: line)
        var seen: NewScreen?
        if waitUntil(60, { seen = self.currentNewScreen(); return seen != nil }) { return seen }
        dumpTree(app, as: "sign-in-code-not-taken")
        XCTFail("no new screen came within 60 s of the sign-in's code \(code), made from the recorded setup's key; on show: \(newScreenOnShow())", file: file, line: line)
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
    ///
    /// With a keyboard up, the middle of the window lies on the keys, where a drag moves nothing. Then each drag starts
    /// and ends inside the part of the element's scroll view that shows (below a bar drawn over its top, above the
    /// keyboard), and moves the element toward the middle of that part by as far as its middle lies from there: half of
    /// that part at most, twenty points at least. Those drags run eight points inside the list's leading edge, beside the
    /// rows and cards, which stand sixteen points in: a drag that starts on a text field stays with the field and moves
    /// no list, and one on the edge itself has moved no list on a page of its own. Where a drag leaves the element where
    /// it was, or one brings it back to where an earlier drag of the call left it, the keyboard is put away once, by a
    /// drag from there down into the keys, and the drags go on at the heights used with no keyboard, still beside the
    /// rows. With no keyboard up, a drag that brings the element back to where an earlier drag of the call left it ends
    /// the drags: more of them would swing it there and back. Each drag prints a line that starts with reachNewRow: to
    /// the test log.
    ///
    /// The element is reached only where a finger can tap it: hittable, and with its frame inside the part of its scroll
    /// view that shows. A press under a bar drawn over the list's top reads as hittable, yet a tap there goes to the bar.
    /// An element taller than that part is reached where its middle lies inside it; where no such part can be measured,
    /// hittable is enough. No drag that leaves the element where it was is made again: with no keyboard up, an element
    /// that can be tapped where it stands then counts as reached, and any other, or a search field, fails the test at
    /// once (`leftStill`). With no keyboard up the drags too start eight points inside the list's leading edge, and down
    /// the middle of the window only where no part of a list can be measured. A built element is dragged no further
    /// than brings it twenty-four points inside the part that shows: a drag that runs the list into its end slides the
    /// finger on over the rows, where it lifts.
    ///
    /// A drag that left the list where it stood may have missed it as well as found it at its end, so one more drag,
    /// sixty points the other way, tells which (`probeBack`): where it moves the list, the list stands at its end; where
    /// it does not, no drag of the reach moves the list. Either way the reach ends, and a failure names the element and
    /// what the drag the other way did.
    ///
    /// Where [tries] is given, that many drags at most. Where it is not, twelve, and past them the drags go on while
    /// each one still brings the element nearer the part that shows, forty at most: a long page needs more of them.
    ///
    /// Where the element is not built, its frame cannot tell whether a drag moved the list, so a mark of the list on show
    /// does: a drag that leaves the mark where it stood fails the test at once (`listLeftStill`), or, where
    /// [quietWhereTheListStands] and the drag the other way moved the list, ends the drags with no failure, for a caller
    /// that goes on looking for it itself.
    ///
    /// Every drag starts where no press can take the touch (`dragNewListClear`): at the point of the part whose nearest
    /// press lies furthest, where the finger lands, where it lifts and where the drag ends each lying twenty-four
    /// points or more in a straight line from every enabled press, rows among them, and thirty from one that leaves the
    /// app; the planned start breaks ties. Where no point serves, as on a list whose rows stand edge to edge, the line
    /// rule picks the start: on the line of the part nearest the planned start that meets no enabled press, never level
    /// with one, and whose line where the finger lifts meets none either; where no line does, on one that meets only
    /// rows, from one point inside the list's edge, sixteen beside them. Where neither finds a start, the test fails
    /// with "no clear start" and what was read instead of dragging beside a press. Before and after every drag the app
    /// must be in front; where
    /// it is not, the test fails at once, as a press a drag took and not as a row that was never reached, and so it does
    /// where a drag brought an ask, an alert or a page's way back on show, or turned a switch. Where [trail] is given, it
    /// keeps the drag after which the element, there before it, was gone, and what stood on show in its place.
    ///
    /// While a sheet stands (`newSheetOnShow`), no drag runs down past the top of its list, where it would pull the sheet
    /// and the sheet's relay would close it: a press above the part that is hittable, inside the window and below the
    /// bar of the screen on show is tapped where it stands, with no drag; a reach that would need a drag down where the
    /// list stands at its top fails, and so does one after whose drag the sheet no longer stands with the page it had
    /// (`dragNewListClear`). A search field the system draws in a bar, at the list's foot or in the drawer under the bar
    /// at its top, is waited for and tapped where it stands, with no drag; one that a drag leaves where it was fails the
    /// test.
    ///
    /// The reach has a time of its own: [timeLimit], 240 s where none is given. In a class that turns on
    /// `reachStopsBeforeTheAllowance`, it also never runs past 90 s before the test's own allowance runs out
    /// (`executionTimeAllowance`, counted from `testStartedAt`; an allowance that is not finite, or is not over those
    /// 90 s, is not counted). Past it, with a drag still needed, the test fails with a line that names the element and
    /// every drag of the call: where it ran and in which part, the element's frame before and after it, and the scroll
    /// view that part was measured in. So a reach that cannot end fails with its own line, within its time, and in such
    /// a class before the allowance cuts the test. A reach that ends by its drags with the element out of reach and no
    /// failure of its own prints the same drags to the test log, for the caller's failure.
    @discardableResult
    func reachNewRow(_ element: XCUIElement, tries: Int? = nil, unbuiltAbove: Bool = false, quietWhereTheListStands: Bool = false,
                     trail: NewReachTrail? = nil, within timeLimit: TimeInterval = 240,
                     file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let height = app.windows.firstMatch.frame.height
        // The sheet that stood before the reach's first drag, if one did: read once, then.
        var sheetRead = false
        var sheetStood: String?
        let sheetBeforeDrags = { () -> String? in
            if !sheetRead {
                sheetStood = self.newSheetOnShow
                sheetRead = true
            }
            return sheetStood
        }
        // How many drags this call made, the putting away of the keyboard included.
        var dragged = 0
        // The drag after which the element, there before it, was gone, and what stood on show then: kept once.
        let noteLeft = { (before: CGRect?, number: Int) in
            guard let trail, trail.left == nil, before != nil, !element.exists else { return }
            trail.left = "after drag \(number) of its reach, with \(self.newScreenOnShow()) in its place"
        }
        // How far the middle of [framed] lies outside [part]: nothing where it lies inside.
        let distance = { (framed: CGRect, part: CGRect) -> CGFloat in
            if framed.midY < part.minY { return part.minY - framed.midY }
            if framed.midY > part.maxY { return framed.midY - part.maxY }
            return 0
        }
        // Whether a drag brought the element nearer [part]: built by it, or its middle a point or more nearer.
        let nearer = { (before: CGRect?, after: CGRect?, part: CGRect) -> Bool in
            guard let after else { return false }
            guard let before else { return true }
            return distance(after, part) < distance(before, part) - 1
        }
        let limit = tries ?? 40
        // The reach's own time (see above), and each drag of this call, for the line of a reach past it.
        let reachStarted = Date()
        let allowance = executionTimeAllowance
        let margin: TimeInterval = 90
        let allowanceEnd = type(of: self).reachStopsBeforeTheAllowance && allowance.isFinite && allowance > margin ? testStartedAt.addingTimeInterval(allowance - margin) : Date.distantFuture
        let deadline = min(reachStarted.addingTimeInterval(timeLimit), allowanceEnd)
        var drags: [String] = []
        // The measure of the part a drag ran in, kept once for each drag after which it changed.
        var toldBefore = ""
        // [ran] is where the drag ran, as dragNewListClear made it.
        let noteDrag = { (number: Int, ran: String, part: CGRect?, before: CGRect?, after: CGRect?, told: String) in
            let framed = { (frame: CGRect?) -> String in frame.map { "\($0)" } ?? "not built" }
            var noted = "drag \(number) \(ran) in \(part.map { "\($0)" } ?? "the window"), the element at \(framed(before)) before it and at \(framed(after)) after it"
            if told != toldBefore {
                noted += " (\(told))"
                toldBefore = told
            }
            drags.append(noted)
        }
        var broughtNearer = true
        let tapReaches = { (part: CGRect?) -> Bool in
            guard self.safelyHittable(element) else { return false }
            guard let part else { return true }
            guard let frame = (try? element.snapshot())?.frame else { return false }
            if frame.height >= part.height { return frame.midY > part.minY && frame.midY < part.maxY }
            // A point of slack on each side for the rounding of frames.
            return frame.minY >= part.minY - 1 && frame.maxY <= part.maxY + 1
        }
        var still = 0
        var keysPutAway = false
        // Where the drags of this call left the element's middle, since the keyboard was last put away.
        var placesLeft: [CGFloat] = []
        // Whether a drag that moved the element left it back where an earlier drag of this call left it: the drags swing
        // it there and back, and more of them land it nowhere. Each drag's place is kept for the next ones.
        let swungBack = { (before: CGRect?, after: CGRect?) -> Bool in
            guard let after else { return false }
            let back = placesLeft.contains { abs($0 - after.midY) < 1 }
            placesLeft.append(after.midY)
            guard let before else { return back }
            return back && abs(after.midY - before.midY) >= 1
        }
        // After a drag that left the list where it stood: one drag the other way, sixty points from the middle of [part],
        // its start chosen as every drag's (`dragNewListClear`), for telling a drag that missed the list from a list that
        // stands at its end. True where it moved the list (the element, or where the element is not built the list's
        // [mark], a point or more; a mark gone counts as moved), false where it left the list where it stood too, nil where
        // no such drag could be made, the test then failed by `dragNewListClear`.
        let probeBack = { (x: CGFloat, planned: CGFloat, part: CGRect, whole: CGRect, told: String,
                           mark: (name: String, frame: CGRect)?) -> Bool? in
            let before = element.exists ? (try? element.snapshot())?.frame : nil
            let from = part.midY
            let to = planned < 0 ? from + 60 : from - 60
            dragged += 1
            guard let made = self.dragNewListClear(x: x, beside: part.minX + 1, from: from, to: to, in: part, app: whole, keepEnd: false,
                                                   hold: 0.2, number: dragged, before: before.map { "\($0.midY)" } ?? "not built",
                                                   holding: element, sheet: sheetBeforeDrags(), told: told, file: file, line: line)
            else { return nil }
            Thread.sleep(forTimeInterval: 1)
            let after = element.exists ? (try? element.snapshot())?.frame : nil
            print("reachNewRow: drag \(dragged), the other way, midY after: \(after.map { "\($0.midY)" } ?? "not built")")
            drags.append("drag \(dragged), the other way, \(made.ran) in \(part), the element at \(before.map { "\($0)" } ?? "not built") before it and at \(after.map { "\($0)" } ?? "not built") after it")
            // The element, built before the drag: moved where it stands elsewhere, or where the list let go of it.
            if let before {
                guard let after else { return true }
                return abs(after.midY - before.midY) >= 1
            }
            guard let mark else { return after != nil }
            guard let now = self.newListMarks(at: CGPoint(x: part.midX, y: part.midY))?[mark.name] else { return true }
            return abs(now.midY - mark.frame.midY) >= 1
        }
        // What the drag the other way told, for a failure's message.
        let probeTold = { (moved: Bool) -> String in
            moved
                ? "a drag the other way, drag \(dragged), moved the list, so the drags reach it and it stands at its end there"
                : "a drag the other way, drag \(dragged), left the list where it stood too, so no drag of this reach moves it: the drags miss the list, or it does not move at all"
        }
        // A drag that left the element where it stood: no other drag but the one the other way is made (`probeBack`). A
        // search field fails the test so, wherever it stands; any other element only where no tap reaches it where it
        // stands, as one that can be tapped there is as near as any drag can bring it. True where it failed.
        let leftStill = { (number: Int, x: CGFloat, from: CGFloat, to: CGFloat, part: CGRect, whole: CGRect, told: String,
                           before: CGRect?, after: CGRect?, named: String, searchField: Bool) -> Bool in
            guard let before, let after, abs(after.midY - before.midY) < 1 else { return false }
            if !searchField && self.safelyHittable(element) { return false }
            let what = searchField ? "the search field" : named
            guard let moved = probeBack(x, to - from, part, whole, told, nil) else { return true }
            self.dumpTree(self.app, as: searchField ? "reach-search-field-still" : "reach-element-still")
            XCTFail("drag \(number) of reachNewRow, planned from (\(x), \(from)) to (\(x), \(to)), left \(what) where it stood, at \(after), where no tap reaches it; \(probeTold(moved)); no other drag is made; the part that shows: \(part); \(told); its drags as they ran: \(drags.joined(separator: "; ")); on show: \(self.newScreenOnShow())", file: file, line: line)
            return true
        }
        // Where the element is not built, its frame cannot tell whether a drag moved the list, so a mark in the list on
        // show does (`newListMarks`): of the list's elements wholly inside [part], the one whose middle lies nearest the
        // part's middle, as a header pinned to the list's top stays where it is while the list moves. Nil where none is
        // read.
        let listMark = { (part: CGRect) -> (name: String, frame: CGRect)? in
            guard let marks = self.newListMarks(at: CGPoint(x: part.midX, y: part.midY)) else { return nil }
            let inside = marks.filter { part.contains($0.value) }
            guard let nearest = inside.min(by: { abs($0.value.midY - part.midY) < abs($1.value.midY - part.midY) }) else { return nil }
            return (name: nearest.key, frame: nearest.value)
        }
        // A drag that left that mark where it stood, with the element still not built, left the list where it stood: the
        // drag the other way tells why (`probeBack`), and no other drag is made. Where it moved the list, the list stands
        // at its end; there, where [quietWhereTheListStands], the drags end with no failure, as the caller goes on looking
        // for the element itself. Any other way the test fails. Where no mark was read before the drag, or it is gone
        // after it, nothing is told. True where the drags end.
        let listLeftStill = { (number: Int, x: CGFloat, from: CGFloat, to: CGFloat, part: CGRect, whole: CGRect, told: String,
                               mark: (name: String, frame: CGRect)?, after: CGRect?) -> Bool in
            guard let mark, after == nil, let now = self.newListMarks(at: CGPoint(x: part.midX, y: part.midY))?[mark.name],
                  abs(now.midY - mark.frame.midY) < 1 else { return false }
            guard let moved = probeBack(x, to - from, part, whole, told, mark) else { return true }
            if moved && quietWhereTheListStands {
                print("reachNewRow: drag \(number) left the list where it stood, \(mark.name) at \(now), with the element not built, and \(probeTold(moved)); the drags end, and the caller looks on; its drags: \(drags.joined(separator: "; "))")
                return true
            }
            self.dumpTree(self.app, as: "reach-list-still")
            XCTFail("drag \(number) of reachNewRow, planned from (\(x), \(from)) to (\(x), \(to)), left the list where it stood, with the element it brings not built: \(mark.name), in the list, stayed at \(now), where it stood at \(mark.frame) before the drag; \(probeTold(moved)); no other drag is made; the part that shows: \(part); \(told); its drags as they ran: \(drags.joined(separator: "; ")); on show: \(self.newScreenOnShow())", file: file, line: line)
            return true
        }
        for index in 0..<limit {
            let keys = keyboardTop()
            let measured = shownPartOfScrollViewTold(holding: element, above: keys ?? height)
            let shown = measured.part
            if tapReaches(shown) { return true }
            // Past the reach's own time, with a drag still needed: the test fails with every drag of the call.
            if Date() >= deadline {
                let spent = Int(Date().timeIntervalSince(reachStarted))
                let seen = element.exists ? (try? element.snapshot())?.frame : nil
                dumpTree(app, as: "reach-out-of-time")
                XCTFail("reachNewRow ran out of its time after \(spent) s and \(dragged) drags, with \(element.description) out of reach (\(seen.map { "at \($0)" } ?? "not built") now); a reach stops at \(Int(timeLimit)) s\(allowanceEnd == Date.distantFuture ? "" : ", or \(Int(margin)) s before the test's allowance of \(Int(allowance)) s runs out"); its drags: \(drags.isEmpty ? "none" : drags.joined(separator: "; ")); the part that shows: \(measured.told); on show: \(newScreenOnShow())", file: file, line: line)
                return false
            }
            // Past the twelfth drag of a call that set no number, only while the last drag brought it nearer.
            if tries == nil && index >= 12 && !broughtNearer { break }
            let seen = element.exists ? (try? element.snapshot()) : nil
            let frame = seen?.frame
            let searchField = seen.map { $0.elementType == .searchField } ?? false
            let named = seen.map { $0.identifier.isEmpty ? $0.label : $0.identifier } ?? "the element, not built"
            // A search field the system draws in the bar at the list's foot does not move with the list: no drag brings
            // it into the part that shows, and a tap there reaches it. So it is tapped where it stands, or the test fails.
            if searchField, let frame, let part = shown, frame.minY >= part.maxY - 1, frame.maxY <= (keys ?? height) + 1 {
                if waitUntil(4, { self.safelyHittable(element) }) {
                    print("reachNewRow: the search field \(named) stands in the bar at the list's foot, at \(frame), below the part that shows, \(part); it is tapped there, with no drag")
                    return true
                }
                dumpTree(app, as: "reach-foot-field-not-hittable")
                XCTFail("reachNewRow made no drag \(dragged + 1): the search field \(named) stands in the bar at the list's foot, at \(frame), below the part that shows, \(part), where no drag moves it, and no tap could reach it there for 4 s; no drag was planned; \(measured.told); on show: \(newScreenOnShow())", file: file, line: line)
                return false
            }
            // A search field the system draws in the drawer under the bar at the list's top stands in that bar, not in
            // the list, and never moves with it: no drag brings it anywhere. What keeps a tap from it there is something
            // over it for a moment, as a sheet on its way out, so it is waited for and tapped where it stands, or the
            // test fails.
            if searchField, let frame, let bar = measured.bar, bar.insetBy(dx: -1, dy: -1).contains(frame) {
                if waitUntil(15, { self.safelyHittable(element) }) {
                    print("reachNewRow: the search field \(named) stands in the bar at the list's top, at \(frame), inside the bar at \(bar); it is tapped there, with no drag")
                    return true
                }
                dumpTree(app, as: "reach-top-field-not-hittable")
                XCTFail("reachNewRow made no drag \(dragged + 1): the search field \(named) stands in the bar at the list's top, at \(frame), inside the bar at \(bar), where no drag moves it, and no tap could reach it there for 15 s; no drag was planned; \(measured.told); on show: \(newScreenOnShow())", file: file, line: line)
                return false
            }
            if keys != nil {
                guard let part = shown else { break }
                // Toward the middle of the part that shows, by as far as the element's middle lies from it: half of that
                // part at most, twenty points at least. A drag of a fixed half carries an element nearly as tall as the
                // part over the room where it fits, there and back. One not built is looked for by drags of a half.
                let above = frame.map { $0.midY < part.midY } ?? unbuiltAbove
                let move = frame.map { min(part.height * 0.5, max(20, abs(part.midY - $0.midY))) } ?? part.height * 0.5
                // The app's frame is what its normalized offsets measure; the part's points are turned into them.
                guard let whole = (try? app.snapshot())?.frame, whole.width >= 1, whole.height >= 1 else { break }
                // The planned start's x, eight points inside the list's leading edge, where no control lies: the rows and
                // cards stand 16 points in. dragNewListClear runs the drag at the point of the part clearest of every
                // press, the planned start breaking ties; where none keeps clear, by the line rule on this x, or beside
                // the rows, one point inside that edge. A drag on the edge itself has moved no list on a page of its own.
                let strip = part.minX + 8
                let near = part.minY + part.height * 0.3
                let far = part.minY + part.height * 0.8
                let from = above ? near : far
                let to = above ? near + move : far - move
                let before = frame.map { "\($0.midY)" } ?? "not built"
                // Where the element is not built, a mark in the list tells whether the drag moved it (`listLeftStill`).
                let mark = frame == nil ? listMark(part) : nil
                dragged += 1
                guard let made = dragNewListClear(x: strip, beside: part.minX + 1, from: from, to: to, in: part, app: whole, keepEnd: false,
                                                  hold: 0.2, number: dragged, before: before, holding: element, sheet: sheetBeforeDrags(),
                                                  told: measured.told, file: file, line: line) else { return false }
                let reached = waitUntil(2, { tapReaches(part) })
                let after = element.exists ? (try? element.snapshot())?.frame : nil
                let moved = after.map { "\($0.midY)" } ?? "not built"
                print("reachNewRow: midY after: \(moved)")
                noteDrag(dragged, made.ran, part, frame, after, measured.told)
                if reached { return true }
                if listLeftStill(dragged, strip, from, to, part, whole, measured.told, mark, after) { return false }
                noteLeft(frame, dragged)
                broughtNearer = nearer(frame, after, part)
                let swung = swungBack(frame, after)
                if let frame, let after, abs(after.midY - frame.midY) < 1 {
                    still += 1
                } else {
                    still = 0
                }
                // A drag that left the element where it stood is never made again: the keyboard is put away at once.
                if still >= 1 || swung {
                    if swung {
                        print("reachNewRow: a drag brought it back to where an earlier drag left it")
                    }
                    // No drag moves it: one that can be tapped at all is as near as it can be brought.
                    if still >= 1 && safelyHittable(element) { return true }
                    if keysPutAway { break }
                    keysPutAway = true
                    still = 0
                    placesLeft = []
                    // As a person would: the list closes the keyboard when a drag on it reaches down into the keys.
                    // The return key is not sent, as on some fields it moves the focus on or presses a press.
                    let keyboard = app.keyboards.firstMatch
                    guard keyboard.exists, let board = (try? keyboard.snapshot())?.frame, board.height >= 1 else { break }
                    let down = board.minY + board.height * 0.9
                    dragged += 1
                    guard let putAway = dragNewListClear(x: strip, beside: part.minX + 1, from: near, to: down, in: part, app: whole,
                                                         keepEnd: true, hold: 0, number: dragged, before: moved, holding: element,
                                                         sheet: sheetBeforeDrags(), told: measured.told,
                                                         file: file, line: line) else { return false }
                    let gone = waitUntil(5) { !self.app.keyboards.firstMatch.exists }
                    print("reachNewRow: keyboard put away by a drag \(putAway.ran), down into the keys; gone: \(gone)")
                    drags.append("drag \(dragged) \(putAway.ran), down into the keys, to put the keyboard away; gone: \(gone)")
                    if !gone { break }
                    // With the keys away the drags start anew, so the next one is given its chance.
                    broughtNearer = true
                }
                continue
            }
            still = 0
            // Down also where the element reaches above the part that shows, as under a bar drawn over the list's top.
            let above = frame.map { framed in
                framed.midY < height * 0.2 || shown.map { framed.minY < $0.minY && framed.height < $0.height } ?? false
            } ?? unbuiltAbove
            // On a sheet, a drag down where its list stands at its top pulls the sheet itself (dragNewListClear). So a
            // press above the part that is built, hittable, inside the window and below the bar of the screen on show,
            // under no bar and so under no status bar either, is tapped where it stands, with no drag.
            if above, let frame, let bar = measured.bar, let sheet = sheetBeforeDrags(),
               let window = (try? app.windows.firstMatch.snapshot())?.frame, frame.minY >= bar.maxY - 1,
               window.insetBy(dx: -1, dy: -1).contains(frame), safelyHittable(element) {
                print("reachNewRow: \(sheet) stands; \(named) at \(frame), below the bar of the screen on show at \(bar), is tapped where it stands, with no drag")
                return true
            }
            // The planned start, eight points inside the list's leading edge, beside its rows and cards, which stand sixteen
            // points in, between the heights used with no keyboard: dragNewListClear runs the drag at the point of the part
            // clearest of every press, the planned start breaking ties; where none keeps clear, by the line rule on this x,
            // or beside the rows, one point inside that edge. A drag on the edge itself has moved no list on a page of its
            // own. Once the keyboard was put away in this call, a list that cannot be measured ends the drags. Where no part
            // can be measured, the planned start is the middle of the window, and the start is picked over the whole window.
            var whole = (try? app.snapshot())?.frame
            if let read = whole, read.width < 1 || read.height < 1 { whole = nil }
            var dx: CGFloat = 0.5
            if let part = shown, let whole {
                dx = (part.minX + 8 - whole.minX) / whole.width
            } else if keysPutAway {
                break
            }
            let start: CGFloat = above ? 0.45 : 0.7
            let end: CGFloat = above ? 0.75 : 0.4
            let before = frame.map { "\($0.midY)" } ?? "not built"
            // Without the app's frame no press can be placed against a start, so no drag is made at all.
            guard let appFrame = whole else {
                dumpTree(app, as: "reach-no-frame")
                XCTFail("reachNewRow made no drag \(dragged + 1): the app's frame could not be read, so no start clear of every press could be chosen; on show: \(newScreenOnShow())", file: file, line: line)
                return false
            }
            // Where the element is not built, a mark in the list tells whether the drag moved it (`listLeftStill`).
            let mark = frame == nil ? listMark(shown ?? appFrame) : nil
            dragged += 1
            let dragX = appFrame.minX + appFrame.width * dx
            let dragFrom = appFrame.minY + appFrame.height * start
            var dragTo = appFrame.minY + appFrame.height * end
            // A built element is moved no further than brings it twenty-four points inside the part that shows, twenty
            // points at least, and twelve more for the finger, which the list lags by about ten (the scroll's slop): a
            // drag that runs the list into its end slides the finger on over the rows, and a row it lifted over has
            // taken the touch.
            if let frame, let part = shown {
                let need = above ? part.minY + 24 - frame.minY : frame.maxY - (part.maxY - 24)
                let travel = min(abs(dragTo - dragFrom), max(20, need) + 12)
                dragTo = dragFrom + (above ? travel : -travel)
            }
            guard let made = dragNewListClear(x: dragX, beside: shown.map { $0.minX + 1 }, from: dragFrom, to: dragTo, in: shown ?? appFrame,
                                              app: appFrame, keepEnd: false, hold: 0.2, number: dragged, before: before, holding: element,
                                              sheet: sheetBeforeDrags(), told: measured.told, file: file, line: line) else { return false }
            let reached = waitUntil(2, { tapReaches(shown) })
            let after = element.exists ? (try? element.snapshot())?.frame : nil
            let moved = after.map { "\($0.midY)" } ?? "not built"
            print("reachNewRow: midY after: \(moved)")
            noteDrag(dragged, made.ran, shown, frame, after, measured.told)
            if reached { return true }
            // Every drag: one that left the element where it stood is never made again (`leftStill`).
            if leftStill(dragged, dragX, dragFrom, dragTo, shown ?? appFrame, appFrame, measured.told, frame, after, named, searchField) { return false }
            if listLeftStill(dragged, dragX, dragFrom, dragTo, shown ?? appFrame, appFrame, measured.told, mark, after) { return false }
            noteLeft(frame, dragged)
            // Where no part can be measured, the window's height stands in for it.
            broughtNearer = nearer(frame, after, shown ?? CGRect(x: 0, y: 0, width: 1, height: height))
            // Left where it stood, and not failed for it: it can be tapped where it stands, as near as it can be brought.
            if let frame, let after, abs(after.midY - frame.midY) < 1 {
                print("reachNewRow: drag \(dragged) left \(named) where it stood, at \(after), where a tap reaches it; it is tapped there")
                return true
            }
            if swungBack(frame, after) {
                print("reachNewRow: a drag brought it back to where an earlier drag left it; the drags end")
                break
            }
        }
        let reachedAtLast = tapReaches(shownPartOfScrollView(holding: element, above: keyboardTop() ?? height))
        if !reachedAtLast && !drags.isEmpty {
            print("reachNewRow: \(element.description) out of reach after \(dragged) drags; its drags: \(drags.joined(separator: "; "))")
        }
        return reachedAtLast
    }

    /// One drag of reachNewRow, planned from ([x], [from]) to ([x], [to]) in the window's points, started where no press
    /// can take the touch. The enabled presses that stand in [part] are read first, from one snapshot (`newPresses`), and
    /// the start is picked from them with no other read, on a grid four points apart: in the middle of the part, away
    /// from the screen's top and bottom, where the bars and the system take a drag for themselves, and eight points or
    /// more inside each of its edges. Three points of a start's drag must each lie twenty-four points or more, in a
    /// straight line, from every press, a row's among them, and thirty from a press that leaves the app
    /// (`newPressesLeavingTheApp`): where the finger lands; where it lifts on the list, twelve points from there on the
    /// side it drags toward, as the list lags the finger by about ten points (the scroll's slop); and where the drag
    /// ends, where the finger lifts on a list at its end, which does not move. Of the starts that serve, the drag takes
    /// the one whose nearest press lies furthest, in whole points, and of those as far, the one nearest the planned
    /// start, so there [x] is a hint. Where no start on the grid serves, as on a list whose rows stand edge to edge, the
    /// line rule picks it, with the presses an Other or an Image counts by its id left out: the line at [x] nearest [from]
    /// that meets no press, with points to spare above and below each, thirty from a press that leaves the app, eight
    /// from a row, and twenty-four from a press that stands on its own, or eight where [x] lies sixteen points or more
    /// beside it, at the line where the finger lands and at the one where it lifts. Where no line serves, the drag runs
    /// at [beside], where given, on the line nearest [from] that meets only rows with [beside] sixteen points or more
    /// beside them, where it lands and where it lifts; even there a switch's row is kept clear as a row on the line is,
    /// eight points above and below, where the finger lands, where it lifts and where the drag ends, and the drag must
    /// leave the rows as they stood, or the test fails. A row is a press that another meets edge to edge over the same
    /// width, and a press that leaves the app is never one. Where neither finds a start, no drag is made and the test
    /// fails with "no clear start" and what was read. Every drag runs straight up or down, its x
    /// fixed, as far as planned, its end inside the part (one up ends no higher than eight points under the part's top,
    /// and below the status bar), twenty points at least; where [keepEnd], it ends at [to] wherever it starts. [app] is
    /// the app's frame, which its normalized offsets measure.
    ///
    /// After every drag, an ask, an alert or a page's way back that came on show, or a switch whose value changed
    /// (`newDragWitness`), within a second, fails the test at once: the drag took a press. Where the app's elements
    /// cannot be read before a drag, within two seconds, or after it, between one and three seconds after, the test
    /// fails too, as a press the drag took could not be told.
    ///
    /// [sheet] is the sheet that stood before the reach's first drag (`newSheetOnShow`), if one did. A drag down on it
    /// runs no further than the topmost row of the list holding [element] lies above the part's top, so that the list
    /// moves at most to its top: past it, the drag pulls the sheet itself, and the sheet's relay presses its way out,
    /// which closes it. Where the list stands at its top or within twenty points of it, or its rows cannot be read, no
    /// drag is made and the test fails. Where that sheet no longer stands with the page it had (`newSheetOnShow` reads
    /// none, or another), before the drag or after it, the test fails at once.
    ///
    /// Where the app is not in front before the drag, the presses cannot be read, or no start serves, the test fails with
    /// what was read and no drag is made. Where the app is no longer in front after the drag, the test fails at once with
    /// the drag's points and the press nearest its start. Where another page stands in the sheet's place after the drag,
    /// the failure names it as a press the drag took. Each failure of a reach on a sheet, or of one that finds no start,
    /// names the planned drag, the part, and where its top and bottom came from ([told]). The answer is the height the
    /// drag started at, with the drag as it ran (its points, and whether it ran beside the rows) for a reach's line, nil
    /// where it failed.
    func dragNewListClear(x: CGFloat, beside: CGFloat? = nil, from: CGFloat, to: CGFloat, in part: CGRect, app whole: CGRect,
                          keepEnd: Bool, hold: TimeInterval, number: Int, before: String, holding element: XCUIElement,
                          sheet: String?, told: String, file: StaticString = #filePath, line: UInt = #line) -> (start: CGFloat, ran: String)? {
        // The planned drag and the part it runs in, for a failure's message.
        let plan = "the drag planned from (\(x), \(from)) to (\(x), \(to)); the part that shows: \(part); \(told)"
        // A press an earlier drag took can send the app away after that drag's own look.
        if app.state != .runningForeground {
            let front = settingsApp.state == .runningForeground ? "; the system's Settings app is in front" : ""
            let earlier = number > 1 ? "drag \(number - 1), on the log's drag line before, may have taken a press" : "it was away before the first drag"
            dumpTree(app, as: "reach-not-in-front")
            XCTFail("reachNewRow made no drag \(number): the app was not in front before it, its state \(app.state.rawValue)\(front); \(earlier)", file: file, line: line)
            return nil
        }
        // A drag that pulled the sheet can have its relay close it after that drag's own look, and one that a row of it
        // took can have put another page in its place.
        let standing = sheet == nil ? nil : newSheetOnShow
        if let sheet, standing != sheet {
            let now = standing.map { "\($0) stands in its place" } ?? "no sheet stands"
            let earlier = number > 1 ? "drag \(number - 1), on the log's drag line before, may have pulled it or pressed a row of it" : "no drag of the reach was made before"
            dumpTree(app, as: "reach-sheet-gone")
            XCTFail("reachNewRow made no drag \(number): \(sheet), which stood before the reach's first drag, no longer stands, \(now); \(earlier); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        guard let read = newPresses(in: part) else {
            dumpTree(app, as: "reach-presses-not-read")
            XCTFail("reachNewRow made no drag \(number): the presses of the list's part that shows, \(part), could not be read, so no start clear of them could be chosen; \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        // The presses the line rule reads: those an Other or an Image counts by its id are left out.
        let presses = read.filter { !$0.byId }
        // The element the reach brings, for a failure's message.
        let reached = { () -> String in
            guard element.exists, let seen = try? element.snapshot() else { return "the element reached: not built" }
            return "the element reached: \(seen.identifier.isEmpty ? seen.label : seen.identifier) at \(seen.frame)"
        }
        // On a sheet, how far a drag down may run: as far as the list's topmost row lies above the part's top.
        var roomDown = CGFloat.greatestFiniteMagnitude
        if let sheet, to > from {
            guard let topmost = newTopmostRow(holding: element) else {
                dumpTree(app, as: "reach-sheet-rows-not-read")
                XCTFail("reachNewRow made no drag \(number): it would run down on \(sheet), and the rows of its list could not be read, so how far it may run before it pulls the sheet is not known; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
                return nil
            }
            roomDown = part.minY - topmost.frame.minY
            if roomDown < 20 {
                let atTop = roomDown < 1
                    ? "is at its top: its topmost row, \(topmost.name) at \(topmost.frame), stands in view, below the part's top"
                    : "is within twenty points of its top: its topmost row, \(topmost.name) at \(topmost.frame), lies \(Int(roomDown)) points above the part's top"
                dumpTree(app, as: "reach-sheet-at-its-top")
                XCTFail("reachNewRow made no drag \(number): it would run down on \(sheet), whose list \(atTop); a drag down there pulls the sheet, and the sheet's relay presses its way out, which closes it, so none is made; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
                return nil
            }
        }
        // How far a start keeps from each press, above and below, with the drag at [at]: thirty points from a press that
        // leaves the app, eight from a row, and twenty-four from a press that stands on its own, or eight where [at] lies
        // sixteen points or more beside it, less a point of slack for the rounding of frames.
        let leaving = presses.map { self.newPressLeavesTheApp($0.name) }
        // Which presses are rows: another press meets each edge to edge over the same width. One that leaves the app
        // never is.
        let isRow: [Bool] = presses.indices.map { (index) -> Bool in
            let frame = presses[index].frame
            return !leaving[index] && presses.contains(where: { other in
                let sameWidth = abs(other.frame.minX - frame.minX) < 1 && abs(other.frame.width - frame.width) < 1
                let edgeToEdge = abs(other.frame.minY - frame.maxY) < 1 || abs(other.frame.maxY - frame.minY) < 1
                return sameWidth && edgeToEdge
            })
        }
        let sparesAt = { (at: CGFloat) -> [CGFloat] in
            presses.indices.map { (index) -> CGFloat in
                if leaving[index] { return 30 }
                if isRow[index] { return 8 }
                let frame = presses[index].frame
                return at <= frame.minX - 15 || at >= frame.maxX + 15 ? 8 : 24
            }
        }
        // [x] for a line clear of every press; [beside], where given, for a line that meets only rows beside it.
        let besideX = beside ?? x
        let spares = sparesAt(x)
        let sparesBeside = sparesAt(besideX)
        // The middle of the part, away from the screen's top and bottom.
        let low = max(part.minY + part.height * 0.25, whole.minY + whole.height * 0.2)
        let high = min(part.minY + part.height * 0.85, whole.maxY - whole.height * 0.12)
        // How far [frame] lies above or below the line at [y]: nothing where the line meets it.
        let gap = { (frame: CGRect, y: CGFloat) -> CGFloat in max(frame.minY - y, y - frame.maxY, 0) }
        // How far each point of a drag from the grid keeps from each press read, in a straight line: thirty points from a
        // press that leaves the app, and twenty-four from any other, a row's among them. The grid lies in the same middle
        // of the part, eight points or more inside each of its edges.
        let keptClear: [CGFloat] = read.map { self.newPressLeavesTheApp($0.name) ? 30 : 24 }
        let gridLow = max(low, part.minY + 8)
        let gridHigh = min(high, part.maxY - 8)
        let left = part.minX + 8
        let right = part.maxX - 8
        // How far [spot] lies from [frame], in a straight line: nothing where the frame holds it.
        let distance = { (frame: CGRect, spot: CGPoint) -> CGFloat in
            let dx = max(frame.minX - spot.x, spot.x - frame.maxX, 0)
            let dy = max(frame.minY - spot.y, spot.y - frame.maxY, 0)
            return (dx * dx + dy * dy).squareRoot()
        }
        let nearest = { (spot: CGPoint) -> String in
            guard let near = read.min(by: { distance($0.frame, spot) < distance($1.frame, spot) }) else { return "none was read in the part" }
            return "\(near.name) at \(near.frame), \(Int(distance(near.frame, spot))) points from (\(spot.x), \(spot.y))"
        }
        // Which presses are rows beside [besideX]: it lies sixteen points or more beside the row, less a point of slack for
        // the rounding of frames. A slow drag that started level with a row eight points beside it has taken the row.
        let besideRows: [Bool] = presses.indices.map { (index) -> Bool in
            isRow[index] && (besideX <= presses[index].frame.minX - 15 || besideX >= presses[index].frame.maxX + 15)
        }
        let planned = to - from
        // Where a drag up may end: inside the part, eight points under its top, and below the status bar. Only a start
        // keeps to the middle of the part, so a drag up that starts near the middle's top still runs as planned.
        let ceiling = max(part.minY + 8, whole.minY + whole.height * 0.08)
        // The line where the finger lifts, on the list, for a drag that starts at [y] and moves the list as planned: the
        // list lags the finger by about ten points, so twelve points from [y], on the side the drag runs toward.
        let lift = { (y: CGFloat) -> CGFloat in planned < 0 ? y - 12 : y + 12 }
        // The line nearest [from] that meets no press, and whose line where the finger lifts meets none either, or, with
        // [rows], none but rows beside [besideX]; with where its drag ends. On a sheet, a drag down ends no further than
        // the room its list has before its top.
        let pick = { (rows: Bool) -> (start: CGFloat, end: CGFloat)? in
            let kept = rows ? sparesBeside : spares
            // With [rows], the rows beside [besideX] are passed over, but for a switch's row.
            let passedOver = { (index: Int) -> Bool in rows && besideRows[index] && !presses[index].isSwitch }
            let meetsAt = { (level: CGFloat) -> Bool in
                presses.indices.contains(where: { gap(presses[$0].frame, level) <= kept[$0] && !passedOver($0) })
            }
            // Where the drag ends, beside rows: a switch's row there is met as at the start, for a list at its end.
            let meetsSwitchAt = { (level: CGFloat) -> Bool in
                rows && presses.indices.contains(where: { presses[$0].isSwitch && gap(presses[$0].frame, level) <= kept[$0] })
            }
            var best: (start: CGFloat, end: CGFloat)?
            var y = low
            var looked = 0
            while y <= high && looked < 4000 {
                looked += 1
                let meets = meetsAt(y) || meetsAt(lift(y))
                if !meets {
                    let ending = keepEnd ? to : min(max(y + planned, ceiling), high, y + roomDown)
                    let travel = ending - y
                    if !meetsSwitchAt(ending) && travel * planned > 0 && abs(travel) >= 20 && travel <= roomDown && best.map({ abs(y - from) < abs($0.start - from) }) ?? true {
                        best = (start: y, end: ending)
                    }
                }
                y += 2
            }
            return best
        }
        // The start picked first, on a grid four points apart over the middle of the part, from the presses read once
        // above: where the finger lands, where it lifts on the list and where the drag ends must each lie as far as
        // [keptClear] or further from every press. Of the starts that serve, the one whose nearest press, from any of
        // those points, lies furthest, in whole points; of those as far, the one nearest the planned start, ([x], [from]).
        // On a sheet, a drag down ends no further than the room its list has before its top.
        var best: (x: CGFloat, start: CGFloat, end: CGFloat, clearance: CGFloat, off: CGFloat)?
        var looked = 0
        var atY = gridLow
        while atY <= gridHigh && looked < 20000 {
            let ending = keepEnd ? to : min(max(atY + planned, ceiling), gridHigh, atY + roomDown)
            let travel = ending - atY
            var atX = left
            while travel * planned > 0 && abs(travel) >= 20 && travel <= roomDown && atX <= right && looked < 20000 {
                looked += 1
                let spots = [CGPoint(x: atX, y: atY), CGPoint(x: atX, y: lift(atY)), CGPoint(x: atX, y: ending)]
                var serves = true
                var clearance = CGFloat.greatestFiniteMagnitude
                for index in read.indices where serves {
                    for spot in spots {
                        let apart = distance(read[index].frame, spot)
                        serves = serves && apart >= keptClear[index]
                        clearance = min(clearance, apart.rounded(.down))
                    }
                }
                let off = ((atX - x) * (atX - x) + (atY - from) * (atY - from)).squareRoot()
                if serves && best.map({ clearance > $0.clearance || (clearance == $0.clearance && off < $0.off) }) ?? true {
                    best = (x: atX, start: atY, end: ending, clearance: clearance, off: off)
                }
                atX += 4
            }
            atY += 4
        }
        // Where no start on the grid serves, the line rule picks one (`pick`): the line at [x] nearest [from] clear of
        // every press as [spares] keeps them, or else one beside rows, at [besideX].
        let clear = best == nil ? pick(false) : nil
        let besideTheRows = best == nil && clear == nil
        let lined = besideTheRows ? pick(true) : clear
        guard let chosen = best.map({ (start: $0.start, end: $0.end) }) ?? lined else {
            let room = roomDown < .greatestFiniteMagnitude ? ", running down no further than \(Int(roomDown)) points, the room the list of \(sheet ?? "the sheet") has before its top" : ""
            dumpTree(app, as: "reach-no-clear-start")
            XCTFail("reachNewRow made no drag \(number): no clear start: no point of the list's part that shows, \(part), from x \(left) to \(right) and y \(gridLow) to \(gridHigh), four points apart, lies 24 points or more in a straight line from every press read there, and 30 from a press that leaves the app, where the finger lands, twelve points on, where it lifts, and where the drag ends; nor, by the line rule, does any line from \(low) to \(high) pass clear of every press at \(x), nor of every press but rows beside \(besideX) that are not a switch's, both where the finger lands and twelve points on, where it lifts, and, of a switch's row, where the drag ends (30 points from a press that leaves the app, 8 from a row, 24 from a press on its own, 8 where the drag lies 16 points or more beside it); each with a drag of twenty points \(planned < 0 ? "up" : "down")\(room), so none was made beside a press; \(read.count) presses read there, \(presses.count) of them by the line rule, the nearest to the planned start (\(x), \(from)): \(nearest(CGPoint(x: x, y: from))); \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        let start = chosen.start
        let end = chosen.end
        // At the x picked on the grid; by the line rule, beside rows at [besideX], or on a line clear of every press, at
        // [x].
        let dragX = best?.x ?? (besideTheRows ? besideX : x)
        let point = { (y: CGFloat) in
            self.app.coordinate(withNormalizedOffset: CGVector(dx: (dragX - whole.minX) / whole.width, dy: (y - whole.minY) / whole.height))
        }
        // What a press the drag took would change, read before it (`newDragWitness`). No drag is made where it cannot be
        // read: a press the drag took would then go unseen.
        var witnessRead: (marks: Set<String>, switches: [String: String])?
        _ = waitUntil(2) {
            witnessRead = self.newDragWitness()
            return witnessRead != nil
        }
        guard let witnessed = witnessRead else {
            dumpTree(app, as: "reach-elements-unread")
            XCTFail("the app's elements could not be read within 2 s before drag \(number) of reachNewRow, from (\(dragX), \(start)) to (\(dragX), \(end)), so a press the drag took could not be told; no drag is made; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        // Which rule picked the start, for the log.
        let how = best.map { $0.clearance < .greatestFiniteMagnitude ? "clear of every press by \(Int($0.clearance)) pt" : "clear of every press, none read in the part" }
            ?? (besideTheRows ? "by the line rule beside rows" : "by the line rule")
        print("reachNewRow: drag from (\(dragX), \(start)) to (\(dragX), \(end)), \(how); midY before: \(before)")
        point(start).press(forDuration: 0.1, thenDragTo: point(end), withVelocity: .slow, thenHoldForDuration: hold)
        if app.state != .runningForeground {
            let state = app.state.rawValue
            let front = settingsApp.state == .runningForeground ? "; the system's Settings app is in front" : ""
            let pressed = "the press nearest its start: \(nearest(CGPoint(x: dragX, y: start)))"
            dumpTree(app, as: "reach-left-the-front")
            XCTFail("the app left the front with drag \(number) of reachNewRow, from (\(dragX), \(start)) to (\(dragX), \(end)): its state is \(state)\(front); \(pressed)", file: file, line: line)
            return nil
        }
        // The sheet must still stand with the page it had: a drag that pulled it has had the sheet's relay close it, and
        // one that a press of it took has put another page in its place, a card's page of Settings among them: that drag
        // is named as one that took a press.
        let standingNow = sheet == nil ? nil : newSheetOnShow
        if let sheet, standingNow != sheet {
            let now = standingNow.map { "\($0) stands in its place" } ?? "no sheet stands"
            let what = standingNow == nil ? "closed \(sheet)" : "took a press of \(sheet)"
            dumpTree(app, as: standingNow == nil ? "reach-closed-the-sheet" : "reach-drag-took-a-press")
            XCTFail("drag \(number) of reachNewRow, from (\(dragX), \(start)) to (\(dragX), \(end)), \(what): it stood before the drag and no longer stands, \(now), so no other drag is made; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        // A press the drag took, near where the finger landed or where it lifted: an ask, an alert or a page's way back
        // that came on show, or a switch turned (`newDragWitness`). The look ends on a press taken, or on a read of the
        // app's elements a second or more after the drag that finds none, for one still on its way; where neither comes
        // within three seconds, the case fails, as whether the drag took a press could not be told.
        var taken: String?
        let lookStart = Date()
        let settled = waitUntil(3) {
            guard let now = self.newDragWitness() else { return false }
            let came = now.marks.subtracting(witnessed.marks).sorted()
            var turned: [String] = []
            for key in witnessed.switches.keys.sorted() {
                if let value = now.switches[key], value != witnessed.switches[key] {
                    turned.append(key)
                }
            }
            if came.isEmpty && turned.isEmpty { return Date().timeIntervalSince(lookStart) >= 1 }
            let cameTold = came.isEmpty ? "" : "\(came.joined(separator: ", ")) came on show"
            let turnedTold = turned.isEmpty ? "" : "the switch \(turned.joined(separator: ", ")) turned"
            taken = [cameTold, turnedTold].filter { !$0.isEmpty }.joined(separator: ", and ")
            return true
        }
        if !settled {
            dumpTree(app, as: "reach-elements-unread")
            XCTFail("no read of the app's elements between 1 and 3 s after drag \(number) of reachNewRow, from (\(dragX), \(start)) to (\(dragX), \(end)), so whether it took a press could not be told; no other drag is made; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        if let taken {
            dumpTree(app, as: "reach-drag-took-a-press")
            XCTFail("drag \(number) of reachNewRow, from (\(dragX), \(start)) to (\(dragX), \(end)), took a press: after it \(taken), so no other drag is made; \(reached()); \(plan); on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        if besideTheRows {
            // Beside rows the drag runs straight up or down: its x never moves, so no row's swipe actions can open. It
            // must also leave the rows as they stood: each row level with its start still there and enabled, and no row
            // slid aside. A row that opened a page or a sheet takes its list away or freezes it, and a swipe action
            // slides its row aside. They are looked for over a second, for a page still on its way; where one is seen,
            // the case fails here, and no other drag is made.
            var wrong: String?
            _ = waitUntil(1) {
                guard let after = self.newPresses(in: part)?.filter({ !$0.byId }) else {
                    wrong = "the presses could not be read after it"
                    return true
                }
                for index in presses.indices where besideRows[index] && !presses[index].name.isEmpty {
                    let row = presses[index]
                    let moved = after.first(where: { $0.name == row.name })
                    if moved == nil && gap(row.frame, start) <= sparesBeside[index] {
                        wrong = "the row \(row.name), level with its start, is gone or frozen, as when a row opens a page or a sheet"
                        return true
                    }
                    if let moved, abs(moved.frame.minX - row.frame.minX) >= 1 || abs(moved.frame.width - row.frame.width) >= 1 {
                        wrong = "the row \(row.name) slid aside, from \(row.frame) to \(moved.frame), as under a swipe action"
                        return true
                    }
                }
                return false
            }
            if let wrong {
                dumpTree(app, as: "reach-beside-rows-changed")
                XCTFail("drag \(number) of reachNewRow, beside rows from (\(dragX), \(start)) to (\(dragX), \(end)), changed them: \(wrong); no other drag is made", file: file, line: line)
                return nil
            }
        }
        return (start, "from (\(dragX), \(start)) to (\(dragX), \(end))\(besideTheRows ? " beside rows" : "")")
    }

    /// The elements of kind Other or Image with an id that take no touch, each told by the beginning of its id, left out
    /// of the presses a drag's start keeps clear of (`newPresses`):
    /// - a tile of the health page is two texts, with no button or gesture (`HealthTile` and `tilesSection` in
    ///   HealthViews.swift).
    private static let newElementsTakingNoTouch: [String] = [
        "vault.health.tile.",
    ]

    /// The enabled presses that stand in [part], from one snapshot of the app: buttons, switches, links, fields and
    /// cells, each with its frame, its id, or its label where it has no id, whether it is a switch, and whether it counts
    /// by its id ([byId]). A frozen page under a sheet is disabled and takes no touch, so it is left out. An Other or an
    /// Image with an id is a press too, by its id, but where it takes no touch or is a group: where it or an element over
    /// it is disabled, frozen with it, as the image in a frozen page's search field is; where a press lies under it, as
    /// under a list, a card's frame or a bar's way back, whose presses count on their own; and where
    /// `newElementsTakingNoTouch` names it. Nil where no snapshot could be read.
    func newPresses(in part: CGRect) -> [(frame: CGRect, name: String, isSwitch: Bool, byId: Bool)]? {
        guard let root = try? app.snapshot() else { return nil }
        let kinds: [XCUIElement.ElementType] = [.button, .switch, .link, .textField, .secureTextField, .searchField, .textView, .cell]
        var found: [(frame: CGRect, name: String, isSwitch: Bool, byId: Bool)] = []
        // Each Other and Image with an id, and whether a press lies under it; [holders] are those over an element.
        var marked: [(frame: CGRect, name: String, holdsAPress: Bool)] = []
        var pending: [(snapshot: XCUIElementSnapshot, frozen: Bool, holders: [Int])] = [(snapshot: root, frozen: false, holders: [])]
        var visited = 0
        while let item = pending.popLast(), visited < 4000 {
            visited += 1
            let next = item.snapshot
            let frozen = item.frozen || !next.isEnabled
            var holders = item.holders
            let frame = next.frame
            if kinds.contains(next.elementType), next.isEnabled {
                for holder in holders {
                    marked[holder].holdsAPress = true
                }
                if frame.width >= 1, frame.height >= 1, frame.intersects(part) {
                    found.append((frame: frame, name: next.identifier.isEmpty ? next.label : next.identifier, isSwitch: next.elementType == .switch, byId: false))
                }
            } else if next.elementType == .other || next.elementType == .image, !frozen, !next.identifier.isEmpty,
                      !UITestCase.newElementsTakingNoTouch.contains(where: { next.identifier.hasPrefix($0) }) {
                holders.append(marked.count)
                marked.append((frame: frame, name: next.identifier, holdsAPress: false))
            }
            for child in next.children {
                pending.append((snapshot: child, frozen: frozen, holders: holders))
            }
        }
        let alsoPresses: [(frame: CGRect, name: String, isSwitch: Bool, byId: Bool)] = marked
            .filter { !$0.holdsAPress && $0.frame.width >= 1 && $0.frame.height >= 1 && $0.frame.intersects(part) }
            .map { (frame: $0.frame, name: $0.name, isSwitch: false, byId: true) }
        return found + alsoPresses
    }

    /// What a press that a drag of reachNewRow took would change, from one snapshot of the app (`dragNewListClear`):
    /// as marks, the ids of the asks on show (an id that starts with ask.), each of the app's alerts by its title (the
    /// system's offer to save a password, with its Not Now, is none: the waits answer it), and the ids of the ways back
    /// in a navigation bar or a toolbar, where a page or a sheet a press opened brings its own; and the value of each
    /// switch that has an id. No row of a list is a mark, so one the list builds or lets go of as it moves changes
    /// nothing, and a switch is compared only where it stands both before and after. Nil where no snapshot could be read.
    func newDragWitness() -> (marks: Set<String>, switches: [String: String])? {
        guard let root = try? app.snapshot() else { return nil }
        // Whether [alert] holds a button labelled Not Now, as the system's offer to save a password does.
        let offersNotNow = { (alert: XCUIElementSnapshot) -> Bool in
            var inner: [XCUIElementSnapshot] = alert.children
            var looked = 0
            while let next = inner.popLast(), looked < 200 {
                looked += 1
                if next.elementType == .button && next.label == "Not Now" { return true }
                inner.append(contentsOf: next.children)
            }
            return false
        }
        var marks = Set<String>()
        var switches: [String: String] = [:]
        var pending: [(snapshot: XCUIElementSnapshot, inBar: Bool)] = [(snapshot: root, inBar: false)]
        var visited = 0
        while let item = pending.popLast(), visited < 4000 {
            visited += 1
            let next = item.snapshot
            let inBar = item.inBar || next.elementType == .navigationBar || next.elementType == .toolbar
            for child in next.children {
                pending.append((snapshot: child, inBar: inBar))
            }
            let id = next.identifier
            if next.elementType == .alert {
                if !offersNotNow(next) { marks.insert("an alert titled \(next.label)") }
            } else if id.hasPrefix("ask.") {
                marks.insert(id)
            } else if inBar && id.hasSuffix(".back") {
                marks.insert(id)
            } else if next.elementType == .switch && !id.isEmpty {
                switches[id] = String(describing: next.value ?? "")
            }
        }
        return (marks: marks, switches: switches)
    }

    /// The top of the keyboard on show, with the bar of suggestions over its keys, or nil where no keyboard is up.
    func keyboardTop() -> CGFloat? {
        let keyboard = app.keyboards.firstMatch
        guard keyboard.exists, let frame = (try? keyboard.snapshot())?.frame,
              frame.width >= 1, frame.height >= 1, frame.intersects(Screen.bounds) else { return nil }
        var top = frame.minY
        let bar = app.otherElements.matching(identifier: "SystemInputAssistantView").firstMatch
        if bar.exists, let barFrame = (try? bar.snapshot())?.frame, barFrame.height >= 1,
           barFrame.maxY <= frame.minY + 1, barFrame.minY < top {
            top = barFrame.minY
        }
        return top
    }

    /// The part of the scroll view holding [element] that shows: its frame within the window, below a navigation bar
    /// drawn over its top, above [keys], and above a search field or a toolbar the system draws over its foot, which
    /// takes a tap there. Where the element is not built yet or no scroll view holds it, the window stands in for the
    /// scroll view. Nil where that part is too low to drag in.
    func shownPartOfScrollView(holding element: XCUIElement, above keys: CGFloat) -> CGRect? {
        shownPartOfScrollViewTold(holding: element, above: keys).part
    }

    /// shownPartOfScrollView's part, with where its top and its bottom came from (each element with its frame, and the
    /// navigation bars read, in the tree's order), for a failure's message, and the bar of the screen on show. That bar
    /// is the last navigation bar in the tree that is enabled and on screen: while a sheet stands, the frozen page under
    /// it keeps its own bar in the tree, before the sheet's own, and that bar can reach lower than the sheet's first
    /// rows. Only the bar of the screen on show is drawn over the list on show.
    func shownPartOfScrollViewTold(holding element: XCUIElement, above keys: CGFloat) -> (part: CGRect?, told: String, bar: CGRect?) {
        guard let window = (try? app.windows.firstMatch.snapshot())?.frame, !window.isEmpty else {
            return (part: nil, told: "the part's top and bottom: none, as the window's frame could not be read", bar: nil)
        }
        var part = window
        var topFrom = "the window's top"
        var bottomFrom = "the window's foot"
        if element.exists, let id = (try? element.snapshot())?.identifier, !id.isEmpty {
            let holder = app.scrollViews.containing(.any, identifier: id).firstMatch
            if holder.exists, let frame = (try? holder.snapshot())?.frame, frame.intersects(window) {
                part = frame.intersection(window)
                topFrom = "the top of the scroll view holding it, at \(frame)"
                bottomFrom = "the foot of the scroll view holding it, at \(frame)"
            }
        }
        var top = part.minY
        let bars = app.navigationBars.allElementsBoundByIndex.compactMap { try? $0.snapshot() }
        let onShow = bars.last(where: { $0.isEnabled && $0.frame.height >= 1 && $0.frame.intersects(window) })?.frame
        if let barFrame = onShow, barFrame.intersects(part), barFrame.minY <= part.minY + 20, barFrame.maxY > top {
            top = barFrame.maxY
            topFrom = "the foot of the bar of the screen on show, at \(barFrame)"
        }
        var bottom = min(part.maxY, keys)
        if keys < part.maxY {
            let board = (try? app.keyboards.firstMatch.snapshot())?.frame
            let boarded = board.map { String(describing: $0) } ?? "none read"
            bottomFrom = "the top of the keyboard with its bar of suggestions, \(keys); the keyboard at \(boarded)"
        }
        // Only an enabled bar standing in the lower half of the part counts: not a search field drawn in a bar at the
        // top, and not the frozen, disabled bars of a page under a sheet, which take no tap.
        for foot in [app.searchFields.firstMatch, app.toolbars.firstMatch] where foot.exists {
            guard let seen = try? foot.snapshot(), seen.isEnabled else { continue }
            let frame = seen.frame
            if frame.height >= 1, frame.intersects(part), frame.minY > part.midY, frame.minY < bottom {
                bottom = frame.minY
                bottomFrom = "the top of the \(seen.elementType == .searchField ? "search field" : "toolbar") at the list's foot, at \(frame)"
            }
        }
        let read = bars.map { "\($0.frame)\($0.isEnabled ? "" : ", not enabled")" }.joined(separator: "; ")
        let told = "the part's top: \(topFrom); its bottom: \(bottomFrom); the navigation bars in the tree, in its order: \(read.isEmpty ? "none" : read)"
        guard bottom - top >= 60 else { return (part: nil, told: told + "; from \(top) to \(bottom), too low to drag in", bar: onShow) }
        return (part: CGRect(x: part.minX, y: top, width: part.width, height: bottom - top), told: told, bar: onShow)
    }

    /// The sheet of the new screens that stands, for the reach's drags, or nil where none does: Settings, told by its
    /// title, a card's page of Settings, told by its Back, or an item's editor, told by its way back. On each, a drag down
    /// while its list stands at its top pulls the sheet itself; the sheet's relay presses its way out on Settings' own
    /// page and on the editor (Settings' Done, the editor's Cancel), and nothing on a card's page.
    var newSheetOnShow: String? {
        if newSettingsTitle.exists { return "Settings' sheet" }
        if let back = newSettingsCardBack { return "a card's page of Settings' sheet (\(back.identifier))" }
        if newEditorBack.exists { return "the sheet of an item's editor" }
        return nil
    }

    /// The topmost row of the list in the scroll view holding [element], on show or not, from one snapshot of that
    /// scroll view: its frame, and its id, or its label where it has no id. Nil where the element, its scroll view or
    /// any row of it cannot be read.
    func newTopmostRow(holding element: XCUIElement) -> (frame: CGRect, name: String)? {
        guard element.exists, let id = (try? element.snapshot())?.identifier, !id.isEmpty else { return nil }
        let holder = app.scrollViews.containing(.any, identifier: id).firstMatch
        guard holder.exists, let root = try? holder.snapshot() else { return nil }
        let kinds: [XCUIElement.ElementType] = [.button, .switch, .link, .textField, .secureTextField, .searchField, .textView, .cell, .staticText, .image]
        var topmost: (frame: CGRect, name: String)?
        var pending: [XCUIElementSnapshot] = root.children
        var visited = 0
        while let next = pending.popLast(), visited < 4000 {
            visited += 1
            pending.append(contentsOf: next.children)
            let frame = next.frame
            guard kinds.contains(next.elementType), frame.width >= 1, frame.height >= 1 else { continue }
            if topmost.map({ frame.minY < $0.frame.minY }) ?? true {
                topmost = (frame: frame, name: next.identifier.isEmpty ? next.label : next.identifier)
            }
        }
        return topmost
    }

    /// The elements with an id of their own in the list on show at [point], each with its frame, from one snapshot of
    /// that list, for telling whether a drag moved it while the element a reach brings is not built. The scroll views
    /// are read as the navigation bars are (`shownPartOfScrollViewTold`): the list is the last of them in the tree that
    /// is enabled and holds [point], as a frozen page under a sheet keeps its own in the tree before the sheet's. An id
    /// that two of the list's elements share is left out, so each id names one element. Nil where no such list can be
    /// read.
    func newListMarks(at point: CGPoint) -> [String: CGRect]? {
        let lists = app.scrollViews.allElementsBoundByIndex.compactMap { try? $0.snapshot() }
        guard let list = lists.last(where: { $0.isEnabled && $0.frame.contains(point) }) else { return nil }
        var marks: [String: CGRect] = [:]
        var shared = Set<String>()
        var pending: [XCUIElementSnapshot] = list.children
        var visited = 0
        while let next = pending.popLast(), visited < 4000 {
            visited += 1
            pending.append(contentsOf: next.children)
            let id = next.identifier
            guard !id.isEmpty, next.frame.width >= 1, next.frame.height >= 1 else { continue }
            if marks[id] != nil { shared.insert(id) }
            marks[id] = next.frame
        }
        for id in shared { marks[id] = nil }
        return marks
    }

    /// The presses of the new screens that leave the app, each told by the beginning of its id and, where its id goes on
    /// to an item's own id, a part it holds after that beginning. A drag never starts within thirty points of one
    /// (`dragNewListClear`): a touch it takes sends the app away.
    /// - Settings' press of the phone's AutoFill settings opens the system's Settings (IphoneAutofillRows.kt).
    /// - Settings' privacy press, the open press of an item's website and that of a site on the health page open an
    ///   address in the browser (`addressPress` in IphoneVaultRows.kt, IphoneItemRows.kt and IphoneHealthRows.kt).
    private static let newPressesLeavingTheApp: [(head: String, holding: String?)] = [
        (head: "vault.settings.autofill.open", holding: nil),
        (head: "vault.settings.privacy", holding: nil),
        (head: "vault.item.address.", holding: ".open."),
        (head: "vault.health.run.", holding: ".site.open"),
    ]

    /// Whether the press named [name] leaves the app (`newPressesLeavingTheApp`).
    func newPressLeavesTheApp(_ name: String) -> Bool {
        UITestCase.newPressesLeavingTheApp.contains { press in
            guard let holding = press.holding else { return name == press.head }
            return name.hasPrefix(press.head) && name.dropFirst(press.head.count).contains(holding)
        }
    }

    /// Bring the vault list's entry [entry] where it can be tapped: the list builds its entries only near the screen, so
    /// one not built is looked for further down first, then further up; a list that stands ends the look down quietly,
    /// and the look up too where [waitsAfter], for a caller that then waits for it. [trail] follows both looks' drags.
    @discardableResult
    func reachNewEntry(_ entry: XCUIElement, waitsAfter: Bool = false, trail: NewReachTrail? = nil, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        reachNewRow(entry, tries: 10, quietWhereTheListStands: true, trail: trail, file: file, line: line)
            || reachNewRow(entry, tries: 20, unbuiltAbove: true, quietWhereTheListStands: waitsAfter, trail: trail, file: file, line: line)
    }

    /// Tap a press of the new screens: once it is there, brought where it can be tapped, enabled, and still where a tap
    /// reaches it with the system's own alerts answered (one that came up over it since it was brought there is closed
    /// first). A line that starts with pressNew: goes to the test log when that took more than one look.
    func pressNew(_ press: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        require(press, what, file: file, line: line)
        let trail = NewReachTrail()
        if !reachNewRow(press, trail: trail, file: file, line: line) {
            failNewUnreachable(press, what, trail: trail, file: file, line: line)
            return
        }
        if !waitUntil(20, { press.exists && press.isEnabled }) {
            dumpTree(app, as: "disabled-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) stayed disabled for 20 s; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        // The wait answers the system's alerts only after a look that failed; this one answers them before every look,
        // the first too, so an alert that is up over a press that still reads as hittable is closed before the tap.
        let started = Date()
        var looks = 0
        let reachable = waitUntil(20) {
            looks += 1
            self.answerSystemAlerts()
            return self.safelyHittable(press)
        }
        if !reachable {
            dumpTree(app, as: "not-hittable-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) was there and enabled but no tap could reach it for 20 s (covered, or off the screen), with the system's alerts answered meanwhile; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        if looks > 1 {
            let took = String(format: "%.1f", Date().timeIntervalSince(started))
            print("pressNew: \(what) became hittable after \(looks) looks, \(took) s")
        }
        press.tap()
    }

    /// The failure of a press [what] that could not be brought where it can be tapped: the tree, and where the press stood
    /// against where a tap can reach, as (x, y, width, height) in the window's points. Where [trail] followed the drags,
    /// it says after which drag the press, there before it, was gone, and what stood on show in its place.
    func failNewUnreachable(_ press: XCUIElement, _ what: String, trail: NewReachTrail? = nil, file: StaticString = #filePath, line: UInt = #line) {
        dumpTree(app, as: "unreachable-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        let frame = press.exists ? (try? press.snapshot())?.frame : nil
        let window = (try? app.windows.firstMatch.snapshot())?.frame
        let measured = shownPartOfScrollViewTold(holding: press, above: keyboardTop() ?? window?.height ?? 0)
        let framed = frame.map { String(describing: $0) } ?? "none read"
        let parted = measured.part.map { String(describing: $0) } ?? "none measured"
        let windowed = window.map { String(describing: $0) } ?? "none read"
        let left = trail.map { $0.left ?? "not after any drag: it was there after each one" } ?? "not followed"
        XCTFail("\(what) could not be brought where it can be tapped; its frame: \(framed); the part of its list that shows: \(parted), with \(measured.told); the window: \(windowed); it left: \(left); on show: \(newScreenOnShow())", file: file, line: line)
    }

    /// Whether iOS's own offer to keep the password just typed is up, in the places answerSystemAlerts looks for it:
    /// its Not Now on SpringBoard, in an alert of the app, or loose in the app's window beside the offer's title.
    var systemSavePromptUp: Bool {
        if springboard.buttons["Not Now"].exists { return true }
        guard app.state == .runningForeground else { return false }
        if app.alerts.buttons["Not Now"].firstMatch.exists { return true }
        return app.staticTexts["Save Password?"].exists
            && app.buttons.matching(NSPredicate(format: "label == 'Not Now'")).firstMatch.exists
    }

    /// After a fresh sign-in iOS offers, a moment later, to keep the password just typed, and its offer covers the
    /// list the test taps next. It is given [seconds] to come up and is answered as every wait answers it; where none
    /// comes, the test goes on. One line that starts with reachNewVault: says in the test log which happened.
    func answerSavePromptAfterSignIn(within seconds: TimeInterval = 6) {
        let start = Date()
        let deadline = start.addingTimeInterval(seconds)
        while Date() < deadline {
            if systemSavePromptUp {
                let after = String(format: "%.1f", Date().timeIntervalSince(start))
                answerSystemAlerts()
                let gone = waitUntil(5) { !self.systemSavePromptUp }
                print("reachNewVault: the system's offer to save the password came \(after) s after the sign-in screen went and was answered; gone: \(gone)")
                return
            }
            Thread.sleep(forTimeInterval: 0.3)
        }
        print("reachNewVault: no system offer to save the password within \(Int(seconds)) s after the sign-in screen went")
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

    /// The master password on the lock screen. The field's return key presses the unlock. Nothing is typed until the
    /// lock screen is free of a quick unlock (its unlock press stands, the line drawn while an unlock runs is gone): a
    /// field under the system's Face ID sheet never takes the keyboard. With quick unlock on, the lock screen asks for a
    /// face by itself after a start and after a return from the background, and in the simulator that ask waits until a
    /// face is shown. So where the lock screen is not free at the first look, a face that does not match is shown and the
    /// system's Cancel is tapped when it comes (refuseFaceID), until the lock screen is free, for at most 20 s, and a line
    /// that starts with quickUnlock: says so in the test log; a refused face that opens the vault fails the test. A lock
    /// screen free at the first look is shown no face. After a refusal one more look decides, so the whole wait for a free
    /// lock screen stays 20 s; where no face was refused the wait of 20 s follows as before. [password] is the account's
    /// master password, the fixture's unless a made-up account's own is given.
    func typeNewUnlock(password: String = Fixture.password, file: StaticString = #filePath, line: UInt = #line) {
        let field = newLockPasswordField
        require(field, "the lock screen's password field", file: file, line: line)
        var refused = false
        if !newLockIsLive {
            refused = true
            let freed = refuseFaceID(until: { self.newLockIsLive || self.currentNewScreen() == .vaultList }, timeout: 20)
            print("quickUnlock: the lock screen was not free of a running unlock before the master password, so a face that does not match was refused until it was; free: \(freed)")
            if currentNewScreen() == .vaultList {
                dumpTree(app, as: "unlock-no-match-opened")
                XCTFail("a face that does not match opened the vault before the master password was typed; \(newQuickUnlockOnShow())", file: file, line: line)
                return
            }
        }
        if !waitUntil(refused ? 0 : 20, { self.newLockIsLive }) {
            dumpTree(app, as: "lock-not-free")
            dumpTree(springboard, as: "lock-not-free-springboard")
            let after = refused ? " of refusing a face that does not match" : ""
            XCTFail("the lock screen's unlock press did not stand free of a running unlock within 20 s\(after), so the master password was not typed; \(newQuickUnlockOnShow())", file: file, line: line)
            return
        }
        clearField(field)
        enter(password + "\n", into: field, what: "the lock screen's password field", file: file, line: line)
    }

    /// Leave the item's editor on show by its own way back, and say yes to the question that asks before nothing is
    /// saved, the system's alert over the editor. The question's answers carry the editor's number, read from the way
    /// back's id; where the alert does not give its buttons their ids, the yes is found by its words.
    func leaveNewEditor(file: StaticString = #filePath, line: UInt = #line) {
        let back = newEditorBack
        require(back, "the editor's way back", file: file, line: line)
        let root = String(back.identifier.dropLast(".back".count))
        pressNew(back, "the editor's way back", file: file, line: line)
        pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving", file: file, line: line)
    }

    /// From whichever new screen is up to the open vault list, by typing: the first screen, the sign-in's choice, the
    /// server's address, the Trust Gate, the sign-in, the lock screen, an item's editor or page (left by its own way
    /// back), or another page of the open vault (locked, then opened again; a card's page of Settings is first left by its
    /// Back). Each screen is acted on once and must then
    /// go; the road ends at the list with an item of the account in it. Where [afterSignIn] is given, it runs the moment
    /// the sign-in screen has gone, in place of the answer to iOS's offer to keep the password just typed.
    /// [relaunchExpected] goes to the first wait for a screen only ([waitForNewScreen]): every later wait follows a press
    /// made here, and a new start there would hide what that press did to the app.
    func reachNewVault(afterSignIn: (() -> Void)? = nil, relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) {
        for attempt in 0..<10 {
            guard let screen = waitForNewScreen(relaunchExpected: attempt == 0 ? relaunchExpected : nil, file: file, line: line) else { return }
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
                // A card's page of Settings has no Lock: its Back first, which leads to Settings' own page.
                if let cardBack = newSettingsCardBack {
                    pressNew(cardBack, "the Back of Settings' open card's page", file: file, line: line)
                    _ = waitUntil(30) { self.newSettingsTitle.exists }
                    continue
                }
                // Settings' own Lock first: the list under its sheet keeps its bar's Lock in the tree, disabled.
                pressNew(newSettingsLock.exists ? newSettingsLock : newVaultLock, "the Lock press of the open vault", file: file, line: line)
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
                if let afterSignIn {
                    afterSignIn()
                } else {
                    answerSavePromptAfterSignIn()
                }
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
    /// and a sign-out. [relaunchExpected] goes to its first wait for a screen ([waitForNewScreen]); the open vault is then
    /// reached from the screen that wait found.
    func reachNewFirstRun(relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) {
        guard let screen = waitForNewScreen(relaunchExpected: relaunchExpected, file: file, line: line) else { return }
        if screen == .firstRun { return }
        reachNewVault(file: file, line: line)
        signOutOfNewVault(file: file, line: line)
    }
}

/// Quick unlock on the new screens: Settings' quick unlock card, the lock screen's quick unlock press, and the system's
/// Face ID prompt they raise. Each helper's failure says what the screen showed: the screen, the card's line and the
/// answer said at the card or above the screen where they are there, and which of the quick unlock presses stand.
extension UITestCase {
    var newQuickTurnOn: XCUIElement { element("vault.settings.quick.turnOn") }
    var newQuickTurnOff: XCUIElement { element("vault.settings.quick.turnOff") }
    /// The card's line: the offer while the engine offers quick unlock now, else the line of its state.
    var newQuickLine: XCUIElement { element("vault.settings.quick.line") }
    /// The answer said at the card, in the error look; a turn-on that did not take says why here.
    var newQuickSaid: XCUIElement { element("vault.settings.quick.said") }
    /// The lock screen's quick unlock press, drawn only while the engine offers quick unlock.
    var newLockQuick: XCUIElement { element("lock.quick") }

    /// What is on show, for the failure of a quick unlock step.
    func newQuickUnlockOnShow() -> String {
        var parts = ["on show: " + newScreenOnShow()]
        let lines: [(String, XCUIElement)] = [
            ("the quick unlock card's line", newQuickLine),
            ("the answer said at the card", newQuickSaid),
            ("the answer said above the screen", newSaidLine),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        let presses: [(String, XCUIElement)] = [
            ("turn on", newQuickTurnOn),
            ("turn off", newQuickTurnOff),
            ("the lock screen's quick unlock", newLockQuick),
        ]
        var standing: [String] = []
        for (what, press) in presses where press.exists {
            standing.append(press.isEnabled ? what : what + " (disabled)")
        }
        parts.append("quick unlock presses standing: " + (standing.isEmpty ? "none" : standing.joined(separator: ", ")))
        return parts.joined(separator: "; ")
    }

    /// Settings' quick unlock card, from whichever new screen is up: through the open vault list and its Settings press
    /// unless Settings is on show already, then down to the card's line, as the card may stand below the fold.
    func openNewQuickUnlockCard(file: StaticString = #filePath, line: UInt = #line) {
        if !newSettingsLock.exists {
            if currentNewScreen() != .vaultList {
                reachNewVault(file: file, line: line)
            }
            pressNew(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line)
            if !waitUntil(30, { self.newSettingsLock.exists }) {
                dumpTree(app, as: "no-new-settings")
                XCTFail("Settings did not come within 30 s of the vault list's Settings press; \(newQuickUnlockOnShow())", file: file, line: line)
                return
            }
        }
        if !reachNewRow(newQuickLine) {
            dumpTree(app, as: "no-quick-card")
            XCTFail("Settings' quick unlock card could not be brought on show; \(newQuickUnlockOnShow())", file: file, line: line)
        }
    }

    /// Whether the card on show has quick unlock on (it offers to turn it off) or off (it offers to turn it on), once
    /// one of the two presses stands. Nil, after a failure, where neither comes.
    func newQuickUnlockIsOn(file: StaticString = #filePath, line: UInt = #line) -> Bool? {
        if !waitUntil(30, { self.newQuickTurnOn.exists || self.newQuickTurnOff.exists }) {
            dumpTree(app, as: "no-quick-press")
            XCTFail("the quick unlock card offered neither to turn quick unlock on nor off within 30 s; \(newQuickUnlockOnShow())", file: file, line: line)
            return nil
        }
        return newQuickTurnOff.exists
    }

    /// Quick unlock on, from whichever new screen is up. Where the card offers to turn it on, the press raises the
    /// system's Face ID prompt, and a matching face is shown until the card offers to turn it off, or says at the card
    /// why it did not turn on (the turn-on press then stands enabled again), for at most [timeout] seconds.
    @discardableResult
    func turnOnNewQuickUnlock(timeout: TimeInterval = 30, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        openNewQuickUnlockCard(file: file, line: line)
        guard let on = newQuickUnlockIsOn(file: file, line: line) else { return false }
        if on { return true }
        pressNew(newQuickTurnOn, "the quick unlock card's turn-on press", file: file, line: line)
        let ended = matchFaceUntil(timeout) {
            if self.newQuickTurnOff.exists { return true }
            // An answer at the card counts once the turn-on is no longer awaited, so an answer left from before the
            // press does not end the wait.
            return self.newQuickSaid.exists && self.newQuickTurnOn.exists && self.newQuickTurnOn.isEnabled
        }
        if newQuickTurnOff.exists { return true }
        dumpTree(app, as: "quick-not-turned-on")
        if ended {
            XCTFail("quick unlock did not turn on with a matching face; \(newQuickUnlockOnShow())", file: file, line: line)
        } else {
            XCTFail("quick unlock neither turned on nor said why within \(Int(timeout)) s of the turn-on press, with a matching face shown meanwhile; \(newQuickUnlockOnShow())", file: file, line: line)
        }
        return false
    }

    /// Quick unlock off, from whichever new screen is up: where the card offers to turn it off, the press is tapped and
    /// the card must then offer to turn it on.
    @discardableResult
    func turnOffNewQuickUnlock(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        openNewQuickUnlockCard(file: file, line: line)
        guard let on = newQuickUnlockIsOn(file: file, line: line) else { return false }
        if !on { return true }
        pressNew(newQuickTurnOff, "the quick unlock card's turn-off press", file: file, line: line)
        if waitUntil(30, { self.newQuickTurnOn.exists }) { return true }
        dumpTree(app, as: "quick-not-turned-off")
        XCTFail("quick unlock did not turn off within 30 s of the turn-off press; \(newQuickUnlockOnShow())", file: file, line: line)
        return false
    }

    /// Lock from Settings, by its own Lock press, and wait for the lock screen.
    func lockNewFromSettings(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newSettingsLock, "the Lock press of Settings", file: file, line: line)
        if !waitUntil(30, { self.currentNewScreen() == .locked }) {
            dumpTree(app, as: "settings-lock-not-locked")
            XCTFail("the lock screen did not come within 30 s of the Lock press of Settings; \(newQuickUnlockOnShow())", file: file, line: line)
        }
    }

    /// The vault list's own Lock press, in its bar, and the lock screen within 30 s. It runs the same lock as Settings'
    /// Lock press, with no drag through Settings' page.
    func lockNewFromList(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newVaultLock, "the Lock press of the vault list", file: file, line: line)
        if !waitUntil(30, { self.currentNewScreen() == .locked }) {
            dumpTree(app, as: "list-lock-not-locked")
            XCTFail("the lock screen did not come within 30 s of the Lock press of the vault list; \(newQuickUnlockOnShow())", file: file, line: line)
        }
    }

    /// The lock screen offers quick unlock.
    func expectNewLockQuick(file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { self.newLockQuick.exists }) {
            dumpTree(app, as: "no-lock-quick")
            XCTFail("the lock screen did not offer quick unlock within 30 s; \(newQuickUnlockOnShow())", file: file, line: line)
        }
    }

    /// Press the lock screen's quick unlock, which raises the system's Face ID prompt. Where an unlock runs already, the
    /// press is not tapped and the prompt is answered as it stands: where the system's prompt shows its Cancel, or where
    /// the lock screen draws the line of a running unlock (lock.unlocking; its unlock press lock.unlock and this press
    /// then stand disabled), which is how the face the screen asked for by itself after a start or a return from the
    /// background shows before any face was refused, when the sheet has no Cancel yet. A line that starts with
    /// quickUnlock: says which in the test log. The look waits at most 20 s for one of the two or for the press to stand
    /// enabled, as long as the press's own wait to be enabled.
    func pressNewLockQuick(file: StaticString = #filePath, line: UInt = #line) {
        expectNewLockQuick(file: file, line: line)
        let quick = newLockQuick
        let unlocking = element("lock.unlocking")
        var cancelUp = false
        var running = false
        let decided = waitUntil(20) {
            cancelUp = self.faceIDCancel != nil
            running = unlocking.exists
            return cancelUp || running || (quick.exists && quick.isEnabled)
        }
        if cancelUp {
            print("quickUnlock: the system's Face ID prompt was up before the lock screen's quick unlock press, which was not tapped")
            return
        }
        if running {
            print("quickUnlock: the lock screen showed a running unlock (its line lock.unlocking) before its quick unlock press, the face it asked for by itself, so the press was not tapped")
            return
        }
        if !decided {
            dumpTree(app, as: "disabled-lock-quick")
            XCTFail("the lock screen's quick unlock press stayed disabled for 20 s, with no unlock running and no Face ID prompt up; \(newQuickUnlockOnShow())", file: file, line: line)
            return
        }
        pressNew(newLockQuick, "the lock screen's quick unlock press", file: file, line: line)
    }

    /// From the lock screen to the open vault by face: the quick unlock press, then a matching face shown until the
    /// vault list is on show, for at most [timeout] seconds. Nothing is typed. A vault that is open at the first look,
    /// before any face was shown, fails the test: the face was not what opened it.
    func openNewVaultByFace(timeout: TimeInterval = 30, file: StaticString = #filePath, line: UInt = #line) {
        pressNewLockQuick(file: file, line: line)
        var looks = 0
        var openedAtLook = 0
        let opened = matchFaceUntil(timeout) {
            looks += 1
            if self.currentNewScreen() == .vaultList {
                openedAtLook = looks
                return true
            }
            return false
        }
        if !opened {
            dumpTree(app, as: "face-did-not-open")
            XCTFail("a matching face did not open the vault within \(Int(timeout)) s of the quick unlock press; \(newQuickUnlockOnShow())", file: file, line: line)
            return
        }
        if openedAtLook == 1 {
            XCTFail("the vault was open before any face was shown, so no face opened it; \(newQuickUnlockOnShow())", file: file, line: line)
        }
        settleOnNewVaultList(file: file, line: line)
    }

    /// After the quick unlock press: once the press is awaited (the engine asks the system's prompt), a face that does
    /// not match is shown until the system's sheet offers its Cancel, up to five times, each given 3 s. The vault must
    /// stay locked; the sheet is left up for the test to give up on.
    func refuseNewFaceOnce(file: StaticString = #filePath, line: UInt = #line) {
        let press = newLockQuick
        if !waitUntil(10, { !press.exists || !press.isEnabled }) {
            print("quickUnlock: the lock screen's quick unlock press stayed enabled for 10 s after it was pressed")
        }
        for _ in 0..<5 {
            Biometrics.noMatch()
            var opened = false
            let answered = waitUntil(3) {
                opened = self.currentNewScreen() == .vaultList
                return opened || self.faceIDCancel != nil
            }
            if opened {
                dumpTree(app, as: "no-match-opened")
                XCTFail("a face that does not match opened the vault; \(newQuickUnlockOnShow())", file: file, line: line)
                return
            }
            if answered { return }
        }
        dumpTree(app, as: "no-face-sheet-cancel")
        XCTFail("the system's Face ID sheet offered no Cancel after five faces that do not match, 3 s apart; \(newQuickUnlockOnShow())", file: file, line: line)
    }
}

/// Password health on the new screens: its page, opened from Settings inside Settings' sheet, and its check run of the
/// logins never checked. Every id of the run holds the run's position and the login's id, so the run's rows are found
/// by their beginning and end, and the login's own lines by the id read off the run. Each helper's failure says what the
/// screen showed: the screen, the page's lines that stand with what they read, and which of its presses stand.
extension UITestCase {
    /// Settings' press of the health page, in its first section: the one road to the page.
    var newHealthPress: XCUIElement { element("vault.settings.pages.health") }
    var newHealthTitle: XCUIElement { element("vault.health.title") }
    var newHealthRunNever: XCUIElement { element("vault.health.checked.runNever") }
    var newHealthRunAll: XCUIElement { element("vault.health.checked.runAll") }
    /// Any row of the check run, on whichever login it stands.
    var newHealthRunRow: XCUIElement { newElement(beginningWith: "vault.health.run.") }
    /// The run's line of its place in the run, on the login it stands on.
    var newHealthRunPosition: XCUIElement { newHealthRunElement(endingWith: ".position") }
    /// The run's stop, on the login it stands on.
    var newHealthRunStop: XCUIElement { newHealthRunElement(endingWith: ".stop") }

    /// The first row of the check run whose id ends with [suffix].
    func newHealthRunElement(endingWith suffix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.health.run.", suffix
        )).firstMatch
    }

    /// The line of where the login [itemId] stands, among the logins by when they were last checked.
    func newHealthCheckedState(of itemId: String) -> XCUIElement {
        element("vault.health.checked." + itemId + ".state")
    }

    /// The login's id in a run's root (the run's prefix, its position, a dot, the login's id), or nil where the root is
    /// not of that shape.
    func newHealthRunItemId(of root: String) -> String? {
        let prefix = "vault.health.run."
        guard root.hasPrefix(prefix) else { return nil }
        let rest = root.dropFirst(prefix.count)
        guard let dot = rest.firstIndex(of: ".") else { return nil }
        let position = rest[..<dot]
        guard !position.isEmpty, position.allSatisfy(\.isNumber) else { return nil }
        let id = String(rest[rest.index(after: dot)...])
        return id.isEmpty ? nil : id
    }

    /// What is on show, for the failure of a health step.
    func newHealthOnShow() -> String {
        var parts = ["on show: " + newScreenOnShow()]
        parts.append(newHealthTitle.exists ? "the health page's title stands" : "the health page's title is not there")
        let lines: [(String, XCUIElement)] = [
            ("the health page's message", element("vault.health.message")),
            ("the answer said on the health page", element("vault.health.said")),
            ("the answer said above the screen", newSaidLine),
            ("the run's place", newHealthRunPosition),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        if newHealthRunPosition.exists {
            parts.append("the run's place has the id " + newHealthRunPosition.identifier)
        }
        let presses: [(String, XCUIElement)] = [
            ("check the logins never checked", newHealthRunNever),
            ("check every login", newHealthRunAll),
            ("the run's stop", newHealthRunStop),
        ]
        var standing: [String] = []
        for (what, press) in presses where press.exists {
            standing.append(press.isEnabled ? what : what + " (disabled)")
        }
        parts.append("health presses standing: " + (standing.isEmpty ? "none" : standing.joined(separator: ", ")))
        return parts.joined(separator: "; ")
    }

    /// The health page, from whichever new screen is up: through the open vault list, its Settings press and Settings'
    /// press of the health page. The page opens inside Settings' sheet, and its way back leads to Settings.
    func openNewHealth(file: StaticString = #filePath, line: UInt = #line) {
        if currentNewScreen() != .vaultList {
            reachNewVault(file: file, line: line)
        }
        openNewSettingsPage(file: file, line: line)
        if !newSettingsTitle.exists { return }
        pressNew(newHealthPress, "Settings' press of the health page", file: file, line: line)
        if !waitUntil(30, { self.newHealthTitle.exists }) {
            dumpTree(app, as: "no-new-health")
            XCTFail("the health page did not come within 30 s of Settings' press of it; \(newHealthOnShow())", file: file, line: line)
        }
    }

    /// The health page's tabs: one segmented choice of this id, each tab's own row (where the words do not fit a
    /// segment) this, a full stop and its part.
    var newHealthTabsId: String { "vault.health.tabs" }

    /// On the health page: the tab of [part] ("passwords", "duplicates" or "checked"), whose words are [words], chosen,
    /// and its segment (or its row) then marked chosen. The tab is the segment of those words in the page's segmented
    /// control, or, where the words did not fit a segment, the tab's own row.
    func chooseNewHealthTab(_ part: String, words: String, file: StaticString = #filePath, line: UInt = #line) {
        let row = element(newHealthTabsId + "." + part)
        let segment = app.segmentedControls[newHealthTabsId].buttons[words]
        if !waitUntil(30, { row.exists || segment.exists }) {
            dumpTree(app, as: "no-health-tab-" + part)
            XCTFail("the health page's tab \(words) did not stand within 30 s; \(newHealthOnShow())", file: file, line: line)
            return
        }
        if row.exists {
            pressNew(row, "the health page's tab \(words), drawn as a row", file: file, line: line)
            if !waitUntil(10, { row.isSelected }) {
                XCTFail("the health page's tab \(words) is not marked chosen 10 s after it was pressed; \(newHealthOnShow())", file: file, line: line)
            }
            return
        }
        segment.tap()
        if !waitUntil(10, { segment.isSelected }) {
            dumpTree(app, as: "health-tab-not-chosen-" + part)
            XCTFail("the health page's tab \(words) is not selected 10 s after it was tapped; \(newHealthOnShow())", file: file, line: line)
        }
    }

    /// On the health page with no run on: the Last checked tab, then the check run of the logins never checked started
    /// by its press, and the run waited for until it stands on its first login. Its root (every id of that login's rows
    /// begins with it), or nil after a failure.
    func startNewHealthCheckOfNeverChecked(file: StaticString = #filePath, line: UInt = #line) -> String? {
        chooseNewHealthTab("checked", words: "Last checked", file: file, line: line)
        let press = newHealthRunNever
        if !waitUntil(30, { press.exists }) {
            dumpTree(app, as: "no-health-run-never")
            XCTFail("the health page offered no check of the logins never checked within 30 s (where every login of the account was checked already, by an earlier run against this server, there is none); \(newHealthOnShow())", file: file, line: line)
            return nil
        }
        pressNew(press, "the health page's press that checks the logins never checked", file: file, line: line)
        let position = newHealthRunPosition
        if !waitUntil(30, { position.exists }) {
            dumpTree(app, as: "no-health-run")
            XCTFail("the check run did not stand on a login within 30 s of its start; \(newHealthOnShow())", file: file, line: line)
            return nil
        }
        return String(position.identifier.dropLast(".position".count))
    }

    /// Answer the run's login at [root], the login [itemId], with the answer that says it worked, and wait until the run
    /// has left that login: it stands on another one, or it is over (the login's own check press, drawn only while no
    /// run is on, stands again).
    func answerNewHealthCheckWorked(root: String, itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        pressNew(element(root + ".answer.ok"), "the run's answer that the login worked", file: file, line: line)
        let position = element(root + ".position")
        let over = element("vault.health.checked." + itemId + ".check")
        let moved = waitUntil(30) {
            !position.exists && (self.newHealthRunPosition.exists || over.exists)
        }
        if !moved {
            dumpTree(app, as: "health-run-did-not-move")
            XCTFail("the run did not leave the login it was answered for within 30 s of the answer; \(newHealthOnShow())", file: file, line: line)
        }
    }

    /// Stop the check run where one stands, by its stop, and wait until none of its rows stands. Where the run ended by
    /// itself with its last login, there is no stop to press: a line that starts with healthRun: says so in the test log.
    func stopNewHealthCheck(file: StaticString = #filePath, line: UInt = #line) {
        let stop = newHealthRunStop
        if stop.exists {
            pressNew(stop, "the run's stop", file: file, line: line)
        } else {
            print("healthRun: no run stood after the answer, so there was no stop to press")
        }
        if !waitUntil(30, { !self.newHealthRunRow.exists }) {
            dumpTree(app, as: "health-run-not-stopped")
            XCTFail("the check run still stood 30 s after its stop; \(newHealthOnShow())", file: file, line: line)
        }
    }
}

/// Signing in as another account, Settings and its deletion card on the new screens. The deletion card opens in place
/// inside Settings; it asks for the account's address and master password, and its delete press asks nothing more.
/// Each helper's failure says what the screen showed: the screen, the lines of Settings and of the card that stand with
/// what they read, and which of the card's presses and fields stand.
extension UITestCase {
    /// Settings' line of the signed-in account's address.
    var newSettingsEmailLine: XCUIElement { element("vault.settings.email") }
    var newDeletionOpen: XCUIElement { element("vault.settings.deletion.open") }
    /// The card's line that asks for the account's address, with that address in it.
    var newDeletionTypeEmail: XCUIElement { element("vault.settings.deletion.typeEmail") }
    var newDeletionEmailField: XCUIElement { element("vault.settings.deletion.email") }
    var newDeletionPasswordField: XCUIElement { element("vault.settings.deletion.password") }
    var newDeletionCodeField: XCUIElement { element("vault.settings.deletion.code") }
    var newDeletionDelete: XCUIElement { element("vault.settings.deletion.delete") }
    /// The answer said at the card, in the error look.
    var newDeletionSaid: XCUIElement { element("vault.settings.deletion.said") }

    /// What is on show, for the failure of a sign-in as another account or of a deletion step.
    func newDeletionOnShow() -> String {
        var parts = ["on show: " + newScreenOnShow()]
        let lines: [(String, XCUIElement)] = [
            ("Settings' account address", newSettingsEmailLine),
            ("the deletion's line asking for the address", newDeletionTypeEmail),
            ("the deletion's working line", element("vault.settings.deletion.working")),
            ("the deletion's line that its outcome cannot be told", element("vault.settings.deletion.unknown")),
            ("the deletion's line that it runs", element("vault.settings.deletion.running")),
            ("a blocker of the deletion", newElement(beginningWith: "vault.settings.deletion.blocker.")),
            ("the answer said at the deletion", newDeletionSaid),
            ("the answer said above the screen", newSaidLine),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        let controls: [(String, XCUIElement)] = [
            ("the deletion's open press", newDeletionOpen),
            ("the deletion's address field", newDeletionEmailField),
            ("the deletion's master password field", newDeletionPasswordField),
            ("the deletion's code field", newDeletionCodeField),
            ("the deletion's delete press", newDeletionDelete),
            ("the vault list's Settings press", newVaultSettingsPress),
        ]
        var standing: [String] = []
        for (what, control) in controls where control.exists {
            standing.append(control.isEnabled ? what : what + " (disabled)")
        }
        parts.append("standing: " + (standing.isEmpty ? "none of the deletion's controls" : standing.joined(separator: ", ")))
        return parts.joined(separator: "; ")
    }

    /// From the first screen to the open vault list of the account [email], by typing: the sign-in's choice, the server,
    /// the Trust Gate where it asks, and the sign-in with [email] and [password]. Each screen is acted on once and must
    /// then go. The account may hold no item, so the list is told by its search field or by its own Settings press, and
    /// no item is waited for. A lock screen, an item's page or editor, or another page of the open vault on the way fails
    /// the test: none of them belongs between the first screen and a fresh sign-in.
    func signInNewAs(email: String, password: String, what: String, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<8 {
            guard let screen = waitForNewScreen(file: file, line: line) else { return }
            switch screen {
            case .vaultList:
                return
            case .vaultOtherPage where newVaultSettingsPress.exists:
                return
            case .firstRun:
                pressNew(newFirstRunSignIn, "the first screen's sign-in press", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the first screen's sign-in press", timeout: 20, file: file, line: line)
            case .signInChoice:
                pressNew(newSignInChoicePasswordPress, "the sign-in's choice of email and password", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the choice of email and password", timeout: 20, file: file, line: line)
            case .serverAddress:
                chooseNewServer(file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the server's Connect press", timeout: 60, file: file, line: line)
            case .trustGate:
                expectNewTrustGateOrigin(file: file, line: line)
                pressNew(newTrustGateConfirm, "the Trust Gate's confirm press", file: file, line: line)
                waitToLeaveNewScreen(screen, after: "the Trust Gate's confirm press", timeout: 60, file: file, line: line)
            case .signIn:
                let address = newSignInEmailField
                let master = newSignInPasswordField
                if !waitUntil(20, { address.exists }) {
                    dumpTree(app, as: "sign-in-as-another-no-email-field")
                    XCTFail("the sign-in's email field did not stand within 20 s; \(newDeletionOnShow())", file: file, line: line)
                    return
                }
                clearField(address)
                enter(email, into: address, what: "the sign-in's email field", file: file, line: line)
                clearField(master)
                enter(password + "\n", into: master, what: "the sign-in's password field", file: file, line: line)
                if !waitUntil(60, { self.currentNewScreen() != .signIn }) {
                    dumpTree(app, as: "sign-in-as-another-stayed")
                    XCTFail("the sign-in as \(what) stayed on show 60 s after the password's return key; \(newDeletionOnShow())", file: file, line: line)
                    return
                }
                answerSavePromptAfterSignIn()
            case .locked, .itemPage, .itemEditor, .vaultOtherPage:
                dumpTree(app, as: "sign-in-as-another-met-" + screen.rawValue)
                XCTFail("the sign-in as \(what) met the new screen \(screen.rawValue) on its way, where only the first screen and the sign-in's own screens belong; \(newDeletionOnShow())", file: file, line: line)
                return
            }
        }
        dumpTree(app, as: "sign-in-as-another-not-reached")
        XCTFail("the open vault list of \(what) was not reached in eight screens; \(newDeletionOnShow())", file: file, line: line)
    }

    /// Settings, from the open vault list by its Settings press; Settings is told by its own Lock press.
    func openNewSettings(file: StaticString = #filePath, line: UInt = #line) {
        guard endNewSearchFor(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line) else { return }
        pressNew(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line)
        if !waitUntil(30, { self.newSettingsLock.exists }) {
            dumpTree(app, as: "no-new-settings-for-deletion")
            XCTFail("Settings did not come within 30 s of the vault list's Settings press; \(newDeletionOnShow())", file: file, line: line)
        }
    }

    /// Whether Settings on show is the throwaway account's: its address line reads the throwaway account's address, and
    /// that address is not the seeded account's. Where it cannot be told, the test fails, saying why, and false comes back.
    func newSettingsShowThrowaway(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let shown = newSettingsEmailLine
        if !waitUntil(30, { shown.exists }) {
            dumpTree(app, as: "no-settings-address")
            XCTFail("Settings drew no line of the account's address within 30 s, so the account on show cannot be told; \(newDeletionOnShow())", file: file, line: line)
            return false
        }
        let throwaway = Fixture.throwawayEmail.lowercased()
        if throwaway == Fixture.email.lowercased() {
            XCTFail("the throwaway account's address is the seeded account's, so the account on show cannot be told apart; \(newDeletionOnShow())", file: file, line: line)
            return false
        }
        let address = withoutBreakMarks(shown.label).lowercased()
        if address != throwaway {
            dumpTree(app, as: "settings-not-the-throwaway")
            XCTFail("Settings shows the account \(address), not the throwaway account \(throwaway); \(newDeletionOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// On Settings: open the deletion card by its press, and wait until its address field stands. An answer said at the
    /// card, a blocker or a line that the outcome cannot be told in its place fails the test, saying what it reads.
    func openNewDeletion(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newDeletionOpen, "Settings' press that opens the deletion", file: file, line: line)
        let field = newDeletionEmailField
        let unknown = element("vault.settings.deletion.unknown")
        let blocker = newElement(beginningWith: "vault.settings.deletion.blocker.")
        let ended = waitUntil(60) {
            field.exists || self.newDeletionSaid.exists || unknown.exists || blocker.exists
        }
        if field.exists { return }
        dumpTree(app, as: "no-deletion-fields")
        if ended {
            XCTFail("the deletion opened without its address field; \(newDeletionOnShow())", file: file, line: line)
        } else {
            XCTFail("the deletion's address field did not come within 60 s of its open press; \(newDeletionOnShow())", file: file, line: line)
        }
    }

    /// Type [email] into the open deletion card's address field and [password] into its master password field, each
    /// brought where it can be tapped first. A code field on the card fails the test: the account was given no second step.
    func fillNewDeletion(email: String, password: String, file: StaticString = #filePath, line: UInt = #line) {
        if newDeletionCodeField.exists {
            dumpTree(app, as: "deletion-asks-a-code")
            XCTFail("the deletion asks for a two-step code, which the account to delete was not given; \(newDeletionOnShow())", file: file, line: line)
            return
        }
        let address = newDeletionEmailField
        let master = newDeletionPasswordField
        if !waitUntil(20, { address.exists && master.exists }) {
            dumpTree(app, as: "deletion-fields-missing")
            XCTFail("the deletion's address and master password fields did not both stand within 20 s; \(newDeletionOnShow())", file: file, line: line)
            return
        }
        if !reachNewRow(address) {
            print("deletionFields: the address field could not be brought where it can be tapped; typing is tried as it stands")
        }
        clearField(address)
        enter(email, into: address, what: "the deletion's address field", file: file, line: line)
        if !reachNewRow(master) {
            print("deletionFields: the master password field could not be brought where it can be tapped; typing is tried as it stands")
        }
        clearField(master)
        enter(password, into: master, what: "the deletion's master password field", file: file, line: line)
    }
}

/// An item's life on the new screens: a login added under a given name, found again by the list's search, its page's
/// password shown, its deletion, the Trash with its restore and its delete for good, the editor's generated password and
/// the earlier versions with their restore. An item's own rows carry the item's id, which is read off its page; a
/// version's rows carry the version's rev. Each helper's failure says what the screen showed: the screen, the row it
/// waited for where that row stands, and the answers said on the screen.
extension UITestCase {
    /// Settings' press of the Trash, in its first section: the one road to the Trash's page.
    var newTrashPress: XCUIElement { element("vault.settings.pages.trash") }
    var newTrashTitle: XCUIElement { element("vault.trash.title") }
    var newTrashBack: XCUIElement { element("vault.trash.back") }
    /// The answer said where a press of the Trash's page did not do what it was pressed for.
    var newTrashSaid: XCUIElement { element("vault.trash.said") }
    /// The answer said in Settings where its press of the Trash did not open the Trash's page.
    var newSettingsTrashSaid: XCUIElement { element("vault.settings.pages.trash.said") }
    /// The vault list's line where no item is listed, or none matches the search.
    var newVaultEmptyLine: XCUIElement { element("vault.empty") }
    var newItemPasswordValue: XCUIElement { element("vault.item.password.value") }
    var newItemDeleteSaid: XCUIElement { element("vault.item.delete.said") }
    var newHistoryLabel: XCUIElement { element("vault.item.history.label") }
    var newHistoryEmpty: XCUIElement { element("vault.item.history.empty") }
    var newHistorySaid: XCUIElement { element("vault.item.history.said") }
    /// The answer said in an item's editor, a new item's or an existing one's, where its save was not done.
    var newEditorSaid: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "(identifier BEGINSWITH %@ OR identifier BEGINSWITH %@) AND identifier ENDSWITH %@",
            "vault.item.new.", "vault.item.edit.", ".said"
        )).firstMatch
    }

    /// On the Trash's page: the row of the item [itemId] stands, and it names [name].
    func expectNewTrashRow(of itemId: String, named name: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        // The item's one entry, whose label is its name, then its second line where it has one.
        let row = newTrashEntry(of: itemId)
        let named = { row.label == name || row.label.hasPrefix(name + ",") }
        // A row whose item is not read yet stands before its name does; the name is waited for with the row.
        if !waitUntil(30, { row.exists && named() }) && !row.exists {
            dumpTree(app, as: "not-in-trash")
            XCTFail("\(what) does not stand in the Trash within 30 s; \(newItemLifeOnShow(row))", file: file, line: line)
            return
        }
        XCTAssertTrue(named(), "the Trash's row of \(what) names another item: \(row.label); \(newItemLifeOnShow(row))", file: file, line: line)
    }

    /// What is on show, for the failure of a step of an item's life: the screen, whether the Trash's page stands, the
    /// row [waited] for (what it reads, or that it is not there), and the answers said on the screen.
    func newItemLifeOnShow(_ waited: XCUIElement? = nil) -> String {
        var parts = ["on show: " + newScreenOnShow()]
        if newTrashTitle.exists { parts.append("the Trash's page stands") }
        if let waited {
            parts.append(waited.exists ? "the row waited for reads: " + waited.label : "the row waited for is not there")
        }
        let lines: [(String, XCUIElement)] = [
            ("the answer said above the screen", newSaidLine),
            ("the answer said at the item's delete", newItemDeleteSaid),
            ("the answer said at the earlier versions", newHistorySaid),
            ("the answer said at the Trash", newTrashSaid),
            ("the answer said in the editor", newEditorSaid),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        parts.append(contentsOf: newVaultListStateOnShow())
        return parts.joined(separator: "; ")
    }

    /// Where the vault list stands, what tells an entry it does not list apart: what its search field holds, whether its
    /// line of no match stands, the first entries it lists with their heights, whether a keyboard is up over them, and
    /// its press of the vault it lists. Each look waits a moment of its own, reads only snapshots, and fails nothing;
    /// where the search field does not stand, the list is not on show and nothing more is looked at.
    func newVaultListStateOnShow() -> [String] {
        let moment: TimeInterval = 0.2
        let field = newVaultSearchField
        guard waitUntil(moment, { field.exists }) else { return [] }
        var parts: [String] = []
        let search = try? field.snapshot()
        if let typed = search?.value as? String, typed != search?.placeholderValue {
            parts.append("the vault list's search field holds [" + typed + "]")
        } else {
            parts.append("the vault list's search field holds no text that could be read")
        }
        let empty = newVaultEmptyLine
        if waitUntil(moment, { empty.exists }), let line = try? empty.snapshot() {
            parts.append("the vault list's line of no match stands and reads: " + line.label)
        } else {
            parts.append("the vault list's line of no match does not stand")
        }
        let entries = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "vault.items."))
        var ids: [String] = []
        var listed: [String] = []
        if waitUntil(moment, { entries.firstMatch.exists }) {
            // An entry's id can stand on more than one element of its row: each id is told once.
            for index in 0..<min(entries.count, 32) {
                if listed.count >= 8 { break }
                guard let row = try? entries.element(boundBy: index).snapshot(), !ids.contains(row.identifier) else { continue }
                ids.append(row.identifier)
                listed.append("[" + row.label + "] at midY \(row.frame.midY)")
            }
        }
        parts.append(listed.isEmpty ? "the vault list shows no entry" : "the first entries the vault list shows: " + listed.joined(separator: ", "))
        let keys = app.keyboards.firstMatch
        if waitUntil(moment, { keys.exists }) {
            let top = keyboardTop().map { "\($0)" } ?? "not measured"
            parts.append("a keyboard is up, its top at y \(top)")
        } else {
            parts.append("no keyboard is up")
        }
        // The bar's Sort and filter press reads the same words whatever it holds: the vault listed is told by the check
        // mark in its menu, which is not opened for a look here.
        let press = newListVaultPress
        if waitUntil(moment, { press.exists }) {
            parts.append("the vault list's Sort and filter press stands")
        } else {
            parts.append("the vault list draws no Sort and filter press")
        }
        if newListAllVaults.exists {
            parts.append("the Sort and filter menu stands open with its choices of a vault")
        }
        return parts
    }

    /// The vault list's press [press] of its bar, back on show where a search of the list stands. While a search
    /// stands, the system takes the bar's presses away (New, Settings, Lock), and a search a test typed into stays
    /// standing after its check, as `newVaultListShows` leaves it. So where [press] is not in the tree within 2 s and
    /// the live list stands by its own search field (`newVaultListStands`), the search is ended as a person ends it: by
    /// the round close press beside iOS 26's search field, or the Cancel of an older iOS (as `endSearch` does on the
    /// first screens). Only a press the system draws is taken: the app's own presses carry dotted names (a notice's
    /// Close is its notice's name and ".close"), so none of them is taken for it. Then [press] is waited for, 20 s.
    /// Where no such search or press stands, nothing is done and true is returned, so the caller's own wait for [press]
    /// goes on as it did. False, with the tree kept and the test failed, where the search was ended and [press] did not
    /// come back; [what] names it there.
    func endNewSearchFor(_ press: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if waitUntil(2, { press.exists }) { return true }
        guard newVaultListStands else { return true }
        let close = app.buttons.matching(NSPredicate(format: "(label == 'close' OR label == 'Close' OR label == 'Cancel') AND NOT (identifier CONTAINS '.')")).firstMatch
        guard safelyHittable(close) else { return true }
        // Read before the tap: the press leaves the tree with the search it ends.
        let label = close.label
        print("endNewSearchFor: \(what) is not in the tree while a search of the vault list stands; the search is ended by its \(label) press")
        close.tap()
        if waitUntil(20, { press.exists }) { return true }
        dumpTree(app, as: "bar-press-gone-after-search-end")
        XCTFail("\(what) did not come back within 20 s of the end of the vault list's search by its \(label) press; the search field \(newVaultSearchField.exists ? "stands" : "does not stand"); on show: \(newScreenOnShow())", file: file, line: line)
        return false
    }

    /// From the open vault list: a new login named [name] with the username [user] and the password [password], typed
    /// into a new login's editor and saved, back on the vault list. A search left standing on the list is ended first,
    /// as it takes the New press away (`endNewSearchFor`). The fields and the save press are waited for before anything
    /// is typed; the save press is pressed only after the typing, as it is drawn off while the name is empty.
    @discardableResult
    func addNewLogin(named name: String, user: String, password: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard endNewSearchFor(element("vault.new"), "the vault list's New press", file: file, line: line) else { return false }
        pressNewInMenu(of: element("vault.new"), "vault.new.login", words: "New login", "the New menu's New login", file: file, line: line)
        expectNewScreen(.itemEditor, file: file, line: line)
        let nameField = app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name")).firstMatch
        require(nameField, "the new login's name field", file: file, line: line)
        if !nameField.exists { return false }
        // Every id of the editor carries its number: the other fields and the save are found under the name's root.
        let root = String(nameField.identifier.dropLast(".name".count))
        let userField = element(root + ".username")
        let passwordField = element(root + ".password")
        let save = element(root + ".save")
        if !waitUntil(20, { userField.exists && passwordField.exists && save.exists }) {
            dumpTree(app, as: "new-login-fields-missing")
            XCTFail("the new login's username field, password field and save press did not all stand within 20 s; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        enter(name, into: nameField, what: "the new login's name field", file: file, line: line)
        enter(user, into: userField, what: "the new login's username field", file: file, line: line)
        if !reachNewRow(passwordField) {
            print("itemLife: the new login's password field could not be brought where it can be tapped; typing is tried as it stands")
        }
        enter(password, into: passwordField, what: "the new login's password field", file: file, line: line)
        pressNew(save, "the new login's save press", file: file, line: line)
        let said = element(root + ".said")
        let closed = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
        if said.exists {
            dumpTree(app, as: "new-login-not-saved")
            XCTFail("the new login was not saved; \(newItemLifeOnShow(said))", file: file, line: line)
            return false
        }
        if !closed {
            dumpTree(app, as: "new-login-editor-stayed")
            XCTFail("the new login's editor did not close within 30 s of its save; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// On the vault list: its search field brought where it can be tapped, emptied, and [name] typed into it.
    ///
    /// Right after an editor closes, the list can still be moving, and a field reached at one look can be under the bar
    /// over the list's top at the next. So the field is waited for until it stands still, on two looks in a row at the
    /// same place, inside the part of its list that shows (where no such part can be measured, hittable is enough), and
    /// is reached once more where it does not come there in a few seconds. A field the system draws in the bar at the
    /// list's foot stands below that part, where a tap reaches it and no drag moves it: reachNewRow taps it where it
    /// stands, and it is waited for to stand still there, never reached again by drags.
    func searchNewVault(for name: String, file: StaticString = #filePath, line: UInt = #line) {
        let field = newVaultSearchField
        require(field, "the vault list's search field", file: file, line: line)
        reachNewRow(field)
        let height = app.windows.firstMatch.frame.height
        var seen: CGRect?
        var part: CGRect?
        var atFoot = false
        let stands = { () -> Bool in
            guard field.exists, let frame = (try? field.snapshot())?.frame else {
                seen = nil
                return false
            }
            let before = seen
            seen = frame
            part = self.shownPartOfScrollView(holding: field, above: self.keyboardTop() ?? height)
            // In the bar at the list's foot: wholly below the part that shows, as reachNewRow tells it.
            atFoot = part.map { frame.minY >= $0.maxY - 1 } ?? false
            guard self.safelyHittable(field) else { return false }
            // The measure reachNewRow takes: the frame inside the part that shows, with a point of slack on each side, or
            // in the bar at the list's foot.
            if let part, !atFoot, !(frame.minY >= part.minY - 1 && frame.maxY <= part.maxY + 1) { return false }
            guard let before else { return false }
            return abs(before.minY - frame.minY) < 1 && abs(before.maxY - frame.maxY) < 1
        }
        var standing = waitUntil(4, stands)
        if !standing && !atFoot {
            reachNewRow(field)
            seen = nil
            standing = waitUntil(4, stands)
        }
        if !standing {
            let framed = seen.map { String(describing: $0) } ?? "none read"
            let parted = part.map { String(describing: $0) } ?? "none measured"
            print("searchNewVault: the vault list's search field did not stand still inside the part of its list that shows; its frame: \(framed); the part that shows: \(parted); typing is tried as it stands")
        }
        clearField(field)
        enter(name, into: field, what: "the vault list's search field", file: file, line: line)
    }

    /// Whether the vault list, searched for [name], comes to list the item named [name] ([listed]) or to list nothing
    /// (not [listed]: the list's line of no match stands and the item does not), within [timeout] seconds. The search
    /// narrows the list to that one name, so an item that stands is built, and one that is gone leaves that line.
    func newVaultListShows(_ name: String, listed: Bool, timeout: TimeInterval = 30, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if !waitUntil(30, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "no-vault-list-to-search")
            XCTFail("the vault list was not on show to be searched; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        searchNewVault(for: name, file: file, line: line)
        let entry = newVaultEntry(named: name)
        let empty = newVaultEmptyLine
        let came: Bool
        if listed {
            // The list builds its entries only near the part that shows: at the largest text the rows over the items can
            // fill the room above the keyboard, so an entry the search found is reached (down, then up) before it is
            // waited for; a list that stands ends the reach with no failure, as the entry may still be on its way. Where
            // the line of no match stands, it is not reached.
            came = waitUntil(min(timeout, 5)) { entry.exists }
                || (!empty.exists && reachNewEntry(entry, waitsAfter: true))
                || waitUntil(timeout) { entry.exists }
        } else {
            came = waitUntil(timeout) { empty.exists && !entry.exists }
        }
        if !came { dumpTree(app, as: listed ? "item-not-listed" : "item-still-listed") }
        return came
    }

    /// The item's id on its page on show, read off the press that shows or hides its password; nil after a failure.
    func newItemIdOnShow(file: StaticString = #filePath, line: UInt = #line) -> String? {
        let show = "vault.item.password.show."
        let hide = "vault.item.password.hide."
        let press = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ OR identifier BEGINSWITH %@", show, hide)).firstMatch
        if !waitUntil(30, { press.exists }) {
            dumpTree(app, as: "no-item-password-press")
            XCTFail("the item's page drew no press that shows or hides its password within 30 s, so its id cannot be read; \(newItemLifeOnShow())", file: file, line: line)
            return nil
        }
        let id = press.identifier
        for prefix in [show, hide] where id.hasPrefix(prefix) {
            let rest = String(id.dropFirst(prefix.count))
            if !rest.isEmpty { return rest }
        }
        XCTFail("the press of the item's password has the id \(id), which holds no item's id; \(newItemLifeOnShow())", file: file, line: line)
        return nil
    }

    /// From the open vault list: the list searched for [name], the item named [name] opened by its entry, and its id read
    /// off its page; nil after a failure.
    func openNewEntry(named name: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        if !newVaultListShows(name, listed: true, file: file, line: line) {
            XCTFail("the item \(name) is not in the vault list to be opened; \(newItemLifeOnShow(newVaultEntry(named: name)))", file: file, line: line)
            return nil
        }
        let entry = newVaultEntry(named: name)
        // An entry the drags gave up on fails here: the press would only drag for it as long once more.
        let trail = NewReachTrail()
        if !reachNewEntry(entry, trail: trail, file: file, line: line) {
            failNewUnreachable(entry, "the vault list's entry of \(name)", trail: trail, file: file, line: line)
            return nil
        }
        pressNew(entry, "the vault list's entry of \(name)", file: file, line: line)
        expectNewScreen(.itemPage, timeout: 30, file: file, line: line)
        return newItemIdOnShow(file: file, line: line)
    }

    /// On the page of the item [itemId]: its password shown by its press, read anew from the engine (a password shown
    /// already is hidden first), the ask answered with [password] where it asks, and what the page shows then; nil after
    /// a failure.
    func revealNewItemPassword(itemId: String, answering password: String = Fixture.password, file: StaticString = #filePath, line: UInt = #line) -> String? {
        let show = element("vault.item.password.show." + itemId)
        let hide = element("vault.item.password.hide." + itemId)
        let value = newItemPasswordValue
        if !waitUntil(30, { show.exists || hide.exists }) {
            dumpTree(app, as: "no-password-presses")
            XCTFail("the item's page drew neither the press that shows its password nor the one that hides it within 30 s; \(newItemLifeOnShow())", file: file, line: line)
            return nil
        }
        if hide.exists {
            pressNew(hide, "the press that hides the item's password", file: file, line: line)
            if !waitUntil(15, { show.exists }) {
                dumpTree(app, as: "password-not-hidden")
                XCTFail("the press that shows the item's password did not come back within 15 s of the hide press; \(newItemLifeOnShow())", file: file, line: line)
                return nil
            }
        }
        pressNew(show, "the press that shows the item's password", file: file, line: line)
        // The press asks unless a yes of the last 30 s still stands, so the ask is answered only where it comes.
        guard answerNewAsk(with: password, at: "the press that shows the item's password", required: false, until: { hide.exists }, file: file, line: line) else {
            return nil
        }
        if !waitUntil(15, { hide.exists }) {
            dumpTree(app, as: "password-not-shown")
            XCTFail("the item's password was not shown within 15 s of its show press; \(newItemLifeOnShow())", file: file, line: line)
            return nil
        }
        require(value, "the password's value", file: file, line: line)
        return value.exists ? value.label : nil
    }

    /// On the page of the item [itemId]: its Delete press, the yes of the question it opens, and the vault list after it.
    func deleteNewItemOnShow(itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        pressNew(element("vault.item.delete." + itemId), "the item page's Delete press", file: file, line: line)
        pressNew(element("vault.item.delete.yes." + itemId), "the yes of the delete's question", file: file, line: line)
        let said = newItemDeleteSaid
        let ended = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
        if said.exists {
            dumpTree(app, as: "item-not-deleted")
            XCTFail("the item was not deleted; \(newItemLifeOnShow(said))", file: file, line: line)
        } else if !ended {
            dumpTree(app, as: "no-list-after-delete")
            XCTFail("the vault list did not come within 30 s of the yes of the delete's question; \(newItemLifeOnShow())", file: file, line: line)
        }
    }

    /// From the open vault list: its Settings press, Settings' press of the Trash, and the Trash's page inside Settings'
    /// sheet, told by its title. Where that press does not open the page, Settings says why on a line of its own.
    func openNewTrash(file: StaticString = #filePath, line: UInt = #line) {
        openNewSettingsPage(file: file, line: line)
        if !newSettingsTitle.exists { return }
        pressNew(newTrashPress, "Settings' Trash press", file: file, line: line)
        let title = newTrashTitle
        let said = newSettingsTrashSaid
        let ended = waitUntil(30) { title.exists || said.exists }
        if title.exists { return }
        dumpTree(app, as: "no-trash-page")
        if ended {
            XCTFail("the Trash's page did not open; \(newItemLifeOnShow(said))", file: file, line: line)
        } else {
            XCTFail("the Trash's page did not come within 30 s of Settings' Trash press; \(newItemLifeOnShow(title))", file: file, line: line)
        }
    }

    /// From the Trash's page inside Settings' sheet: its way back, which leads to Settings, then Settings' way back, and
    /// the vault list.
    func leaveNewTrash(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newTrashBack, "the Trash page's way back", file: file, line: line)
        if !waitUntil(30, { !self.newTrashTitle.exists && self.newSettingsTitle.exists }) {
            dumpTree(app, as: "trash-not-left")
            XCTFail("Settings did not come within 30 s of the Trash page's way back; \(newItemLifeOnShow())", file: file, line: line)
            return
        }
        leaveNewSettingsPage(file: file, line: line)
    }

    /// On the Trash's page: the Restore press in the menu of the item [itemId]'s entry, and its row gone from the page.
    func restoreNewFromTrash(itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        let row = newTrashEntry(of: itemId)
        pressNewInMenu(of: row, "vault.trash." + itemId + ".restore", words: "Restore", "the Trash's Restore press of the item", file: file, line: line)
        if !waitUntil(30, { !row.exists || self.newTrashSaid.exists }) || row.exists {
            dumpTree(app, as: "trash-not-restored")
            XCTFail("the restored item still stands in the Trash 30 s after its Restore press; \(newItemLifeOnShow(row))", file: file, line: line)
        }
    }

    /// On the Trash's page: the delete for good of the item [itemId], by its press in the menu of the item's entry and
    /// the yes of the alert that asks before it, and its row gone from the page.
    func purgeNewFromTrash(itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        let row = newTrashEntry(of: itemId)
        pressNewInMenu(of: row, "vault.trash." + itemId + ".purge", words: "Delete forever", "the Trash's press that deletes the item for good", file: file, line: line)
        pressNewOver("vault.trash." + itemId + ".purge.confirm", words: "Delete it forever now", "the yes of the alert that confirms the delete for good", file: file, line: line)
        if !waitUntil(30, { !row.exists || self.newTrashSaid.exists }) || row.exists {
            dumpTree(app, as: "trash-not-purged")
            XCTFail("the item deleted for good still stands in the Trash 30 s after the confirming press; \(newItemLifeOnShow(row))", file: file, line: line)
        }
    }

    /// On the page of the item [itemId]: its Edit press, and the root of the editor's ids (the editor's way back's id
    /// without its last part); nil after a failure.
    func openNewItemEditor(itemId: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        pressNew(element("vault.item.edit." + itemId), "the item page's Edit press", file: file, line: line)
        expectNewScreen(.itemEditor, timeout: 30, file: file, line: line)
        let back = newEditorBack
        if !back.exists { return nil }
        let root = String(back.identifier.dropLast(".back".count))
        if !root.hasPrefix("vault.item.edit.") {
            XCTFail("the editor's way back has the id \(back.identifier), which is not an existing item's editor; \(newItemLifeOnShow())", file: file, line: line)
            return nil
        }
        return root
    }

    /// In the editor of the id root [root]: a password made by its Generate press. Over a password the field holds, the
    /// first press only asks, and the question's note stands under the press; the second press then makes the password,
    /// and the note goes.
    func generateNewPasswordInEditor(root: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let press = element(root + ".generate")
        let note = element(root + ".generate.note")
        pressNew(press, "the editor's Generate press", file: file, line: line)
        if !waitUntil(10, { note.exists }) {
            print("itemLife: the Generate press asked nothing within 10 s, so it made the password at its first press")
            return true
        }
        pressNew(press, "the editor's Generate press, pressed again over the password it asked about", file: file, line: line)
        if !waitUntil(20, { !note.exists }) {
            dumpTree(app, as: "generate-still-asks")
            XCTFail("the Generate press's question still stood 20 s after it was pressed again; \(newItemLifeOnShow(note))", file: file, line: line)
            return false
        }
        return true
    }

    /// In the editor of the id root [root]: its save press, and the item's page after it.
    func saveNewItemEditor(root: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let said = element(root + ".said")
        pressNew(element(root + ".save"), "the editor's save press", file: file, line: line)
        let closed = waitUntil(30) { self.currentNewScreen() == .itemPage || said.exists }
        if said.exists {
            dumpTree(app, as: "edit-not-saved")
            XCTFail("the editor's save was not done; \(newItemLifeOnShow(said))", file: file, line: line)
            return false
        }
        if !closed {
            dumpTree(app, as: "editor-stayed")
            XCTFail("the item's page did not come back within 30 s of the editor's save; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// On the page of the item [itemId]: the press that opens its earlier versions, and their label after it.
    func openNewItemHistory(itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        pressNew(element("vault.item.history.open." + itemId), "the item page's press that opens the earlier versions", file: file, line: line)
        let label = newHistoryLabel
        let said = newHistorySaid
        let ended = waitUntil(60) { label.exists || said.exists }
        if label.exists && !said.exists { return }
        dumpTree(app, as: "no-history")
        if ended {
            XCTFail("the earlier versions did not open; \(newItemLifeOnShow(said))", file: file, line: line)
        } else {
            XCTFail("the earlier versions did not come within 60 s of their press; \(newItemLifeOnShow(label))", file: file, line: line)
        }
    }

    /// On the page of the item [itemId] with its earlier versions open: each version's password shown by its press, in
    /// turn, the ask answered with [password] where it asks, until one reads [text]; that version restored by its Restore
    /// press and the yes of the question it opens. False after a failure: no version holds a password, none holds [text],
    /// it offers no restore, or the restore was not done.
    func restoreNewVersion(holding text: String, itemId: String, answering password: String = Fixture.password, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let prefix = "vault.item.history."
        let marker = ".password.show."
        let shows = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier CONTAINS %@", prefix, marker))
        if !waitUntil(30, { shows.firstMatch.exists }) {
            dumpTree(app, as: "no-version-password")
            XCTFail("no earlier version offers a password to show within 30 s; \(newItemLifeOnShow(newHistoryEmpty))", file: file, line: line)
            return false
        }
        var ids: [String] = []
        for press in shows.allElementsBoundByIndex.prefix(12) where !ids.contains(press.identifier) {
            ids.append(press.identifier)
        }
        var chosen: String?
        var others: [String] = []
        for id in ids {
            guard id.hasSuffix(marker + itemId), let cut = id.range(of: marker) else { continue }
            let root = String(id[..<cut.lowerBound])
            let rev = String(root.dropFirst(prefix.count))
            guard !rev.isEmpty, rev.allSatisfy(\.isNumber) else { continue }
            let hide = element(root + ".password.hide." + itemId)
            pressNew(element(id), "the press that shows the password of the earlier version \(rev)", file: file, line: line)
            // The press asks unless a yes of the last 30 s still stands, so the ask is answered only where it comes.
            guard answerNewAsk(with: password, at: "the press that shows the password of the earlier version \(rev)", required: false, until: { hide.exists }, file: file, line: line) else {
                return false
            }
            if !waitUntil(15, { hide.exists }) {
                dumpTree(app, as: "version-password-not-shown")
                XCTFail("the password of the earlier version \(rev) was not shown within 15 s of its press; \(newItemLifeOnShow())", file: file, line: line)
                return false
            }
            if element(root + ".password.value").label == text {
                chosen = rev
                break
            }
            others.append(rev)
        }
        guard let rev = chosen else {
            dumpTree(app, as: "no-version-holds-the-password")
            XCTFail("none of the earlier versions shown (\(others.joined(separator: ", "))) holds the first password; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        let restore = element(prefix + rev + ".restore")
        if !restore.exists {
            dumpTree(app, as: "version-offers-no-restore")
            XCTFail("the earlier version \(rev) offers no Restore press; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        pressNew(restore, "the Restore press of the earlier version \(rev)", file: file, line: line)
        let yes = element(prefix + "restore.yes." + rev)
        pressNew(yes, "the yes of the restore's question", file: file, line: line)
        let said = newHistorySaid
        let ended = waitUntil(30) { !yes.exists || said.exists }
        if said.exists {
            dumpTree(app, as: "version-not-restored")
            XCTFail("the earlier version \(rev) was not restored; \(newItemLifeOnShow(said))", file: file, line: line)
            return false
        }
        if !ended {
            dumpTree(app, as: "restore-question-stayed")
            XCTFail("the restore's question still stood 30 s after its yes; \(newItemLifeOnShow(yes))", file: file, line: line)
            return false
        }
        return true
    }
}

/// A vault's features on the new screens: the page of shared vaults with its field and press that create one, the vault
/// list's choice of the vault it lists, an item's choices of another vault with their Copy and Move, and the two-step
/// card of Settings with its setup, its key, its Verify and its Turn off. A vault's rows carry the vault's id, which is
/// read off the row that shows its name. Each helper's failure says what the screen showed: the screen, the row it
/// waited for where that row stands, and the answers said on the screen.
extension UITestCase {
    /// Settings' press of the page of shared vaults, in its first section: the one road to that page.
    var newSharingPress: XCUIElement { element("vault.settings.pages.sharing") }
    var newSharingTitle: XCUIElement { element("vault.sharing.title") }
    var newSharingBack: XCUIElement { element("vault.sharing.back") }
    var newSharingCreateField: XCUIElement { element("vault.sharing.create.name") }
    var newSharingCreatePress: XCUIElement { element("vault.sharing.create") }
    /// The vault list's Sort and filter press in the bar: its menu holds the choices of the vault it lists, each id this
    /// prefix and the vault's id ("all" for every vault), only where the account holds more than one vault.
    var newListVaultPress: XCUIElement { element("vault.sortFilter") }
    var newListVaultChoicePrefix: String { "vault.sortFilter.vault." }
    /// The menu's choices of every kind (the order, the kind of item, the vault): each id begins with this prefix, and
    /// they stand only while the menu is open, on an account of one vault too.
    var newListMenuChoices: XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "vault.sortFilter."))
    }
    /// The menu's choice of every vault: it stands while the menu is open on an account of more than one vault.
    var newListAllVaults: XCUIElement { element(newListVaultChoicePrefix + "all") }
    /// The way back of an item's choices of another vault: it stands while those choices are open.
    var newItemMoveBack: XCUIElement { element("vault.item.move.back") }
    var newItemMoveSaid: XCUIElement { element("vault.item.move.said") }
    var newSettingsTitle: XCUIElement { element("vault.settings.title") }
    var newSettingsBack: XCUIElement { element("vault.settings.back") }
    /// Settings' press of the two-step card's page, a page row with a chevron.
    var newTwoStepOpen: XCUIElement { element("vault.settings.twoStep.open") }
    /// The open card's line that says whether two-step sign-in is on.
    var newTwoStepState: XCUIElement { element("vault.settings.twoStep.state") }
    var newTwoStepSaid: XCUIElement { element("vault.settings.twoStep.said") }
    var newTwoStepBack: XCUIElement { element("vault.settings.twoStep.back") }
    var newTwoStepTitle: XCUIElement { element("vault.settings.twoStep.title") }
    /// The Back of whichever of Settings' four card pages stands, found in one look; nil on Settings' own page.
    var newSettingsCardBack: XCUIElement? {
        let ids = ["twoStep", "devices", "passChange", "recovery"].map { "vault.settings.\($0).back" }
        let back = app.descendants(matching: .any).matching(NSPredicate(format: "identifier IN %@", ids as NSArray)).firstMatch
        return back.exists ? back : nil
    }
    /// While it is off with no setup under way: the password field and the press that starts a setup.
    var newTwoStepTurnOnField: XCUIElement { element("vault.settings.twoStep.turnOnPassword") }
    var newTwoStepTurnOn: XCUIElement { element("vault.settings.twoStep.turnOn") }
    /// While a setup is under way: its key in groups of four, the code field and Verify, whose id carries the setup's
    /// number; where the key's time ran out, only the line that says so.
    var newTwoStepKey: XCUIElement { element("vault.settings.twoStep.key") }
    var newTwoStepKeyGone: XCUIElement { element("vault.settings.twoStep.keyGone") }
    var newTwoStepVerifyField: XCUIElement { element("vault.settings.twoStep.verifyCode") }
    var newTwoStepVerify: XCUIElement { newElement(beginningWith: "vault.settings.twoStep.verify.") }
    /// While it is on with no setup under way: the password field, the code field and Turn off.
    var newTwoStepOffPasswordField: XCUIElement { element("vault.settings.twoStep.password") }
    var newTwoStepOffCodeField: XCUIElement { element("vault.settings.twoStep.code") }
    var newTwoStepTurnOff: XCUIElement { element("vault.settings.twoStep.turnOff") }

    /// Eight digits of the time in milliseconds, the same width at every run, so that no run's name is the beginning of
    /// another run's and two runs never share one.
    func newRunStamp() -> String {
        String(format: "%08ld", Int(Date().timeIntervalSince1970 * 1000) % 100_000_000)
    }

    /// What is on show, for the failure of a step of a vault's features: what an item's life says, then which of the
    /// pages and choices of these helpers stand, and the answers said at a move or copy and at the two-step card.
    func newFeatureOnShow(_ waited: XCUIElement? = nil) -> String {
        var parts = [newItemLifeOnShow(waited)]
        if newSharingTitle.exists { parts.append("the page of shared vaults stands") }
        if newSettingsTitle.exists { parts.append("Settings stands") }
        if let back = newSettingsCardBack { parts.append("a card's page of Settings stands (\(back.identifier))") }
        if newItemMoveBack.exists { parts.append("an item's choices of another vault stand") }
        if newListAllVaults.exists { parts.append("the vault list's choices of a vault stand in the Sort and filter menu") }
        let lines: [(String, XCUIElement)] = [
            ("the answer said at the move or copy", newItemMoveSaid),
            ("the answer said at the two-step card", newTwoStepSaid),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        return parts.joined(separator: "; ")
    }

    /// [row] stands within [timeout] seconds; else the test fails, saying what the screen showed, and false comes back.
    @discardableResult
    func expectNewFeatureRow(_ row: XCUIElement, _ what: String, timeout: TimeInterval = 30, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if waitUntil(timeout, { row.exists }) { return true }
        dumpTree(app, as: "missing-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        XCTFail("\(what) did not stand within \(Int(timeout)) s; \(newFeatureOnShow(row))", file: file, line: line)
        return false
    }

    /// The vault list on show within 30 s, before [what]; else the test fails, saying what the screen showed.
    @discardableResult
    func expectNewVaultListFor(_ what: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if waitUntil(30, { self.currentNewScreen() == .vaultList }) { return true }
        dumpTree(app, as: "no-vault-list-for-feature")
        XCTFail("the vault list was not on show for \(what) within 30 s; \(newFeatureOnShow())", file: file, line: line)
        return false
    }

    /// From the open vault list: its Settings press, Settings' press of Sharing, and the page of shared vaults inside
    /// Settings' sheet, told by its title.
    func openNewSharing(file: StaticString = #filePath, line: UInt = #line) {
        openNewSettingsPage(file: file, line: line)
        if !newSettingsTitle.exists { return }
        if !expectNewFeatureRow(newSharingPress, "Settings' Sharing press", file: file, line: line) { return }
        pressNew(newSharingPress, "Settings' Sharing press", file: file, line: line)
        expectNewFeatureRow(newSharingTitle, "the title of the page of shared vaults", file: file, line: line)
    }

    /// On the page of shared vaults: [name] typed into the name field of a new shared vault, its create press, and the
    /// row of the new vault that shows that name. The field and the press are waited for to stand before anything is
    /// typed, and the press is pressed only after the typing, as it is drawn off while the field is empty.
    func createNewSharedVault(named name: String, file: StaticString = #filePath, line: UInt = #line) {
        let field = newSharingCreateField
        let press = newSharingCreatePress
        if !waitUntil(30, { field.exists && press.exists }) {
            dumpTree(app, as: "no-shared-vault-create")
            XCTFail("the name field and the create press of a new shared vault did not both stand within 30 s; \(newFeatureOnShow(field))", file: file, line: line)
            return
        }
        if !reachNewRow(field) {
            print("feature: the name field of a new shared vault could not be brought where it can be tapped; typing is tried as it stands")
        }
        clearField(field)
        enter(name, into: field, what: "the name field of a new shared vault", file: file, line: line)
        pressNew(press, "the press that creates a shared vault", file: file, line: line)
        // The vault's one entry: its name, then its role line.
        let row = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier CONTAINS %@ AND label BEGINSWITH %@",
            "vault.sharing.vault.", ".name.", name + ", "
        )).firstMatch
        if !waitUntil(60, { row.exists }) {
            dumpTree(app, as: "shared-vault-not-created")
            XCTFail("the new shared vault \(name) did not stand on the page of shared vaults within 60 s of its create press; \(newFeatureOnShow(row))", file: file, line: line)
        }
    }

    /// From the page of shared vaults inside Settings' sheet: its way back, which leads to Settings, then Settings' way
    /// back, and the vault list.
    func leaveNewSharing(file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewFeatureRow(newSharingBack, "the way back of the page of shared vaults", file: file, line: line) { return }
        pressNew(newSharingBack, "the way back of the page of shared vaults", file: file, line: line)
        if !waitUntil(30, { !self.newSharingTitle.exists && self.newSettingsTitle.exists }) {
            dumpTree(app, as: "sharing-not-left")
            XCTFail("Settings did not come within 30 s of the way back of the page of shared vaults; \(newFeatureOnShow())", file: file, line: line)
            return
        }
        leaveNewSettingsPage(file: file, line: line)
    }

    /// On the vault list: the vault of the id [vaultId] ([what]) chosen by the bar's Sort and filter press and the choice
    /// of its menu that carries that id; the menu closes with the choice. The press's words stay the same whatever is
    /// chosen, so what the list then lists is for the caller to look at. A menu taller than its room, as at the largest
    /// text size, has only the choices in view in the tree, and the choices of a vault come after the order and the
    /// kind of item: the open menu is scrolled up, six slow swipes at most, until the choice can be tapped. A choice
    /// still missing then fails the test as it did before, with the tree.
    func chooseNewListVault(id vaultId: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewVaultListFor("the choice of \(what)", file: file, line: line) { return }
        let choice = element(newListVaultChoicePrefix + vaultId)
        if !choice.exists {
            guard endNewSearchFor(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line) else { return }
            if !expectNewFeatureRow(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line) { return }
            pressNew(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line)
        }
        // Each swipe starts on the lowest choice a tap reaches, so that it starts inside the menu, and is slow, so that
        // the menu follows the finger rather than flicking past the choice. A menu whose choice is in reach once it is
        // open is not swiped at all.
        if waitUntil(10, { self.newListMenuChoices.firstMatch.exists }) {
            var swipes = 0
            while swipes < 6, !waitUntil(2, { self.safelyHittable(choice) }), let lowest = lowestNewMenuChoiceInReach() {
                swipes += 1
                print("chooseNewListVault: swipe \(swipes) up on the menu's lowest choice in reach, as its choice of \(what) is not in reach")
                lowest.swipeUp(velocity: .slow)
            }
        }
        if !expectNewFeatureRow(choice, "the Sort and filter menu's choice of \(what)", file: file, line: line) { return }
        pressNew(choice, "the Sort and filter menu's choice of \(what)", file: file, line: line)
        if !waitUntil(30, { !choice.exists && self.newListVaultPress.exists }) {
            dumpTree(app, as: "list-vault-not-chosen")
            XCTFail("the Sort and filter menu still stood 30 s after its choice of \(what); \(newFeatureOnShow(choice))", file: file, line: line)
        }
    }

    /// The open Sort and filter menu's lowest choice that a tap reaches, or nil where none does: where a swipe up of
    /// the menu starts, inside the menu and with the most of it above to travel over. The choices are looked at from
    /// the bottom up, as each look at whether a tap reaches one waits for it to stand still.
    private func lowestNewMenuChoiceInReach() -> XCUIElement? {
        var choices: [(choice: XCUIElement, bottom: CGFloat)] = []
        for choice in newListMenuChoices.allElementsBoundByIndex {
            if let frame = (try? choice.snapshot())?.frame, frame.height >= 1 {
                choices.append((choice: choice, bottom: frame.maxY))
            }
        }
        return choices.sorted { $0.bottom > $1.bottom }.first { self.safelyHittable($0.choice) }?.choice
    }

    /// On the vault list: every vault listed. Where the account holds one vault, the Sort and filter menu offers no
    /// choice of a vault and the list lists every item already: the menu is opened for the look and closed again.
    func chooseNewListAllVaults(file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewVaultListFor("the choice of every vault", file: file, line: line) { return }
        if !newListAllVaults.exists {
            guard endNewSearchFor(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line) else { return }
            if !expectNewFeatureRow(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line) { return }
            pressNew(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line)
            if !waitUntil(5, { self.newListAllVaults.exists }) {
                closeNewBarMenu(file: file, line: line)
                return
            }
        }
        chooseNewListVault(id: "all", "every vault", file: file, line: line)
    }

    /// The open menu of the bar's Sort and filter press closed, as a person closes it: a tap on the dimmed page below the
    /// bar, outside the menu, which the system takes as the menu's dismissal. The menu's frame is read from its choices'
    /// frames. The tap lands in the list's padding at its leading edge, where the list draws no press, below the bar and
    /// the search field under it, twenty points or more outside that frame: just under the bar, else under the menu.
    /// The status bar is never tapped: the system keeps it for itself. A menu none of whose choices stands within 10 s
    /// fails the test, as no close of it can be proved; so does one whose choices still stand 10 s after the tap. The
    /// vault list must stand afterwards with none of the menu's choices on show.
    func closeNewBarMenu(file: StaticString = #filePath, line: UInt = #line) {
        let choices = newListMenuChoices
        if !waitUntil(10, { choices.firstMatch.exists }) {
            dumpTree(app, as: "bar-menu-not-open")
            XCTFail("the Sort and filter menu was to be closed, but none of its choices stood within 10 s, so no close of it could be proved; \(newFeatureOnShow())", file: file, line: line)
            return
        }
        var menu = CGRect.null
        for choice in choices.allElementsBoundByIndex {
            if let frame = (try? choice.snapshot())?.frame, frame.width >= 1, frame.height >= 1 {
                menu = menu.union(frame)
            }
        }
        guard !menu.isNull, let window = (try? app.windows.firstMatch.snapshot())?.frame, !window.isEmpty,
              let whole = (try? app.snapshot())?.frame, whole.width >= 1, whole.height >= 1 else {
            dumpTree(app, as: "bar-menu-not-measured")
            XCTFail("the Sort and filter menu's frame could not be read from its choices, or the window's, so no tap outside it could be placed; \(newFeatureOnShow())", file: file, line: line)
            return
        }
        // The bottom of the bar, and of the search field the system draws under it.
        var below = window.minY
        for edge in [app.navigationBars.firstMatch, newVaultSearchField] where edge.exists {
            if let frame = (try? edge.snapshot())?.frame, frame.height >= 1, frame.intersects(window) {
                below = max(below, frame.maxY)
            }
        }
        let x = window.minX + 8
        let kept = menu.insetBy(dx: -20, dy: -20)
        let spot = [below + 30, menu.maxY + 40].first { y in
            y > below + 10 && y < window.maxY - 40 && !kept.contains(CGPoint(x: x, y: y))
        }
        guard let y = spot else {
            dumpTree(app, as: "bar-menu-no-place-to-tap")
            XCTFail("no point of the page below the bar (its bottom at \(below)) lies twenty points outside the Sort and filter menu \(menu) in the window \(window), so the menu was not tapped away; \(newFeatureOnShow())", file: file, line: line)
            return
        }
        print("closeNewBarMenu: a tap at (\(x), \(y)), below the bar's bottom at \(below) and outside the menu \(menu)")
        app.coordinate(withNormalizedOffset: CGVector(dx: (x - whole.minX) / whole.width, dy: (y - whole.minY) / whole.height)).tap()
        if !waitUntil(10, { !choices.firstMatch.exists && self.newListVaultPress.exists }) {
            dumpTree(app, as: "bar-menu-not-closed")
            XCTFail("the Sort and filter menu still stood 10 s after a tap outside it at (\(x), \(y)); \(newFeatureOnShow())", file: file, line: line)
        }
    }

    /// On the page of the item [itemId]: its press of a move or copy, and the choices of another vault it opens.
    func openNewMoveChoices(itemId: String, file: StaticString = #filePath, line: UInt = #line) {
        let press = element("vault.item.move." + itemId)
        if !expectNewFeatureRow(press, "the item page's press of a move or copy", file: file, line: line) { return }
        pressNew(press, "the item page's press of a move or copy", file: file, line: line)
        expectNewFeatureRow(newItemMoveBack, "the way back of the item's choices of another vault", file: file, line: line)
    }

    /// On an item's page with its choices of another vault open: their way back, and the choices gone.
    func closeNewMoveChoices(file: StaticString = #filePath, line: UInt = #line) {
        let back = newItemMoveBack
        pressNew(back, "the way back of the item's choices of another vault", file: file, line: line)
        if !waitUntil(20, { !back.exists }) {
            dumpTree(app, as: "move-choices-not-closed")
            XCTFail("the item's choices of another vault still stood 20 s after their way back; \(newFeatureOnShow(back))", file: file, line: line)
        }
    }

    /// From an item's page: its way back, and the vault list.
    func leaveNewItemPage(file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { self.currentNewScreen() == .itemPage }) {
            dumpTree(app, as: "no-item-page-to-leave")
            XCTFail("no item's page was on show to be left within 30 s; \(newFeatureOnShow(newItemBack))", file: file, line: line)
            return
        }
        pressNew(newItemBack, "the item page's way back", file: file, line: line)
        if !waitUntil(30, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "item-page-not-left")
            XCTFail("the vault list did not come within 30 s of the item page's way back; \(newFeatureOnShow())", file: file, line: line)
        }
    }

    /// On the page of the item [itemId]: its choices of another vault opened, the vault named [vault] found among them
    /// by the row that shows its name, and its Copy press, or its Move press where [move]. The id of that vault comes
    /// back once the choices have closed (a copy done keeps the item's page, a move done lets it go); nil after a failure.
    func copyOrMoveNewItem(itemId: String, toVaultNamed vault: String, move: Bool, file: StaticString = #filePath, line: UInt = #line) -> String? {
        let prefix = "vault.item.move.to."
        openNewMoveChoices(itemId: itemId, file: file, line: line)
        let name = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@ AND label == %@",
            prefix, ".name", vault
        )).firstMatch
        if !expectNewFeatureRow(name, "the choice of the vault \(vault)", file: file, line: line) { return nil }
        let root = String(name.identifier.dropLast(".name".count))
        let vaultId = String(root.dropFirst(prefix.count))
        if vaultId.isEmpty {
            XCTFail("the row of the vault \(vault) has the id \(name.identifier), which holds no vault's id; \(newFeatureOnShow(name))", file: file, line: line)
            return nil
        }
        let doing = move ? "move" : "copy"
        let press = element(root + (move ? ".move" : ".copy"))
        if !expectNewFeatureRow(press, "the \(doing) press of the vault \(vault)", file: file, line: line) { return nil }
        pressNew(press, "the \(doing) press of the vault \(vault)", file: file, line: line)
        let back = newItemMoveBack
        let said = newItemMoveSaid
        let ended = waitUntil(60) { !back.exists || said.exists }
        if said.exists {
            dumpTree(app, as: "move-or-copy-not-done")
            XCTFail("the \(doing) into the vault \(vault) was not done; \(newFeatureOnShow(said))", file: file, line: line)
            return nil
        }
        if !ended {
            dumpTree(app, as: "move-or-copy-choices-stayed")
            XCTFail("the item's choices of another vault still stood 60 s after the \(doing) press; \(newFeatureOnShow(back))", file: file, line: line)
            return nil
        }
        return vaultId
    }

    /// On an item's page with its choices of another vault open: the id of the personal vault among the vaults offered,
    /// told as the one whose Copy press stands and whose line for a shared vault does not (that line stands before the
    /// press); nil after a failure.
    func newPersonalMoveTarget(file: StaticString = #filePath, line: UInt = #line) -> String? {
        let prefix = "vault.item.move.to."
        let names = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", prefix, ".name"))
        if !waitUntil(30, { names.firstMatch.exists }) {
            dumpTree(app, as: "no-move-target")
            XCTFail("the item's choices offered no vault to go to within 30 s; \(newFeatureOnShow(element("vault.item.move.none")))", file: file, line: line)
            return nil
        }
        var ids: [String] = []
        for row in names.allElementsBoundByIndex.prefix(60) where !ids.contains(row.identifier) {
            ids.append(row.identifier)
        }
        for id in ids {
            let root = String(id.dropLast(".name".count))
            let vaultId = String(root.dropFirst(prefix.count))
            if vaultId.isEmpty { continue }
            if element(root + ".copy").exists && !element(root + ".shared").exists { return vaultId }
        }
        dumpTree(app, as: "no-personal-move-target")
        XCTFail("none of the vaults offered to go to (\(ids.joined(separator: ", "))) is the personal vault; \(newFeatureOnShow())", file: file, line: line)
        return nil
    }

    /// From the open vault list: its Settings press, and Settings, told by its title. Where [atResumedTwoStepCard] is
    /// true, the caller expects Settings to open at the two-step card's page instead, and only that page is taken: see
    /// expectNewResumedTwoStepCard.
    func openNewSettingsPage(atResumedTwoStepCard: Bool = false, file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewVaultListFor("the Settings press", file: file, line: line) { return }
        guard endNewSearchFor(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line) else { return }
        if !expectNewFeatureRow(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line) { return }
        pressNew(newVaultSettingsPress, "the vault list's Settings press", file: file, line: line)
        if atResumedTwoStepCard {
            expectNewResumedTwoStepCard(file: file, line: line)
            return
        }
        let title = newSettingsTitle
        if waitUntil(30, { title.exists }) { return }
        dumpTree(app, as: "missing-the-title-of-Settings")
        let shown = newFeatureOnShow(title)
        // Whether the press was alive: what it reads as enabled, and whether one more press opens Settings. The case
        // fails either way, as the first press did not open it.
        let press = newVaultSettingsPress
        var enabled = "unread, as the press is not there"
        if press.exists, let state = try? press.snapshot() {
            enabled = state.isEnabled ? "yes" : "no"
        }
        var second = "not tried, as the press could not be brought where it can be tapped"
        if reachNewRow(press) {
            tapWhereItIs(press, in: app)
            second = waitUntil(5, { title.exists }) ? "yes" : "no"
        }
        XCTFail("the title of Settings did not stand within 30 s; the Settings press reads enabled: \(enabled); a second press opened Settings: \(second); \(shown)", file: file, line: line)
    }

    /// Just after the vault list's Settings press, where a two-step setup was under way when the app locked: the two-step
    /// card's page, told by its Back and its line of state, as openNewTwoStepCard reads a card that already stands, with
    /// Settings' own title gone. After the unlock the app puts such a setup back on its confirm step, so Settings opens at
    /// that page and not at its own rows. Nothing else is taken, neither Settings' own rows nor another card's page: where
    /// the page does not stand within 30 s, the test fails at the caller's line with the tree kept, and nothing more is
    /// pressed or dragged. False after a failure.
    @discardableResult
    func expectNewResumedTwoStepCard(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let back = newTwoStepBack
        let state = newTwoStepState
        let title = newSettingsTitle
        if waitUntil(30, { back.exists && state.exists && !title.exists }) { return true }
        dumpTree(app, as: "no-resumed-two-step-card")
        XCTFail("Settings did not open at the two-step card's page with its state within 30 s of the vault list's Settings press, where the app puts a setup under way before the lock back on its confirm step; \(newFeatureOnShow(state))", file: file, line: line)
        return false
    }

    /// From Settings: its way back, and the vault list.
    func leaveNewSettingsPage(file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewFeatureRow(newSettingsBack, "the way back of Settings", file: file, line: line) { return }
        pressNew(newSettingsBack, "the way back of Settings", file: file, line: line)
        if !waitUntil(30, { !self.newSettingsTitle.exists && self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "settings-not-left")
            XCTFail("the vault list did not come within 30 s of the way back of Settings; \(newFeatureOnShow())", file: file, line: line)
        }
    }

    /// In Settings: the two-step card's page, by Settings' press of it where Settings' own page stands, with the rows of
    /// its state: the setup's key or the line that it ran out, or the press that turns it on, or the one that turns it
    /// off. False after a failure.
    func openNewTwoStepCard(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let open = newTwoStepOpen
        let state = newTwoStepState
        if !waitUntil(30, { open.exists || state.exists }) {
            dumpTree(app, as: "no-two-step-card")
            XCTFail("Settings drew neither the two-step card's open press nor its state within 30 s; \(newFeatureOnShow(open))", file: file, line: line)
            return false
        }
        if !state.exists {
            pressNew(open, "the two-step card's open press", file: file, line: line)
            if !waitUntil(60, { state.exists }) {
                dumpTree(app, as: "two-step-card-not-opened")
                XCTFail("the two-step card did not open within 60 s of its open press; \(newFeatureOnShow(state))", file: file, line: line)
                return false
            }
        }
        let rows = waitUntil(30) {
            self.newTwoStepKey.exists || self.newTwoStepKeyGone.exists || self.newTwoStepTurnOnField.exists || self.newTwoStepTurnOff.exists
        }
        if !rows {
            dumpTree(app, as: "two-step-card-no-rows")
            XCTFail("the open two-step card drew neither a setup's key nor the press that turns it on or off within 30 s; \(newFeatureOnShow(state))", file: file, line: line)
            return false
        }
        return true
    }

    /// On the open two-step card, while two-step sign-in is off with no setup under way: the account's password typed
    /// into its field and the Turn on press, and the setup's key then shown, without its spaces; nil after a failure. The
    /// field and the press are waited for to stand before anything is typed, and the press is pressed only after the
    /// typing, as it is drawn off while the field is empty.
    func startNewTwoStep(file: StaticString = #filePath, line: UInt = #line) -> String? {
        if newTwoStepTurnOff.exists {
            dumpTree(app, as: "two-step-already-on")
            XCTFail("two-step sign-in was already on before the setup, so an earlier run left the account with it on; \(newFeatureOnShow(newTwoStepTurnOff))", file: file, line: line)
            return nil
        }
        if newTwoStepKey.exists || newTwoStepKeyGone.exists {
            dumpTree(app, as: "two-step-setup-already-there")
            XCTFail("a setup already stood on the two-step card before Turn on was pressed; \(newFeatureOnShow(newTwoStepKey))", file: file, line: line)
            return nil
        }
        let field = newTwoStepTurnOnField
        let press = newTwoStepTurnOn
        if !waitUntil(30, { field.exists && press.exists }) {
            dumpTree(app, as: "no-two-step-turn-on")
            XCTFail("the two-step card's password field and Turn on press did not both stand within 30 s; \(newFeatureOnShow(field))", file: file, line: line)
            return nil
        }
        if !reachNewRow(field) {
            print("feature: the two-step card's password field could not be brought where it can be tapped; typing is tried as it stands")
        }
        clearField(field)
        enter(Fixture.password, into: field, what: "the two-step card's password field", file: file, line: line)
        pressNew(press, "the two-step card's Turn on press", file: file, line: line)
        return readNewTwoStepKey(afterATrip: false, file: file, line: line)
    }

    /// On the open two-step card while a setup is under way: the key it shows, with only its letters and digits kept,
    /// once that key and the setup's code field and Verify press stand; nil after a failure. [afterATrip] names, in a
    /// failure's message, whether the key was looked for after Settings was left and opened again or after Turn on.
    func readNewTwoStepKey(afterATrip: Bool, file: StaticString = #filePath, line: UInt = #line) -> String? {
        let when = afterATrip ? "after Settings was left and opened again" : "after Turn on"
        if afterATrip && !openNewTwoStepCard(file: file, line: line) { return nil }
        let key = newTwoStepKey
        if !waitUntil(60, { key.exists || self.newTwoStepKeyGone.exists }) || !key.exists {
            dumpTree(app, as: "no-two-step-key")
            XCTFail("the two-step card showed no setup's key within 60 s \(when); \(newFeatureOnShow(key))", file: file, line: line)
            return nil
        }
        let text = String(key.label.filter { $0.isLetter || $0.isNumber })
        if text.isEmpty || Authenticator.code(base32: text) == nil {
            dumpTree(app, as: "two-step-key-not-base32")
            XCTFail("the setup's key \(when) reads \(key.label), which is not a base32 key; \(newFeatureOnShow(key))", file: file, line: line)
            return nil
        }
        if !expectNewFeatureRow(newTwoStepVerifyField, "the two-step card's code field \(when)", file: file, line: line) { return nil }
        if !expectNewFeatureRow(newTwoStepVerify, "the two-step card's Verify press \(when)", file: file, line: line) { return nil }
        // From here a Verify may turn two-step sign-in on: the key is recorded for a later test until it is seen off.
        TwoStepLeftOn.note(text)
        return text
    }

    /// On the open two-step card while the setup of the key [key] is under way: the code an authenticator app makes from
    /// that key at this time typed into the code field, the Verify press, and the press that turns two-step sign-in off
    /// then shown, as it is while two-step sign-in is on. The press and the field are brought where they can be tapped
    /// first, and the code is made only then, so the time they take is not taken from the code's 30 seconds. A code in
    /// the last seconds of its 30 may expire on the way, so the next one is waited for. The press is pressed only after
    /// the typing, as it is drawn off while the field is empty. False after a failure.
    func confirmNewTwoStep(key: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let field = newTwoStepVerifyField
        let press = newTwoStepVerify
        if !waitUntil(30, { field.exists && press.exists }) {
            dumpTree(app, as: "no-two-step-verify")
            XCTFail("the two-step card's code field and Verify press did not both stand within 30 s; \(newFeatureOnShow(field))", file: file, line: line)
            return false
        }
        if !reachNewRow(press) {
            print("feature: the two-step card's Verify press could not be brought where it can be tapped before the code was made")
        }
        if !reachNewRow(field) {
            print("feature: the two-step card's code field could not be brought where it can be tapped; typing is tried as it stands")
        }
        // The code is made at the start of a fresh 30-second step: on a slow machine the typing and the press take most
        // of a minute, and a code made late in its step would reach the server after the last step it is taken in.
        Thread.sleep(forTimeInterval: Double(Authenticator.secondsLeft + 1))
        guard let code = Authenticator.code(base32: key) else {
            XCTFail("no code can be made from the setup's key \(key); \(newFeatureOnShow(newTwoStepKey))", file: file, line: line)
            return false
        }
        clearField(field)
        enter(code, into: field, what: "the two-step card's code field", file: file, line: line)
        pressNew(press, "the two-step card's Verify press", file: file, line: line)
        let off = newTwoStepTurnOff
        if waitUntil(60, { off.exists }) { return true }
        dumpTree(app, as: "two-step-not-on")
        XCTFail("two-step sign-in did not turn on within 60 s of the Verify press with the code \(code); \(newFeatureOnShow(off))", file: file, line: line)
        return false
    }

    /// On the open two-step card while two-step sign-in is on: the account's password and the code made from [key] in
    /// the next 30 seconds (a code is taken once, so the one a Verify took is not used again) typed into their fields,
    /// the Turn off press, and the password field of Turn on then shown, as it is while two-step sign-in is off. Tried
    /// twice at most, each time with a code of its own; false after a failure. The press is pressed only after the
    /// typing, as it is drawn off while either field is empty.
    @discardableResult
    func turnNewTwoStepOff(key: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let field = newTwoStepOffPasswordField
        let codeField = newTwoStepOffCodeField
        let press = newTwoStepTurnOff
        let offRow = newTwoStepTurnOnField
        for attempt in 1...2 {
            if !waitUntil(30, { field.exists && codeField.exists && press.exists }) {
                dumpTree(app, as: "no-two-step-turn-off")
                XCTFail("the two-step card's password field, code field and Turn off press did not all stand within 30 s; \(newFeatureOnShow(press))", file: file, line: line)
                return false
            }
            if !reachNewRow(field) {
                print("feature: the two-step card's password field could not be brought where it can be tapped; typing is tried as it stands")
            }
            clearField(field)
            enter(Fixture.password, into: field, what: "the two-step card's password field of Turn off", file: file, line: line)
            if !reachNewRow(codeField) {
                print("feature: the two-step card's code field could not be brought where it can be tapped; typing is tried as it stands")
            }
            clearField(codeField)
            // The code is made only now, at the start of a fresh step, after the password is typed: made before the
            // slow typing, it was too old for the server when the press came.
            Thread.sleep(forTimeInterval: Double(Authenticator.secondsLeft + 1))
            guard let code = Authenticator.code(base32: key) else {
                XCTFail("no code can be made from the setup's key \(key); \(newFeatureOnShow())", file: file, line: line)
                return false
            }
            enter(code, into: codeField, what: "the two-step card's code field of Turn off", file: file, line: line)
            pressNew(press, "the two-step card's Turn off press", file: file, line: line)
            if waitUntil(60, { offRow.exists }) {
                TwoStepLeftOn.clear()
                return true
            }
            print("feature: two-step sign-in was still on 60 s after Turn off, try \(attempt) of 2; \(newFeatureOnShow(newTwoStepSaid))")
        }
        dumpTree(app, as: "two-step-not-off")
        XCTFail("two-step sign-in did not turn off at two codes in turn; \(newFeatureOnShow(newTwoStepSaid))", file: file, line: line)
        return false
    }

    /// At the end of a test that pressed the two-step card's Verify and did not see its Turn off end: from whatever is on
    /// show, Settings and the two-step card, and Turn off with the key [key] where two-step sign-in is on, so that the
    /// account all tests share is not left asking for a code. Every step is tried whatever the one before came to; each
    /// failure is said, and what is left behind is printed to the test log with a line that starts with feature:.
    func restoreNewTwoStepOff(key: String) {
        continueAfterFailure = true
        print("feature: the test ended with two-step sign-in possibly on; it is turned off here")
        if app.state != .runningForeground { launchNewScreens() }
        if !newSettingsTitle.exists && !newTwoStepState.exists {
            reachNewVault(relaunchExpected: "the clean-up after a test cut short starts from whatever that test left on show")
            openNewSettingsPage()
        }
        if !openNewTwoStepCard() {
            print("feature: the two-step card could not be opened; two-step sign-in may be left on, with the key \(key)")
            return
        }
        // A Verify the server took but answered as unreachable leaves the card showing the setup's key while the account
        // is on: the card is closed and opened again, and only what it then shows is judged.
        if !newTwoStepTurnOff.exists && !reopenNewTwoStepCard() {
            print("feature: the two-step card could not be closed and opened again, so whether two-step sign-in is on cannot be told; it may be left on, with the key \(key)")
            return
        }
        if !newTwoStepTurnOff.exists {
            // Off is told only by the rows the card draws while it is off with no setup under way: the field of Turn on.
            // A setup's key or its expired line on the card opened again leaves the account's state untold.
            if newTwoStepTurnOnField.exists {
                TwoStepLeftOn.clear()
                print("feature: two-step sign-in is off on the card opened again; nothing is left to turn off")
            } else {
                print("feature: the card opened again still shows a setup under way, so whether two-step sign-in is on cannot be told; it may be left on, with the key \(key)")
            }
            return
        }
        if turnNewTwoStepOff(key: key) {
            print("feature: two-step sign-in was turned off at the end of the test")
        } else {
            print("feature: two-step sign-in could not be turned off; the account is left asking for a code made from the key \(key)")
        }
    }

    /// Before every test ([UITestCase.setUp]): where an earlier test left the record of a two-step setup
    /// ([TwoStepLeftOn]), two-step sign-in is turned off first, so that no test depends on an earlier test's tear-down,
    /// which XCTest does not run for a test it stops at its time cap. This is tried once per record: the record is
    /// dropped whatever came of it, so a state that cannot be turned off fails only the tests that then meet the
    /// sign-in's code step ([answerNewSignInCode]), each at once and naming the cause, and never every later test here.
    func turnTwoStepOffWhereAnEarlierTestLeftItOn() {
        guard let key = TwoStepLeftOn.key else { return }
        print("feature: an earlier test left the record of a two-step setup; two-step sign-in is turned off before this test")
        restoreNewTwoStepOff(key: key)
        continueAfterFailure = false
        app.terminate()
        if TwoStepLeftOn.key != nil {
            TwoStepLeftOn.clear()
            print("feature: two-step sign-in was not seen off before this test; the record is dropped, and a sign-in that meets the code step fails at once")
        }
    }

    /// In Settings with the two-step card open: the card's page left by its Back, then opened again by Settings' press of
    /// it, so that its rows are drawn anew rather than kept from the answer before. False after a failure, which says what
    /// the screen showed.
    func reopenNewTwoStepCard(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let back = newTwoStepBack
        let open = newTwoStepOpen
        let state = newTwoStepState
        if !expectNewFeatureRow(back, "the Back of the two-step card's page", file: file, line: line) { return false }
        pressNew(back, "the Back of the two-step card's page", file: file, line: line)
        if !waitUntil(30, { open.exists && !state.exists }) {
            dumpTree(app, as: "two-step-card-not-closed")
            XCTFail("the two-step card's page did not go within 30 s of its Back; \(newFeatureOnShow(state))", file: file, line: line)
            return false
        }
        return openNewTwoStepCard(file: file, line: line)
    }
}

/// The key of a two-step setup that may have left two-step sign-in on for the account all tests share. It is kept in a
/// file from the moment a setup shows its key ([readNewTwoStepKey]) until two-step sign-in is seen off, outside out/: in
/// UITEST_STATE_DIR, a folder the runs of one job share and that is never uploaded, else in this runner's temporary
/// folder. XCTest runs no tear-down for a test it stops at its time cap, so this file, not a tear-down, is how a later
/// test learns that the account may ask for a code ([turnTwoStepOffWhereAnEarlierTestLeftItOn]).
enum TwoStepLeftOn {
    private static var file: URL {
        let folder: URL
        if let path = ProcessInfo.processInfo.environment["UITEST_STATE_DIR"], !path.isEmpty {
            folder = URL(fileURLWithPath: path, isDirectory: true)
        } else {
            folder = FileManager.default.temporaryDirectory
        }
        return folder.appendingPathComponent("two-step-left-on.key")
    }

    /// The recorded key, or nil where none is recorded.
    static var key: String? {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        let key = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return key.isEmpty ? nil : key
    }

    /// Records [key]. A failure to write is printed, never failed: the test that set it up still turns it off at its end.
    static func note(_ key: String) {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try key.write(to: file, atomically: true, encoding: .utf8)
        } catch {
            print("feature: the two-step setup's key could not be recorded for a later test (\(error)); a test stopped at its time cap would leave it untold")
        }
    }

    /// Two-step sign-in was seen off: nothing is left to tell.
    static func clear() {
        try? FileManager.default.removeItem(at: file)
    }
}

/// What another device or another account did, as the new screens show it after a sync: the vault list's sync press,
/// the notices the list draws of shared vaults that left or came back, the account's shared vaults on the page of shared
/// vaults, and a vault the list chooses by its name. A notice's id carries the notice's own id, which the test does not
/// know, so a notice is told by the prefix of its id and a text its line holds. Each helper's failure says what the
/// screen showed: the screen, the row it waited for where that row stands, the sync's lines and the notices that stand.
extension UITestCase {
    /// The vault list's sync press: drawn off while the engine or the content is busy, or a sync runs.
    var newSyncNowPress: XCUIElement { element("vault.syncNow") }
    /// The engine's answer where the last sync of the press was not done.
    var newSyncNowSaid: XCUIElement { element("vault.syncNow.said") }
    /// What the content's state says of its sync.
    var newVaultSyncLine: XCUIElement { element("vault.sync") }
    var newVaultErrorLine: XCUIElement { element("vault.error") }
    /// The first part of the id of a notice of the vault list; its Close carries the notice's id and ends with .close.
    var newVaultNoticePrefix: String { "vault.notice." }

    /// What is on show, for the failure of a step of what another side did: what a vault's features say, then the sync
    /// press's state, the sync's lines and every notice that stands on the vault list, with what each reads.
    func newOtherSideOnShow(_ waited: XCUIElement? = nil) -> String {
        var parts = [newFeatureOnShow(waited)]
        let press = newSyncNowPress
        if press.exists { parts.append(press.isEnabled ? "the sync press stands enabled" : "the sync press stands drawn off") }
        let lines: [(String, XCUIElement)] = [
            ("the sync line", newVaultSyncLine),
            ("the answer said at the sync press", newSyncNowSaid),
            ("the vault list's error", newVaultErrorLine),
        ]
        for (what, row) in lines where row.exists {
            parts.append(what + " reads: " + row.label)
        }
        let notices = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND NOT (identifier ENDSWITH %@)",
            newVaultNoticePrefix, ".close"
        ))
        for row in notices.allElementsBoundByIndex.prefix(10) {
            parts.append("the notice " + row.identifier + " reads: " + row.label)
        }
        return parts.joined(separator: "; ")
    }

    /// On the vault list: its sync press, once it is enabled, and the end of the sync it started, told by the press
    /// enabled again. False where the press stayed drawn off (the test then fails) or where the sync was not done (the
    /// engine's answer is printed to the test log with a line that starts with otherSide:, and a later look says it).
    @discardableResult
    func syncNewVaultNow(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if !expectNewVaultListFor("the sync press", file: file, line: line) { return false }
        let press = newSyncNowPress
        guard endNewSearchFor(press, "the vault list's sync press", file: file, line: line) else { return false }
        if !expectNewFeatureRow(press, "the vault list's sync press", file: file, line: line) { return false }
        // The press sends no input: it is drawn off only while the engine is busy or a sync runs, its own sync too.
        if !waitUntil(120, { press.exists && press.isEnabled }) {
            dumpTree(app, as: "sync-press-off-before")
            XCTFail("the vault list's sync press stayed drawn off for 120 s before it could be pressed; \(newOtherSideOnShow(press))", file: file, line: line)
            return false
        }
        pressNew(press, "the vault list's sync press", file: file, line: line)
        // The press is drawn off while the sync it started runs; a sync that ends at once may never be seen drawn off.
        waitUntil(5) { !press.exists || !press.isEnabled }
        if !waitUntil(180, { press.exists && press.isEnabled }) {
            dumpTree(app, as: "sync-press-off-after")
            XCTFail("the vault list's sync press stayed drawn off for 180 s after it was pressed, so the sync did not end; \(newOtherSideOnShow(press))", file: file, line: line)
            return false
        }
        let said = newSyncNowSaid
        if said.exists {
            print("otherSide: the sync of the press was not done: " + said.label)
            return false
        }
        return true
    }

    /// On the vault list: the id of a notice whose line holds [text], other than the notice of the id [other]; nil where
    /// none stands. It looks once and fails nothing.
    func newVaultNoticeId(holding text: String, otherThan other: String? = nil) -> String? {
        let prefix = newVaultNoticePrefix
        let rows = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND NOT (identifier ENDSWITH %@) AND label CONTAINS %@",
            prefix, ".close", text
        ))
        for row in rows.allElementsBoundByIndex.prefix(20) {
            let id = row.identifier
            if id.count > prefix.count && id != other { return id }
        }
        return nil
    }

    /// On the vault list: a sync, then a look of 15 s for a notice whose line holds [text], other than the notice of the
    /// id [other], [syncs] times at most; the notice's id, or nil after a failure, which says [what] did not stand.
    func syncNewUntilVaultNotice(holding text: String, otherThan other: String?, _ what: String, syncs: Int = 6, file: StaticString = #filePath, line: UInt = #line) -> String? {
        for round in 1...max(1, syncs) {
            syncNewVaultNow(file: file, line: line)
            if !expectNewVaultListFor(what, file: file, line: line) { return nil }
            var found: String?
            let stood = waitUntil(15) {
                found = self.newVaultNoticeId(holding: text, otherThan: other)
                return found != nil
            }
            if stood, let id = found { return id }
            print("otherSide: \(what) did not stand after sync \(round) of \(syncs)")
        }
        dumpTree(app, as: "no-vault-notice")
        XCTFail("\(what) did not stand on the vault list after \(syncs) syncs; \(newOtherSideOnShow())", file: file, line: line)
        return nil
    }

    /// On the vault list: the Close of the notice of the id [id] ([what]), and that notice and its Close then gone.
    func closeNewVaultNotice(id: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        if !expectNewVaultListFor("the Close of \(what)", file: file, line: line) { return }
        let row = element(id)
        let close = element(id + ".close")
        if !expectNewFeatureRow(close, "the Close of \(what)", file: file, line: line) { return }
        pressNew(close, "the Close of \(what)", file: file, line: line)
        if !waitUntil(30, { !row.exists && !close.exists }) {
            dumpTree(app, as: "vault-notice-not-closed")
            XCTFail("\(what) still stood 30 s after its Close was pressed; \(newOtherSideOnShow(row))", file: file, line: line)
        }
    }

    /// From the vault list: a sync, then the page of shared vaults, where the vault named [name] ([what]) is looked for
    /// 20 s by the row that shows its name, then the way back, [syncs] times at most, until that vault stands there and
    /// is not marked deleted. The root of that vault's rows on the page, or nil after a failure.
    @discardableResult
    func syncNewUntilSharedVault(named name: String, _ what: String, syncs: Int = 6, file: StaticString = #filePath, line: UInt = #line) -> String? {
        var seen = "it was not looked for"
        for round in 1...max(1, syncs) {
            syncNewVaultNow(file: file, line: line)
            openNewSharing(file: file, line: line)
            // The vault's one entry: its name, then its role line.
            let row = app.descendants(matching: .any).matching(NSPredicate(
                format: "identifier BEGINSWITH %@ AND identifier CONTAINS %@ AND label BEGINSWITH %@",
                "vault.sharing.vault.", ".name.", name + ", "
            )).firstMatch
            if waitUntil(20, { row.exists }) {
                let root = row.identifier.components(separatedBy: ".name.").first ?? ""
                let deleted = element(root + ".deleted")
                if !deleted.exists {
                    leaveNewSharing(file: file, line: line)
                    return root
                }
                seen = "it stood marked deleted, with the line: " + deleted.label
            } else {
                seen = "it did not stand; " + newOtherSideOnShow(row)
            }
            print("otherSide: \(what) after sync \(round) of \(syncs): \(seen)")
            leaveNewSharing(file: file, line: line)
        }
        dumpTree(app, as: "shared-vault-not-shown")
        XCTFail("\(what), named \(name), did not stand among the shared vaults unmarked as deleted after \(syncs) syncs; at the last look \(seen); now \(newOtherSideOnShow())", file: file, line: line)
        return nil
    }

    /// On the vault list: the id of the vault named [name] among the Sort and filter menu's choices of a vault, the menu
    /// opened for the look and closed again by a tap outside it; nil where no choice shows that name, or where the menu
    /// offers no choice of a vault (the account holds one vault). A closed vault's choice carries its closed line as a
    /// second line, which its label may hold after the name.
    func newListVaultChoiceId(named name: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        if !expectNewVaultListFor("the vault list's choices of a vault", file: file, line: line) { return nil }
        if !newListAllVaults.exists {
            if !newListVaultPress.exists { return nil }
            pressNew(newListVaultPress, "the vault list's Sort and filter press", file: file, line: line)
            if !waitUntil(5, { self.newListAllVaults.exists }) {
                closeNewBarMenu(file: file, line: line)
                return nil
            }
        }
        let prefix = newListVaultChoicePrefix
        let choice = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND (label == %@ OR label BEGINSWITH %@)",
            prefix, name, name + ", "
        )).firstMatch
        let id = choice.exists ? String(choice.identifier.dropFirst(prefix.count)) : ""
        closeNewBarMenu(file: file, line: line)
        return id.isEmpty ? nil : id
    }

    /// From the vault list: a sync, then the vault named [vault] chosen among the list's choices once it is one of them,
    /// and the item named [item] ([what]) looked for 15 s in that vault's list, [syncs] times at most. The vault's id,
    /// with the list listing that vault, or nil after a failure.
    func syncNewUntilListedInVault(named vault: String, item: String, _ what: String, syncs: Int = 6, file: StaticString = #filePath, line: UInt = #line) -> String? {
        var vaultId = ""
        for round in 1...max(1, syncs) {
            syncNewVaultNow(file: file, line: line)
            if vaultId.isEmpty, let found = newListVaultChoiceId(named: vault, file: file, line: line) {
                vaultId = found
                chooseNewListVault(id: vaultId, "the vault \(vault)", file: file, line: line)
            }
            if !vaultId.isEmpty && newVaultListShows(item, listed: true, timeout: 15, file: file, line: line) { return vaultId }
            print("otherSide: \(what) not listed after sync \(round) of \(syncs); the vault \(vault) \(vaultId.isEmpty ? "is not among the list's choices" : "is chosen")")
        }
        dumpTree(app, as: "not-listed-in-vault")
        let chosen = vaultId.isEmpty ? "the vault \(vault) never stood among the vault list's choices" : "the vault \(vault) was chosen"
        XCTFail("\(what), named \(item), did not stand in the vault \(vault) after \(syncs) syncs: \(chosen); \(newOtherSideOnShow(newVaultEntry(named: item)))", file: file, line: line)
        return nil
    }

    /// From the open vault list: the list searched for [name], the item named [name] opened by its entry, and its id read
    /// off its page's press of a move or copy (the one row of the page whose id begins so while the choices are closed);
    /// nil after a failure, which also says that press did not stand.
    func openNewEntryByItsMovePress(named name: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        if !newVaultListShows(name, listed: true, file: file, line: line) {
            XCTFail("the item \(name) is not in the vault list to be opened; \(newOtherSideOnShow(newVaultEntry(named: name)))", file: file, line: line)
            return nil
        }
        let entry = newVaultEntry(named: name)
        if !reachNewEntry(entry) {
            print("otherSide: the vault list's entry of \(name) could not be brought where it can be tapped; the press is tried as it stands")
        }
        pressNew(entry, "the vault list's entry of \(name)", file: file, line: line)
        expectNewScreen(.itemPage, timeout: 30, file: file, line: line)
        let prefix = "vault.item.move."
        let press = newElement(beginningWith: prefix)
        if !waitUntil(30, { press.exists }) {
            dumpTree(app, as: "no-item-move-press")
            XCTFail("the page of \(name) drew no press of a move or copy within 30 s; \(newOtherSideOnShow(press))", file: file, line: line)
            return nil
        }
        let id = String(press.identifier.dropFirst(prefix.count))
        if id.isEmpty || id.hasPrefix("to.") || ["back", "none", "said"].contains(id) {
            dumpTree(app, as: "item-move-press-no-id")
            XCTFail("the press of a move or copy of \(name) has the id \(press.identifier), which holds no item's id; \(newOtherSideOnShow(press))", file: file, line: line)
            return nil
        }
        return id
    }
}
