import XCTest

/// Quick unlock by Face ID on the new engine's screens, beside the old screens' own tests. The simulator's Face ID is
/// driven as Simulator's Features menu drives it (Biometrics.swift), and a simulator build of the shared code keeps a
/// software key where a phone keeps one in the Secure Enclave, so these prove the app's flow around quick unlock, not
/// the hardware protection of the key. Each test starts the app anew and brings the state it needs itself (the open
/// vault, quick unlock on or off), whatever the one before left. Every failure says what the screen showed.
final class N2QuickUnlockTests: UITestCase {
    override func setUp() {
        super.setUp()
        XCTAssertTrue(Biometrics.setEnrolled(true), "the simulator's Face ID could not be enrolled")
    }

    /// Settings offers to turn quick unlock on; the prompt needs a matching face, and then the card offers to turn it
    /// off. Lock in Settings leads to the lock screen, which offers quick unlock, and a matching face opens the vault
    /// with no password typed. The test sets quick unlock's state itself, on and then off before it turns it on, so
    /// what the test before left does not decide it. Known failing (andvari issue #171): quick unlock turned off and
    /// on again offers no quick unlock until the master password is typed once, so the lock screen's checks are
    /// expected to fail until that issue is fixed; then the expectation itself fails, and the mark comes off.
    func test01_TurningQuickUnlockOnInSettingsLetsAFaceOpenTheVault() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("settings-offers-turn-on") {
            turnOnNewQuickUnlock()
            turnOffNewQuickUnlock()
            if !newQuickTurnOn.exists {
                dumpTree(app, as: "no-quick-turn-on")
                XCTFail("Settings does not offer to turn quick unlock on; \(newQuickUnlockOnShow())")
            }
        }
        step("quick-unlock-on") {
            turnOnNewQuickUnlock()
        }
        step("locked-offers-quick-unlock") {
            lockNewFromSettings()
            // Only the known failure is expected: the lock screen offering no quick unlock, and then, should the test go
            // on, the face's open failing for want of that press. Any failure before the first of these counts as it
            // always would.
            var noQuickPress = false
            let known = XCTExpectedFailure.Options()
            known.issueMatcher = { issue in
                let words = issue.compactDescription
                if words.contains("the lock screen did not offer quick unlock within") {
                    noQuickPress = true
                    return true
                }
                return noQuickPress
                    && (words.contains("the lock screen's quick unlock press stayed disabled for")
                        || words.contains("a matching face did not open the vault within"))
            }
            XCTExpectFailure("Known to fail until andvari issue #171 is fixed: quick unlock turned off and on again can't be used until the next master password", options: known) {
                expectNewLockQuick()
                openNewVaultByFace()
            }
        }
    }

    /// With quick unlock on, the vault locked by a new start of the app opens by a matching face.
    func test02_WithQuickUnlockOnALockedVaultOpensByFace() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("quick-unlock-on") {
            turnOnNewQuickUnlock()
        }
        step("locked-after-relaunch") {
            app.terminate()
            launchNewScreens()
            expectNewScreen(.locked)
            expectNewLockQuick()
        }
        step("vault-by-face") {
            openNewVaultByFace()
            let entry = newVaultEntry(named: Fixture.siteItem)
            if !reachNewEntry(entry) {
                dumpTree(app, as: "face-opened-no-entry")
                XCTFail("the seeded login is not in the vault list the face opened; \(newQuickUnlockOnShow())")
            }
        }
    }

    /// A face that does not match leaves the vault locked, and the master password still opens it.
    func test03_AFaceThatDoesNotMatchLeavesTheVaultLocked() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("quick-unlock-on") {
            turnOnNewQuickUnlock()
        }
        step("locked-offers-quick-unlock") {
            lockNewFromSettings()
            expectNewLockQuick()
        }
        step("no-match-stays-locked") {
            pressNewLockQuick()
            refuseNewFaceOnce()
            shot("face-not-recognized")
            dismissBiometricPrompt()
            // The press stands enabled again once the engine has its answer to the prompt that was given up on.
            let settled = waitUntil(20) { self.newLockQuick.exists && self.newLockQuick.isEnabled }
            XCTAssertTrue(settled, "the lock screen did not settle within 20 s of the prompt's Cancel; \(newQuickUnlockOnShow())")
            XCTAssertEqual(currentNewScreen(), .locked, "a face that does not match must leave the vault locked; \(newQuickUnlockOnShow())")
        }
        step("password-still-works") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// The app left for the home screen comes back locked, and a matching face opens the vault again.
    func test04_LeavingTheAppLocksItAndAFaceOpensItAgain() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("quick-unlock-on") {
            turnOnNewQuickUnlock()
        }
        step("vault-by-face") {
            lockNewFromSettings()
            expectNewLockQuick()
            openNewVaultByFace()
        }
        step("home-screen") {
            let pressed = Date()
            XCUIDevice.shared.press(.home)
            // The lock comes with the move to the background; the same process is brought back below.
            let away = waitUntil(45) {
                let state = self.app.state
                return (state == .runningBackground || state == .runningBackgroundSuspended) && Date().timeIntervalSince(pressed) >= 2
            }
            XCTAssertTrue(away, "the app did not stay in the background for 2 s within 45 s of the home press (state \(app.state.rawValue))")
        }
        step("locked-on-return") {
            bringNewScreensBack()
            expectNewScreen(.locked)
            expectNewLockQuick()
        }
        step("vault-by-face-on-return") {
            openNewVaultByFace()
        }
    }

    /// Turning quick unlock off takes its offer away: the lock screen then offers only the master password, which
    /// opens the vault.
    func test05_TurningQuickUnlockOffTakesTheOfferAway() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("quick-unlock-on") {
            turnOnNewQuickUnlock()
        }
        step("quick-unlock-off") {
            turnOffNewQuickUnlock()
        }
        step("no-offer-when-locked") {
            lockNewFromSettings()
            // The lock screen has settled once its password field and its unlock press stand (the press is drawn off
            // while the field holds no text, so it is not asked to be enabled); the offer is then given its time to
            // come, and must not.
            let unlockPress = element("lock.unlock")
            let passwordField = newLockPasswordField
            let settled = waitUntil(30) { unlockPress.exists && passwordField.exists }
            XCTAssertTrue(settled, "the lock screen's password field and unlock press did not stand within 30 s; \(newQuickUnlockOnShow())")
            let offered = waitUntil(10) { self.newLockQuick.exists }
            XCTAssertFalse(offered, "quick unlock is still offered on the lock screen after it was turned off; \(newQuickUnlockOnShow())")
            // With quick unlock off no face is asked for: neither the line of a running unlock nor the system's sheet.
            let unlockingLine = element("lock.unlocking")
            let asked = unlockingLine.exists || faceIDCancel != nil
            XCTAssertFalse(asked, "an unlock runs on the lock screen with quick unlock off; \(newQuickUnlockOnShow())")
        }
        step("password-opens") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }
}
