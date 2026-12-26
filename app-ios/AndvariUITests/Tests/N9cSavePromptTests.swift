import XCTest

/// iOS's offer to save a login to andvari, and no Passwords key over the keyboard of the app's lock screen, on the new
/// engine's screens. The steps outside the app (Safari, the save sheet, the keyboard, Face ID) go through the same
/// helpers as the old screens' tests; the app's side is found by the new screens' ids. Each test brings the app's state
/// it needs itself, whatever the one before left. A step the simulator cannot do is a skip with the reason, never a pass.
final class N9cSavePromptTests: UITestCase {
    /// iOS 26.2 and later: a new login submitted in Safari is offered to andvari, and at its next unlock the app saves it
    /// by itself, lists it in the group of logins autofill saved as a new login, and the login then stands in the vault.
    func test01_ALoginSavedFromSafariIsAppliedAtUnlockAndStandsInTheVault() throws {
        if !systemAtLeast(26, 2) {
            try skip("The save request (SupportsSavePasswordCredentials) needs iOS 26.2; this simulator runs \(systemVersion.major).\(systemVersion.minor).")
        }
        // Drawn per run: a login an earlier run saved never stands for this one.
        // A stamp of fixed width: a name of an earlier run can then never contain the name of this one.
        let user = "saved" + newRunStamp()
        let sampleWord = "Saved-Passw0rd-1"
        step("provider-on-and-no-applied-group") {
            requireNewAutoFillProvider()
            if newSavePromptAppliedTitle.exists {
                closeNewSavePromptAppliedList()
            }
            XCTAssertFalse(newSavePromptAppliedName(holding: user).exists, "a line of the login drawn for this run stands before it was saved; \(newSavePromptOnShow(user))")
            expectNewScreen(.vaultList)
        }
        step("save-offered-and-taken") {
            let offered = submitLoginAndSaveWithSavePrompt(page: "signup.html", heading: "Sign up", user: user, word: sampleWord, wordField: "New password", submit: "Create account")
            XCTAssertTrue(offered, "iOS did not offer to save the new login to andvari; \(newFillingOnShow())")
        }
        let title = newSavePromptAppliedTitle
        let name = newSavePromptAppliedName(holding: user)
        step("saved-by-itself-at-unlock") {
            bringNewSavePromptAppBack()
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "no-applied-save")
                XCTFail("the app did not list the login as saved by autofill within 15 s of the unlock; \(newSavePromptOnShow(user))")
                return
            }
            // The line's id ends with .name; the login's other rows share its root.
            let root = String(name.identifier.dropLast(".name".count))
            XCTAssertFalse(element(root + ".replaced").exists, "the applied line says the save replaced a login's password, not that it added a new one; \(newSavePromptOnShow(user))")
            XCTAssertTrue(element(root + ".undo").exists, "the applied line of the login has no undo press of its own; \(newSavePromptOnShow(user))")
        }
        step("in-the-vault") {
            closeNewSavePromptAppliedList(user)
            XCTAssertFalse(name.exists, "the applied line of the login still stands after the group was closed; \(newSavePromptOnShow(user))")
            searchNewVault(for: user)
            let entry = newSavePromptVaultEntry(holding: user)
            if !waitUntil(30, { entry.exists }) {
                dumpTree(app, as: "saved-login-not-listed")
                XCTFail("the saved login is not in the vault list searched for its username; \(newItemLifeOnShow(entry))")
                return
            }
            clearField(newVaultSearchField)
        }
    }

    /// The lock screen's password field is drawn as a one-time code's field, so iOS shows no Passwords key over its
    /// keyboard: with the field holding the keyboard, a watch of 10 s that sees the key fails. First a control: the
    /// same watch over a Safari password field, where iOS shows the key, must see it as a button just over the
    /// keyboard, or the test fails, as the key's absence on the lock screen would then prove nothing. A watch whose
    /// field loses the keyboard, whose keyboard goes or under which a Face ID prompt stands is void, and fails too.
    func test02_TheLockScreensPasswordFieldShowsNoPasswordsKey() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        step("control-page") {
            openInSafari(Fixture.siteOrigin + "/login.html", heading: "Sign in")
        }
        let page = webField("Password")
        step("control-field-focused") {
            requireInFilling(page, "the page's password field")
            focus(page, heading: "Sign in")
            closeFillOffer()
            if !safari.keyboards.firstMatch.exists {
                page.tap()
                Thread.sleep(forTimeInterval: 2)
                closeFillOffer()
            }
            if !waitUntil(10, { self.hasKeyboardFocus(page) && self.safari.keyboards.firstMatch.exists }) {
                dumpEverything("control-field-no-keyboard")
                XCTFail("the page's password field did not hold the keyboard within 10 s of the offer's close; \(newFillingOnShow())")
                return
            }
        }
        step("control-key-seen") {
            let watch = watchForPasswordsKey(in: safari, over: page, faceIDPromptUp: { self.faceIDCancel != nil })
            if let reason = watch.voidReason {
                dumpEverything("control-watch-void")
                XCTFail("the watch over the page's password field is void: \(reason); \(newFillingOnShow())")
                return
            }
            if watch.seen?.standsOverKeyboard != true {
                dumpEverything("control-no-key")
                XCTFail("the query found no Passwords key as a button just over the keyboard within 10 s, even on a Safari password field, so its absence on the lock screen's field would prove nothing; the watch saw \(watch.seen?.told ?? "nothing"); \(newFillingOnShow())")
                return
            }
        }
        step("app-back") {
            bringNewSavePromptAppBack()
        }
        let field = newLockPasswordField
        let quick = newLockQuick
        step("lock-screen") {
            pressNew(newVaultLock, "the vault list's Lock press")
            expectNewScreen(.locked)
            // With quick unlock on, the screen asks for a face by itself; its press is drawn off while that prompt is
            // awaited, and the system's sheet only offers Cancel once a face has failed. Wait for that prompt first, so
            // the test does not type under it.
            _ = waitUntil(6) { (quick.exists && !quick.isEnabled) || self.faceIDCancel != nil }
            let refused = refuseFaceID(until: { self.faceIDCancel == nil && (!quick.exists || quick.isEnabled) && self.safelyHittable(field) })
            XCTAssertTrue(refused, "the Face ID prompt is still up, or the lock screen's password field cannot be tapped; \(newQuickUnlockOnShow())")
        }
        step("field-focused") {
            field.tap()
            if !waitUntil(10, { self.hasKeyboardFocus(field) }) {
                dumpTree(app, as: "lock-field-no-keyboard")
                XCTFail("the lock screen's password field did not take the keyboard within 10 s; on show: \(newScreenOnShow())")
                return
            }
            dumpTree(app, as: "app-field-focused")
        }
        step("no-passwords-key") {
            let watch = watchForPasswordsKey(in: app, over: field, faceIDPromptUp: { self.faceIDCancel != nil || (quick.exists && !quick.isEnabled) })
            if let seen = watch.seen {
                dumpTree(app, as: "lock-field-passwords-key")
                XCTFail("the lock screen's password field shows a Passwords key over its keyboard: \(seen.told); on show: \(newScreenOnShow())")
                return
            }
            if let reason = watch.voidReason {
                dumpTree(app, as: "lock-field-watch-void")
                XCTFail("the watch over the lock screen's password field is void: \(reason); on show: \(newScreenOnShow())")
            }
        }
        step("opened-again") {
            // Leave the vault open, as the tests after this one expect to find it.
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// AutoFill in an app that names no website: the one password field of the test host app (app-ios/AndvariUITestHost),
    /// which has no associated domains. The key above the keyboard opens the provider's list with every login. The host
    /// names no website and the login chosen is saved for none, so the list asks first with the shared code's line for
    /// neither (FILL_OTHER_SITE_LINE_NEITHER_SITE), and its yes, "Fill anyway", puts the password in the field.
    func test03_AnAppWithNoWebsiteIsFilledFromTheProvidersListAfterFillAnyway() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        let hostID = "com.andvaripass.app.uitesthost"
        let host = XCUIApplication(bundleIdentifier: hostID)
        let field = host.secureTextFields["host.password"]
        // Whatever step the test ends at, the host is closed before the next test.
        addTeardownBlock {
            let running: [XCUIApplication.State] = [.runningForeground, .runningBackground, .runningBackgroundSuspended]
            if running.contains(host.state) { host.terminate() }
        }
        step("host-in-front") {
            // The launch of an app the simulator does not hold fails inside XCTest, in its own words: the test goes on past
            // that failure only to name the app and the cause.
            let failuresBefore = testRun?.totalFailureCount ?? 0
            continueAfterFailure = true
            host.launch()
            continueAfterFailure = false
            if (testRun?.totalFailureCount ?? 0) > failuresBefore {
                XCTFail("the host app \(hostID) is not on the simulator, so the test run did not install it: its launch failed, as the failure before this one says (state \(host.state.rawValue))")
                return
            }
            if !waitUntil(15, { host.state == .runningForeground && field.exists }) {
                dumpTree(host, as: "host-no-field")
                XCTFail("the host app \(hostID) did not show its password field within 15 s of its launch: state \(host.state.rawValue), field \(field.exists ? "there" : "absent")")
                return
            }
        }
        var before: String?
        step("field-focused") {
            before = field.value as? String
            field.tap()
            if !waitUntil(10, { self.hasKeyboardFocus(field) }) {
                dumpTree(host, as: "host-field-no-keyboard")
                XCTFail("the host app's password field did not take the keyboard within 10 s; keyboard \(host.keyboards.firstMatch.exists ? "up" : "not up"), host state \(host.state.rawValue)")
                return
            }
            dumpTree(host, as: "host-field-focused")
        }
        step("passwords-key") {
            let key = host.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] 'Passwords' OR label CONTAINS[c] 'AutoFill'")).firstMatch
            if !waitUntil(10, { key.exists }) {
                dumpTree(host, as: "host-no-passwords-key")
                XCTFail("the Passwords key above the keyboard did not appear over the host app's field within 10 s; keyboard \(host.keyboards.firstMatch.exists ? "up" : "not up")")
                return
            }
            key.tap()
            // With two providers on, iOS asks which one's list to open.
            chooseAndvariProvider(in: host)
        }
        step("list-after-face-id") {
            let seeded = "No Address"
            let row = { [self] in [host, springboard].map { self.labelled(seeded, in: $0) }.first { $0.exists } }
            let shown = matchFaceUntil(25) { row() != nil }
            dumpTree(host, as: "host-list")
            XCTAssertTrue(shown, "andvari's list did not show the login \(seeded) over the host app within 25 s; the list's bar \(host.navigationBars["andvari"].exists ? "stands" : "is not there")")
            row()?.tap()
        }
        step("no-website-confirmed") {
            // The host names no website and the login is saved for none: the shared code's line for neither
            // (FILL_OTHER_SITE_LINE_NEITHER_SITE), with its yes FILL_OTHER_SITE_FILL "Fill anyway".
            let line = "andvari can't tell which website is asking, and this login isn't saved for a website. Fill it only if you're sure it belongs here."
            let yes = { [self] in [host, springboard].map { $0.alerts.buttons["Fill anyway"].firstMatch }.first { $0.exists } }
            if !waitUntil(10, { yes() != nil }) {
                dumpTree(host, as: "host-no-other-site-confirm")
                XCTFail("the list did not ask before filling a login into the host app within 10 s; the list's bar \(host.navigationBars["andvari"].exists ? "stands" : "is not there")")
                return
            }
            let said = [host, springboard].map { $0.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", line)).firstMatch }.first { $0.exists }
            if said == nil {
                let alert = [host, springboard].map { $0.alerts.firstMatch }.first { $0.exists }
                let words = alert?.staticTexts.allElementsBoundByIndex.map(\.label).joined(separator: " / ") ?? "no alert"
                dumpTree(host, as: "host-confirm-not-neither")
                XCTFail("the question before the fill does not say the line for a request and a login that both name no website; it says: \(words)")
                return
            }
            yes()?.tap()
        }
        step("field-filled") {
            let filled = waitUntil(10) {
                let value = (field.value as? String) ?? ""
                return !value.isEmpty && value != before && value != field.placeholderValue
            }
            XCTAssertTrue(filled, "the host app's password field was not filled: it reads \(String(describing: field.value)), as before the list \(String(describing: before))")
        }
        step("host-closed") {
            // Close the host and leave the vault open in a new app process, as the tests after this one expect to find it.
            host.terminate()
            relaunchNewAndUnlock()
        }
    }

    // MARK: - The key over the keyboard

    /// The first element watchForPasswordsKey's query found, read from one snapshot: what it is, its label and its
    /// frame, with the top of the keyboard's keys at that look.
    private struct PasswordsKeySighting {
        let isButton: Bool
        let kind: String
        let label: String
        let frame: CGRect
        let keyboardTop: CGFloat

        /// A button in the bar of suggestions, which iOS draws right over the keys: its foot at most 1 point under
        /// their top, its head at most 60 points over it.
        var standsOverKeyboard: Bool {
            isButton && frame.maxY <= keyboardTop + 1 && frame.minY >= keyboardTop - 60
        }

        /// The sighting in words, for a failure's message.
        var told: String {
            "\(kind) labelled '\(label)' at \(frame), the keyboard's top at \(keyboardTop)"
        }
    }

    /// [field] of [application] watched for 10 s, a look about every 0.5 s, for the key over the keyboard: the first
    /// element of [application], of any type, whose label contains Passwords or AutoFill in any case of its letters.
    /// The watch ends at the first look that finds one, and returns it. At its start, at every look and at its end,
    /// [field] must hold the keyboard, the keyboard of [application] must be on screen and [faceIDPromptUp] must be
    /// false; where one of them drops, the watch is void and ends there, and its reason says which one and when. Each
    /// look reads snapshots only, with no wait in between: a wait answers the system's alerts.
    private func watchForPasswordsKey(in application: XCUIApplication, over field: XCUIElement, faceIDPromptUp: () -> Bool) -> (seen: PasswordsKeySighting?, voidReason: String?) {
        let key = application.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] 'Passwords' OR label CONTAINS[c] 'AutoFill'")).firstMatch
        let keyboard = application.keyboards.firstMatch
        let start = Date()
        let end = start.addingTimeInterval(10)
        var looks = 0
        while true {
            looks += 1
            let now = Date()
            let seconds = String(format: "%.1f", now.timeIntervalSince(start))
            let when = looks == 1 ? "at the watch's start" : now >= end ? "at the watch's end, \(seconds) s in" : "\(seconds) s into the watch"
            if !hasKeyboardFocus(field) {
                return (nil, "the watched field did not hold the keyboard " + when)
            }
            // The top of the keys: the bar of suggestions, where the key stands, is drawn over it.
            let shown = keyboard.exists ? (try? keyboard.snapshot())?.frame : nil
            guard let board = shown, board.width >= 1, board.height >= 1, board.intersects(Screen.bounds) else {
                return (nil, "the keyboard was not on screen " + when)
            }
            if faceIDPromptUp() {
                return (nil, "a Face ID prompt stood " + when)
            }
            if key.exists, let snapshot = try? key.snapshot() {
                let isButton = snapshot.elementType == .button
                let kind = isButton ? "a button" : "an element of type \(snapshot.elementType.rawValue)"
                return (PasswordsKeySighting(isButton: isButton, kind: kind, label: snapshot.label, frame: snapshot.frame, keyboardTop: board.minY), nil)
            }
            if now >= end { return (nil, nil) }
            Thread.sleep(forTimeInterval: 0.5)
        }
    }
}
