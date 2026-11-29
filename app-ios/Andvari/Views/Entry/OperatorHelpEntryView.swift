#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.OperatorHelp` screen. A placeholder for now: it shows the screen's class name.
struct OperatorHelpEntryView: View {
    let screen: EntryScreen.OperatorHelp
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.OperatorHelp")
    }
}
#endif
