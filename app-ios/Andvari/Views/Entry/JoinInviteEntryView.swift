#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.JoinInvite` screen. A placeholder for now: it shows the screen's class name.
struct JoinInviteEntryView: View {
    let screen: EntryScreen.JoinInvite
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.JoinInvite")
    }
}
#endif
