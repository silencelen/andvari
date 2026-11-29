#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.ServerSetup` screen. A placeholder for now: it shows the screen's class name.
struct ServerSetupEntryView: View {
    let screen: EntryScreen.ServerSetup
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.ServerSetup")
    }
}
#endif
