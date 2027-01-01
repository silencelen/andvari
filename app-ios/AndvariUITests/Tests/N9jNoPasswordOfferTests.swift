import XCTest

/// iOS's own offer to keep a password just typed (the Passwords app's) does not come after andvari takes one: after a
/// fresh sign-in, after the master password typed to turn two-step sign-in off, after a new login is saved and after that
/// login is saved again with a new password typed into its editor, and after a backup export is saved with a passphrase.
/// Every wait of these tests answers the system's alerts, that offer among them, so a wait would hide it: from the moment
/// each case counts from, the offer is looked for every 0.3 s for 8 s, with nothing in between that waits. An offer seen
/// fails the case, saying after what and after how many seconds it came, and is then answered so that the case goes on
/// and leaves the account as it found it; where none came, a line that starts with N9j: says so in the test log.
///
/// Nor does the bar over the keyboard offer a stored password or a one-time code over a field that takes a secret (the
/// lock screen's master password, a new login's password in its editor, the app's own ask for the master password and
/// the export's passphrase). Each field is given the keyboard and the bar is read for a few seconds; a line that starts
/// with N9j: says what it held, and a picture of the screen is kept under the field's name. And a username that is not
/// an email is saved exactly as it was typed. Each test starts the app anew and ends on the vault list.
///
/// andvari is off as the phone's AutoFill provider in every test of this class: where it is on, it is turned off first, so
/// that the class always meets the same settings, whatever ran before it.
final class N9jNoPasswordOfferTests: UITestCase {
    /// How long each case looks for the offer, from the moment it counts from.
    private let watchSeconds: TimeInterval = 8

    /// The key of a two-step setup whose Verify was pressed and whose turning off has not ended: the account all tests
    /// share must not be left asking for a code, so the end of the test turns it off where the test could not.
    private var twoStepKeyLeftOn: String?

    override func setUp() {
        super.setUp()
        setNewAutoFillProvider(on: false)
    }

    override func tearDown() {
        if let key = twoStepKeyLeftOn {
            twoStepKeyLeftOn = nil
            restoreNewTwoStepOff(key: key)
        }
        super.tearDown()
    }

    /// No offer after a fresh sign-in (not an unlock), counted from the moment the sign-in screen goes.
    func test01_NoOfferToKeepAPasswordAfterAFreshSignIn() {
        launchNewScreens()
        step("first-screen") {
            // Signed out where the app is signed in, so that the way to the vault list goes through the sign-in.
            reachNewFirstRun()
        }
        step("signed-in") {
            var watched = false
            reachNewVault(afterSignIn: {
                watched = true
                self.watchForOffer(after: "a fresh sign-in", since: Date())
            })
            XCTAssertTrue(watched, "the way to the vault list met no sign-in screen, so no fresh sign-in was watched; on show: \(newScreenOnShow())")
        }
    }

    /// No offer after the master password is typed to turn two-step sign-in off, counted from the Turn off press. Two-step
    /// sign-in is set up and turned on first, and it is off again at the end.
    func test02_NoOfferToKeepAPasswordAfterTwoStepIsTurnedOff() {
        var key = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("two-step-on") {
            openNewSettingsPage()
            if !openNewTwoStepCard() { return }
            guard let shown = startNewTwoStep() else { return }
            key = shown
            twoStepKeyLeftOn = key
            if !confirmNewTwoStep(key: key) { return }
        }
        if key.isEmpty { return }
        step("turned-off") {
            if turnTwoStepOffWatched(key: key) {
                twoStepKeyLeftOn = nil
            }
            XCTAssertTrue(newTwoStepTurnOnField.exists, "two-step sign-in did not turn off; \(newFeatureOnShow(newTwoStepTurnOn))")
        }
        step("back-to-list") {
            if !expectNewFeatureRow(newTwoStepBack, "the Back of the two-step card's page") { return }
            pressNew(newTwoStepBack, "the Back of the two-step card's page")
            if !waitUntil(30, { self.newTwoStepOpen.exists && !self.newTwoStepState.exists }) {
                dumpTree(app, as: "two-step-card-not-closed")
                XCTFail("the two-step card's page did not go within 30 s of its Back; \(newFeatureOnShow(newTwoStepState))")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// No offer after a new login is saved, counted from its Save press, nor after that login is saved again with a new
    /// password typed into its editor, counted from the editor's Save press.
    func test03_NoOfferToKeepAPasswordAfterALoginIsSavedNewAndWithANewPassword() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "No Offer " + stamp
        let first = "Nf5-" + stamp + "-gT2k"
        let changed = "Ch8-" + stamp + "-wZ4r"
        var itemId = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("new-login-saved") {
            saveNewLoginWatched(named: name, user: "nora", typed: first)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("edited-login-saved") {
            guard let opened = openNewEntry(named: name) else { return }
            itemId = opened
            guard let root = openNewItemEditor(itemId: itemId) else { return }
            // The editor's field of a password the login holds stands empty; a password typed there replaces it.
            let field = element(root + ".password")
            reachNewRow(field)
            clearField(field)
            enter(changed, into: field, what: "the editor's password field")
            pressNew(element(root + ".save"), "the editor's save press")
            watchForOffer(after: "the save press of a login whose password was changed in its editor", since: Date())
            let said = element(root + ".said")
            let closed = waitUntil(30) { self.currentNewScreen() == .itemPage || said.exists }
            if said.exists {
                dumpTree(app, as: "edit-not-saved")
                XCTFail("the editor's save was not done; \(newItemLifeOnShow(said))")
                return
            }
            XCTAssertTrue(closed, "the item's page did not come back within 30 s of the editor's save; \(newItemLifeOnShow())")
        }
        if itemId.isEmpty { return }
        step("new-password-kept") {
            guard let shown = revealNewItemPassword(itemId: itemId) else { return }
            XCTAssertEqual(shown, changed, "the login's page does not show the password typed into its editor; \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// No offer after a backup export is saved with a passphrase: counted from the export's Save press, through the
    /// system's sheet to save the file (cancelled, as the file is not what the case is about) until 8 s after that sheet
    /// went; then again for 8 s from the press that closes the export, as its passphrase fields leave the screen.
    func test04_NoOfferToKeepAPasswordAfterABackupIsSavedWithAPassphrase() {
        let phrase = "Bk6-" + newRunStamp() + "-wQ3n-Zr8d"
        let phraseField = element("vault.export.passphrase")
        var savedAt = Date()
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("export-open") {
            openNewSettingsPage()
            pressNew(element("vault.settings.backup.backup"), "the Settings press that exports a backup")
            // Every export asks for the master password as it opens.
            if !answerNewAsk(with: Fixture.password, at: "the export's opening", required: true, until: { false }) { return }
            expectNewFeatureRow(phraseField, "the export's passphrase field")
        }
        step("saved") {
            let again = element("vault.export.passphrase.again")
            reachNewRow(phraseField)
            clearField(phraseField)
            enter(phrase, into: phraseField, what: "the export's passphrase field")
            reachNewRow(again)
            clearField(again)
            enter(phrase, into: again, what: "the export's second passphrase field")
            pressNew(element("vault.export.save"), "the export's Save press")
            savedAt = Date()
            watchThroughFileSheet(since: savedAt)
        }
        step("export-closed") {
            // The press's own waits answer the system's alerts before its tap: one look first, with nothing that waits.
            offerUp(after: "the export's Save press", since: savedAt)
            pressNew(element("vault.export.cancel"), "the export's Cancel press")
            watchForOffer(after: "the press that closed the export with its passphrase fields", since: Date())
            if !waitUntil(30, { !phraseField.exists }) {
                dumpTree(app, as: "export-not-closed")
                XCTFail("the export still stood 30 s after its Cancel press; \(exportOnShow())")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// The bar over the keyboard of the master password offers no stored password and no one-time code: the lock
    /// screen's password field, the vault locked by the Lock press of Settings. The vault is then opened again with the
    /// master password.
    func test05_TheKeyboardBarOverTheMasterPasswordOffersNoPasswordAndNoCode() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("lock-screen-keys") {
            openNewSettingsPage()
            lockNewFromSettings()
            // A field under the system's Face ID sheet never takes the keyboard: the lock screen is let settle first.
            waitUntil(20) { self.newLockIsLive }
            readKeyboardBar(over: newLockPasswordField, "the lock screen's master password", picture: "lock-password")
        }
        step("vault-again") {
            reachNewVault()
        }
    }

    /// The bar over the keyboard of a login's password in its editor offers no stored password and no one-time code: the
    /// password field of a new login's editor, with nothing typed. The editor is then left unsaved.
    func test06_TheKeyboardBarOverALoginsPasswordInItsEditorOffersNoPasswordAndNoCode() {
        var root = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("editor-keys") {
            guard let opened = openNewLoginForm() else { return }
            root = opened
            readKeyboardBar(over: element(root + ".password"), "a new login's password in its editor", picture: "editor-password")
        }
        if root.isEmpty { return }
        step("back-to-list") {
            leaveNewEditor()
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// The bar over the keyboard offers no stored password and no one-time code over the app's own ask for the master
    /// password, which every export opens with, nor over the export's passphrase. The export is then closed unsaved.
    func test07_TheKeyboardBarOverTheAskAndTheExportPassphraseOffersNoPasswordAndNoCode() {
        let phraseField = element("vault.export.passphrase")
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("ask-keys") {
            openNewSettingsPage()
            pressNew(element("vault.settings.backup.backup"), "the Settings press that exports a backup")
            // The ask stands on purpose while its field has the keyboard; the next step answers it.
            holdAskWatch()
            defer { releaseAskWatch() }
            readKeyboardBar(over: newAskField, "the app's own ask for the master password", picture: "ask-password")
        }
        step("export-keys") {
            if !answerNewAsk(with: Fixture.password, at: "the export's opening", required: true, until: { false }) { return }
            if !expectNewFeatureRow(phraseField, "the export's passphrase field") { return }
            readKeyboardBar(over: phraseField, "the export's passphrase", picture: "export-passphrase")
        }
        step("export-closed") {
            pressNew(element("vault.export.cancel"), "the export's Cancel press")
            if !waitUntil(30, { !phraseField.exists }) {
                dumpTree(app, as: "export-not-closed")
                XCTFail("the export still stood 30 s after its Cancel press; \(exportOnShow())")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// A username that is not an email keeps what was typed: a new login saved with the username rowan-k, its Save press
    /// watched for the offer as a new login's is above, shows exactly that username on its page, with no correction,
    /// capital or suggestion put in its place.
    func test08_AUsernameThatIsNotAnEmailIsSavedAsTyped() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "Plain Username " + stamp
        let user = "rowan-k"
        let typed = "Rk7-" + stamp + "-pW3s"
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("new-login-saved") {
            saveNewLoginWatched(named: name, user: user, typed: typed)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("username-kept") {
            if openNewEntry(named: name) == nil { return }
            let shown = element("vault.item.username.value")
            require(shown, "the login page's username")
            XCTAssertEqual(shown.label, user, "the login's page does not show the username exactly as it was typed; \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    // MARK: - The watch

    /// One look for iOS's offer to keep a password, in the places systemSavePromptUp looks, with nothing that waits. Where
    /// it is up, the case fails, saying after [what] and how long after [start] it was seen, and the offer is answered so
    /// that the case goes on. True when it was up.
    @discardableResult
    private func offerUp(after what: String, since start: Date) -> Bool {
        guard systemSavePromptUp else { return false }
        let took = String(format: "%.1f", Date().timeIntervalSince(start))
        // The failure is kept and the case goes on, so that what the case changed is put back by its own steps.
        let before = continueAfterFailure
        continueAfterFailure = true
        XCTFail("iOS offered to keep a password \(took) s after \(what)")
        answerSystemAlerts()
        continueAfterFailure = before
        return true
    }

    /// The offer looked for every 0.3 s from [start] until [watchSeconds] later, with nothing that waits: every wait of
    /// these tests answers the system's alerts, and would answer the offer unseen. Where none came, one line that starts
    /// with N9j: says so in the test log.
    private func watchForOffer(after what: String, since start: Date) {
        let end = start.addingTimeInterval(watchSeconds)
        while true {
            if offerUp(after: what, since: start) { return }
            if Date() >= end { break }
            Thread.sleep(forTimeInterval: 0.3)
        }
        print("N9j: no offer to keep a password within \(Int(watchSeconds)) s after \(what)")
    }

    /// The typing of turnNewTwoStepOff and its Turn off press, the offer then watched for from the press before the end
    /// of Turn off is waited for. Tried twice at most, each time with a code of its own; true once two-step sign-in is off.
    private func turnTwoStepOffWatched(key: String) -> Bool {
        let field = newTwoStepOffPasswordField
        let codeField = newTwoStepOffCodeField
        let press = newTwoStepTurnOff
        for attempt in 1...2 {
            if !waitUntil(30, { field.exists && codeField.exists && press.exists }) {
                dumpTree(app, as: "no-two-step-turn-off")
                XCTFail("the two-step card's password field, code field and Turn off press did not all stand within 30 s; \(newFeatureOnShow(press))")
                return false
            }
            reachNewRow(field)
            clearField(field)
            enter(Fixture.password, into: field, what: "the two-step card's password field of Turn off")
            reachNewRow(codeField)
            clearField(codeField)
            // The code is made only now, at the start of a fresh step, so that the slow typing does not make it too old.
            Thread.sleep(forTimeInterval: Double(Authenticator.secondsLeft + 1))
            guard let code = Authenticator.code(base32: key) else {
                XCTFail("no code can be made from the setup's key \(key); \(newFeatureOnShow())")
                return false
            }
            enter(code, into: codeField, what: "the two-step card's code field of Turn off")
            pressNew(press, "the two-step card's Turn off press")
            watchForOffer(after: "the two-step Turn off press with the master password typed", since: Date())
            if waitUntil(60, { self.newTwoStepTurnOnField.exists }) {
                TwoStepLeftOn.clear()
                return true
            }
            print("feature: two-step sign-in was still on 60 s after Turn off, try \(attempt) of 2; \(newFeatureOnShow(newTwoStepSaid))")
        }
        dumpTree(app, as: "two-step-not-off")
        XCTFail("two-step sign-in did not turn off at two codes in turn; \(newFeatureOnShow(newTwoStepSaid))")
        return false
    }

    /// The typing of addNewLogin into a new login's editor and its Save press, the offer then watched for from the press
    /// before the editor's close is waited for.
    private func saveNewLoginWatched(named name: String, user: String, typed: String) {
        pressNewInMenu(of: element("vault.new"), "vault.new.login", words: "New login", "the New menu's New login")
        expectNewScreen(.itemEditor)
        let nameField = app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name")).firstMatch
        require(nameField, "the new login's name field")
        // Every id of the editor carries its number: the other fields and the save are found under the name's root.
        let root = String(nameField.identifier.dropLast(".name".count))
        let userField = element(root + ".username")
        let field = element(root + ".password")
        let save = element(root + ".save")
        if !waitUntil(20, { userField.exists && field.exists && save.exists }) {
            dumpTree(app, as: "new-login-fields-missing")
            XCTFail("the new login's username field, password field and save press did not all stand within 20 s; \(newItemLifeOnShow())")
            return
        }
        enter(name, into: nameField, what: "the new login's name field")
        enter(user, into: userField, what: "the new login's username field")
        reachNewRow(field)
        enter(typed, into: field, what: "the new login's password field")
        pressNew(save, "the new login's save press")
        watchForOffer(after: "the save press of a new login", since: Date())
        let said = element(root + ".said")
        let closed = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
        if said.exists {
            dumpTree(app, as: "new-login-not-saved")
            XCTFail("the new login was not saved; \(newItemLifeOnShow(said))")
            return
        }
        XCTAssertTrue(closed, "the new login's editor did not close within 30 s of its save; \(newItemLifeOnShow())")
    }

    /// The Cancel or Close of a sheet of the system's, such as the one that saves a file: an element of the app's tree, of
    /// whatever type, whose label reads Cancel or Close in any case of its letters. Every press of the app's own rows and
    /// of its ask carries an id of its own, and none of those is taken.
    private let systemSheetCancelFormat = "(label ==[c] 'cancel' OR label ==[c] 'close') AND NOT (identifier BEGINSWITH 'vault.') AND NOT (identifier BEGINSWITH 'ask.')"

    /// Any element that shows a sheet of the system's stands in the app's tree: an element of the document picker that
    /// saves a file, whose own elements carry ids that begin DOC. (on iOS 26 its only Cancel is not a button), or any
    /// Cancel or Close of systemSheetCancelFormat.
    private var systemSheetMark: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "(identifier BEGINSWITH 'DOC.') OR (" + systemSheetCancelFormat + ")")).firstMatch
    }

    /// The first sort item of the view menu of the Files sheet that saves a file, where that menu stands; its sort items
    /// carry ids that begin DOC.sortMenuButton. On iOS 26.2 the sheet's More press opens that menu: a new folder, the
    /// view and the sort, and no Cancel or Close.
    private var filesViewMenu: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'DOC.sortMenuButton.'")).firstMatch
    }

    /// What closes a sheet of the system's by a tap where it can be tapped now, nil where nothing can: a button or a
    /// menu's item that reads Cancel or Close (an older sheet's own), the first that can be tapped of the first four in
    /// the tree's order ([firstHittable]). The Files sheet of iOS 26.2 has none: what reads Cancel there is not a button
    /// and lies right under its More, which opens its view menu ([filesViewMenu]) with no Cancel in it. So neither is
    /// tapped, and that sheet is swiped down from its top instead ([swipeSystemSheetDown]).
    private func hittableSystemSheetClose() -> XCUIElement? {
        let cancels = app.descendants(matching: .any).matching(NSPredicate(format: systemSheetCancelFormat))
        let presses = cancels.matching(NSPredicate(format: "elementType == %lu OR elementType == %lu", XCUIElement.ElementType.button.rawValue, XCUIElement.ElementType.menuItem.rawValue))
        return firstHittable(presses)
    }

    /// The Files sheet's view menu ([filesViewMenu]) closed by a tap beside it: on the side of the screen with more room,
    /// halfway across that room, at the height of its first sort item. A tap outside a menu closes the menu alone and
    /// reaches nothing under it.
    private func closeFilesViewMenu() {
        let screen = app.windows.firstMatch.frame
        let item = filesViewMenu.frame
        let right = screen.maxX - item.maxX
        let left = item.minX - screen.minX
        let x = right >= left ? item.maxX + right / 2 : screen.minX + left / 2
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0)).withOffset(CGVector(dx: x, dy: item.midY)).tap()
    }

    /// A swipe down from the top of a sheet of the system's, one way a person may close a sheet that offers no Cancel.
    /// The drag runs down the middle of the screen, from the height of what reads Cancel or Close in the sheet's top
    /// bar (else 24 points below the top of the first element whose id begins DOC., else a tenth of the screen down) to
    /// 12 points above the keyboard where one stands, else to a twelfth of the screen above its foot, and is at least
    /// 200 points long.
    private func swipeSystemSheetDown() {
        let screen = app.windows.firstMatch.frame
        let cancel = app.descendants(matching: .any).matching(NSPredicate(format: systemSheetCancelFormat)).firstMatch
        let picker = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'DOC.'")).firstMatch
        let top: CGFloat
        if cancel.exists {
            top = cancel.frame.midY
        } else if picker.exists {
            top = picker.frame.minY + 24
        } else {
            top = screen.minY + screen.height / 10
        }
        let keyboard = app.keyboards.firstMatch
        let foot = max(top + 200, keyboard.exists ? keyboard.frame.minY - 12 : screen.maxY - screen.height / 12)
        let origin = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
        origin.withOffset(CGVector(dx: screen.midX, dy: top)).press(forDuration: 0.1, thenDragTo: origin.withOffset(CGVector(dx: screen.midX, dy: foot)))
    }

    /// The first of at most four matches of [query], in the tree's order, that can be tapped now; nil where none can.
    private func firstHittable(_ query: XCUIElementQuery) -> XCUIElement? {
        for element in query.allElementsBoundByIndex.prefix(4) where safelyHittable(element) { return element }
        return nil
    }

    /// From the export's Save press [start]: the offer is looked for every 0.3 s, without waiting on anything, while the
    /// file is made and the system's sheet to save it comes. That sheet is found by systemSheetMark and given 1.5 s to
    /// draw. Then its tree is kept, and the test tries to close it, one act at a time, each at least 2.5 s after the
    /// last: a tap on its Cancel or Close where one can be tapped (hittableSystemSheetClose), else a tap beside its view
    /// menu where that stands (at most three), else a swipe down from its top (at most three). The looks go on until
    /// [watchSeconds] after it has gone, for at most 150 s in all. A sheet that never came, went too late for those
    /// looks, or came and was not closed fails the case, each with a line of its own and the tree kept.
    private func watchThroughFileSheet(since start: Date) {
        let deadline = start.addingTimeInterval(150)
        var seen = false
        var goneAt: Date?
        var taps = 0
        var menuTaps = 0
        var swipes = 0
        var nextAct: Date?
        while true {
            if offerUp(after: "the export's Save press", since: start) { return }
            let now = Date()
            if systemSheetMark.exists {
                if !seen { nextAct = now.addingTimeInterval(1.5) }
                seen = true
                goneAt = nil
                // One act at a time, the next at least 2.5 s later, so that whatever an act opens or moves has settled
                // before the next act.
                if let due = nextAct, now >= due {
                    // What this iOS draws in the sheet, kept before the first act, whatever happens after it.
                    if taps + menuTaps + swipes == 0 { dumpTree(app, as: "export-file-sheet-first-sight") }
                    if let close = hittableSystemSheetClose() {
                        tapWhereItIs(close, in: app)
                        taps += 1
                    } else if menuTaps < 3, filesViewMenu.exists {
                        closeFilesViewMenu()
                        menuTaps += 1
                    } else if swipes < 3 {
                        swipeSystemSheetDown()
                        swipes += 1
                    }
                    nextAct = Date().addingTimeInterval(2.5)
                }
            } else if seen && goneAt == nil {
                goneAt = now
            }
            if let goneAt, now >= goneAt.addingTimeInterval(watchSeconds) {
                print("N9j: no offer to keep a password from the export's Save press to \(Int(watchSeconds)) s after the system's sheet to save the file went")
                return
            }
            if now >= deadline {
                if !seen {
                    dumpTree(app, as: "export-file-sheet-never-came")
                    XCTFail("no system sheet to save the file came within 150 s of the export's Save press: nothing with an id that begins DOC. and no Cancel or Close outside the app's own ids stood; \(exportOnShow())")
                } else if let goneAt {
                    dumpTree(app, as: "export-file-sheet-went-late")
                    XCTFail("the system's sheet to save the file went only \(Int(deadline.timeIntervalSince(goneAt))) s before the 150 s from the export's Save press ran out, short of the \(Int(watchSeconds)) s of looks after it; \(exportOnShow())")
                } else {
                    var acts: [String] = []
                    if taps > 0 { acts.append(taps == 1 ? "a tap on its Cancel or Close" : "\(taps) taps on its Cancel or Close") }
                    if menuTaps > 0 { acts.append(menuTaps == 1 ? "a tap beside its view menu" : "\(menuTaps) taps beside its view menu") }
                    if swipes > 0 { acts.append(swipes == 1 ? "a swipe down from its top" : "\(swipes) swipes down from its top") }
                    let why = acts.isEmpty ? "it came too late for any act" : "it still stood after " + acts.joined(separator: ", ")
                    dumpTree(app, as: "export-file-sheet-not-closed")
                    XCTFail("the system's sheet to save the file came and could not be closed within 150 s of the export's Save press: \(why); \(exportOnShow())")
                }
                return
            }
            Thread.sleep(forTimeInterval: 0.3)
        }
    }

    /// What the export's page says, for a failure: its error line, where one stands.
    private func exportOnShow() -> String {
        let error = element("vault.export.error")
        if error.exists { return "the export says: " + error.label }
        return "the export draws no error line; on show: " + newScreenOnShow()
    }

    // MARK: - The bar over the keyboard

    /// How long the bar over the keyboard is read once its field has the keyboard: the system fills the bar a moment
    /// after the keyboard comes.
    private let barSeconds: TimeInterval = 3

    /// [field] given the keyboard, and the bar over the keyboard read for [barSeconds]. A line that starts with N9j: says
    /// what the bar held over [what], a picture of the screen with the keyboard is kept as keyboard-bar-[picture], and the
    /// case fails where the bar offers a stored password or a one-time code; that failure is kept and the case goes on,
    /// so that the screen is left by the case's own steps. Where no bar is found the case does not fail: the line says
    /// so, and the trees are kept to show where the bar lives.
    private func readKeyboardBar(over field: XCUIElement, _ what: String, picture: String) {
        if !focusNewHiddenField(field, what) { return }
        // The keyboard takes a moment to come; where it never comes, the bar is still looked for.
        waitUntil(10) { self.app.keyboards.firstMatch.exists }
        let held = keyboardBarLabels()
        shot("keyboard-bar-" + picture)
        guard let seen = held else {
            print("N9j: keyboard bar over \(what): not found")
            dumpTree(app, as: "keyboard-bar-" + picture)
            dumpTree(springboard, as: "keyboard-bar-" + picture + "-springboard")
            return
        }
        print("N9j: keyboard bar over \(what): " + (seen.isEmpty ? "none" : seen.joined(separator: " | ")))
        var offers: [String] = []
        let passwords = seen.filter { offersStoredPassword($0) }
        if !passwords.isEmpty { offers.append("a stored password (" + passwords.joined(separator: " | ") + ")") }
        let codes = seen.filter { offersCode($0) }
        if !codes.isEmpty { offers.append("a one-time code (" + codes.joined(separator: " | ") + ")") }
        if offers.isEmpty { return }
        let before = continueAfterFailure
        continueAfterFailure = true
        XCTFail("the bar over the keyboard of \(what) offers " + offers.joined(separator: " and "))
        continueAfterFailure = before
    }

    /// The labels of every element inside the bar over the keyboard (the SystemInputAssistantView keyboardTop measures),
    /// read every 0.5 s for [barSeconds], each one kept once in the order it was first read; nil where no read found the
    /// bar.
    private func keyboardBarLabels() -> [String]? {
        let bar = app.otherElements.matching(identifier: "SystemInputAssistantView").firstMatch
        let end = Date().addingTimeInterval(barSeconds)
        var found = false
        var seen: [String] = []
        while true {
            if bar.exists, let snapshot = try? bar.snapshot() {
                found = true
                for label in barLabels(inside: snapshot) where !seen.contains(label) {
                    seen.append(label)
                }
            }
            if Date() >= end { break }
            Thread.sleep(forTimeInterval: 0.5)
        }
        return found ? seen : nil
    }

    /// The labels of the elements inside [snapshot], not its own, in the order they stand, each with its spaces and line
    /// breaks made single spaces; the empty ones are left out. At most 500 elements are read.
    private func barLabels(inside snapshot: XCUIElementSnapshot) -> [String] {
        var labels: [String] = []
        var pending: [XCUIElementSnapshot] = snapshot.children.reversed()
        var visited = 0
        while let next = pending.popLast(), visited < 500 {
            visited += 1
            let label = next.label.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
            if !label.isEmpty { labels.append(label) }
            pending.append(contentsOf: next.children.reversed())
        }
        return labels
    }

    /// A label of the bar that offers a stored password: one that names a password, the Passwords app or AutoFill.
    private func offersStoredPassword(_ label: String) -> Bool {
        let lower = label.lowercased()
        return lower.contains("password") || lower.contains("autofill") || lower.contains("keychain")
    }

    /// A label of the bar that offers a one-time code: one of 4 to 8 digits, spaces aside, or with a word of 4 to 8
    /// digits in it, or one that names a code from Messages.
    private func offersCode(_ label: String) -> Bool {
        if label.lowercased().contains("messages") { return true }
        if isCodeWord(label.filter { !$0.isWhitespace }) { return true }
        return label.split(separator: " ").contains { isCodeWord($0) }
    }

    /// 4 to 8 digits and nothing else.
    private func isCodeWord<Text: StringProtocol>(_ text: Text) -> Bool {
        (4...8).contains(text.count) && text.allSatisfy { $0.isASCII && $0.isNumber }
    }
}
