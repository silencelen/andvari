#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.AskOperator` screen. A placeholder for now: it shows the screen's class name.
struct AskOperatorEntryView: View {
    let screen: EntryScreen.AskOperator
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.AskOperator")
    }
}
#endif
