#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's `EntryScreen.SignInChoice` screen. A placeholder for now: it shows the screen's class name.
struct SignInChoiceEntryView: View {
    let screen: EntryScreen.SignInChoice
    @ObservedObject var model: IphoneModel

    var body: some View {
        EntryPlaceholder(screen: screen, identifier: "entry.SignInChoice")
    }
}
#endif
