#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.TrustGate` screen. A placeholder for now: it shows the screen's class name.
struct TrustGateEntryView: View {
    let screen: EntryScreen.TrustGate
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.TrustGate")
    }
}
#endif
