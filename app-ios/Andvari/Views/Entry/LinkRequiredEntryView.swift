#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.LinkRequired` screen. A placeholder for now: it shows the screen's class name.
struct LinkRequiredEntryView: View {
    let screen: EntryScreen.LinkRequired
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.LinkRequired")
    }
}
#endif
