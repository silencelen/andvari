import LocalAuthentication
import XCTest

/// Pictures of the new screens around Settings, so their look can be judged: the first screen signed out, Settings from
/// top to bottom, the seeded login's editor with its Generate press, the lock screen with quick unlock on, by Face ID
/// and by Touch ID, a login's editor inside Settings' sheet and its question before leaving, and a login's page right
/// after Password health's offer saved a new password to it, each in dark and light, at the default text size and at
/// the largest accessibility size; and Settings' first section at the largest size in dark, named by the screen's
/// width. The editor inside Settings' sheet and the offer's page are of logins the tests add for themselves, so no
/// seeded login is checked or changed. A picture is kept as every step's own, and the test log names each one on a
/// line of its own. Each test starts the app itself in each look, so any one of them runs alone, and the test log ends
/// each test with how many starts it made. Where one test would not have the time for all four looks, two or three
/// tests share them.
final class N2PicturesTests: UITestCase {
    /// A reach of this class stops 90 s before the test's own allowance runs out, so a reach that cannot end fails with
    /// its own line before the allowance cuts the test.
    override class var reachStopsBeforeTheAllowance: Bool { true }

    /// A look a picture is taken in: the end of the picture's name, and what the app is started with for it.
    private struct Look {
        let name: String
        let arguments: [String]
    }

    /// The system's own switch for the text size, at its largest.
    private static let largestText = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// The app's own choice of look, which a release build reads too, then the text size.
    private static let looks = [
        Look(name: "dark-default", arguments: ["-appearance", "dark"]),
        Look(name: "dark-ax5", arguments: ["-appearance", "dark"] + N2PicturesTests.largestText),
        Look(name: "light-default", arguments: ["-appearance", "light"]),
        Look(name: "light-ax5", arguments: ["-appearance", "light"] + N2PicturesTests.largestText),
    ]
    /// The dark and the light look at the default text size, and the two at the largest.
    private static let defaultTextLooks = [N2PicturesTests.looks[0], N2PicturesTests.looks[2]]
    private static let largestTextLooks = [N2PicturesTests.looks[1], N2PicturesTests.looks[3]]
    /// The two dark looks, and the two light ones, each with the default text size first. A test adds its login and
    /// checks it in that first look, which brings the login to the top of its list. At the largest size that list is
    /// several times as long.
    private static let darkLooks = [N2PicturesTests.looks[0], N2PicturesTests.looks[1]]
    private static let lightLooks = [N2PicturesTests.looks[2], N2PicturesTests.looks[3]]
    /// The most time the run allows a test, in seconds. It is for the tests here that go down Settings or through
    /// Password health in more than one look, or at the largest text size: on a slow simulator they need more than the
    /// ten minutes a test gets by default.
    private static let longestAllowance: TimeInterval = 900
    /// English, as the demo's pictures are taken.
    private static let english = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]

    /// Settings' presses that open a page of their own: the password change, two-step sign-in, devices and recovery.
    private static let cardPageRowIds = [
        "vault.settings.passChange.open", "vault.settings.twoStep.open", "vault.settings.devices.open", "vault.settings.recovery.open",
    ]
    private static let forgetServerId = "vault.settings.server.forget.forget"
    private static let settingsSignOutId = "vault.settings.signOut"
    private static let lockSignOutId = "lock.signOut"
    /// Settings' first section: its title, then the presses of the Sharing page, Password health, the Trash and the
    /// import, the last only where something can be saved.
    private static let settingsTitleId = "vault.settings.title"
    private static let pagesRowIds = [
        "vault.settings.pages.sharing", "vault.settings.pages.health", "vault.settings.pages.trash", "vault.settings.pages.import",
    ]
    /// At most this many screenfuls of one screen are pictured.
    private static let screenfulLimit = 40
    /// Password health's offer for a login whose check was answered as one that did not work: its press that opens the
    /// login's page, and its press that saves a new password to the login. Each id ends with the login's id.
    private static let offerOpenPrefix = "vault.health.offer.bad.open."
    private static let offerNewPrefix = "vault.health.offer.bad.new."
    /// The login's page after the offer saved a new password to it: the line of the step that follows, and that line's
    /// Close, whose id ends with the login's id.
    private static let offerStepId = "vault.item.offerStep"
    private static let offerStepClosePrefix = "vault.item.offerStep.close."
    /// The username and the short password of every login these tests add, and what is typed after an editor's name.
    private static let ownUser = "n2-pictures"
    private static let ownPassword = "pw-n2p1"
    private static let typedName = " n2 draft"

    /// How many times this test started the app, the drivers' own starts it could tell included.
    private var launches = 0
    /// What the app was last started with.
    private var lookArguments: [String] = []
    /// Whether this test turned quick unlock on and has not turned it off again.
    private var quickUnlockLeftOn = false
    /// The id of the login this test added for Password health's offer, once added: each look after the first checks
    /// that login again, so a test adds one login however many looks it takes.
    private var ownLoginId: String?

    override func tearDown() {
        print("N2 pictures: launches \(launches) in \(name)")
        auditSecondsTaken = 0
        super.tearDown()
    }

    // MARK: - The pictures

    /// The first screen, signed out: one sign-out, then a new start in each look.
    func test01_FirstScreenSignedOut() {
        launch(Self.looks[0])
        reachNewFirstRun()
        lookDropped()
        for look in Self.looks {
            launch(look)
            picture("n2-first-" + look.name, settling: newFirstRunSignIn) {
                expectNewScreen(.firstRun, timeout: 60)
            }
        }
    }

    /// Settings from its top down to its Sign out, a picture per screenful, in dark and light at the default text size
    /// (`pictureSettings`).
    func test02_SettingsTopToBottom() {
        executionTimeAllowance = Self.longestAllowance
        pictureSettings(Self.defaultTextLooks)
    }

    /// The same at the largest text size, in dark.
    func test09_SettingsTopToBottomLargestTextDark() {
        executionTimeAllowance = Self.longestAllowance
        pictureSettings([Self.largestTextLooks[0]])
    }

    /// The same at the largest text size, in light.
    func test10_SettingsTopToBottomLargestTextLight() {
        executionTimeAllowance = Self.longestAllowance
        pictureSettings([Self.largestTextLooks[1]])
    }

    /// Settings from its top down to its Sign out, a picture per screenful, in each of [looks]. A press of a card's page
    /// of Settings, Forget this server and Sign out are each wholly on show in one of the pictures.
    private func pictureSettings(_ looks: [Look]) {
        for look in looks {
            startAtVault(look)
            openNewSettings()
            let watched = Self.cardPageRowIds + [Self.forgetServerId, Self.settingsSignOutId]
            let seen = pictureScreenfuls("settings", look, downTo: Self.settingsSignOutId, settling: newSettingsLock, watching: watched)
            XCTAssertTrue(Self.cardPageRowIds.contains { seen.contains($0) }, "no press of a card's page of Settings was wholly on show in the pictures in the look \(look.name)")
            XCTAssertTrue(seen.contains(Self.forgetServerId), "Forget this server was not wholly on show in the pictures in the look \(look.name)")
            XCTAssertTrue(seen.contains(Self.settingsSignOutId), "Settings' Sign out was not wholly on show in the pictures in the look \(look.name)")
        }
    }

    /// The seeded login's editor with its Generate press brought on show, in each look.
    func test03_LoginEditorWithGenerate() {
        for look in Self.looks {
            startAtVault(look)
            guard let itemId = openNewEntry(named: Fixture.siteItem), let root = openNewItemEditor(itemId: itemId) else { return }
            let generate = element(root + ".generate")
            picture("n2-editor-" + look.name, settling: generate) {
                if !reachNewRow(generate) {
                    dumpTree(app, as: "n2-pictures-no-generate")
                    XCTFail("the editor's Generate press could not be brought on show in the look \(look.name); on show: \(newScreenOnShow())")
                }
            }
        }
    }

    /// The lock screen with quick unlock on, on a device with Face ID, from its top down to its Sign out, in each look.
    /// On a device without Face ID the test says so in its log and passes.
    func test04_LockScreenQuickUnlockFaceID() {
        guard runnerBiometry() == .faceID else {
            print("N2 pictures: no Face ID on this device")
            return
        }
        pictureLockScreens("lock-faceid")
    }

    /// The same on a device with Touch ID. The simulators that run the tests by default have Face ID; there the test
    /// says so in its log and passes.
    func test05_LockScreenQuickUnlockTouchID() {
        guard runnerBiometry() == .touchID else {
            print("N2 pictures: no Touch ID on this device")
            return
        }
        pictureLockScreens("lock-touchid")
    }

    /// Settings' first section, its title and the presses of its pages brought on show, at the largest text size in
    /// dark, on whatever device runs it; the picture's name ends with the screen's width in points.
    func test06_SettingsFirstSectionDarkLargestText() {
        startAtVault(Self.looks[1])
        openNewSettings()
        let rows = Self.pagesRowIds.map { element($0) }
        require(rows[0], "Settings' press of the Sharing page", timeout: 30)
        bringUp(rows[2])
        // The import's press stands right after the Trash's, so it is built by now where it stands at all.
        let withImport = waitUntil(3) { rows[3].exists }
        if withImport {
            bringUp(rows[3])
        } else {
            print("N2 pictures note: Settings shows no import press")
        }
        let width = Int(app.windows.firstMatch.frame.width.rounded())
        picture("n2-settings-first-dark-ax5-\(width)pt", settling: rows[0])
        if !wholeOnShow(element(Self.settingsTitleId)) {
            print("N2 pictures note: Settings' title is not wholly on show above its first section")
        }
        let ids = withImport ? Self.pagesRowIds : Array(Self.pagesRowIds.prefix(3))
        let notWhole = ids.filter { !wholeOnShow(element($0)) }
        XCTAssertTrue(notWhole.isEmpty, "Settings' first section does not fit the screen at this size; not wholly on show: \(notWhole.joined(separator: ", "))")
    }

    /// A login's editor inside Settings' sheet, over Settings, then its question before leaving, in dark at both text
    /// sizes (`pictureEditorInSettings`).
    func test07_EditorInSettingsSheetWithItsLeaveQuestion() {
        executionTimeAllowance = Self.longestAllowance
        pictureEditorInSettings(Self.darkLooks)
    }

    /// The same in light.
    func test11_EditorInSettingsSheetWithItsLeaveQuestionLight() {
        executionTimeAllowance = Self.longestAllowance
        pictureEditorInSettings(Self.lightLooks)
    }

    /// A login's editor inside Settings' sheet, over Settings, then its question before leaving, which its Cancel asks
    /// once a name is typed, in each of [looks]. The login is one the test adds: Password health's offer for it opens
    /// its page inside the sheet, and the page's Edit opens the editor in the page's place. The question's yes leaves
    /// the editor with nothing saved, and the login's page comes back.
    private func pictureEditorInSettings(_ looks: [Look]) {
        for look in looks {
            startAtVault(look)
            guard let itemId = offerForOwnLogin("edit", look) else { return }
            pressNew(element(Self.offerOpenPrefix + itemId), "the offer's press that opens the login's page")
            expectNewScreen(.itemPage, timeout: 30)
            guard let root = openNewItemEditor(itemId: itemId) else {
                dumpTree(app, as: "n2-pictures-no-settings-editor")
                XCTFail("the Edit of the login's page inside Settings' sheet opened no editor of the login in the look \(look.name); \(newItemLifeOnShow())")
                return
            }
            let cancel = element(root + ".back")
            picture("n2-settings-editor-" + look.name, settling: cancel)
            enter(Self.typedName, into: element(root + ".name"), what: "the editor's name field")
            pressNew(cancel, "the editor's Cancel")
            guard let yes = newOverButton(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving", timeout: 15, anywhere: false, required: false),
                  newOverButton(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving", timeout: 15, anywhere: false, required: false) != nil
            else {
                dumpTree(app, as: "n2-pictures-no-leave-question")
                XCTFail("the editor's question before leaving did not come within 15 s of its Cancel with a name typed in the look \(look.name); \(newItemLifeOnShow())")
                return
            }
            picture("n2-settings-editor-leave-" + look.name, settling: yes)
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
            if !waitUntil(30, { !cancel.exists && self.newItemBack.exists }) {
                dumpTree(app, as: "n2-pictures-editor-not-left")
                XCTFail("the login's page did not come back within 30 s of the yes of the editor's question before leaving in the look \(look.name); \(newItemLifeOnShow())")
            }
        }
    }

    /// A login's page inside Settings' sheet right after Password health's offer saved a new password to it, in dark at
    /// both text sizes (`pictureOfferSaved`).
    func test08_LoginPageAfterTheOfferSavedANewPassword() {
        executionTimeAllowance = Self.longestAllowance
        pictureOfferSaved(Self.darkLooks)
    }

    /// The same in light.
    func test12_LoginPageAfterTheOfferSavedANewPasswordLight() {
        executionTimeAllowance = Self.longestAllowance
        pictureOfferSaved(Self.lightLooks)
    }

    /// A login's page inside Settings' sheet right after Password health's offer saved a new password to it, with the
    /// line of the step that follows and that line's Close, in each of [looks]. The login is one the test adds, so the
    /// new password is saved to no login any other test uses.
    private func pictureOfferSaved(_ looks: [Look]) {
        for look in looks {
            startAtVault(look)
            guard let itemId = offerForOwnLogin("offer", look) else { return }
            pressNew(element(Self.offerNewPrefix + itemId), "the offer's press that makes a new password")
            let stepLine = element(Self.offerStepId)
            let close = element(Self.offerStepClosePrefix + itemId)
            picture("n2-offer-saved-" + look.name, settling: stepLine) {
                if !waitUntil(30, { self.currentNewScreen() == .itemPage && stepLine.exists && close.exists }) {
                    dumpTree(app, as: "n2-pictures-no-offer-step")
                    let editor = newEditorBack.exists ? "an editor stands, so the made password was not saved; " : ""
                    XCTFail("the login's page with the line of the step after the offer's save and that line's Close did not stand within 30 s of the offer's press in the look \(look.name); \(editor)\(newItemLifeOnShow(stepLine))")
                }
            }
        }
    }

    // MARK: - Starts

    /// A new start of the app in [look], in English, and the wait for any of the new screens. The drivers' own wait is
    /// not leaned on: a new start it makes where its caller expects one ([waitForNewScreen]) is made without the look's
    /// arguments.
    private func launch(_ look: Look) {
        app.terminate()
        lookArguments = [UITestCase.newScreensArgument] + Self.english + look.arguments
        app.launchArguments = lookArguments
        app.launch()
        launches += 1
        if !waitUntil(60, { self.currentNewScreen() != nil }) {
            dumpTree(app, as: "n2-pictures-no-screen")
            XCTFail("none of the new screens came within 60 s of a start in the look \(look.name); on show: \(newScreenOnShow())")
        }
    }

    /// Whether the drivers' own wait started the app again since this test's last start, without the look's arguments;
    /// such a start is counted.
    @discardableResult
    private func lookDropped() -> Bool {
        if app.launchArguments == lookArguments { return false }
        launches += 1
        lookArguments = app.launchArguments
        return true
    }

    /// The open vault list in a process started in [look]. Where the drivers' wait started the app again on the way,
    /// without the look, the app is started in the look once more, once.
    private func startAtVault(_ look: Look) {
        launch(look)
        reachNewVault()
        if !lookDropped() { return }
        print("N2 pictures note: the app was started again without the look \(look.name) on the way to the vault; it is started in the look once more")
        launch(look)
        reachNewVault()
        if lookDropped() {
            XCTFail("the app was started again without the look \(look.name) on the way to the vault, twice; on show: \(newScreenOnShow())")
        }
    }

    /// The device's biometric as the test runner reads it, the way the app reads it: known once the policy was asked
    /// about, whatever the answer.
    private func runnerBiometry() -> LABiometryType {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        return context.biometryType
    }

    // MARK: - Password health's offer

    /// From the open vault list in [look]: in the test's first look, a new login under a stamped name with a short
    /// password, its id read off its page; then Settings and its press of the health page, the login's own check press
    /// on the tab of the logins by when they were last checked, and the check answered as one that did not work, so the
    /// page offers the login a new password and its page. That tab lists the logins whose last check did not work first,
    /// newest first, so every later look finds the same login at the tab's top. The login's id, or nil after a failure.
    /// No seeded login is checked here.
    private func offerForOwnLogin(_ what: String, _ look: Look) -> String? {
        let itemId: String
        if let added = ownLoginId {
            itemId = added
        } else {
            let name = "N2 pictures \(what) \(Int(Date().timeIntervalSince1970))"
            guard addNewLogin(named: name, user: Self.ownUser, password: Self.ownPassword),
                  let id = openNewEntry(named: name)
            else { return nil }
            pressNew(newItemBack, "the way back of the new login's page")
            expectNewScreen(.vaultList, timeout: 30)
            ownLoginId = id
            itemId = id
        }
        openNewHealth()
        chooseNewHealthTab("checked", words: "Last checked")
        pressNew(element("vault.health.checked." + itemId + ".check"), "the new login's own check press on the health page")
        pressNew(element("vault.health.run.1." + itemId + ".answer.bad"), "the check's answer that the new login did not work")
        let offer = element(Self.offerOpenPrefix + itemId)
        if !waitUntil(30, { offer.exists }) {
            dumpTree(app, as: "n2-pictures-no-offer")
            XCTFail("the health page offered nothing for the new login within 30 s of the check's answer that it did not work, in the look \(look.name); \(newHealthOnShow())")
            return nil
        }
        return itemId
    }

    // MARK: - The lock screen

    /// The lock screen with quick unlock on, from its top down to its Sign out, in each look. It is locked by the vault
    /// list's own Lock press every time, as a start asks for a face by itself and a lock does not: the first look opens
    /// the vault by its master password, turns quick unlock on and leaves Settings, each later start opens it by a
    /// matching face. Settings' Lock runs the same lock, but at the largest text it stands thousands of points down
    /// Settings' page, more drags away than a test has time for. Quick unlock is off again at the end, and, where the
    /// test stops before that, once it has stopped, by a sign-out at the lock screen (`signOutAtTheLockScreen`), with
    /// no drag through Settings' page.
    private func pictureLockScreens(_ screen: String) {
        XCTAssertTrue(Biometrics.setEnrolled(true), "the simulator's biometric could not be enrolled")
        addTeardownBlock {
            guard self.quickUnlockLeftOn else { return }
            print("N2 pictures note: quick unlock is turned off by a sign-out at the lock screen after a test that stopped with it on")
            self.signOutAtTheLockScreen()
            self.lookDropped()
        }
        for (index, look) in Self.looks.enumerated() {
            if index == 0 {
                startAtVault(look)
                quickUnlockLeftOn = true
                turnOnNewQuickUnlock()
                leaveNewSettingsPage()
            } else {
                launch(look)
                expectNewScreen(.locked)
                expectNewLockQuick()
                openNewVaultByFace()
            }
            lockNewFromList()
            expectNewLockQuick()
            let settled = waitUntil(20) { self.newLockQuick.exists && self.newLockQuick.isEnabled }
            XCTAssertTrue(settled, "the lock screen's quick unlock press did not stand enabled within 20 s in the look \(look.name); \(newQuickUnlockOnShow())")
            pictureScreenfuls(screen, look, downTo: Self.lockSignOutId, settling: newLockQuick)
        }
        signOutAtTheLockScreen()
        lookDropped()
        quickUnlockLeftOn = false
    }

    /// Quick unlock off with no drag through Settings' page: a sign-out ends the session on this device, and its
    /// quick-unlock record with it. A new start in the first look; where the lock screen offers quick unlock, the
    /// start's own ask for a face is answered by a matching face, and the vault list's own Lock brings the lock screen
    /// back with no ask of the system over it. Then the lock screen's sign-out press, the yes of its question, and the
    /// yes of its second question where changes wait to be sent, tapped until it goes, as a tap in its first moment on
    /// show does nothing; the first screen must then stand. An app that starts on the first screen is signed out
    /// already, and nothing more is done.
    private func signOutAtTheLockScreen() {
        launch(Self.looks[0])
        if currentNewScreen() == .firstRun {
            print("N2 pictures note: the app started on the first screen, signed out already")
            return
        }
        expectNewScreen(.locked)
        if waitUntil(30, { self.newLockQuick.exists }) {
            openNewVaultByFace()
            lockNewFromList()
        } else {
            print("N2 pictures note: the lock screen offered no quick unlock within 30 s; it is signed out where it stands")
        }
        pressNew(element(Self.lockSignOutId), "the lock screen's sign-out press")
        pressNew(element("lock.signOutAsk.yes.first"), "the yes of the lock screen's sign-out question")
        let second = element("lock.signOutAsk.yes.second")
        if !waitUntil(60, { self.currentNewScreen() == .firstRun || second.exists }) {
            dumpTree(app, as: "n2-pictures-not-signed-out")
            XCTFail("neither the first screen nor the second question of the lock screen's sign-out came within 60 s of the yes of its question; on show: \(newScreenOnShow())")
            return
        }
        for _ in 0..<5 {
            if !second.exists { break }
            pressNew(second, "the yes of the second question of the lock screen's sign-out")
            _ = waitUntil(5) { !second.exists }
        }
        expectNewScreen(.firstRun, timeout: 60)
    }

    // MARK: - Pictures, drags and what shows

    /// The most time one test's accessibility audits may take, in seconds. Past it, a picture's screen is not audited,
    /// and its file says so, so the audits never carry a test past its own time allowance.
    private static let auditSecondsAllowed: TimeInterval = 90
    /// The time this test's accessibility audits have taken so far, in seconds. It is set back to nothing as each try
    /// ends (`tearDown`), in case a later try of the test runs in the same object.
    private var auditSecondsTaken: TimeInterval = 0

    /// A picture named [name], taken once [body] has run and [mark] stands still, kept as every step's own, and a line
    /// in the test log that names it. Then the screen is audited for accessibility (`auditAccessibility`), once per
    /// screen and look: a screen pictured screenful by screenful carries the screenful's number in its name
    /// (`n2-<screen>-<number>-<look>`), and only its first screenful is audited. Once this test's audits have taken
    /// `auditSecondsAllowed`, a screen's audit is written down as not run, with the reason. What the audit finds never
    /// fails the test; an app that is not in front for it does, at [file] and [line], the caller's own.
    private func picture(_ name: String, settling mark: XCUIElement? = nil, file: StaticString = #filePath, line: UInt = #line, _ body: () -> Void = {}) {
        step(name) {
            body()
            if let mark {
                settle(mark)
            }
        }
        print("N2 pictures: " + name)
        let laterScreenful = name.split(separator: "-").contains { (Int($0) ?? 0) > 1 }
        if laterScreenful {
            return
        }
        if auditSecondsTaken < Self.auditSecondsAllowed {
            auditSecondsTaken += auditAccessibility(name, file: file, line: line)
        } else {
            auditAccessibility(name, notRun: "this test's audits have already taken \(Int(auditSecondsTaken)) s, the most they may take in one test", file: file, line: line)
        }
    }

    /// The screen on show, from its top, pictured down to the element [lastId], a picture per screenful: between two
    /// pictures one slow drag (`dragUp`) moves the rows up by a little more than half of the part that shows, so the
    /// pictures overlap. Gives the ids of [watched] wholly on show in any of the pictures. One that a snapshot of the
    /// list places off the screen is not looked at any closer, as each closer look takes a second or more. Where a drag
    /// left the screen where it stood, [lastId] where it was, or every mark of the list on show where [lastId] is not
    /// built, and [lastId] is not wholly on show in the picture after it, the test fails at once and no other drag is
    /// made; so it does where [lastId] is not on show after the limit of screenfuls.
    @discardableResult
    private func pictureScreenfuls(_ screen: String, _ look: Look, downTo lastId: String, settling mark: XCUIElement, watching watched: [String] = []) -> Set<String> {
        let last = element(lastId)
        var seen = Set<String>()
        // What shows, to tell whether a drag moved the screen: [lastId] with its frame where it is built, or else the
        // marks of the list on show that meet [part] (`newListMarks`), by name, each with its frame; a press fixed over
        // the list is no mark. Empty where nothing is read.
        let whatShows = { (part: CGRect) -> [(frame: CGRect, name: String)] in
            if let frame = self.frameOnScreen(last) { return [(frame: frame, name: lastId)] }
            let marks = (self.newListMarks(at: CGPoint(x: part.midX, y: part.midY)) ?? [:]).filter { part.intersects($0.value) }
            return marks.map { (frame: $0.value, name: $0.key) }.sorted { $0.name < $1.name }
        }
        // The screenful before this one: what showed before its drag, and that drag's number and points. Nil before the
        // first drag.
        var earlier: (shown: [(frame: CGRect, name: String)], drag: String)?
        // The sheet the screen stands in, if one does, read once: a page that takes its place only after the look that
        // follows a drag is then told before the next drag.
        let sheet = newSheetOnShow
        for number in 1...Self.screenfulLimit {
            picture("n2-\(screen)-\(number)-\(look.name)", settling: mark)
            let left = watched.filter { !seen.contains($0) }
            var marks: [String: CGRect] = [:]
            if !left.isEmpty {
                marks = newListMarks(at: CGPoint(x: Screen.bounds.midX, y: Screen.bounds.midY)) ?? [:]
            }
            for id in left {
                if let frame = marks[id], !frame.intersects(Screen.bounds) { continue }
                if wholeOnShow(element(id)) { seen.insert(id) }
            }
            if wholeOnShow(last) { return seen }
            guard let part = shownPart(holding: last) else {
                dumpTree(app, as: "n2-pictures-no-part-" + screen)
                XCTFail("\(screen): no part of the screen to drag in could be measured after \(number) pictures in the look \(look.name); on show: \(newScreenOnShow())")
                return seen
            }
            let shown = whatShows(part)
            // The end is told first, above: where [lastId] is wholly on show, the pictures end there, whether the drag
            // before moved the screen or the screen already stood at its end. Past it, a screenful that shows what the one
            // before showed, each thing read with its name and within a point of where it was, follows a drag that left
            // the screen where it stood: no drag moves it, so the test fails at once and no other drag is made. It is read
            // after the picture's settling, so the screen is at rest.
            if let earlier, !shown.isEmpty, shown.count == earlier.shown.count {
                let stood = zip(earlier.shown, shown).allSatisfy({ (pair) -> Bool in
                    let (was, now) = pair
                    return was.name == now.name && abs(was.frame.minX - now.frame.minX) < 1 && abs(was.frame.minY - now.frame.minY) < 1
                })
                if stood {
                    let what = shown.map { "\($0.name) at \($0.frame)" }.joined(separator: "; ")
                    dumpTree(app, as: "n2-pictures-still-" + screen)
                    XCTFail("\(screen): \(earlier.drag), after \(number - 1) pictures in the look \(look.name), left the screen where it stood, with \(lastId) not wholly on show; what did not move, read in the part that shows, \(part): \(what); no other drag is made; on show: \(newScreenOnShow())")
                    return seen
                }
            }
            let ran = dragUp(part.height * 0.55, in: part, holding: last, number: number, sheet: sheet) ?? "not made, as the app's frame could not be read"
            earlier = (shown: shown, drag: "drag \(number), \(ran)")
        }
        dumpTree(app, as: "n2-pictures-too-long-" + screen)
        XCTFail("\(screen): \(lastId) was not wholly on show after \(Self.screenfulLimit) pictures in the look \(look.name); on show: \(newScreenOnShow())")
        return seen
    }

    /// [row] wholly on show by the fewest drags up that bring its bottom above the bottom of the part that shows, so
    /// what stands above it stays on show where there is room; one not built yet is looked for by drags of half that
    /// part. Six drags at most.
    private func bringUp(_ row: XCUIElement) {
        let sheet = newSheetOnShow
        for number in 1...6 {
            if wholeOnShow(row) { return }
            guard let part = shownPart(holding: row) else { return }
            if let frame = frameOnScreen(row) {
                let below = frame.maxY - part.maxY + 16
                if below <= 0 { return }
                dragUp(below, in: part, holding: row, number: number, sheet: sheet)
            } else {
                dragUp(part.height * 0.5, in: part, holding: row, number: number, sheet: sheet)
            }
        }
    }

    /// One slow drag up, planned [move] points long, 24 at least and 55 hundredths of [part] at most, from eight tenths of
    /// [part]'s height, with [element] the one the drags bring up and [number] the drag's own. It is made as the drivers
    /// make theirs (`dragNewListClear`): from a point clear of every press or, where there is none, beside them. It is
    /// shorter where such a start leaves no room for all of it. The test fails where a press took it, or where [sheet],
    /// the one that stood before the first drag, no longer stands with its page. The finger stands still before it
    /// lifts, so the rows stop where it lets go. Gives where the drag ran, or nil where no drag was made.
    @discardableResult
    private func dragUp(_ move: CGFloat, in part: CGRect, holding element: XCUIElement, number: Int, sheet: String?) -> String? {
        guard let whole = (try? app.snapshot())?.frame, whole.width >= 1, whole.height >= 1 else { return nil }
        let distance = min(part.height * 0.55, max(24, move))
        let from = part.minY + part.height * 0.8
        let before = frameOnScreen(element).map { "\($0.midY)" } ?? "not built"
        let made = dragNewListClear(x: part.minX + 8, beside: part.minX + 1, from: from, to: from - distance, in: part, app: whole,
                                    keepEnd: false, hold: 0.2, number: number, before: before, holding: element,
                                    sheet: sheet, told: "a drag for a picture")
        return made?.ran
    }

    /// The part of the scroll view holding [element] that shows, above the keyboard where one is up, as the drivers
    /// measure it; the window stands in where no scroll view holds the element.
    private func shownPart(holding element: XCUIElement) -> CGRect? {
        shownPartOfScrollView(holding: element, above: keyboardTop() ?? .greatestFiniteMagnitude)
    }

    private func frameOnScreen(_ element: XCUIElement) -> CGRect? {
        element.exists ? (try? element.snapshot())?.frame : nil
    }

    /// Whether [element] is wholly on show: hittable, with its frame inside the part that shows. One taller than that
    /// part counts where its middle lies inside it.
    private func wholeOnShow(_ element: XCUIElement) -> Bool {
        guard let rect = frameOnScreen(element), element.isHittable, let part = shownPart(holding: element) else { return false }
        if rect.height > part.height {
            return rect.midY >= part.minY && rect.midY <= part.maxY
        }
        return rect.minY >= part.minY - 1 && rect.maxY <= part.maxY + 1
    }

    /// Waits until [mark] stands still, the same frame at two looks 0.3 s apart, so a sheet's coming or a drag has
    /// ended before a picture; 15 looks at most. A mark that is not there is not waited for.
    private func settle(_ mark: XCUIElement) {
        var before = frameOnScreen(mark)
        for _ in 0..<15 {
            guard before != nil else { return }
            Thread.sleep(forTimeInterval: 0.3)
            let now = frameOnScreen(mark)
            if now == before { return }
            before = now
        }
    }
}
