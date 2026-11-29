#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.SignInServer` screen. A placeholder for now: it shows the screen's class name.
struct SignInServerEntryView: View {
    let screen: EntryScreen.SignInServer
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.SignInServer")
    }
}
#endif
