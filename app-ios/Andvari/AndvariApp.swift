import SwiftUI
import UIKit

@main
struct AndvariApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var shipping = ShippingBox()
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system.rawValue

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            // A Debug build started with -AndvariNewEngine draws the new engine's screens instead. A Release build has
            // no such test: it always draws the shipping app.
            if let model = shipping.model {
                RootView()
                    .environmentObject(model)
                    .preferredColorScheme((Appearance(rawValue: appearance) ?? .system).scheme)
            } else {
                NewRootView()
            }
            #else
            RootView()
                .environmentObject(shipping.model)
                .preferredColorScheme((Appearance(rawValue: appearance) ?? .system).scheme)
            #endif
        }
    }
}

/// Holds the shipping session model for as long as the app runs, so that a scene built again gets the same one.
/// Where a Debug build draws the new engine's screens instead, the shipping model is never built.
@MainActor
final class ShippingBox: ObservableObject {
    #if DEBUG
    let model: AppModel?

    init() {
        if NewEngineSwitch.isOn {
            model = nil
        } else {
            model = AppModel()
        }
    }
    #else
    let model = AppModel()
    #endif
}

/// UIKit's application delegate, for what SwiftUI has no hook for: keeping other apps' keyboards out. Only Apple's
/// keyboards type into andvari unless the person allows others in Settings; the setting is read every time UIKit asks.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, shouldAllowExtensionPointIdentifier extensionPointIdentifier: UIApplication.ExtensionPointIdentifier) -> Bool {
        extensionPointIdentifier != .keyboard || ThirdPartyKeyboards.allowed
    }
}
