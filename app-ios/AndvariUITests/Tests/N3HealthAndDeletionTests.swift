import XCTest

/// Password health and the deletion of an account on the new engine's screens (a Debug build started with the new
/// screens' argument). Each test starts the app anew and brings the state it needs itself, whatever the one before left.
/// The deletion test deletes only the second, empty account the seed tool made for it, and leaves the app signed out.
final class N3HealthAndDeletionTests: UITestCase {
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
    /// one, by Settings' line of the account's address, read before the card opens and again with it open.
    func test02_DeletingTheThrowawayAccountLeavesTheAppOnTheFirstScreen() {
        var throwawayShown = false
        launchNewScreens()
        step("signed-out") {
            reachNewFirstRun()
            expectNewScreen(.firstRun)
        }
        step("throwaway-signed-in") {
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
    }
}
