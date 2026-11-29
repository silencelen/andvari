#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.SignIn` screen. A placeholder for now: it shows the screen's class name.
struct SignInEntryView: View {
    let screen: EntryScreen.SignIn
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.SignIn")
    }
}
#endif
