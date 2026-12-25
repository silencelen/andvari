import AndvariCore
import SwiftUI
import UIKit

/// Start look, a test app of its own: one page of words about the start mark on this iPhone. It's never merged.
@main
struct StartLookApp: App {
    var body: some Scene {
        WindowGroup {
            StartLookPage()
        }
    }
}

struct StartLookPage: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var words = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Text(verbatim: words)
                    .font(.callout.monospaced())
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button("Copy these words") {
                    UIPasteboard.general.string = words
                }
            }
            .padding()
        }
        .onChange(of: scenePhase, initial: true) { _, now in
            if now == .active { words = StartMarkLook.shared.app() }
        }
    }
}
