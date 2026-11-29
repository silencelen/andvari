#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.LinkDevicePassword` screen. A placeholder for now: it shows the screen's class name.
struct LinkDevicePasswordEntryView: View {
    let screen: EntryScreen.LinkDevicePassword
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.LinkDevicePassword")
    }
}
#endif
