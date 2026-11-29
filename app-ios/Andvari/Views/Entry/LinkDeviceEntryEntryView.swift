#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.LinkDeviceEntry` screen. A placeholder for now: it shows the screen's class name.
struct LinkDeviceEntryEntryView: View {
    let screen: EntryScreen.LinkDeviceEntry
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.LinkDeviceEntry")
    }
}
#endif
