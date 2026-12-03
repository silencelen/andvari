import XCTest

/// The everyday app on the new engine's screens (a Debug build started with the new screens' argument), beside the old
/// screens' own tests. The tests run in name order and each one starts from whatever the one before left: each starts
/// the app anew and proves its own way to the open vault.
final class N1AppFlowTests: UITestCase {
    /// The Lock press of the vault list locks the vault, and the master password opens it again.
    func test01_TheLockPressLocksTheVaultAndThePasswordOpensItAgain() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("locked") {
            pressNew(newVaultLock, "the vault list's Lock press")
            expectNewScreen(.locked)
        }
        step("unlocked-again") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// Leaving the app for the home screen locks the vault: it comes back at the lock screen, and the master password
    /// opens it again.
    func test02_LeavingTheAppLocksTheVaultAndThePasswordOpensItAgain() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("home-screen") {
            XCUIDevice.shared.press(.home)
            let away = waitUntil(15) { self.app.state == .runningBackground || self.app.state == .runningBackgroundSuspended }
            XCTAssertTrue(away, "the app did not leave the screen after the home press (state \(app.state.rawValue))")
        }
        step("locked-on-return") {
            bringNewScreensForward()
            expectNewScreen(.locked)
        }
        step("unlocked-again") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }
}
