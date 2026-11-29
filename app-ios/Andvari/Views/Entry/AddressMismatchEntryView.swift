#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.AddressMismatch` screen. A placeholder for now: it shows the screen's class name.
struct AddressMismatchEntryView: View {
    let screen: EntryScreen.AddressMismatch
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.AddressMismatch")
    }
}
#endif
