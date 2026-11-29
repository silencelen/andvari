#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.NotTakingAccounts` screen. A placeholder for now: it shows the screen's class name.
struct NotTakingAccountsEntryView: View {
    let screen: EntryScreen.NotTakingAccounts
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.NotTakingAccounts")
    }
}
#endif
