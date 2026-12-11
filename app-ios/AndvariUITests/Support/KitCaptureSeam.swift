import Foundation

/// Where the tests of the recovery kit under screen capture (KitCaptureTests) meet the app. Each entry's body is what
/// the app offers for it; when the app's names change, only these bodies change, and each keeps what its comment says
/// it MEANS. No entry changes its meaning, and no test of KitCaptureTests changes, without a written security review.
///
/// The test runner is a process of the simulator, so it reaches the app as Biometrics.swift reaches the simulator's
/// Face ID: with Darwin notifications (libnotify, found through dlsym). The bodies marked "Placeholder" reach nothing in
/// the app today; each says what it must become.
enum KitCaptureSeam {
    /// The places where the app shows a recovery kit, each drawn over a made-up account by a Debug build that links the
    /// debug Kotlin framework.
    enum Place: String {
        /// A kit made in Settings, over the open vault.
        case settings
        /// A new account's first kit, right after sign-up, before the vault opens.
        case signUp
        /// The new kit right after a recovery with the kit, before the vault opens.
        case recovery
    }

    /// The launch arguments, besides the new screens' own, that start the app with the kit of [place] on show, at the
    /// step that shows the kit (its groups and its QR picture).
    static func launchArguments(_ place: Place) -> [String] {
        switch place {
        case .settings:
            // The app's own Debug argument today (NewRootView.swift, DemoSwitch): the made-up kit made in Settings.
            return ["-AndvariDemoKitInSettings"]
        case .signUp:
            // The app's Debug argument (NewRootView.swift, DemoSwitch): the made-up scene of a kit right after sign-up,
            // the shared code's fake scene KIT_REVEAL.
            return ["-AndvariDemoKitAfterSignUp"]
        case .recovery:
            // The app's Debug argument (NewRootView.swift, DemoSwitch): the made-up scene of the new kit after a
            // recovery, the shared code's fake scene KIT_AFTER_RECOVERY.
            return ["-AndvariDemoKitAfterRecovery"]
        }
    }

    /// The prefix of the ids of the kit's rows at [place]: the shared code names the kit over the open vault
    /// "vault.kit." and the kit before the vault opens "kit." (IphoneKitRows). The tests of the sign-up and recovery
    /// kits check, last, that the prefix is "kit.": a stand-in launch fails there once everything else passes.
    static func idPrefix(_ place: Place) -> String {
        switch place {
        case .settings:
            return "vault.kit."
        case .signUp, .recovery:
            // The kit before the vault opens, as the launches above draw it.
            return "kit."
        }
    }

    /// The launch arguments, added last, under which a Debug build takes its screen's capture state from
    /// [setCaptured] and hears [tookScreenshot] as a screenshot. A Release build reads no such argument.
    static var captureArguments: [String] {
        // The app's Debug-only argument (ScreenCapture.swift, CaptureFromTests): its capture source, the one place that
        // otherwise reads the scenes' capture state and hears its change, follows the Darwin state set by
        // [setCaptured], and the app turns each post of [tookScreenshot] into
        // UIApplication.userDidTakeScreenshotNotification on its own NotificationCenter.
        ["-AndvariCaptureFromTests"]
    }

    /// The screen is captured (recorded, mirrored or shown over AirPlay) from now on, or no longer. It holds for the
    /// app running now and for the next launch, which must read it before it draws anything. False where the
    /// notification could not be set.
    @discardableResult
    static func setCaptured(_ captured: Bool) -> Bool {
        // Sets and posts the Darwin notification the app, started with [captureArguments], reads at launch and at
        // every post (ScreenCapture.swift, CaptureFromTests): a state of 1 is the screen being captured, exactly as the
        // scenes' capture state becoming active, and 0 is not captured.
        guard let register = symbol("notify_register_check", as: RegisterCheck.self),
              let setState = symbol("notify_set_state", as: SetState.self)
        else { return false }
        if token == nil {
            var made: Int32 = 0
            guard capturedName.withCString({ register($0, &made) }) == 0 else { return false }
            token = made
        }
        guard let held = token, setState(held, captured ? 1 : 0) == 0 else { return false }
        return post(capturedName)
    }

    /// A screenshot was taken now, as the side button and volume up take one. False where it could not be posted.
    @discardableResult
    static func tookScreenshot() -> Bool {
        // Posts the Darwin notification the app, started with [captureArguments], turns into
        // UIApplication.userDidTakeScreenshotNotification on NotificationCenter.default at each post
        // (ScreenCapture.swift, CaptureFromTests), so the app's own observer of real screenshots answers it.
        post(screenshotName)
    }

    // MARK: - Darwin notifications

    /// The names the two entries post under. Placeholder names; the app must listen under the same ones.
    private static let capturedName = "com.andvaripass.app.uitest.captured"
    private static let screenshotName = "com.andvaripass.app.uitest.screenshot"

    /// The runner's registration of [capturedName], held for the whole run: the state lives while one is held.
    private static var token: Int32?

    private typealias RegisterCheck = @convention(c) (UnsafePointer<CChar>, UnsafeMutablePointer<Int32>) -> UInt32
    private typealias SetState = @convention(c) (Int32, UInt64) -> UInt32
    private typealias Post = @convention(c) (UnsafePointer<CChar>) -> UInt32

    private static func symbol<T>(_ name: String, as type: T.Type) -> T? {
        // RTLD_DEFAULT
        guard let pointer = dlsym(UnsafeMutableRawPointer(bitPattern: -2), name) else { return nil }
        return unsafeBitCast(pointer, to: type)
    }

    private static func post(_ name: String) -> Bool {
        guard let post = symbol("notify_post", as: Post.self) else { return false }
        return name.withCString { post($0) } == 0
    }
}
