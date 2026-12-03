#if DEBUG
import AndvariCore
import AuthenticationServices
import Foundation
import Network
import SwiftUI

/// What the new engine's root draws, read from the iPhone's screen model in the shared code (`IphoneApp`), and the
/// app's own events told to that model. Debug builds only, behind `NewEngineSwitch`: no Release build compiles this
/// file's body.
///
/// The shared code runs on the main queue and calls the change handler there, so everything here is main-actor work.
/// Swift decides nothing: it mirrors the snapshot, takes every sentence from the shared code, tells the model of each
/// event of the app with the call its comment names, does what the call's answer says, and tells the model which
/// snapshot it drew.
@MainActor
final class IphoneModel: ObservableObject {
    /// The one model of the process. The shared code keeps one screen model per process and hands the one it built, with
    /// the change handler of the call that built it, to every later call (`IphoneApp.screens`): a second Swift model
    /// would get screens whose changes reach the first one. So the process builds this one and no other, and it lives
    /// as long as the process, with the shared code's model.
    static let shared = IphoneModel()

    /// The engine's phase, by its name in the shared code; nil until a snapshot was read.
    @Published private(set) var phaseName: String?
    /// The entry's screen while the phase is the entry's; nil in every other phase.
    @Published private(set) var entryScreen: EntryScreen?
    /// The first screen's first line, from the shared code's sentences; nil unless the entry's screen is the first screen.
    @Published private(set) var firstRunTitle: String?
    /// A kit on show was covered when the app went away: the model's answer, drawn over everything in the same pass.
    @Published private(set) var kitCovered = false
    /// Why there is no screen model: the entry handed none yet, or it threw. A diagnostic of the Debug build, never copy.
    @Published private(set) var notBuilt: String?
    /// Grows with every snapshot read, so the view can tell the model after it drew one.
    @Published private(set) var revision = 0

    private var screens: IphoneScreens?

    /// The shared code's screens, for the views that draw its rows; nil until the model is built. A change of what they
    /// draw comes through the same change handler as every other change, so `revision` grows with it.
    var rowScreens: IphoneScreens? {
        screens
    }

    /// The snapshot read last and not yet reported as drawn.
    private var undrawn: AppSnapshot?
    /// The snapshot reported as drawn last: the same one is not reported twice.
    private var lastDrawn: AppSnapshot?

    /// Where the app is, as its scene said last: in front, away without a lock (inactive), or in the background.
    private enum Presence {
        case inFront
        case wentAway
        case backgrounded
    }

    private var presence = Presence.inFront
    /// The model's clock, about once a second while the app is in front and the model is built.
    private var ticker: Timer?
    private let pathMonitor = NWPathMonitor()
    /// Whether the last path the system named could reach a network; nil before the first one.
    private var hadPath: Bool?
    /// A link the app was opened with before the model was built: handed to the model once it is.
    private var heldLink: String?

    private init() {
        watchPaths()
        connect()
    }

    /// The scene changed its phase. Leaving the front tells the model at once, and its answer (a kit on show is
    /// covered) is drawn in the same pass; coming back tells it once, and a model that could not be built yet is asked
    /// for again.
    func sceneChanged(from old: ScenePhase, to new: ScenePhase) {
        switch new {
        case .active:
            if presence != .inFront {
                presence = .inFront
                screens?.model.returnedToForeground()
                // The person may have turned andvari on or off as a provider in Settings while away.
                readAutofillProvider()
            }
            if screens == nil {
                connect()
            } else {
                startTicking()
            }
        case .inactive:
            // Inactive on the way back from the background is the way in, not a leaving.
            if old == .active {
                leave(.wentAway)
            }
        case .background:
            leave(.backgrounded)
        @unknown default:
            // A phase this build does not know is taken as away: a kit on show is covered rather than left on show.
            leave(.wentAway)
        }
    }

    /// The app's protected data became readable: a model that could not be built yet is asked for again, and only then.
    func protectedDataBecameAvailable() {
        if screens == nil {
            connect()
        }
    }

    /// A touch anywhere in the new root.
    func touched() {
        screens?.model.touched()
    }

    /// The app was opened with a link: only the app's own link reaches the model, and the model opens it or keeps it.
    func opened(_ url: URL) {
        let link = url.absoluteString
        guard let model = screens?.model else {
            heldLink = link
            return
        }
        open(link, in: model)
    }

    /// The view drew what `revision` names: the model hears of each snapshot once, after it was drawn.
    func drawn() {
        guard let screens, let shown = undrawn else { return }
        undrawn = nil
        if let lastDrawn, lastDrawn === shown { return }
        lastDrawn = shown
        screens.model.onSnapshot(shown: shown)
    }

    private func connect() {
        do {
            let built = try IphoneApp.shared.screens(onChange: { [weak self] _ in
                assert(Thread.isMainThread, "the iPhone screen model calls its change handler on the main thread")
                MainActor.assumeIsolated {
                    self?.changed()
                }
            })
            guard let built else {
                notBuilt = "IphoneApp.screens returned nil: the app's seam is not built yet"
                return
            }
            screens = built
            notBuilt = nil
            begin(built.model)
            changed()
        } catch {
            screens = nil
            notBuilt = "IphoneApp.screens threw: \(String(describing: error))"
        }
    }

    /// The model was just built, which happens once in the process: it is started, told that the app's own window is on
    /// show, told where the app is if it is not in front, and handed a link that came before it.
    private func begin(_ model: IphoneTrustModel) {
        model.start()
        model.openedAsTheApp()
        readAutofillProvider()
        switch presence {
        case .inFront:
            startTicking()
        case .wentAway:
            kitCovered = model.wentAway()
        case .backgrounded:
            kitCovered = model.backgrounded()
        }
        if let link = heldLink {
            heldLink = nil
            open(link, in: model)
        }
    }

    private func open(_ link: String, in model: IphoneTrustModel) {
        if model.isAppLink(url: link) {
            model.openLink(url: link)
        }
    }

    private func leave(_ how: Presence) {
        presence = how
        stopTicking()
        guard let model = screens?.model else { return }
        switch how {
        case .wentAway:
            kitCovered = model.wentAway()
        case .backgrounded:
            kitCovered = model.backgrounded()
        case .inFront:
            break
        }
    }

    private func startTicking() {
        guard ticker == nil, screens != nil, presence == .inFront else { return }
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] timer in
            MainActor.assumeIsolated {
                guard let self else {
                    timer.invalidate()
                    return
                }
                self.screens?.model.tick()
            }
        }
        // The common modes, so that the clock keeps its pace while the person scrolls.
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    private func stopTicking() {
        ticker?.invalidate()
        ticker = nil
    }

    /// The system's network paths, on the main queue: only a change from no path to a path tells the model.
    private func watchPaths() {
        let monitor = pathMonitor
        monitor.pathUpdateHandler = { [weak self, weak monitor] path in
            let hasPath = path.status == .satisfied
            MainActor.assumeIsolated {
                guard let self else {
                    monitor?.cancel()
                    return
                }
                self.pathChanged(hasPath: hasPath)
            }
        }
        monitor.start(queue: .main)
    }

    private func pathChanged(hasPath: Bool) {
        let returned = hasPath && hadPath == false
        hadPath = hasPath
        if returned {
            screens?.model.networkReturned()
        }
    }

    /// Something a screen draws changed (or the model was just built): mirror the snapshot as it stands now.
    private func changed() {
        guard let screens else { return }
        let snapshot = screens.model.api.snapshot
        phaseName = snapshot.phase.name
        if snapshot.phase == AppPhase.entry {
            entryScreen = snapshot.entry
        } else {
            entryScreen = nil
        }
        if snapshot.entry is EntryScreen.FirstRun {
            firstRunTitle = IphoneSentences.shared.key(key: CopyKey.firstScanInvite).shown()
        } else {
            firstRunTitle = nil
        }
        undrawn = snapshot
        revision += 1
        followSystemLogins(screens.model)
        followAutofillSettingsAsk(screens.model)
    }

    /// Whether andvari is the phone's AutoFill provider: published for the Safari extension as before, and handed to the
    /// model on the main actor, which draws it on Settings.
    private func readAutofillProvider() {
        CredentialIdentities.publishProviderState(group: Self.systemLoginsGroup) { enabled in
            Task { @MainActor in
                IphoneModel.shared.screens?.model.autofillProviderIs(on: enabled)
            }
        }
    }

    /// A press asked for the phone's own AutoFill settings: the ask is taken once and the phone opens them; the model hears
    /// when the phone answered, and a new press may then ask again.
    private func followAutofillSettingsAsk(_ model: IphoneTrustModel) {
        guard model.takeAutofillSettingsAsk() else { return }
        ASSettingsHelper.openCredentialProviderAppSettings { _ in
            Task { @MainActor in
                IphoneModel.shared.screens?.model.autofillSettingsAnswered()
            }
        }
    }

    /// The new storage group, named after the new app id; the shared code's own constant is not visible from Swift.
    private static let systemLoginsGroup = "group.com.andvaripass.app"

    /// The logins handed to the system last; nil while none were handed, or since the list was emptied.
    private var handedLogins: [CredentialIdentity]?
    /// Whether the system's list was emptied and nothing was handed since.
    private var loginsEmptied = false

    /// The system's suggestions above the keyboard follow the open vault: hosts and usernames, never a password. They
    /// go once nobody is signed in, and stay as they are while the vault is locked or cannot be read.
    private func followSystemLogins(_ model: IphoneTrustModel) {
        switch model.systemLogins() {
        case is IphoneSystemLogins.Forget:
            guard !loginsEmptied else { return }
            loginsEmptied = true
            handedLogins = nil
            CredentialIdentities.clear(group: Self.systemLoginsGroup)
        case let hold as IphoneSystemLogins.Hold:
            let list = hold.list
            guard list != handedLogins else { return }
            handedLogins = list
            loginsEmptied = false
            CredentialIdentities.replace(list, group: Self.systemLoginsGroup)
        default:
            break
        }
    }
}
#endif
