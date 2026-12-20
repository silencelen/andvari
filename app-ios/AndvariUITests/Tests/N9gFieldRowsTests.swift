import XCTest

/// Field rows with more than one press on the new engine's screens (a Debug build started with the new screens'
/// argument), against the test server: a website row with its open and copy presses, a website that is not opened, and
/// Settings' account ID as a field with its copy. Each test starts the app anew and reaches the open vault list by its
/// own way. A login a test adds has a name of its own for each run. Each look a page is checked in is a test of its
/// own, in a process of its own, so that every test ends well inside its time allowance.
final class N9gFieldRowsTests: UITestCase {
    /// The system's switch for the text size, at its largest.
    private static let largestTextArguments = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// The app's own choice of look, set to light for this process whatever the system's look is.
    private static let lightArguments = ["-appearance", "light"]
    /// Its tests must end with a line of their own, never by the allowance's cut, so a reach here stops 90 s before it.
    override class var reachStopsBeforeTheAllowance: Bool { true }

    /// The seeded site login's website row offers an open press to the left of its copy, in the look the process starts
    /// with at the default text size, and the item page's way back leads to the vault list.
    func test01_AWebsiteOpensBesideItsCopy() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("site-opens") {
            guard openNewEntry(named: Fixture.siteItem) != nil else { return }
            expectNewWebsiteRow(opens: true)
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList)
        }
    }

    /// Settings shows the account ID as one field row, with its copy press beside it and no title row of its own; a copy
    /// of it is confirmed as an item field's is, with the press's copied word and the line of the copy under the field.
    func test02_SettingsShowsTheAccountIdAsOneFieldWithItsCopy() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("account-id") {
            openNewSettings()
            expectNewAccountIdField()
        }
        step("account-id-copied") {
            copyNewAccountId()
        }
    }

    /// A login added for this run through the app's own editor, whose website carries a name before its host, offers no
    /// open press, and the line under its row says it is not opened, in the look the process starts with at the default
    /// text size.
    func test03_ALoginAddedWithANameBeforeItsHostSaysItsWebsiteIsNotOpened() {
        let stamp = newRunStamp()
        let name = "Fields Refused " + stamp
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("login-added") {
            addNewLogin(named: name, user: "tom", password: "Rf7-" + stamp + "-qT2m", site: "https://tom@example.com/sign-in")
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("refused") {
            guard openNewEntry(named: name) != nil else { return }
            expectNewWebsiteRow(opens: false)
        }
    }

    /// At the largest text size: the seeded site login's website row offers its open press beside its copy, and the
    /// seeded login whose website carries a name before its host offers none and says it is not opened.
    func test04_AtTheLargestTextASiteOpensBesideItsCopyAndANameBeforeItsHostIsNotOpened() {
        bothWebsiteRows(in: "largest-text", Self.largestTextArguments)
    }

    /// In the light look: the seeded site login's website row offers its open press beside its copy, and the seeded
    /// login whose website carries a name before its host offers none and says it is not opened.
    func test05_InTheLightLookASiteOpensBesideItsCopyAndANameBeforeItsHostIsNotOpened() {
        bothWebsiteRows(in: "light", Self.lightArguments)
    }

    /// At the largest text size in the light look: the seeded site login's website row offers its open press beside its
    /// copy, and the seeded login whose website carries a name before its host offers none and says it is not opened.
    func test06_AtTheLargestTextInTheLightLookASiteOpensBesideItsCopyAndANameBeforeItsHostIsNotOpened() {
        bothWebsiteRows(in: "largest-text-light", Self.largestTextArguments + Self.lightArguments)
    }

    /// Both website rows in a process started in [look], with [extra] after the new screens' own argument, as
    /// launchNewScreens() starts the app: the seeded site login's opens beside its copy, and the seeded login whose
    /// website carries a name before its host (`Fixture.namedHostItem`) says it is not opened.
    private func bothWebsiteRows(in look: String, _ extra: [String]) {
        app.launchArguments = [UITestCase.newScreensArgument] + extra
        app.launch()
        step("vault-" + look) {
            reachNewVault()
        }
        step("site-opens-" + look) {
            guard openNewEntry(named: Fixture.siteItem) != nil else { return }
            expectNewWebsiteRow(opens: true)
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList)
        }
        step("refused-" + look) {
            guard openNewEntry(named: Fixture.namedHostItem) != nil else { return }
            expectNewWebsiteRow(opens: false)
        }
    }
}
