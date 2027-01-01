import XCTest

/// What the phone shows after a page with a typed name and a typed password goes, written down for the app's fields as they
/// are released and for each other form of them (FieldForms.swift). This class is a record: none of its tests fails for what
/// the phone shows. One fails where the app did not take its form, where a way out of a page could not be taken, or where a
/// page that stays lost what was typed into it.
///
/// Each form has two tests, so that neither comes near the time that a test may take. One leaves the sign-in's page by its
/// Back and by its answer; the other leaves a new login's editor by its Save, by its way back with the yes of the question,
/// and by a lock. After each page went, the test looks every 0.3 s for 8 s, with nothing in between that waits: every wait of
/// these tests answers the system's questions. It also writes down what the bar over the keyboard holds over each field.
/// Each line starts with N9x: in the test log, and all of a test's lines are kept together as text. The tests with andvari
/// off as the phone's AutoFill provider come first, then those with it on, which take one answer and one Save alone.
final class N9xFieldFormsTests: UITestCase {
    private var form = ""
    private var lines: [String] = []

    override func tearDown() {
        if !lines.isEmpty {
            keepText(lines.joined(separator: "\n"), as: "lines")
        }
        super.tearDown()
    }

    func test01_AsReleased_SignIns() { signIns([]) }
    func test02_AsReleased_Logins() { logins([]) }
    func test03_A_SignIns() { signIns(["A"]) }
    func test04_A_Logins() { logins(["A"]) }
    func test05_A2_SignIns() { signIns(["A2"]) }
    func test06_A2_Logins() { logins(["A2"]) }
    func test07_B_SignIns() { signIns(["B"]) }
    func test08_B_Logins() { logins(["B"]) }
    func test09_B2_SignIns() { signIns(["B2"]) }
    func test10_B2_Logins() { logins(["B2"]) }
    func test11_B3_SignIns() { signIns(["B3"]) }
    func test12_B3_Logins() { logins(["B3"]) }
    func test13_AAndB_SignIns() { signIns(["A", "B"]) }
    func test14_AAndB_Logins() { logins(["A", "B"]) }
    func test15_D_SignIns() { signIns(["D"]) }
    func test16_D_Logins() { logins(["D"]) }
    func test17_A2AndB2AndB3AndD_SignIns() { signIns(["A2", "B2", "B3", "D"]) }
    func test18_A2AndB2AndB3AndD_Logins() { logins(["A2", "B2", "B3", "D"]) }
    func test19_AsReleasedOnceMore_SignIns() { signIns([]) }
    func test20_AsReleasedOnceMore_Logins() { logins([]) }
    func test21_AsReleasedWithAndvariOn_SignIns() { signIns([], andvariOn: true) }
    func test22_AsReleasedWithAndvariOn_Logins() { logins([], andvariOn: true) }
    func test23_AAndBWithAndvariOn_SignIns() { signIns(["A", "B"], andvariOn: true) }
    func test24_AAndBWithAndvariOn_Logins() { logins(["A", "B"], andvariOn: true) }
    func test25_A2AndB2AndB3AndDWithAndvariOn_SignIns() { signIns(["A2", "B2", "B3", "D"], andvariOn: true) }
    func test26_A2AndB2AndB3AndDWithAndvariOn_Logins() { logins(["A2", "B2", "B3", "D"], andvariOn: true) }

    // MARK: - One form

    /// The phone's setting, then the app, started with the arguments of its form.
    private func start(_ forms: [String], _ andvariOn: Bool) {
        executionTimeAllowance = 900
        form = forms.isEmpty ? "released" : forms.joined(separator: "+")
        step("provider") {
            setNewAutoFillProvider(on: andvariOn)
            say("andvari=\(andvariOn ? "on" : "off") ios=\(ProcessInfo.processInfo.operatingSystemVersionString)")
        }
        app.launchArguments = [UITestCase.newScreensArgument] + forms.map { "-AndvariField" + $0 }
        app.launch()
        step("form") {
            waitForNewScreen()
            if forms.isEmpty {
                XCTAssertFalse(formLine.exists, "the app draws the line of a form, and it was started with none")
            } else {
                require(formLine, "the app's line of its fields' form")
                XCTAssertTrue(formLine.label.hasPrefix(form + " "), "the app took another form than \(form): \(formLine.label)")
            }
        }
    }

    /// The sign-in's page, left twice by its Back, then by its answer: three times, or once with andvari on.
    private func signIns(_ forms: [String], andvariOn: Bool = false) {
        start(forms, andvariOn)
        step("sign-in-keys") {
            toFirstScreen()
            toSignIn()
            sayBar(over: newSignInEmailField, "email")
            sayBar(over: newSignInPasswordField, "master-password")
        }
        if !andvariOn {
            for turn in 1...2 {
                step("back-\(turn)") {
                    toSignIn()
                    typeSignIn(then: "")
                    if turn == 1 { shot("sign-in-typed") }
                    pressNew(element("signIn.back"), "the sign-in's Back")
                    look("back", turn) { !self.newSignInPasswordField.exists }
                }
            }
        }
        for turn in 1...(andvariOn ? 1 : 3) {
            step("answer-\(turn)") {
                if turn > 1 {
                    lockNewFromList()
                    toFirstScreen()
                }
                toSignIn()
                typeSignIn(then: "\n")
                look("answer", turn) { !self.newSignInPasswordField.exists }
                expectNewScreen(.vaultList)
            }
        }
    }

    /// A new login's editor, left by its Save, twice, or once with andvari on; then by its way back and by a lock.
    private func logins(_ forms: [String], andvariOn: Bool = false) {
        let saves = andvariOn ? 1 : 2
        start(forms, andvariOn)
        step("vault") {
            reachNewVault()
        }
        for turn in 1...saves {
            step("save-\(turn)") {
                guard let typed = typeNewLogin(withKeys: turn == 1) else { return }
                pressNew(element(typed.root + ".save"), "the new login's Save")
                look("save", turn) { !self.element(typed.root + ".password").exists }
                expectNewScreen(.vaultList)
                if turn == saves { expectKept(typed) }
            }
        }
        if andvariOn { return }
        step("leave") {
            guard let typed = typeNewLogin() else { return }
            let field = element(typed.root + ".password")
            pressNew(newEditorBack, "the editor's way back")
            pressNewOver(typed.root + ".leave.keep", words: "Keep editing", "the answer that stays in the editor")
            _ = waitUntil(10) { !self.newSomethingOver }
            XCTAssertEqual(newHiddenMarks(field), typed.password.count, "the editor stayed, and its password field lost what was typed")
            pressNew(newEditorBack, "the editor's way back, once more")
            pressNewOver(typed.root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
            look("leave", 1) { !field.exists }
            expectNewScreen(.vaultList)
        }
        step("lock") {
            guard let typed = typeNewLogin() else { return }
            XCUIDevice.shared.press(.home)
            // Away for 3 s, with nothing that waits: leaving the app locks it.
            Thread.sleep(forTimeInterval: 3)
            app.activate()
            look("lock", 1) { !self.element(typed.root + ".password").exists }
            expectNewScreen(.locked)
            typeNewUnlock()
            expectNewScreen(.vaultList)
        }
    }

    // MARK: - The pages

    private var formLine: XCUIElement { element("new-root-fields") }

    /// The first screen. A start with an account on the phone stands on the lock screen, whose own sign-out leads there.
    private func toFirstScreen() {
        guard let screen = waitForNewScreen() else { return }
        if screen == .firstRun { return }
        if screen != .locked {
            reachNewVault()
            lockNewFromList()
        }
        pressNew(element("lock.signOut"), "the lock screen's sign-out")
        pressNew(element("lock.signOutAsk.yes.first"), "the yes of the lock screen's sign-out")
        let second = element("lock.signOutAsk.yes.second")
        _ = waitUntil(60) { self.currentNewScreen() == .firstRun || second.exists }
        for _ in 0..<5 where second.exists {
            pressNew(second, "the yes of the sign-out's second question")
            _ = waitUntil(5) { !second.exists }
        }
        expectNewScreen(.firstRun)
    }

    /// The sign-in's page, from the first screen or from a page between the two.
    private func toSignIn() {
        for _ in 0..<8 {
            guard let screen = waitForNewScreen() else { return }
            switch screen {
            case .signIn:
                return
            case .firstRun:
                pressNew(newFirstRunSignIn, "the first screen's sign-in press")
            case .signInChoice:
                pressNew(newSignInChoicePasswordPress, "the sign-in's choice of email and password")
            case .serverAddress:
                chooseNewServer()
            case .trustGate:
                pressNew(newTrustGateConfirm, "the Trust Gate's confirm press")
            default:
                XCTFail("no way to the sign-in's page from \(newScreenOnShow())")
                return
            }
            waitToLeaveNewScreen(screen, after: "the press that leads on", timeout: 60)
        }
        XCTFail("the sign-in's page was not reached in eight screens; on show: \(newScreenOnShow())")
    }

    private func typeSignIn(then key: String) {
        clearField(newSignInEmailField)
        enter(Fixture.email, into: newSignInEmailField, what: "the sign-in's email field")
        clearField(newSignInPasswordField)
        enter(Fixture.password + key, into: newSignInPasswordField, what: "the sign-in's password field")
    }

    /// A new login's editor from the vault list, with a name, a username and a password typed; [withKeys]: the bar over the
    /// keyboard is written down first, over the username and over the password.
    private func typeNewLogin(withKeys: Bool = false) -> (root: String, name: String, password: String)? {
        guard let root = openNewLoginForm() else { return nil }
        let user = element(root + ".username")
        let field = element(root + ".password")
        if withKeys {
            sayBar(over: user, "username")
            sayBar(over: field, "password")
        }
        let stamp = newRunStamp()
        let name = "Forms " + stamp
        let password = "Ff3-" + stamp + "-kD8s"
        reachNewRow(element(root + ".name"))
        enter(name, into: element(root + ".name"), what: "the new login's name field")
        enter("nora", into: user, what: "the new login's username field")
        reachNewRow(field)
        enter(password, into: field, what: "the new login's password field")
        XCTAssertEqual(newHiddenMarks(field), password.count, "the new login's password field does not hold what was typed")
        if withKeys { shot("login-typed") }
        return (root, name, password)
    }

    /// The login as it was saved shows the username and the password that were typed.
    private func expectKept(_ typed: (root: String, name: String, password: String)) {
        guard let itemId = openNewEntry(named: typed.name) else { return }
        let user = element("vault.item.username.value")
        require(user, "the login page's username")
        XCTAssertEqual(user.label, "nora", "the login's page shows another username than was typed")
        guard let shown = revealNewItemPassword(itemId: itemId) else { return }
        XCTAssertEqual(shown, typed.password, "the login's page shows another password than was typed")
        pressNew(newItemBack, "the item page's way back")
        expectNewScreen(.vaultList)
    }

    // MARK: - What is written down

    private func say(_ words: String) {
        let line = "N9x: form=\(form) \(words)"
        lines.append(line)
        print(line)
    }

    /// After the page of one round was left: every 0.3 s whether a question of the system's stands, until 8 s after the page
    /// went ([gone]), for 45 s at most. Nothing here waits or answers. Where one stands, its picture is kept, and only then
    /// is it answered.
    private func look(_ round: String, _ turn: Int, _ gone: () -> Bool) {
        let start = Date()
        say("looks after=\(round)-\(turn)")
        let since = { String(format: "%.1f", Date().timeIntervalSince(start)) }
        var seenAt = "-"
        var wentAt = "-"
        var went: Date?
        while true {
            if systemSavePromptUp {
                seenAt = since()
                break
            }
            if went == nil && gone() {
                went = Date()
                wentAt = since()
            }
            let end = went?.addingTimeInterval(8) ?? start.addingTimeInterval(45)
            if Date() >= end { break }
            Thread.sleep(forTimeInterval: 0.3)
        }
        if seenAt != "-" {
            shot("\(round)-\(turn)-seen")
            answerSystemAlerts()
            _ = waitUntil(10) { !self.systemSavePromptUp }
        }
        say("round=\(round)-\(turn) seen=\(seenAt) went=\(wentAt) app=[\(formLine.exists ? formLine.label : "-")]")
        if seenAt == "-" && went == nil {
            XCTFail("the page of the round \(round) still stood 45 s after it was left; on show: \(newScreenOnShow())")
        }
    }

    /// What the bar over the keyboard holds over [field], read for 3 s, each label once.
    private func sayBar(over field: XCUIElement, _ name: String) {
        if !focusNewHiddenField(field, "the field \(name)") { return }
        _ = waitUntil(10) { self.app.keyboards.firstMatch.exists }
        let bar = app.otherElements.matching(identifier: "SystemInputAssistantView").firstMatch
        let end = Date().addingTimeInterval(3)
        var labels: Set<String> = []
        while Date() < end {
            if bar.exists, let top = try? bar.snapshot() {
                var pending: [XCUIElementSnapshot] = top.children
                while let next = pending.popLast() {
                    let label = next.label.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
                    if !label.isEmpty { labels.insert(label) }
                    pending.append(contentsOf: next.children)
                }
            }
            Thread.sleep(forTimeInterval: 0.5)
        }
        say("bar=\(name) holds=\(labels.isEmpty ? "-" : labels.sorted().joined(separator: " | "))")
    }
}
