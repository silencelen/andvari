import XCTest

/// Pictures and accessibility audits of five screens in four looks, drawn over the made-up demo vault (a Debug build
/// started with `-AndvariDemoVault`; no server): the lock screen, the vault list, the page of the demo's login with a
/// one-time code, that login's editor in its sheet, and the top of Settings' sheet, each at the default text size and at
/// the largest accessibility size, in light and in dark; at the default size in light, the editor's question before
/// leaving too; in every look but the largest size in dark, the account's deletion in Settings, which counts the changes
/// and the kept vault that go with it; in every look but the default size in dark, the second step of Settings' sign-out
/// question, which says that a vault kept under Recently removed goes too. A fifth test, at the default size in light,
/// pictures and audits the other screens the demo reaches with no sign-out: the screens of the made-up first run's
/// sign-in as far as its form, Settings' first section, the page of shared vaults, the members page of the demo's shared
/// vault and a member's menu, Password health, and the page of a made-up recovery kit with its check. Every picture is
/// followed by the audit of the screen it shows (`auditAccessibility`), which writes its findings beside the pictures:
/// what it finds never fails a test, and an app that is not in front for it does.
///
/// Nothing is saved, and the only thing typed is the demo login's name, into the vault list's search, to open it: the
/// lock screen is left by a new start of the app, the editor by its question's yes with nothing changed, the sign-in's
/// form by a new start with its fields empty, a member's menu by a new start with no press made in it, the account's
/// deletion by its Close, and the sign-out question by the test's end with its second yes not pressed; nobody signs in
/// or out, no account is deleted, the login's one-time code is never shown, and the kit's check is pictured empty.
///
/// The class is drawn over the demo vault, which only the debug Kotlin framework hands out, so the file of parts gives
/// it part 0: the workflow's job of pictures runs it, on a large phone.
final class N2AccessibilityMatrixTests: UITestCase {
    /// A look the screens are pictured and audited in: the end of each picture's name, and what the app is started with.
    private struct Look {
        let name: String
        let arguments: [String]
    }

    /// The system's own switch for the text size, at its largest.
    private static let largestText = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// English, as the demo's pictures are taken.
    private static let english = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
    /// The app's own choice of look, which a release build reads too, then the text size.
    private static let lightDefault = Look(name: "light-default", arguments: ["-appearance", "light"])
    private static let darkDefault = Look(name: "dark-default", arguments: ["-appearance", "dark"])
    private static let lightLargest = Look(name: "light-ax5", arguments: ["-appearance", "light"] + N2AccessibilityMatrixTests.largestText)
    private static let darkLargest = Look(name: "dark-ax5", arguments: ["-appearance", "dark"] + N2AccessibilityMatrixTests.largestText)

    /// The launch argument of a Debug build that draws over the demo vault, signed in and open.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// The launch argument that, beside the demo vault's, has its sign-out count one vault kept under Recently removed,
    /// and its account's deletion that vault and two changes not sent. Nothing else of the demo changes.
    private static let demoKeptVaultArgument = "-AndvariDemoKeptVault"
    /// The launch argument of a Debug build that draws over a made-up first run, signed out, its first screen on show.
    private static let demoFirstRunArgument = "-AndvariDemoFirstRun"
    /// The server choice's public instance, which the made-up first run offers.
    private static let publicServerId = "signInServer.public"
    /// The launch argument of a Debug build that draws over a recovery kit just made in Settings, signed in, its page on
    /// show over the open vault.
    private static let demoKitArgument = "-AndvariDemoKitInSettings"
    /// A card only the demo vault holds: its entry in the list proves the demo is on show.
    private static let demoCard = "Everyday Visa"
    /// The demo's login that carries a one-time code.
    private static let demoCodeLogin = "GitHub"
    /// The demo's shared vault.
    private static let demoSharedVault = "Home"
    /// Settings' first section: the presses of the Sharing page, Password health and the Trash.
    private static let firstSectionRowIds = ["vault.settings.pages.sharing", "vault.settings.pages.health", "vault.settings.pages.trash"]
    /// A member's entry on the members page, and the Remove press in that entry's menu, each followed by the model's
    /// number of the member. An entry with a menu of the member's presses is a button; this account's own is not.
    private static let memberEntryPrefix = "vault.sharing.members.list."
    private static let memberRemovePrefix = "vault.sharing.members.remove."
    /// The kit page's press on to its check, and the check's first field and its confirm press.
    private static let kitSavedNextId = "vault.kit.savedNext"
    private static let kitFirstGroupId = "vault.kit.group0"
    private static let kitConfirmId = "vault.kit.confirm"
    /// The id that the parts of Settings' sign-out question begin with.
    private static let signOutAskId = "vault.settings.signOutAsk"
    /// The id that the lines of the account's deletion on what goes from this phone unsent begin with, and its Close.
    private static let deletionLostPrefix = "vault.settings.deletion.lost."
    private static let deletionCloseId = "vault.settings.deletion.close"

    // MARK: - The four looks

    /// The five screens at the default text size in light, the editor's question before leaving among them, then the
    /// account's deletion and the sign-out question of Settings.
    func test01_DefaultSizeLight() {
        guard pictureFiveScreens(Self.lightDefault, withLeaveQuestion: true) else { return }
        pictureDeletion(Self.lightDefault)
        pictureSignOutQuestion(Self.lightDefault)
    }

    /// The five screens at the default text size in dark, then the account's deletion in Settings.
    func test02_DefaultSizeDark() {
        guard pictureFiveScreens(Self.darkDefault, withLeaveQuestion: false) else { return }
        pictureDeletion(Self.darkDefault)
    }

    /// The five screens at the largest accessibility text size in light, then the account's deletion and the sign-out
    /// question of Settings.
    func test03_LargestTextLight() {
        guard pictureFiveScreens(Self.lightLargest, withLeaveQuestion: false) else { return }
        pictureDeletion(Self.lightLargest)
        pictureSignOutQuestion(Self.lightLargest)
    }

    /// The five screens at the largest accessibility text size in dark, then Settings' sign-out question.
    func test04_LargestTextDark() {
        guard pictureFiveScreens(Self.darkLargest, withLeaveQuestion: false) else { return }
        pictureSignOutQuestion(Self.darkLargest)
    }

    /// At the default text size in light, the other screens: first the sign-in's, as far as its form; then Settings'
    /// first section, the page of shared vaults, the members page and a member's menu, Password health, and the kit's
    /// page and its check. A launch over the demo vault comes first and must show the demo's card: the first run of a
    /// build that links the release framework looks the same as the made-up one, so only that launch tells them apart.
    func test05_DefaultSizeLightOtherScreens() {
        let look = Self.lightDefault
        guard launchOverDemoVault(look) else { return }
        pictureSignIn(look)
        guard launchOverDemoVault(look) else { return }
        openNewSettingsPage()
        pictureSettingsFirstSection(look)
        leaveNewSettingsPage()
        guard pictureSharing(look) else { return }
        guard launchOverDemoVault(look) else { return }
        pictureAndAudit("ax-health-" + look.name, settling: newHealthTitle) {
            openNewHealth()
        }
        pictureKitPages(look)
    }

    // MARK: - The screens

    /// In [look]: the lock screen, reached by the vault list's Lock press; then, in a new start, the vault list, the page
    /// of the demo's login with a one-time code as it opens (the code hidden), that login's editor in its sheet, and the
    /// top of Settings' sheet over the vault list; each pictured, then audited. The editor is left by its Cancel and its
    /// question's yes, with nothing changed; where [withLeaveQuestion], the question is pictured and audited before its
    /// yes. Settings stays open at the end. False where the test failed on the way.
    @discardableResult
    private func pictureFiveScreens(_ look: Look, withLeaveQuestion: Bool) -> Bool {
        guard launchOverDemoVault(look) else { return false }
        pictureAndAudit("ax-lock-" + look.name, settling: newLockPasswordField) {
            lockNewFromList()
        }
        guard launchOverDemoVault(look) else { return false }
        pictureAndAudit("ax-vault-list-" + look.name, settling: newVaultSettingsPress)
        var opened: String?
        pictureAndAudit("ax-item-code-" + look.name, settling: newItemBack) {
            opened = openNewEntry(named: Self.demoCodeLogin)
        }
        guard let itemId = opened else { return false }
        var editor: String?
        pictureAndAudit("ax-editor-" + look.name, settling: newEditorBack) {
            editor = openNewItemEditor(itemId: itemId)
        }
        guard let root = editor else { return false }
        if withLeaveQuestion {
            var yes: XCUIElement?
            pictureAndAudit("ax-editor-leave-" + look.name) {
                pressNew(element(root + ".back"), "the editor's Cancel")
                yes = newOverButton(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving", timeout: 15, anywhere: false)
                if let yes {
                    matrixSettle(yes)
                }
            }
            guard yes != nil else { return false }
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
        } else {
            leaveNewEditor()
        }
        expectNewScreen(.itemPage, timeout: 30)
        pressNew(newItemBack, "the way back of the login's page")
        expectNewScreen(.vaultList, timeout: 30)
        pictureAndAudit("ax-settings-top-" + look.name, settling: newSettingsBack) {
            openNewSettingsPage()
        }
        return newSettingsTitle.exists
    }

    /// In [look], with Settings open: opens the account's deletion, brings the last of its lines on what goes from this
    /// phone unsent on show, then pictures and audits it, and closes it. Nothing is typed and nothing is deleted.
    private func pictureDeletion(_ look: Look) {
        let line = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND label CONTAINS %@", Self.deletionLostPrefix, "without sending anything"
        )).firstMatch
        pictureAndAudit("ax-delete-account-" + look.name, settling: line) {
            flingSettingsToItsFoot()
            pressNew(newDeletionOpen, "the press of Settings that opens the account's deletion")
            matrixExpect(line, "the line that nothing of it is sent", after: "the press that opens the account's deletion", in: look)
            _ = reachNewRow(line)
        }
        pressNew(element(Self.deletionCloseId), "the deletion's Close")
        matrixExpect(newDeletionOpen, "the press that opens the account's deletion", after: "the deletion's Close", in: look)
    }

    /// In [look], with Settings open: presses Sign out and the first question's yes, brings the second question to its
    /// line that the vault kept under Recently removed goes too, then pictures and audits it. The second yes is not
    /// pressed.
    private func pictureSignOutQuestion(_ look: Look) {
        let line = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND label CONTAINS %@", Self.signOutAskId + ".line.", "Recently removed"
        )).firstMatch
        pictureAndAudit("ax-sign-out-" + look.name, settling: line) {
            flingSettingsToItsFoot()
            pressNew(newSettingsSignOut, "the sign-out press of Settings")
            pressNew(element(Self.signOutAskId + ".yes.first"), "the yes of the first sign-out question")
            matrixExpect(element(Self.signOutAskId + ".yes.second"), "the second sign-out question", after: "the yes of the first", in: look)
            matrixExpect(line, "the line that the kept vault goes too", after: "the yes of the first sign-out question", in: look)
            _ = reachNewRow(line)
        }
    }

    /// Settings, open at its top, brought to where its Sign out is at most two screens away. At the largest text size
    /// Sign out stands many screens down, and reaching it by a press's own slow drags takes long. These drags are
    /// quick, sixteen at most, and run at the screen's edge, beside the rows, where no press takes them.
    private func flingSettingsToItsFoot() {
        let low = app.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.8))
        let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.25))
        for _ in 0..<16 {
            guard let at = matrixFrame(of: newSettingsSignOut), at.minY > app.frame.height * 2 else { return }
            low.press(forDuration: 0.05, thenDragTo: high, withVelocity: .fast, thenHoldForDuration: 0)
        }
    }

    /// In [look]: a new start over the made-up first run, then its sign-in's road as far as the sign-in form, each screen
    /// pictured and audited once it stands: the first screen, the choice of how to sign in, the choice of the server, and
    /// the form with its fields empty. Nothing is typed and nobody signs in. False where the test failed on the way.
    @discardableResult
    private func pictureSignIn(_ look: Look) -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoFirstRunArgument] + Self.english + look.arguments
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .firstRun }) {
            dumpTree(app, as: "ax-matrix-no-first-run")
            XCTFail("the made-up first run is not on show: its first screen did not come within 60 s of a launch with \(Self.demoFirstRunArgument) in the look \(look.name); on show: \(newScreenOnShow())")
            return false
        }
        pictureAndAudit("ax-first-" + look.name, settling: newFirstRunSignIn)
        let choice = newSignInChoicePasswordPress
        pictureAndAudit("ax-sign-in-choice-" + look.name, settling: choice) {
            pressNew(newFirstRunSignIn, "the first screen's sign-in press")
            matrixExpect(choice, "the choice to sign in with a password", after: "the first screen's sign-in press", in: look)
        }
        guard choice.exists else { return false }
        let publicServer = element(Self.publicServerId)
        pictureAndAudit("ax-sign-in-server-" + look.name, settling: publicServer) {
            pressNew(choice, "the choice to sign in with a password")
            matrixExpect(publicServer, "the server choice's public instance", after: "the choice to sign in with a password", in: look)
        }
        guard publicServer.exists else { return false }
        let password = newSignInPasswordField
        pictureAndAudit("ax-sign-in-" + look.name, settling: password) {
            pressNew(publicServer, "the server choice's public instance")
            matrixExpect(password, "the sign-in form's password field", after: "the server choice's public instance", in: look)
        }
        return password.exists
    }

    /// Settings' first section in [look], with Settings open: where each of its presses can be tapped at Settings' top,
    /// the picture and audit of Settings' top in the same look, taken in that look's test of the five screens, hold the
    /// section, and none is taken again; else the Trash's press is brought on show, and the section is pictured and
    /// audited.
    private func pictureSettingsFirstSection(_ look: Look) {
        let rows = Self.firstSectionRowIds.map { element($0) }
        if rows.allSatisfy({ safelyHittable($0) }) {
            print("AX matrix note: Settings' first section is on show at its top in the look \(look.name); the picture and audit of Settings' top in the same look, in that look's test of the five screens, hold it")
            return
        }
        pictureAndAudit("ax-settings-first-" + look.name, settling: rows[2]) {
            if !reachNewRow(rows[2]) {
                print("AX matrix note: the Trash's press of Settings' first section could not be brought on show in the look \(look.name); the picture shows what stands")
            }
        }
    }

    /// From the vault list in [look]: the page of shared vaults, the members page of the demo's shared vault, and the menu
    /// of the first member's entry that has one; each pictured, then audited. No press of the menu is made: the next
    /// start of the app ends it. False where the test failed on the way.
    private func pictureSharing(_ look: Look) -> Bool {
        pictureAndAudit("ax-sharing-" + look.name, settling: newSharingTitle) {
            openNewSharing()
        }
        var root: String?
        pictureAndAudit("ax-members-" + look.name, settling: element(newMembersTitleId)) {
            root = openNewMembersPage(ofVaultNamed: Self.demoSharedVault)
        }
        guard root != nil else { return false }
        let member = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", Self.memberEntryPrefix)).firstMatch
        if !waitUntil(10, { member.exists }) {
            _ = reachNewRow(member, quietWhereTheListStands: true)
        }
        if !member.exists {
            dumpTree(app, as: "ax-matrix-no-member-menu")
            XCTFail("the members page of the demo's shared vault \(Self.demoSharedVault) shows no member's entry with a menu in the look \(look.name); on show: \(newScreenOnShow())")
            return false
        }
        _ = reachNewEntry(member)
        let removeId = Self.memberRemovePrefix + String(member.identifier.dropFirst(Self.memberEntryPrefix.count))
        // Where no button of the page has the Remove's words before the menu opens, the Remove is looked for anywhere.
        let onPage = newHittableButtons(words: "Remove").count
        var remove: XCUIElement?
        pictureAndAudit("ax-member-menu-" + look.name) {
            pressNew(member, "the first member's entry with a menu on the members page")
            remove = newOverButton(removeId, words: "Remove", "the Remove press in the member's menu", anywhere: onPage == 0)
            if let remove {
                matrixSettle(remove)
            }
        }
        return remove != nil
    }

    /// In [look]: a new start over the made-up recovery kit just made in Settings, its page pictured and audited as it
    /// opens; then its press on to the kit's check, and the check, empty, pictured and audited. Nothing is typed.
    private func pictureKitPages(_ look: Look) {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoKitArgument] + Self.english + look.arguments
        app.launch()
        let next = element(Self.kitSavedNextId)
        if !waitUntil(60, { next.exists }) {
            dumpTree(app, as: "ax-matrix-no-kit")
            XCTFail("the made-up kit is not on show: no press on to its check came within 60 s of a launch with \(Self.demoKitArgument) in the look \(look.name), so this build does not draw over the made-up kit (only a Debug build that links the debug framework does); on show: \(newScreenOnShow())")
            return
        }
        pictureAndAudit("ax-kit-" + look.name, settling: next)
        let first = element(Self.kitFirstGroupId)
        let confirm = element(Self.kitConfirmId)
        pictureAndAudit("ax-kit-check-" + look.name, settling: confirm) {
            pressNew(next, "the kit's press on to its check")
            if !waitUntil(30, { first.exists && confirm.exists }) {
                dumpTree(app, as: "ax-matrix-no-kit-check")
                XCTFail("the kit's check did not come within 30 s of its press on from the kit (no first field and no confirm press) in the look \(look.name); on show: \(newScreenOnShow())")
            }
        }
    }

    // MARK: - Starts, pictures and audits

    /// A new start of the app over the demo vault in [look], in English, and the proof that it is the demo: the vault
    /// list stands and lists the demo's card. Where the card is not built yet the list is dragged to it, then back to its
    /// top. False, with the test failed, where the demo is not on show.
    private func launchOverDemoVault(_ look: Look) -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoVaultArgument, Self.demoKeptVaultArgument] + Self.english + look.arguments
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "ax-matrix-no-demo-vault")
            XCTFail("the demo vault is not on show: no vault list came within 60 s of a launch with \(Self.demoVaultArgument) in the look \(look.name), so this build does not draw over the demo (only a Debug build that links the debug framework does); on show: \(newScreenOnShow())")
            return false
        }
        let card = newVaultEntry(named: Self.demoCard)
        var dragged = false
        if !waitUntil(10, { card.exists }) {
            dragged = true
            _ = reachNewEntry(card, waitsAfter: true)
        }
        if !card.exists {
            dumpTree(app, as: "ax-matrix-not-the-demo")
            XCTFail("the demo vault is not on show: the vault list stands in the look \(look.name) but does not list the demo's card, so it is drawn over another vault; on show: \(newScreenOnShow())")
            return false
        }
        if dragged {
            for _ in 0..<6 {
                app.swipeDown()
            }
            Thread.sleep(forTimeInterval: 1)
        }
        return true
    }

    /// A picture named [name], taken once [body] has run and [mark] stands still, kept as every step's own; a line in
    /// the test log that names it; then the accessibility audit of the screen it shows. What the audit finds never fails
    /// the test; an app that is not in front for it does, at [file] and [line], the caller's own.
    private func pictureAndAudit(_ name: String, settling mark: XCUIElement? = nil, file: StaticString = #filePath, line: UInt = #line, _ body: () -> Void = {}) {
        step(name) {
            body()
            if let mark {
                matrixSettle(mark)
            }
        }
        print("AX matrix: " + name)
        auditAccessibility(name, file: file, line: line)
    }

    /// Waits up to 30 s for [mark], named [what], to come after the press [press]; where it does not, the tree is kept
    /// and the test fails.
    private func matrixExpect(_ mark: XCUIElement, _ what: String, after press: String, in look: Look) {
        if !waitUntil(30, { mark.exists }) {
            dumpTree(app, as: "ax-matrix-not-after-press")
            XCTFail("\(what) did not come within 30 s of \(press) in the look \(look.name); on show: \(newScreenOnShow())")
        }
    }

    /// Waits until [mark] stands still, the same frame at two looks 0.3 s apart, so a sheet's coming has ended before a
    /// picture; 15 looks at most. A mark that is not there is not waited for.
    private func matrixSettle(_ mark: XCUIElement) {
        var before = matrixFrame(of: mark)
        for _ in 0..<15 {
            guard before != nil else { return }
            Thread.sleep(forTimeInterval: 0.3)
            let now = matrixFrame(of: mark)
            if now == before { return }
            before = now
        }
    }

    private func matrixFrame(of element: XCUIElement) -> CGRect? {
        element.exists ? (try? element.snapshot())?.frame : nil
    }
}
