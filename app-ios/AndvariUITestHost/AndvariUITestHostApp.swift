import SwiftUI

/// An app the UI tests fill from AutoFill: one password field and nothing else. It has no entitlements, so no associated
/// domains, and no web view, so a fill request from it names no website.
@main
struct AndvariUITestHostApp: App {
    var body: some Scene {
        WindowGroup {
            HostPasswordScreen()
        }
    }
}

/// The one screen: a secure field typed as a password, which the tests find by its id.
struct HostPasswordScreen: View {
    @State private var password = ""

    var body: some View {
        SecureField("Password", text: $password)
            .textContentType(.password)
            .accessibilityIdentifier("host.password")
            .padding()
    }
}
