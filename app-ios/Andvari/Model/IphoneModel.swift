import AndvariCore
import AuthenticationServices
import Foundation
import Network
import SwiftUI

/// What the new engine's root draws, read from the iPhone's screen model in the shared code (`IphoneApp`), and the
/// app's own events told to that model. Every build compiles it: a Release build always draws the new engine's
/// screens, and a Debug build draws them when `NewEngineSwitch` is on.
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
    /// A kit on show was covered when the app went away: the model's answer, drawn over everything in the same pass, so
    /// that the system's picture of the app never shows the kit. It goes when the scene is active again.
    @Published private(set) var kitCovered = false
    /// The shared code's one line for a screen model that could not be built (the entry handed none yet, or it threw);
    /// nil while there is a model. It never holds the fault's own text.
    @Published private(set) var notBuilt: String?
    #if DEBUG
    /// Why there is no screen model, in the code's own terms: a diagnostic of a Debug build, drawn under the line.
    @Published private(set) var notBuiltReason: String?
    #endif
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

    /// Whether the snapshot read last showed an open vault: a change from open to anything else is a lock or a sign-out.
    private var wasOpen = false

    private init() {
        // At launch, before anything can be staged: what is created in the temporary folder is readable only while the
        // device is unlocked, and whatever an export left when the app was stopped during it goes.
        TemporaryFiles.protect()
        TemporaryFiles.clear()
        #if DEBUG
        DemoSwitch.apply()
        #endif
        watchCapture()
        watchPaths()
        connect()
    }

    /// The app's one capture source (`ScreenCapture`), read before the model is built: each change of the capture and
    /// each screenshot are told to the model as they come.
    private func watchCapture() {
        let capture = ScreenCapture.shared
        capture.onChange = { [weak self] captured in
            self?.captureChanged(captured)
        }
        capture.onScreenshot = { [weak self] in
            self?.screenshotTaken()
        }
    }

    /// The screen's capture began or ended. When it began over a kit on show, an open print panel, whose preview draws
    /// the kit's printed page, closes first. The model is told in one call, which builds the kit's rows from then on
    /// with or without the kit, and the rows are drawn again at once: the kit comes back without a press once the
    /// capture ends.
    private func captureChanged(_ captured: Bool) {
        guard let screens else { return }
        if captured && Self.kitOnShow(screens.model.api.snapshot) {
            RowDesk.endPrinting()
        }
        screens.model.screenCaptured(captured: captured)
        changed()
    }

    /// The person took a screenshot: the model is told, and where a kit stood drawn on its page, its line is drawn.
    private func screenshotTaken() {
        guard let screens else { return }
        screens.model.screenshotTaken()
        changed()
    }

    /// The scene changed its phase. Leaving the front tells the model at once, and its answer (a kit on show is
    /// covered) is drawn over everything in the same pass; coming back tells it once, a model that could not be built
    /// yet is asked for again, and the cover over everything goes.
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
            // Back in front, the kit's own rows are its cover: the shared model keeps the kit covered until the person
            // presses to show it again, so the cover over everything goes on every return, and that press can be reached.
            kitCovered = false
        case .inactive:
            // Inactive on the way back from the background is the way in, not a leaving.
            if old == .active {
                leave(.wentAway)
            }
        case .background:
            // Nothing an export staged stays behind the app, and no print panel or sheet for saving a file stays open
            // over it.
            endExports()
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

    /// A touch anywhere in the window, on the main thread: the idle window starts again.
    func touched() {
        screens?.model.touched()
    }

    /// The app is about to end: the shared code's model and its watcher end with it (`IphoneApp.close`), and nothing of
    /// them is called afterwards.
    func close() {
        stopTicking()
        guard screens != nil else { return }
        screens = nil
        do {
            try IphoneApp.shared.close()
        } catch {
            // The process is ending and nothing can be drawn any more; a Debug build stops here so the fault is seen.
            assertionFailure("IphoneApp.close threw: \(error)")
        }
    }

    /// An open print panel closes and its page is let go of; every open sheet for saving a file ends (its file is told it
    /// was not saved and its bytes are let go), and only then is the temporary folder emptied, whether a sheet was open
    /// or not: no sheet is left offering to save a file that is gone.
    private func endExports() {
        RowDesk.endPrinting()
        RowDesk.endEverySaving()
        TemporaryFiles.clear()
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
            }, keptAppearance: {
                // The appearance this device keeps, under the earlier screens' own key: both roots follow one choice.
                UserDefaults.standard.string(forKey: Appearance.storageKey)
            }, keepAppearance: { kept in
                UserDefaults.standard.set((Appearance(rawValue: kept) ?? .system).rawValue, forKey: Appearance.storageKey)
            })
            guard let built else {
                couldNotBuild("IphoneApp.screens returned nil: the app's seam is not built yet")
                return
            }
            screens = built
            notBuilt = nil
            #if DEBUG
            notBuiltReason = nil
            #endif
            begin(built.model)
            changed()
        } catch {
            screens = nil
            couldNotBuild("IphoneApp.screens threw: \(String(describing: error))")
        }
    }

    /// There is no screen model: the person sees the shared code's one line for it, which needs no model (a static of
    /// the sentences object). The reason is read in a Debug build only, and never shown in a Release build.
    private func couldNotBuild(_ reason: @autoclosure () -> String) {
        notBuilt = IphoneSentences.shared.placeholder(placeholder: IphonePlaceholder.appNotStarted).shown()
        #if DEBUG
        notBuiltReason = reason()
        #endif
    }

    /// The model was just built, which happens once in the process: it is told whether the screen is captured now and
    /// which biometric the phone has (taken in any
    /// state but closed, so before the start and before the first read of its rows), started, told that the app's own
    /// window is on show, told where the app is if it is not in front, and handed a link that came before it.
    private func begin(_ model: IphoneTrustModel) {
        // Before anything is drawn: a kit is never built while the screen is captured, not even at the first drawing.
        model.screenCaptured(captured: ScreenCapture.shared.isCaptured)
        model.quickUnlockKindIs(kind: Self.biometryKind)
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

    /// The phone's biometric as the shared model names it; any other kind and none are its unknown value.
    private static var biometryKind: IphoneBiometryKind {
        switch Biometry.kind {
        case .faceID: IphoneBiometryKind.faceId
        case .touchID: IphoneBiometryKind.touchId
        case .unknown: IphoneBiometryKind.unknown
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
        // The vault locked or its person signed out: an open print panel closes, every sheet for saving a file ends,
        // and nothing an export staged stays behind.
        let open = snapshot.phase == AppPhase.unlocked
        if wasOpen && !open {
            endExports()
        }
        wasOpen = open
        // No kit is on show, neither the journey's nor the one made with the vault open (the same test as the shared
        // code's kit under the idle clock): an open print panel closes and lets go of the kit's page. It does nothing
        // while the panel holds no page, so every such change may call it.
        if !Self.kitOnShow(snapshot) {
            RowDesk.endPrinting()
        }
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
        #if DEBUG
        FieldForms.modelChanged(screens)
        #endif
        revision += 1
        followSystemLogins(screens.model)
        followAutofillSettingsAsk(screens.model)
    }

    /// A kit is on show in [snapshot]: the journey's, or the one made with the vault open (the same test as the shared
    /// code's kit under the idle clock).
    private static func kitOnShow(_ snapshot: AppSnapshot) -> Bool {
        snapshot.entry is EntryScreen.Kit || (snapshot.phase == AppPhase.unlocked && snapshot.account?.kit != nil)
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
    /// The passkeys handed with `handedLogins`; nil while none were handed, or since the list was emptied.
    private var handedPasskeys: [IphonePasskeyIdentity]?
    /// The round handed with `handedLogins` (the model's count of times the same lists must be handed again); nil while
    /// none was handed, or since the list was emptied.
    private var handedRound: Int32?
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
            handedPasskeys = nil
            handedRound = nil
            CredentialIdentities.clear(group: Self.systemLoginsGroup)
        case let hold as IphoneSystemLogins.Hold:
            let list = hold.list
            let passkeys = hold.passkeys
            let round = hold.round
            guard list != handedLogins || passkeys != handedPasskeys || round != handedRound else { return }
            handedLogins = list
            handedPasskeys = passkeys
            handedRound = round
            loginsEmptied = false
            // When andvari is not the provider the model is told so (the round grows when the provider is switched on);
            // a write the system did not take while andvari is the provider makes it grow the round, and the lists are handed again.
            CredentialIdentities.replace(list, passkeys: passkeys, group: Self.systemLoginsGroup) { on, taken in
                Task { @MainActor in
                    if !on {
                        IphoneModel.shared.screens?.model.autofillProviderIs(on: false)
                    } else {
                        IphoneModel.shared.screens?.model.systemLoginsWritten(taken: taken)
                    }
                }
            }
        default:
            break
        }
    }
}
