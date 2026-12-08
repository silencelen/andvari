import XCTest

/// Pictures of the new engine's screens drawn over the made-up demo vault, for the app's product page. Each test starts
/// a new process of a Debug build with the new screens' argument and one of the two demo arguments, in English, and
/// takes its pictures through `step`. No server is used: nothing is signed in to, and no address or password is typed.
///
/// The first check of every launch is hostile to its own setup: it proves the made-up vault is on show before any
/// picture is taken. A build that links the release framework hands out no demo and starts as it always does, so these
/// tests fail at that check instead of taking pictures of something else.
///
/// The file's name does not begin with N and the file of parts names no class of it, so the three parts of the UI-test
/// workflow never run it; the workflow's job of pictures runs this class alone, on a large phone.
final class DemoPicturesTests: UITestCase {
    /// The launch argument of a Debug build that draws over the demo vault, signed in and open.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// The launch argument of a Debug build that draws over the made-up first run, signed out.
    private static let demoFirstRunArgument = "-AndvariDemoFirstRun"
    /// The launch argument that, beside the demo vault's, builds it with quick unlock off and its question asked in front.
    private static let demoQuickQuestionArgument = "-AndvariDemoQuickQuestion"
    /// A card only the demo vault holds: its entry in the list proves the demo is on show.
    private static let demoCard = "Everyday Visa"
    /// The demo's login that carries a one-time code.
    private static let demoCodeLogin = "GitHub"
    /// The demo's login that carries a passkey.
    private static let demoPasskeyLogin = "Google"
    /// The demo's shared vault.
    private static let demoSharedVault = "Home"
    /// The personal vault's id in the made-up vault content.
    private static let demoPersonalVaultId = "00000000-0000-4000-8000-000000000001"
    /// The one-time code's value on an item's page.
    private static let codeValueId = "vault.item.code.value"
    /// The passkey's row on an item's page.
    private static let passkeyRowId = "vault.item.passkey"
    /// The backup press of Settings' section Vault backup, and the title of the export page it opens.
    private static let backupPressId = "vault.settings.backup.backup"
    private static let exportTitleId = "vault.export.title"
    /// The two answers of the quick-unlock question in front of the vault's list.
    private static let quickFrontYesId = "vault.quickFront.yes"
    private static let quickFrontNoId = "vault.quickFront.no"
    /// The system's own switch for the text size, at its largest.
    private static let largestTextArguments = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// A member's Remove press on the members page, followed by the model's number of the member; once pressed, its
    /// question stands under the same id, with its yes and its cancel at that id and ".yes" or ".cancel".
    private static let memberRemovePrefix = "vault.sharing.members.remove."

    /// A new process of the app, on the new screens, over the demo that [demoArgument] names, in English, with the
    /// arguments [extra] after the others.
    private func launchDemo(_ demoArgument: String, adding extra: [String] = []) {
        app.terminate()
        var arguments = [UITestCase.newScreensArgument, demoArgument, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        arguments.append(contentsOf: extra)
        app.launchArguments = arguments
        app.launch()
    }

    /// A new process over the demo vault, with the arguments [extra] added, and the proof that it is the demo: the vault
    /// list stands and lists the demo's card. Where the card is not built yet the list is dragged to it, then back to its
    /// top, a bounded number of times. False, with the test failed, where the demo is not on show.
    private func launchOverDemoVault(adding extra: [String] = [], file: StaticString = #filePath, line: UInt = #line) -> Bool {
        launchDemo(Self.demoVaultArgument, adding: extra)
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "demo-vault-no-list")
            XCTFail("the demo vault is not on show: no vault list came within 60 s of a launch with \(Self.demoVaultArgument), so this build does not draw over the demo (only a Debug build that links the debug framework does); on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        let card = newVaultEntry(named: Self.demoCard)
        var dragged = false
        if !waitUntil(10, { card.exists }) {
            dragged = true
            _ = reachNewEntry(card)
        }
        if !card.exists {
            dumpTree(app, as: "demo-vault-not-the-demo")
            XCTFail("the demo vault is not on show: the vault list stands but does not list the demo's card, so it is drawn over another vault; on show: \(newScreenOnShow())", file: file, line: line)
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

    /// The first screen, signed out. A launch over the demo vault comes first and must show the demo's card: the first
    /// run of a build that links the release framework looks the same, so only that launch can tell the two apart. Then
    /// a new process over the made-up first run must show the first screen and no vault list.
    func test01_FirstRun() {
        guard launchOverDemoVault() else { return }
        launchDemo(Self.demoFirstRunArgument)
        if !waitUntil(60, { self.currentNewScreen() == .firstRun }) {
            dumpTree(app, as: "demo-no-first-run")
            XCTFail("the made-up first run is not on show: its first screen did not come within 60 s of a launch with \(Self.demoFirstRunArgument); on show: \(newScreenOnShow())")
            return
        }
        if newVaultSearchField.exists {
            dumpTree(app, as: "demo-first-run-with-list")
            XCTFail("the made-up first run is not on show alone: a vault list stands beside its first screen")
            return
        }
        step("1-first-run") {
            expectNewScreen(.firstRun, timeout: 10)
        }
    }

    /// The vault list of the personal vault.
    func test02_VaultList() {
        guard launchOverDemoVault() else { return }
        step("2-vault-list") {
            chooseNewListVault(id: Self.demoPersonalVaultId, "the personal vault")
            if !waitUntil(30, { self.newVaultEntry(named: Self.demoCodeLogin).exists }) {
                dumpTree(app, as: "demo-personal-list")
                XCTFail("the list of the personal vault does not list the demo's login with a one-time code within 30 s; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The page of the login with a one-time code, its code on show.
    func test03_LoginOneTimeCode() {
        guard launchOverDemoVault() else { return }
        step("3-github-one-time-code") {
            guard openNewEntry(named: Self.demoCodeLogin) != nil else {
                XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
                return
            }
            let code = element(Self.codeValueId)
            if !waitUntil(30, { code.exists }) {
                dumpTree(app, as: "demo-no-code")
                XCTFail("the login's page shows no one-time code within 30 s of its opening; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The health page.
    func test04_PasswordHealth() {
        guard launchOverDemoVault() else { return }
        step("4-password-health") {
            openNewHealth()
        }
    }

    /// The members of the shared vault. The picture waits until the page has come to rest: the vault row's Members
    /// press, drawn while the page still moves, lands over a line of text otherwise.
    func test05_SharedVaultMembers() {
        guard launchOverDemoVault() else { return }
        var root: String?
        XCTContext.runActivity(named: "5-open-home-members") { _ in
            openNewSharing()
            root = openNewMembersPage(ofVaultNamed: Self.demoSharedVault)
            if root == nil {
                XCTFail("the members page of the demo's shared vault did not open; on show: \(newScreenOnShow())")
            }
        }
        guard let root = root else { return }
        let rested = waitUntilAtRest(element(root + ".members"), element(newMembersTitleId))
        step(rested ? "5-home-members" : "5-home-members-not-at-rest") {}
    }

    /// Whether [press] and [title] both stand still within the rig's usual bound: each frame within a point of itself
    /// at two looks one poll apart. An element missing at a look does not stand.
    private func waitUntilAtRest(_ press: XCUIElement, _ title: XCUIElement) -> Bool {
        var seenPress: CGRect?
        var seenTitle: CGRect?
        return waitUntil(20) {
            let pressFrame = (try? press.snapshot())?.frame
            let titleFrame = (try? title.snapshot())?.frame
            let beforePress = seenPress
            let beforeTitle = seenTitle
            seenPress = pressFrame
            seenTitle = titleFrame
            guard let pressFrame, let titleFrame, let beforePress, let beforeTitle else { return false }
            return self.sameWithinAPoint(beforePress, pressFrame) && self.sameWithinAPoint(beforeTitle, titleFrame)
        }
    }

    /// Two frames are the same where every edge differs by less than a point (the rig's own rest measure).
    private func sameWithinAPoint(_ a: CGRect, _ b: CGRect) -> Bool {
        let edges: [(CGFloat, CGFloat)] = [(a.minX, b.minX), (a.maxX, b.maxX), (a.minY, b.minY), (a.maxY, b.maxY)]
        return edges.allSatisfy { abs($0.0 - $0.1) < 1 }
    }

    /// The page of the login with a passkey, its passkey's row on show.
    func test06_LoginPasskey() {
        guard launchOverDemoVault() else { return }
        step("6-google-passkey") {
            guard openNewEntry(named: Self.demoPasskeyLogin) != nil else {
                XCTFail("the page of the demo's login with a passkey did not open; on show: \(newScreenOnShow())")
                return
            }
            let passkey = element(Self.passkeyRowId)
            reachNewRow(passkey)
            if !waitUntil(30, { passkey.exists }) {
                dumpTree(app, as: "demo-no-passkey")
                XCTFail("the login's page shows no passkey within 30 s of its opening; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The page that makes a backup file, opened by Settings' backup press.
    func test07_ExportBackup() {
        guard launchOverDemoVault() else { return }
        step("7-export-backup") {
            openNewSettingsPage()
            let press = element(Self.backupPressId)
            if !expectNewFeatureRow(press, "the backup press of Settings") { return }
            pressNew(press, "the backup press of Settings")
            let title = element(Self.exportTitleId)
            if !waitUntil(30, { title.exists }) {
                dumpTree(app, as: "demo-no-export")
                XCTFail("the page that makes a backup file did not come within 30 s of the backup press of Settings; on show: \(newFeatureOnShow(title))")
            }
        }
    }

    /// The quick-unlock question in front of the vault's list, as after the vault's first opening on a phone, then the
    /// list without it once Not now is pressed. No face is enrolled and Turn on is never pressed.
    func test08_QuickUnlockQuestion() {
        guard launchOverDemoVault(adding: [Self.demoQuickQuestionArgument]) else { return }
        let yes = element(Self.quickFrontYesId)
        let no = element(Self.quickFrontNoId)
        step("8-quick-unlock-question") {
            if !waitUntil(30, { yes.exists && no.exists }) {
                dumpTree(app, as: "demo-no-quick-question")
                XCTFail("the quick-unlock question does not stand in front of the list within 30 s of a launch with \(Self.demoQuickQuestionArgument); on show: \(newScreenOnShow())")
            }
        }
        step("8-quick-unlock-question-not-now") {
            pressNew(no, "Not now of the quick-unlock question")
            if !waitUntil(30, { !yes.exists && !no.exists }) {
                dumpTree(app, as: "demo-quick-question-stays")
                XCTFail("the quick-unlock question still stands 30 s after its Not now was pressed; on show: \(newScreenOnShow())")
                return
            }
            let card = newVaultEntry(named: Self.demoCard)
            if !waitUntil(10, { card.exists }) {
                _ = reachNewEntry(card)
            }
            if !card.exists {
                dumpTree(app, as: "demo-quick-question-no-card")
                XCTFail("the list no longer lists the demo's card after the quick-unlock question went; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The question before a member's removal, drawn in place of the first Remove press on the members page of the
    /// shared vault, then its cancel. Nothing is removed: the yes is never pressed.
    func test09_MemberRemovalQuestion() {
        pictureMemberRemovalQuestion(adding: [], as: "9-member-removal-question")
    }

    /// The vault list of the personal vault, as the second picture shows it, at the largest text size.
    func test10_VaultListLargestText() {
        guard launchOverDemoVault(adding: Self.largestTextArguments) else { return }
        XCTContext.runActivity(named: "10-choose-the-personal-vault") { _ in
            chooseNewListVault(id: Self.demoPersonalVaultId, "the personal vault")
        }
        let listed = waitUntil(30, { self.newVaultEntry(named: Self.demoCodeLogin).exists })
        if !listed {
            dumpTree(app, as: "demo-personal-list-largest-text")
        }
        step(listed ? "10-vault-list-largest-text" : "10-vault-list-largest-text-not-there") {}
    }

    /// The question before a member's removal, as the ninth picture shows it, at the largest text size. Nothing is
    /// removed: the yes is never pressed.
    func test11_MemberRemovalQuestionLargestText() {
        pictureMemberRemovalQuestion(adding: Self.largestTextArguments, as: "11-member-removal-question-largest-text")
    }

    /// The quick-unlock question in front of the vault's list, as the eighth picture shows it, at the largest text size.
    /// No face is enrolled, and neither Turn on nor Not now is pressed.
    func test12_QuickUnlockQuestionLargestText() {
        guard launchOverDemoVault(adding: [Self.demoQuickQuestionArgument] + Self.largestTextArguments) else { return }
        let yes = element(Self.quickFrontYesId)
        let no = element(Self.quickFrontNoId)
        let asked = waitUntil(30, { yes.exists && no.exists })
        if !asked {
            dumpTree(app, as: "demo-no-quick-question-largest-text")
        }
        step(asked ? "12-quick-unlock-question-largest-text" : "12-quick-unlock-question-largest-text-not-there") {}
    }

    /// The account's deletion opened inside Settings, its address field empty. Nothing is typed and nothing is deleted.
    func test13_AccountDeletionPage() {
        guard launchOverDemoVault() else { return }
        XCTContext.runActivity(named: "13-open-settings") { _ in
            openNewSettingsPage()
        }
        let open = newDeletionOpen
        let field = newDeletionEmailField
        if !waitUntil(10, { open.exists }) {
            reachNewRow(open)
        }
        var opened = false
        if open.exists {
            pressNew(open, "Settings' press that opens the deletion")
            opened = waitUntil(30, { field.exists })
        }
        if !opened {
            dumpTree(app, as: "demo-no-deletion")
        }
        step(opened ? "13-account-deletion-empty" : "13-account-deletion-empty-not-there") {}
    }

    /// Over the demo vault with the arguments [extra] added: the members page of the shared vault, as the fifth picture
    /// opens it, then its first Remove press pressed and the question that stands in its place, pictured as [picture];
    /// then the question's cancel. Where the press or the question does not come, the picture is taken of what stands
    /// under [picture] with "-not-there" at its end, and the case goes on green. The yes is never pressed.
    private func pictureMemberRemovalQuestion(adding extra: [String], as picture: String) {
        guard launchOverDemoVault(adding: extra) else { return }
        var root: String?
        XCTContext.runActivity(named: picture + "-open-home-members") { _ in
            openNewSharing()
            root = openNewMembersPage(ofVaultNamed: Self.demoSharedVault)
            if root == nil {
                XCTFail("the members page of the demo's shared vault did not open; on show: \(newScreenOnShow())")
            }
        }
        guard root != nil else { return }
        let remove = newElement(beginningWith: Self.memberRemovePrefix)
        if !waitUntil(10, { remove.exists }) {
            reachNewRow(remove)
        }
        if !remove.exists {
            dumpTree(app, as: "demo-no-member-remove")
            step(picture + "-not-there") {}
            return
        }
        // The question's parts begin with the same words as the press, so the press's own id is kept before it is pressed.
        let removeId = remove.identifier
        let yes = element(removeId + ".yes")
        let cancel = element(removeId + ".cancel")
        pressNew(element(removeId), "the first member's Remove press of the shared vault")
        let asked = waitUntil(30, { yes.exists })
        if !asked {
            dumpTree(app, as: "demo-no-member-removal-question")
        }
        step(asked ? picture : picture + "-not-there") {}
        if !asked || !cancel.exists { return }
        pressNew(cancel, "Cancel of the question before a member's removal")
        if !waitUntil(30, { !yes.exists }) {
            dumpTree(app, as: "demo-member-removal-question-stays")
        }
    }
}
