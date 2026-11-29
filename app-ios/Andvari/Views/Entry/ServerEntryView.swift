#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.Server` screen. A placeholder for now: it shows the screen's class name.
struct ServerEntryView: View {
    let screen: EntryScreen.Server
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.Server")
    }
}
#endif
