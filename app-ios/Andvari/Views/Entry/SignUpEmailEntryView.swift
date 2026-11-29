#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.SignUpEmail` screen. A placeholder for now: it shows the screen's class name.
struct SignUpEmailEntryView: View {
    let screen: EntryScreen.SignUpEmail
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.SignUpEmail")
    }
}
#endif
