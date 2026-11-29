#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's first screen (`EntryScreen.FirstRun`). A placeholder for now: the screen's class name and the screen's
/// first line in the shared code's words.
struct FirstRunEntryView: View {
    let screen: EntryScreen.FirstRun
    @ObservedObject var model: IphoneModel

    var body: some View {
        VStack(spacing: 16) {
            EntryPlaceholder.className(screen)
            if let title = model.firstRunTitle {
                Text(verbatim: title)
                    .font(.title2)
                    .multilineTextAlignment(.center)
                    .accessibilityIdentifier("new-root-first-run-title")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("entry.FirstRun")
    }
}
#endif
