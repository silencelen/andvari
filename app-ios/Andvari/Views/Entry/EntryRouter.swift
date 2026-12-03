#if DEBUG
import AndvariCore
import SwiftUI

/// The entry's screen, drawn by its own view: one case for each screen of the shared code's `EntryScreen`, each in its
/// own file named after the screen. A screen this build does not know shows its class name, so it is seen at once.
/// Nothing draws it yet, so only a Debug build compiles it and the entry views beside it.
struct EntryRouter: View {
    let screen: EntryScreen
    @ObservedObject var model: IphoneModel

    var body: some View {
        switch screen {
        case let s as EntryScreen.FirstRun:
            FirstRunEntryView(screen: s, model: model)
        case let s as EntryScreen.InviteEntry:
            InviteEntryEntryView(screen: s, model: model)
        case let s as EntryScreen.OwnServer:
            OwnServerEntryView(screen: s, model: model)
        case let s as EntryScreen.TrustGate:
            TrustGateEntryView(screen: s, model: model)
        case let s as EntryScreen.ServerChanged:
            ServerChangedEntryView(screen: s, model: model)
        case let s as EntryScreen.AddressMismatch:
            AddressMismatchEntryView(screen: s, model: model)
        case let s as EntryScreen.Server:
            ServerEntryView(screen: s, model: model)
        case let s as EntryScreen.JoinInvite:
            JoinInviteEntryView(screen: s, model: model)
        case let s as EntryScreen.NotTakingAccounts:
            NotTakingAccountsEntryView(screen: s, model: model)
        case let s as EntryScreen.SignUpEmail:
            SignUpEmailEntryView(screen: s, model: model)
        case let s as EntryScreen.SignUpCode:
            SignUpCodeEntryView(screen: s, model: model)
        case let s as EntryScreen.CreateAccount:
            CreateAccountEntryView(screen: s, model: model)
        case let s as EntryScreen.RecoveryWarning:
            RecoveryWarningEntryView(screen: s, model: model)
        case let s as EntryScreen.Kit:
            KitEntryView(screen: s, model: model)
        case let s as EntryScreen.ServerSetup:
            ServerSetupEntryView(screen: s, model: model)
        case let s as EntryScreen.SignInChoice:
            SignInChoiceEntryView(screen: s, model: model)
        case let s as EntryScreen.SignInServer:
            SignInServerEntryView(screen: s, model: model)
        case let s as EntryScreen.SignIn:
            SignInEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkRequired:
            LinkRequiredEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkDeviceEntry:
            LinkDeviceEntryEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkDeviceWaiting:
            LinkDeviceWaitingEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkDeviceCode:
            LinkDeviceCodeEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkDevicePassword:
            LinkDevicePasswordEntryView(screen: s, model: model)
        case let s as EntryScreen.LinkDeviceEnded:
            LinkDeviceEndedEntryView(screen: s, model: model)
        case let s as EntryScreen.Forgot:
            ForgotEntryView(screen: s, model: model)
        case let s as EntryScreen.KitEntry:
            KitEntryEntryView(screen: s, model: model)
        case let s as EntryScreen.KitRecover:
            KitRecoverEntryView(screen: s, model: model)
        case let s as EntryScreen.ReplacePassword:
            ReplacePasswordEntryView(screen: s, model: model)
        case let s as EntryScreen.AskOperator:
            AskOperatorEntryView(screen: s, model: model)
        case let s as EntryScreen.CheckAccount:
            CheckAccountEntryView(screen: s, model: model)
        case let s as EntryScreen.OperatorHelp:
            OperatorHelpEntryView(screen: s, model: model)
        default:
            // A screen the shared code has and this router does not: its class name, never an empty view.
            EntryPlaceholder(screen: screen, identifier: "entry.unknown")
        }
    }
}

/// What an entry screen's view shows until it is drawn for real: the screen's class name, a diagnostic, under the
/// view's accessibility identifier.
struct EntryPlaceholder: View {
    let screen: EntryScreen
    let identifier: String

    var body: some View {
        VStack(spacing: 16) {
            EntryPlaceholder.className(screen)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }

    /// The screen's class name as one plain line.
    static func className(_ screen: EntryScreen) -> some View {
        Text(verbatim: String(describing: type(of: screen)))
            .font(.footnote.monospaced())
            .accessibilityIdentifier("entry-class-name")
    }
}
#endif
