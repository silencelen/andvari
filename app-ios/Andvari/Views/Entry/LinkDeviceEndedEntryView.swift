#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.LinkDeviceEnded` screen. A placeholder for now: it shows the screen's class name.
struct LinkDeviceEndedEntryView: View {
    let screen: EntryScreen.LinkDeviceEnded
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.LinkDeviceEnded")
    }
}
#endif
