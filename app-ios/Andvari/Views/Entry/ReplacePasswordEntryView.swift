#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.ReplacePassword` screen. A placeholder for now: it shows the screen's class name.
struct ReplacePasswordEntryView: View {
    let screen: EntryScreen.ReplacePassword
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.ReplacePassword")
    }
}
#endif
