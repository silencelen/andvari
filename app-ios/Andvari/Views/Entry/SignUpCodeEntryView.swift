#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.SignUpCode` screen. A placeholder for now: it shows the screen's class name.
struct SignUpCodeEntryView: View {
    let screen: EntryScreen.SignUpCode
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.SignUpCode")
    }
}
#endif
