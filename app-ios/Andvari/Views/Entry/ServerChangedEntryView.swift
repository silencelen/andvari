#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.ServerChanged` screen. A placeholder for now: it shows the screen's class name.
struct ServerChangedEntryView: View {
    let screen: EntryScreen.ServerChanged
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.ServerChanged")
    }
}
#endif
