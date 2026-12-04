import SwiftUI
import UIKit

@main
struct AndvariApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    #if DEBUG
    @StateObject private var shipping = ShippingBox()
    #endif
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system.rawValue

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            // A Debug build started with -AndvariNewEngine draws the new engine's screens; started without it, it draws
            // the earlier screens, which only a Debug build compiles.
            if let model = shipping.model {
                RootView()
                    .environmentObject(model)
                    .preferredColorScheme((Appearance(rawValue: appearance) ?? .system).scheme)
            } else {
                NewRootView()
                    .preferredColorScheme((Appearance(rawValue: appearance) ?? .system).scheme)
            }
            #else
            // A Release build always draws the new engine's screens: it reads no launch argument and has no other root.
            NewRootView()
                .preferredColorScheme((Appearance(rawValue: appearance) ?? .system).scheme)
            #endif
        }
    }
}

#if DEBUG
/// Holds the earlier screens' session model for as long as the app runs, so that a scene built again gets the same one.
/// Only a Debug build has it; where that build draws the new engine's screens, the model is never built.
@MainActor
final class ShippingBox: ObservableObject {
    let model: AppModel?

    init() {
        if NewEngineSwitch.isOn {
            model = nil
        } else {
            model = AppModel()
        }
    }
}
#endif

/// UIKit's application delegate, for what SwiftUI has no hook for: keeping other apps' keyboards out. Only Apple's
/// keyboards type into andvari unless the person allows others in Settings; the setting is read every time UIKit asks.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, shouldAllowExtensionPointIdentifier extensionPointIdentifier: UIApplication.ExtensionPointIdentifier) -> Bool {
        extensionPointIdentifier != .keyboard || ThirdPartyKeyboards.allowed
    }
}
