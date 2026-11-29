#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.LinkDeviceWaiting` screen. A placeholder for now: it shows the screen's class name.
struct LinkDeviceWaitingEntryView: View {
    let screen: EntryScreen.LinkDeviceWaiting
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.LinkDeviceWaiting")
    }
}
#endif
