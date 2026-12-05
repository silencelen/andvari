import XCTest

/// Password health and the deletion of an account on the new engine's screens (a Debug build started with the new
/// screens' argument). Each test starts the app anew and brings the state it needs itself, whatever the one before left.
/// The deletion test deletes only the second, empty account the seed tool made for it, and leaves the app signed out.
final class N3HealthAndDeletionTests: UITestCase {
    /// Set as test 02's sign-in as the throwaway account starts, and cleared at that test's end: a failure on the way
    /// leaves it set, and the tearDown then signs the throwaway account out, so that the tests after it do not meet the
    /// throwaway account where they expect the seeded one.
    private var throwawayMayBeSignedIn = false

    override func tearDown() {
        if throwawayMayBeSignedIn {
            throwawayMayBeSignedIn = false
            signOutOfThrowawayLeftSignedIn()
        }
        super.tearDown()
    }

    /// After test 02 failed on its way: the app started anew, which opens on the lock screen where an account is signed
    /// in; the throwaway account's master password there; and, only where Settings then shows the throwaway account's
    /// address, the sign-out of the new screens. Where no account is signed in, or Settings shows another account,
    /// nothing is signed out. Every wait is bounded; what it came to is printed to the test log with a line that starts
    /// with throwaway:, and a failure of the sign-out itself is said after the test's own.
    private func signOutOfThrowawayLeftSignedIn() {
        continueAfterFailure = true
        shot("throwaway-may-be-signed-in")
        print("throwaway: test 02 ended before its end with the throwaway account possibly signed in; it is signed out here")
        app.terminate()
        launchNewScreens()
        var screen: NewScreen?
        let launched = waitUntil(30) {
            screen = self.currentNewScreen()
            return screen != nil
        }
        if !launched {
            print("throwaway: none of the new screens came within 30 s of the launch, so nothing is signed out; on show: \(newScreenOnShow())")
            return
        }
        if screen == .locked {
            let field = newLockPasswordField
            clearField(field)
            enter(Fixture.throwawayPassword + "\n", into: field, what: "the lock screen's password field")
            if !waitUntil(60, { self.newVaultSettingsPress.exists }) {
                print("throwaway: the throwaway account's master password did not open a vault within 60 s, so nothing is signed out; on show: \(newScreenOnShow())")
                return
            }
        } else if !newVaultSettingsPress.exists {
            print("throwaway: no account is open after the launch, so nothing is signed out; on show: \(newScreenOnShow())")
            return
        }
        pressNew(newVaultSettingsPress, "the vault list's Settings press")
        let shown = newSettingsEmailLine
        if !waitUntil(30, { shown.exists }) {
            print("throwaway: Settings drew no line of the account's address within 30 s, so nothing is signed out; \(newDeletionOnShow())")
            return
        }
        let address = withoutBreakMarks(shown.label).lowercased()
        if address != Fixture.throwawayEmail.lowercased() || address == Fixture.email.lowercased() {
            print("throwaway: Settings shows the account \(address), not the throwaway one, so it is left signed in")
            return
        }
        pressNew(newSettingsBack, "the way back of Settings")
        if !waitUntil(30, { self.newVaultSettingsPress.exists }) {
            print("throwaway: the vault list did not come within 30 s of the way back of Settings, so nothing is signed out; \(newDeletionOnShow())")
            return
        }
        signOutOfNewVault()
        print("throwaway: the throwaway account was signed out; on show: \(newScreenOnShow())")
    }

    /// From the vault list's Password health, a check run of the logins never checked records only what the person
    /// answers: the first login is answered as one that worked, the run is stopped, and that login's line no longer
    /// reads as it did while it was never checked.
    func test01_PasswordHealthRecordsACheckOfALogin() {
        var itemId = ""
        var stateBefore = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("health") {
            openNewHealth()
            let counts = newElement(beginningWith: "vault.health.tile.")
            if !waitUntil(30, { counts.exists }) {
                dumpTree(app, as: "no-health-counts")
                XCTFail("the health page drew none of its counts within 30 s; \(newHealthOnShow())")
            }
        }
        step("run") {
            guard let root = startNewHealthCheckOfNeverChecked() else { return }
            guard let id = newHealthRunItemId(of: root) else {
                XCTFail("the run's first login has no item id in its row id \(root); \(newHealthOnShow())")
                return
            }
            itemId = id
            let state = newHealthCheckedState(of: itemId)
            if !waitUntil(15, { state.exists }) {
                dumpTree(app, as: "no-checked-line-of-the-run-login")
                XCTFail("the login the run stands on has no line among the logins by when they were last checked; \(newHealthOnShow())")
                return
            }
            stateBefore = state.label
            answerNewHealthCheckWorked(root: root, itemId: itemId)
        }
        step("stopped") {
            stopNewHealthCheck()
        }
        step("recorded") {
            // The run is over here: its rows are gone, and the login's own check press, drawn only while no run is on,
            // stands again.
            XCTAssertTrue(!newHealthRunRow.exists, "a row of the check run still stands after its stop; \(newHealthOnShow())")
            let press = element("vault.health.checked." + itemId + ".check")
            if !waitUntil(30, { press.exists }) {
                dumpTree(app, as: "no-login-check-press-after-the-run")
                XCTFail("the checked login's own check press did not stand again within 30 s of the run's stop; \(newHealthOnShow())")
                return
            }
            let state = newHealthCheckedState(of: itemId)
            let changed = waitUntil(30) { state.exists && state.label != stateBefore }
            if !changed {
                dumpTree(app, as: "check-not-recorded")
                let now = state.exists ? state.label : "no line"
                XCTFail("the checked login's line still reads as before the check (before: \(stateBefore); now: \(now)); \(newHealthOnShow())")
            }
        }
    }

    /// Settings' deletion deletes the throwaway account once its address and master password are typed, and the app
    /// ends on the first screen, not in the vault. Before the delete press the account on show must be the throwaway
    /// one, by Settings' line of the account's address, read before the card opens and again with it open. After the
    /// deletion, a sign-in with that address and master password is refused: the sign-in stays, with the answer said
    /// above it, and no vault opens.
    func test02_DeletingTheThrowawayAccountLeavesTheAppOnTheFirstScreen() {
        var throwawayShown = false
        launchNewScreens()
        step("signed-out") {
            reachNewFirstRun()
            expectNewScreen(.firstRun)
        }
        step("throwaway-signed-in") {
            // Set before the sign-in: a failure inside it may come once the account is already open.
            throwawayMayBeSignedIn = true
            signInNewAs(email: Fixture.throwawayEmail, password: Fixture.throwawayPassword, what: "the throwaway account")
        }
        step("settings-of-the-throwaway") {
            openNewSettings()
            throwawayShown = newSettingsShowThrowaway()
        }
        if !throwawayShown {
            XCTFail("the deletion was not pressed: the account on show could not be told to be the throwaway one; \(newDeletionOnShow())")
            return
        }
        step("deletion-open") {
            openNewDeletion()
            // The card's line that asks for the address stands with the fields. The address typed below must match the
            // account's own for the delete to go on, so the seeded account would refuse it as well.
            if !waitUntil(20, { self.newDeletionTypeEmail.exists }) {
                dumpTree(app, as: "no-deletion-address-line")
                XCTFail("the deletion's line that asks for the account's address did not stand within 20 s; \(newDeletionOnShow())")
            }
            // Settings is read again with the card open: the account on show is still the throwaway one.
            throwawayShown = newSettingsShowThrowaway()
        }
        if !throwawayShown {
            XCTFail("the deletion was not pressed: with the card open the account on show could not be told to be the throwaway one; \(newDeletionOnShow())")
            return
        }
        step("fields-typed") {
            fillNewDeletion(email: Fixture.throwawayEmail, password: Fixture.throwawayPassword)
        }
        step("deleted") {
            pressNew(newDeletionDelete, "the deletion's delete press")
            if !waitUntil(90, { self.currentNewScreen() == .firstRun }) {
                dumpTree(app, as: "not-deleted")
                XCTFail("the first screen did not come within 90 s of the delete press; \(newDeletionOnShow())")
                return
            }
            XCTAssertTrue(!newVaultSettingsPress.exists, "the vault still stands after the deletion; \(newDeletionOnShow())")
        }
        step("sign-in-reached-after-the-deletion") {
            // The road a sign-in takes from the first screen; the server's address and the Trust Gate are asked only
            // where the app does not hold them from before, so each screen is acted on as it comes.
            var reached = false
            for _ in 0..<6 {
                guard let screen = waitForNewScreen(30) else { return }
                if screen == .signIn {
                    reached = true
                    break
                }
                switch screen {
                case .firstRun:
                    pressNew(newFirstRunSignIn, "the first screen's sign-in press")
                    waitToLeaveNewScreen(screen, after: "the first screen's sign-in press", timeout: 20)
                case .signInChoice:
                    pressNew(newSignInChoicePasswordPress, "the sign-in's choice of email and password")
                    waitToLeaveNewScreen(screen, after: "the choice of email and password", timeout: 20)
                case .serverAddress:
                    chooseNewServer()
                    waitToLeaveNewScreen(screen, after: "the server's Connect press", timeout: 60)
                case .trustGate:
                    expectNewTrustGateOrigin()
                    pressNew(newTrustGateConfirm, "the Trust Gate's confirm press")
                    waitToLeaveNewScreen(screen, after: "the Trust Gate's confirm press", timeout: 60)
                default:
                    dumpTree(app, as: "deleted-sign-in-met-" + screen.rawValue)
                    XCTFail("on the way to the sign-in after the deletion the new screen \(screen.rawValue) came, where only the first screen and the sign-in's own screens belong; \(newDeletionOnShow())")
                    return
                }
            }
            if !reached {
                dumpTree(app, as: "deleted-sign-in-not-reached")
                XCTFail("the sign-in was not reached in six screens after the deletion; \(newDeletionOnShow())")
            }
        }
        step("deleted-account-refused") {
            // A refusal of the sign-in is said above the screen, in the frame's line, and the sign-in stays. That line
            // must not stand before the typing, or the refusal could not be told from an earlier answer.
            let said = newSaidLine
            if !waitUntil(10, { !said.exists }) {
                dumpTree(app, as: "said-before-the-deleted-sign-in")
                XCTFail("an answer was already said above the sign-in before the deleted account's password was typed; \(newDeletionOnShow())")
                return
            }
            let address = newSignInEmailField
            let master = newSignInPasswordField
            if !waitUntil(20, { address.exists && master.exists }) {
                dumpTree(app, as: "deleted-sign-in-no-fields")
                XCTFail("the sign-in's email and password fields did not both stand within 20 s; \(newDeletionOnShow())")
                return
            }
            clearField(address)
            enter(Fixture.throwawayEmail, into: address, what: "the sign-in's email field")
            clearField(master)
            enter(Fixture.throwawayPassword + "\n", into: master, what: "the sign-in's password field")
            let opened: () -> Bool = {
                if self.newVaultSettingsPress.exists { return true }
                switch self.currentNewScreen() {
                case .vaultList?, .vaultOtherPage?, .itemPage?, .itemEditor?, .locked?:
                    return true
                default:
                    return false
                }
            }
            // Only a said line or an opened vault ends the wait; one that runs out with neither fails, so a slow answer
            // is never read as a refusal.
            if !waitUntil(90, { said.exists || opened() }) {
                dumpTree(app, as: "deleted-sign-in-no-answer")
                XCTFail("the sign-in as the deleted account had neither a refusal said above it nor an opened vault within 90 s; \(newDeletionOnShow())")
                return
            }
            if opened() {
                dumpTree(app, as: "deleted-account-opened")
                XCTFail("the deleted account's address and master password opened a vault; \(newDeletionOnShow())")
                return
            }
            XCTAssertTrue(said.exists, "no refusal is said above the sign-in; \(newDeletionOnShow())")
            XCTAssertEqual(currentNewScreen(), .signIn, "the sign-in did not stay on show at the refusal; \(newDeletionOnShow())")
        }
        throwawayMayBeSignedIn = false
    }
}
