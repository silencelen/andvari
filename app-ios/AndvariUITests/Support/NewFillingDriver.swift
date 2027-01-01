import XCTest

/// The new screens' twins of the app-side helpers the AutoFill tests start from (SystemDriver.swift): the open vault
/// from whatever state the new screens are in, the app made ready for filling, and andvari on as the AutoFill provider.
/// What happens outside the app (Settings, Safari, the keyboard, Face ID) goes through SystemDriver's own helpers as
/// they are. Each failure says what was on show: the new screen, Safari's page and keyboard, or Settings' switches.
extension UITestCase {
    /// What is on show while a filling test works in Safari: whether Safari is in front, its offer and its keyboard,
    /// the first lines of its page, and the app's own screen.
    func newFillingOnShow() -> String {
        var parts: [String] = []
        let browser = safari
        if browser.state == .runningForeground {
            parts.append("Safari in front")
            parts.append("Safari's offer " + (fillOfferButton.exists ? "up" : "not up"))
            parts.append("keyboard " + (browser.keyboards.firstMatch.exists ? "up" : "not up"))
            let texts = browser.webViews.staticTexts
            var lines: [String] = []
            for index in 0..<min(texts.count, 6) {
                let label = texts.element(boundBy: index).label
                if !label.isEmpty { lines.append(label) }
            }
            parts.append("page lines: " + (lines.isEmpty ? "none" : lines.joined(separator: " | ")))
        } else {
            parts.append("Safari not in front (state \(browser.state.rawValue))")
        }
        parts.append("the app: " + newScreenOnShow())
        return "on show: " + parts.joined(separator: "; ")
    }

    /// What is on show while the provider switch is looked for: whether Settings is in front, andvari's switch and its
    /// value, and the labels of the first switches of the screen.
    func newProviderSwitchOnShow() -> String {
        let settings = settingsApp
        guard settings.state == .runningForeground else {
            return "on show: Settings not in front (state \(settings.state.rawValue)); the app: " + newScreenOnShow()
        }
        let toggle = autoFillProviderSwitch
        var parts = ["Settings in front"]
        parts.append(toggle.exists ? "andvari's switch reads \(String(describing: toggle.value))" : "no switch for andvari")
        let switches = settings.switches
        var labels: [String] = []
        for index in 0..<min(switches.count, 6) {
            labels.append(switches.element(boundBy: index).label)
        }
        parts.append("switches: " + (labels.isEmpty ? "none" : labels.joined(separator: " | ")))
        return "on show: " + parts.joined(separator: "; ")
    }

    /// Wait for [element] of Safari or SpringBoard; where it does not come, the test fails saying what was on show.
    func requireInFilling(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 20, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { element.exists }) {
            dumpEverything("missing-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) did not appear within \(Int(timeout)) s; \(newFillingOnShow())", file: file, line: line)
        }
    }

    /// Twin of reachVaultAnyWay: from the lock screen to the open vault list with a face where quick unlock is offered,
    /// with the master password otherwise or where no face opens it; from any other new screen by reachNewVault.
    /// [relaunchExpected] goes to its first wait for a screen ([waitForNewScreen]).
    func reachNewVaultByAnyWay(relaunchExpected: String? = nil, file: StaticString = #filePath, line: UInt = #line) {
        guard let screen = waitForNewScreen(relaunchExpected: relaunchExpected, file: file, line: line) else { return }
        guard screen == .locked else {
            reachNewVault(file: file, line: line)
            return
        }
        // The quick unlock press is drawn only while the engine offers quick unlock: it is given a few seconds to come.
        let quick = newLockQuick
        if waitUntil(5, { quick.exists }) {
            if !openNewLockByFace(25, quick: quick) {
                print("reachNewVaultByAnyWay: no face opened the vault within 25 s; the master password is typed. \(newQuickUnlockOnShow())")
                // A prompt still up is ended first, so nothing is typed under the system's sheet.
                endNewQuickUnlockPrompt()
                if currentNewScreen() != .vaultList {
                    typeNewUnlock(file: file, line: line)
                }
            }
        } else {
            typeNewUnlock(file: file, line: line)
        }
        expectNewScreen(.vaultList, timeout: 60, file: file, line: line)
        settleOnNewVaultList(file: file, line: line)
    }

    /// The lock screen opened by face within [timeout] seconds; false where the vault is still locked then. A matching
    /// face is shown all along. The lock screen may raise the system's prompt by itself, and [quick] is drawn off while
    /// that prompt is awaited: a press that stays enabled with no prompt up means the screen's own offer was used up, and
    /// it is pressed, but only while enough of the time is left for the faces that must follow it. The look that decides
    /// whether the vault is open taps nothing, so no press is made once the time is up. A press that stands enabled again
    /// after a press, with the vault still locked, leaves one dump of the app, for the line the app drew there.
    func openNewLockByFace(_ timeout: TimeInterval, quick: XCUIElement) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        var enabledSince: Date?
        var pressed = false
        var offSincePress = false
        var cameBackDumped = false
        Thread.sleep(forTimeInterval: 1.5)
        while Date() < deadline {
            if newVaultListOnTop { return true }
            if quick.exists && quick.isEnabled && faceIDCancel == nil {
                if offSincePress && !cameBackDumped {
                    cameBackDumped = true
                    dumpTree(app, as: "quick-unlock-came-back")
                }
                if let since = enabledSince, Date().timeIntervalSince(since) > 3 {
                    enabledSince = nil
                    if deadline.timeIntervalSince(Date()) > 6 {
                        tapWhereItIs(quick, in: app)
                        pressed = true
                        offSincePress = false
                    }
                } else if enabledSince == nil {
                    enabledSince = Date()
                }
            } else {
                enabledSince = nil
                if pressed { offSincePress = true }
            }
            answerSystemAlerts()
            Biometrics.match()
            Thread.sleep(forTimeInterval: 1.5)
        }
        return newVaultListOnTop
    }

    /// The lock screen free of a quick unlock: its unlock press stands and no unlock is running (the line drawn while
    /// one runs is gone).
    var newLockIsLive: Bool {
        element("lock.unlock").exists && !element("lock.unlocking").exists
    }

    /// A quick unlock prompt that is still up after the faces, ended the way refuseFaceID ends one: a face that does
    /// not match, then the sheet's Cancel, until the lock screen is free of the unlock or the vault is open.
    func endNewQuickUnlockPrompt() {
        let ended = refuseFaceID(until: { self.newLockIsLive || self.currentNewScreen() == .vaultList }, timeout: 20)
        if !ended {
            print("reachNewVaultByAnyWay: the quick unlock was still running 20 s after its prompt was refused. \(newQuickUnlockOnShow())")
        }
    }

    /// Twin of prepareAppForFilling: Face ID enrolled, the app on the new screens at its open vault, quick unlock on in
    /// Settings, and back at the vault list with the seeded login in it. What both extensions need before they fill.
    func prepareNewAppForFilling(file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(Biometrics.setEnrolled(true), "the simulator's Face ID could not be enrolled", file: file, line: line)
        launchNewScreens()
        reachNewVaultByAnyWay(file: file, line: line)
        if !turnOnNewQuickUnlock(file: file, line: line) { return }
        leaveNewSettingsPage(file: file, line: line)
        let entry = newVaultEntry(named: Fixture.siteItem)
        if !reachNewEntry(entry) {
            dumpTree(app, as: "filling-no-seeded-entry")
            XCTFail("the seeded login \(Fixture.siteItem) is not in the vault list; on show: \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// Twin of relaunchAndUnlock: a new app process on the new screens, opened: the system's suggestions are rebuilt
    /// from the vault it shows.
    func relaunchNewAndUnlock(file: StaticString = #filePath, line: UInt = #line) {
        launchNewScreens()
        reachNewVaultByAnyWay(file: file, line: line)
        // The identity store is written off the main thread, and nothing on screen tells when it is done.
        Thread.sleep(forTimeInterval: 3)
    }

    /// Twin of requireAutoFillProvider: the app made ready on the new screens at every call, whatever the class or the
    /// test before left; andvari turned on under AutoFill From where no test of this run has seen it on yet; then a new
    /// app process opened, so its suggestions are in the system's store. A test that needs it and cannot have it fails
    /// with the reason, it does not pass.
    func requireNewAutoFillProvider(file: StaticString = #filePath, line: UInt = #line) {
        prepareNewAppForFilling(file: file, line: line)
        if !SystemState.providerEnabled {
            if !openAutoFillSettings() {
                dumpTree(settingsApp, as: "filling-no-autofill-settings")
                XCTFail("Settings has no AutoFill & Passwords screen; \(newProviderSwitchOnShow())", file: file, line: line)
                return
            }
            let toggle = autoFillProviderSwitch
            if !waitUntil(20, { toggle.exists }) {
                dumpTree(settingsApp, as: "filling-no-provider-switch")
                XCTFail("the andvari switch under AutoFill From did not appear within 20 s; \(newProviderSwitchOnShow())", file: file, line: line)
                return
            }
            if !isOn(toggle) {
                flip(toggle)
                Thread.sleep(forTimeInterval: 2)
                answerSystemAlerts()
            }
            let on = waitUntil(5) { self.isOn(self.autoFillProviderSwitch) }
            if !on {
                dumpTree(settingsApp, as: "filling-provider-not-on")
                XCTFail("andvari could not be turned on as an AutoFill provider; \(newProviderSwitchOnShow())", file: file, line: line)
                return
            }
            settingsApp.terminate()
            SystemState.providerEnabled = true
        }
        relaunchNewAndUnlock(file: file, line: line)
    }

    /// andvari on or off ([wanted]) under AutoFill From in the phone's Settings, where no test of this run has seen it so
    /// yet. Nothing else of the app or of the phone is made ready, so a test starts the app itself afterwards. A line that
    /// starts with provider: says in the test log how it stands. False, with the test failed, where it could not be set.
    @discardableResult
    func setNewAutoFillProvider(on wanted: Bool, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let seen: Bool? = SystemState.providerEnabled ? true : (SystemState.providerSeenOff ? false : nil)
        if seen != wanted {
            // Settings lists the app's AutoFill once the app has been started on the phone.
            launchNewScreens()
            waitForNewScreen(file: file, line: line)
            if !openAutoFillSettings() {
                dumpTree(settingsApp, as: "provider-no-autofill-settings")
                XCTFail("Settings has no AutoFill & Passwords screen; \(newProviderSwitchOnShow())", file: file, line: line)
                return false
            }
            let toggle = autoFillProviderSwitch
            if !waitUntil(20, { toggle.exists }) {
                dumpTree(settingsApp, as: "provider-no-switch")
                XCTFail("the andvari switch under AutoFill From did not appear within 20 s; \(newProviderSwitchOnShow())", file: file, line: line)
                return false
            }
            for _ in 0..<3 where isOn(toggle) != wanted {
                flip(toggle)
                Thread.sleep(forTimeInterval: 2)
                answerSystemAlerts()
                _ = waitUntil(5) { self.isOn(self.autoFillProviderSwitch) == wanted }
            }
            if isOn(autoFillProviderSwitch) != wanted {
                dumpTree(settingsApp, as: "provider-not-set")
                XCTFail("andvari could not be turned \(wanted ? "on" : "off") as an AutoFill provider; \(newProviderSwitchOnShow())", file: file, line: line)
                return false
            }
            shot("provider-" + (wanted ? "on" : "off"))
            settingsApp.terminate()
            SystemState.providerEnabled = wanted
            SystemState.providerSeenOff = !wanted
        }
        print("provider: andvari is \(wanted ? "on" : "off") under AutoFill From")
        return true
    }
}
