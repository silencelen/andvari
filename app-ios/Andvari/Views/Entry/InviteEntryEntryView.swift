#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.InviteEntry` screen. A placeholder for now: it shows the screen's class name.
struct InviteEntryEntryView: View {
    let screen: EntryScreen.InviteEntry
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.InviteEntry")
    }
}
#endif
