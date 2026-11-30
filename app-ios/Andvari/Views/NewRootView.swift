#if DEBUG
import AndvariCore
import Combine
import SwiftUI
import UIKit

/// Whether this process draws the new engine's screens: a Debug build started with `-AndvariNewEngine` only. A Release
/// build compiles none of this, so nothing there can reach the new path.
enum NewEngineSwitch {
    static let argument = "-AndvariNewEngine"

    static var isOn: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }
}

/// The new engine's root: what the iPhone's screen model in the shared code hands, drawn as it is. It shows the engine's
/// phase and, on every screen, the rows of the screen on show, drawn by `RowListView`. The rows are read from the shared
/// code again on every pass of this view, so every change the model reports (its `revision` grows) draws them anew;
/// no list is kept here. Where the model could not be built, one plain line says why; that line is a diagnostic of the
/// Debug build. The app's events (its scene's phases, a touch, a link it is opened with, its protected data becoming
/// readable) go to the model as they come. A symbol control opens the gallery of rows in its place (and a start with
/// `-AndvariRowGallery` opens on it).
struct NewRootView: View {
    @StateObject private var model = IphoneModel.shared
    @Environment(\.scenePhase) private var scenePhase
    @State private var showingRows = RowGallerySwitch.isOn

    var body: some View {
        Group {
            if showingRows {
                RowGalleryView(model: model) {
                    showingRows = false
                }
            } else {
                root
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityHidden(model.kitCovered)
        .overlay {
            if model.kitCovered {
                Color(uiColor: .systemBackground)
                    .ignoresSafeArea()
                    .accessibilityIdentifier("new-root-kit-cover")
            }
        }
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded {
            model.touched()
        })
        .onAppear {
            model.drawn()
        }
        .onChange(of: model.revision) { _, _ in
            model.drawn()
        }
        .onChange(of: scenePhase) { old, new in
            model.sceneChanged(from: old, to: new)
        }
        .onOpenURL { url in
            model.opened(url)
        }
        .onReceive(
            NotificationCenter.default
                .publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)
                .receive(on: DispatchQueue.main)
        ) { _ in
            model.protectedDataBecameAvailable()
        }
    }

    private var root: some View {
        VStack(spacing: 0) {
            if let reason = model.notBuilt {
                Text(verbatim: reason)
                    .font(.footnote.monospaced())
                    .accessibilityIdentifier("new-root-not-built")
                    .padding()
            } else {
                if let phase = model.phaseName {
                    Text(verbatim: phase)
                        .font(.footnote.monospaced())
                        .accessibilityIdentifier("new-root-phase")
                        .padding(.vertical, 8)
                }
                if let screens = model.rowScreens {
                    // Read on this pass, never kept: the list's own view forgets typed texts under a new screen key.
                    RowListView(list: RowNames.rows(screens), screens: screens)
                } else {
                    Spacer()
                }
                Button {
                    showingRows = true
                } label: {
                    Image(systemName: "rectangle.grid.1x2")
                }
                .accessibilityIdentifier("new-root-rows-gallery")
                .padding(.vertical, 12)
            }
        }
    }
}
#endif
