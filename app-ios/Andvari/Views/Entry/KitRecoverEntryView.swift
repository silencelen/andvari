#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.KitRecover` screen. A placeholder for now: it shows the screen's class name.
struct KitRecoverEntryView: View {
    let screen: EntryScreen.KitRecover
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.KitRecover")
    }
}
#endif
