import Foundation
import SwiftUI
import UIKit

/// Whether the phone's screen is captured now (recorded, mirrored, or shown over AirPlay), and each screenshot the
/// person takes: the one place the app reads either. The capture state is the scenes' own (`sceneCaptureState`, which
/// says it for a recording, a mirrored screen and AirPlay alike): captured while any connected window scene says so,
/// read once when this is made and again at every change of that trait and every scene that comes or goes. A
/// screenshot is the system's `userDidTakeScreenshotNotification`. Both are handed on to the app's model (`IphoneModel`),
/// which tells the shared model in one call each; the views that draw typed kit text read `isCaptured` here.
///
/// A Debug build started with `CaptureFromTests.argument` (the UI tests of the kit under capture) takes the capture state
/// from the tests instead of the scenes, and hears the tests' screenshot as the system's notification, so that the
/// app's own observer below is the one the tests reach. A Release build compiles none of that.
@MainActor
final class ScreenCapture: ObservableObject {
    static let shared = ScreenCapture()

    /// The screen is captured now.
    @Published private(set) var isCaptured = false

    /// Told each change of `isCaptured`, after it holds the new state; set once, by the app's model.
    var onChange: (@MainActor (Bool) -> Void)?

    /// Told each screenshot; set once, by the app's model.
    var onScreenshot: (@MainActor () -> Void)?

    /// The observers of the notification center this holds for as long as the process lives.
    private var observers: [NSObjectProtocol] = []

    /// Each connected window scene's registration for changes of its capture state, by the scene.
    private var registrations: [ObjectIdentifier: any UITraitChangeRegistration] = [:]

    private init() {
        observers.append(NotificationCenter.default.addObserver(
            forName: UIApplication.userDidTakeScreenshotNotification, object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.onScreenshot?()
            }
        })
        #if DEBUG
        if CaptureFromTests.isOn {
            isCaptured = CaptureFromTests.captured()
            CaptureFromTests.listen(self)
            return
        }
        #endif
        for name in [UIScene.willConnectNotification, UIScene.didActivateNotification, UIScene.didDisconnectNotification] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.followScenes()
                }
            })
        }
        followScenes()
    }

    /// Every connected window scene is watched for changes of its capture state, and the screen is captured while any
    /// of them says so.
    private func followScenes() {
        var captured = false
        var connected: Set<ObjectIdentifier> = []
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            let key = ObjectIdentifier(scene)
            connected.insert(key)
            if registrations[key] == nil {
                registrations[key] = scene.registerForTraitChanges([UITraitSceneCaptureState.self]) { [weak self] (_: UIWindowScene, _: UITraitCollection) in
                    MainActor.assumeIsolated {
                        self?.followScenes()
                    }
                }
            }
            if scene.traitCollection.sceneCaptureState == .active {
                captured = true
            }
        }
        registrations = registrations.filter { connected.contains($0.key) }
        follow(captured)
    }

    /// The screen is captured or no longer: held, and told on, only when that changed.
    fileprivate func follow(_ captured: Bool) {
        guard captured != isCaptured else { return }
        isCaptured = captured
        onChange?(captured)
    }
}

#if DEBUG
/// A Debug build started with `-AndvariCaptureFromTests` takes its screen's capture state from the Darwin notification
/// state the UI tests set under `capturedName` (1: captured, 0: not), read when the capture source is made, before
/// anything is drawn, and again at each post of that name; and it turns each post of `screenshotName` into the system's
/// `userDidTakeScreenshotNotification` on its own notification center. libnotify is reached through dlsym, as the tests
/// reach it. A Release build compiles none of this.
enum CaptureFromTests {
    static let argument = "-AndvariCaptureFromTests"
    static let capturedName = "com.andvaripass.app.uitest.captured"
    static let screenshotName = "com.andvaripass.app.uitest.screenshot"

    static var isOn: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }

    private typealias RegisterCheck = @convention(c) (UnsafePointer<CChar>, UnsafeMutablePointer<Int32>) -> UInt32
    private typealias GetState = @convention(c) (Int32, UnsafeMutablePointer<UInt64>) -> UInt32

    /// This process's registration of `capturedName`, made at the first read and kept.
    private static var token: Int32?

    /// The state the tests set: captured at any state but 0; not captured where it cannot be read.
    static func captured() -> Bool {
        guard let register = symbol("notify_register_check", as: RegisterCheck.self),
              let getState = symbol("notify_get_state", as: GetState.self)
        else { return false }
        if token == nil {
            var made: Int32 = 0
            guard capturedName.withCString({ register($0, &made) }) == 0 else { return false }
            token = made
        }
        guard let held = token else { return false }
        var state: UInt64 = 0
        guard getState(held, &state) == 0 else { return false }
        return state != 0
    }

    /// Both names are heard from now on, on the main queue, by [capture] (the one being made: this is called from its
    /// initializer, so it is handed in rather than read from `ScreenCapture.shared`).
    @MainActor
    static func listen(_ capture: ScreenCapture) {
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        let callback: CFNotificationCallback = { _, _, name, _, _ in
            guard let name else { return }
            let heard = name.rawValue as String
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    CaptureFromTests.heard(heard)
                }
            }
        }
        let observer = UnsafeRawPointer(Unmanaged.passUnretained(capture).toOpaque())
        for name in [capturedName, screenshotName] {
            CFNotificationCenterAddObserver(center, observer, callback, name as CFString, nil, .deliverImmediately)
        }
    }

    @MainActor
    private static func heard(_ name: String) {
        if name == capturedName {
            ScreenCapture.shared.follow(captured())
        } else if name == screenshotName {
            NotificationCenter.default.post(name: UIApplication.userDidTakeScreenshotNotification, object: UIApplication.shared)
        }
    }

    private static func symbol<T>(_ name: String, as type: T.Type) -> T? {
        // RTLD_DEFAULT
        guard let pointer = dlsym(UnsafeMutableRawPointer(bitPattern: -2), name) else { return nil }
        return unsafeBitCast(pointer, to: type)
    }
}
#endif
