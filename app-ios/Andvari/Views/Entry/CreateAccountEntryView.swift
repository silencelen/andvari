#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.CreateAccount` screen. A placeholder for now: it shows the screen's class name.
struct CreateAccountEntryView: View {
    let screen: EntryScreen.CreateAccount
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.CreateAccount")
    }
}
#endif
