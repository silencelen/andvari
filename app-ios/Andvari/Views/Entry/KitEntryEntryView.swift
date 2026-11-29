#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.KitEntry` screen. A placeholder for now: it shows the screen's class name.
struct KitEntryEntryView: View {
    let screen: EntryScreen.KitEntry
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.KitEntry")
    }
}
#endif
