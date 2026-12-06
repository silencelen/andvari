import AndvariCore
import AuthenticationServices

/// The system's AutoFill suggestions (`ASCredentialIdentityStore`): which sites and usernames andvari can fill, so
/// iOS can offer them above the keyboard. It never holds a password, and nothing is written while the person has
/// andvari turned off under Settings > Passwords > Password Options.
///
/// Every change goes through one serial queue and carries a generation: a replace that was asked for before a
/// clear (sign-out) and reaches the store after it is dropped, so a cleared store stays clear.
enum CredentialIdentities {
    private static let queue = DispatchQueue(label: "io.silencelen.andvari.credential-identities")
    private static var generation = 0
    private static let storeTimeout: TimeInterval = 10
    private static let appGroup = "group.com.silencelen.andvari"
    private static let providerEnabledKey = "autofillProviderEnabled"

    /// Publish whether andvari is the enabled AutoFill provider, without touching the suggestions (on every return
    /// to the app: the person changes this in Settings). `read`, where given, is handed the same state, on the store's
    /// own queue.
    static func publishProviderState(group: String = appGroup, read: (@Sendable (Bool) -> Void)? = nil) {
        ASCredentialIdentityStore.shared.getState { state in
            UserDefaults(suiteName: group)?.set(state.isEnabled, forKey: providerEnabledKey)
            read?(state.isEnabled)
        }
    }

    /// The AutoFill extension cannot answer a passkey request yet, so the system must not be told of any; the piece
    /// that makes it answer turns this on together with the extension's `ProvidesPasskeys`.
    static let passkeysOn = false

    /// Hand the system the list, only while andvari is the enabled provider. `written`, where given, is called once for a
    /// request that was still the latest, on the store's own queue: with whether andvari is the enabled provider and
    /// whether the system took the list (false when andvari is not the provider, when the system's call failed, or when
    /// the store did not answer in time). A request overtaken by a newer one calls nothing.
    static func replace(_ identities: [CredentialIdentity], passkeys: [IphonePasskeyIdentity] = [], group: String = appGroup,
                        written: (@Sendable (Bool, Bool) -> Void)? = nil) {
        let wanted: [(host: String, user: String, record: String, totp: Bool)] = identities.map { ($0.host, $0.username, $0.itemId, $0.hasTotp) }
        let wantedPasskeys: [(rp: String, user: String, credential: Data, handle: Data, record: String)] =
            passkeysOn ? passkeys.compactMap { passkey($0) } : []
        queue.async {
            generation += 1
            let mine = generation
            let store = ASCredentialIdentityStore.shared
            let done = DispatchSemaphore(value: 0)
            // `written` is called once: an answer of the store that comes after the timeout calls nothing more.
            // It starts at zero and is signalled once, because the system stops a process that frees a semaphore
            // holding less than its starting value.
            let once = DispatchSemaphore(value: 0)
            once.signal()
            store.getState { state in
                // The Safari extension reads this: on iOS 26.2 it leaves saving to the system only while andvari is
                // the enabled provider (SafariWebExtensionHandler).
                UserDefaults(suiteName: group)?.set(state.isEnabled, forKey: providerEnabledKey)
                // Still the latest request? `generation` is only written on this queue, which is waiting on us.
                guard state.isEnabled, mine == generation else {
                    if mine == generation, once.wait(timeout: .now()) == .success {
                        written?(false, false)
                    }
                    done.signal()
                    return
                }
                var all: [any ASCredentialIdentity] = wanted.map {
                    ASPasswordCredentialIdentity(serviceIdentifier: service($0.host), user: $0.user, recordIdentifier: $0.record)
                }
                if #available(iOS 18.0, *) {
                    all += wanted.filter(\.totp).map {
                        ASOneTimeCodeCredentialIdentity(serviceIdentifier: service($0.host), label: $0.user, recordIdentifier: $0.record)
                    }
                }
                all += wantedPasskeys.map {
                    ASPasskeyCredentialIdentity(relyingPartyIdentifier: $0.rp, userName: $0.user, credentialID: $0.credential, userHandle: $0.handle, recordIdentifier: $0.record)
                }
                store.replaceCredentialIdentities(all) { taken, _ in
                    if once.wait(timeout: .now()) == .success {
                        written?(true, taken)
                    }
                    done.signal()
                }
            }
            // A store that never answers must not hold every later change (a sign-out's clear) behind it.
            if done.wait(timeout: .now() + storeTimeout) == .timedOut, once.wait(timeout: .now()) == .success {
                written?(true, false)
            }
        }
    }

    static func clear(group: String = appGroup) {
        queue.async {
            generation += 1
            let done = DispatchSemaphore(value: 0)
            ASCredentialIdentityStore.shared.removeAllCredentialIdentities { _, _ in done.signal() }
            _ = done.wait(timeout: .now() + storeTimeout)
        }
    }

    /// One passkey for the store, its credential id and handle decoded from standard base64; nil where either does not.
    private static func passkey(_ identity: IphonePasskeyIdentity) -> (rp: String, user: String, credential: Data, handle: Data, record: String)? {
        guard let credential = Data(base64Encoded: identity.credentialId), let handle = Data(base64Encoded: identity.userHandle) else { return nil }
        return (identity.rpId, identity.userName, credential, handle, identity.itemId)
    }

    private static func service(_ host: String) -> ASCredentialServiceIdentifier {
        ASCredentialServiceIdentifier(identifier: host, type: .domain)
    }
}
