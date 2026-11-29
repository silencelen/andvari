#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.Kit` screen. A placeholder for now: it shows the screen's class name.
struct KitEntryView: View {
    let screen: EntryScreen.Kit
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.Kit")
    }
}
#endif
