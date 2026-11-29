#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.CheckAccount` screen. A placeholder for now: it shows the screen's class name.
struct CheckAccountEntryView: View {
    let screen: EntryScreen.CheckAccount
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.CheckAccount")
    }
}
#endif
