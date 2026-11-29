#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.Forgot` screen. A placeholder for now: it shows the screen's class name.
struct ForgotEntryView: View {
    let screen: EntryScreen.Forgot
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.Forgot")
    }
}
#endif
