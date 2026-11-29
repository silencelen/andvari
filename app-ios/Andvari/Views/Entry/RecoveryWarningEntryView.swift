#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.RecoveryWarning` screen. A placeholder for now: it shows the screen's class name.
struct RecoveryWarningEntryView: View {
    let screen: EntryScreen.RecoveryWarning
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.RecoveryWarning")
    }
}
#endif
