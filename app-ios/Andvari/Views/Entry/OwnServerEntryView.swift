#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.OwnServer` screen. A placeholder for now: it shows the screen's class name.
struct OwnServerEntryView: View {
    let screen: EntryScreen.OwnServer
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.OwnServer")
    }
}
#endif
