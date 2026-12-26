# andvari browser extension (MV3)

Desktop autofill for Chromium (Chrome/Edge/Brave) + Firefox — logins, payment cards and passkeys
for sites. The tree also builds a Safari target, the iOS app's Safari Web Extension, from its own
`manifest.safari.json`.
**Status: shipping.** The version lives in `manifest.json` — read it there, this sentence
deliberately does not repeat the number (a hand-copied literal beside "the version lives in
manifest.json" is exactly the drift the G43 pins were added to stop, and it had already gone
stale by one release). The extension rides its **own** version track — separate store-review
cadence, so it does not move with every fleet release — and the top `CHANGELOG.md` heading names
both versions;
`package.mjs` refuses to package if `manifest.json`, `manifest.firefox.json`,
`manifest.safari.json`, and `package.json` disagree, so that one file is the answer. Per-release
detail is in the repo-root
[`CHANGELOG.md`](../CHANGELOG.md).

It is a full client, not a shim: pure-JS `@noble` crypto (no WASM, no `eval`) byte-identical to
the fleet, member (shared-vault) grants, a Web-Worker KDF, a session that survives MV3
service-worker death, and a detection + fill engine for logins and payment providers' card forms. It talks
only to the one andvari server you configure — your own instance or the shipped default — and
holds decrypted items in service-worker memory only.

Design record: the go/no-go spike
[`docs/design/2026-07-08-browser-extension-spike.md`](../docs/design/2026-07-08-browser-extension-spike.md),
the rework plan [`docs/design/2026-07-09-extension-rework-plan.md`](../docs/design/2026-07-09-extension-rework-plan.md),
the endpoint-agnostic model [`docs/design/2026-07-15-multi-tenant-endpoints.md`](../docs/design/2026-07-15-multi-tenant-endpoints.md),
the card-fill chain (`2026-07-10-extension-card-fill`, `2026-07-23-card-autofill-*`,
`2026-07-26-in-page-card-chip`), the live-sync engine
[`2026-07-13-ext-live-sync.md`](../docs/design/2026-07-13-ext-live-sync.md), and the login-health
work the usage ledger and the signup reuse alert come out of
[`2026-08-22-login-health-staleness-verification.md`](../docs/design/2026-08-22-login-health-staleness-verification.md).

## Build

```bash
cd extension
npm ci --ignore-scripts   # exactly the committed lockfile, and no dependency install hooks (.npmrc sets it too)
npm run build        # → dist/ release build (minified, no payment-provider test hosts; esbuild — 0 wasm, 0 eval; copies the pages, popup.css, theme-boot.js, icons, INSTALL.txt)
DEBUG=1 npm run build  # → dist/ dev build (readable, sourcemaps, the providers' test hosts listed)
npm run typecheck    # tsc --noEmit
npm run test         # node --test over src/**/*.test.ts
npm run package      # → artifacts/andvari-extension-{chrome,firefox}-<ver>.zip + andvari-extension-chrome-store-<ver>.<n>.zip (minified release)
```

## Tests — where they actually live

There is **no browser harness in this tree** (no puppeteer, no playwright). On-browser behaviour
is verified by hand, per the procedure in "Load + verify" and the B2-10 section below. What *is*
automated:

- **`extension/src/*.test.ts`** — `npm test`, Node's built-in runner (`node --test`, native
  type-stripping). The security-critical logic is deliberately factored into chrome-free **leaf
  modules** (`serverurl`, `locksequence`, `quickunlock`, `serverswitch`, `grantflow`, `trustgate`,
  `updateverify`, `card`, `cardfill`, `detect`, `urimatch`, `totp`, `errors`, `knownlogins`,
  `savetarget`, `reusealert`, `usage`, `siteurl`, `events`/`livemsg`, …) so the real
  enforcement is driven under plain node instead of a hand-rolled mirror. The `*.vectors.test.ts`
  files in that set read `spec/test-vectors/` directly — the same bytes the Kotlin and web engines
  are graded against (provenance: `spec/test-vectors/README.md`).
- **`web/src/extension-pins.test.ts`** — the house pattern, stated at that file's top: the
  extension has a suite of its own, and this file holds what must match across the
  extension/web seam — its safety-critical constants (`format.ts` format-version ceiling/floor,
  `card.ts` derivations, `detect.ts` CVV classification, `cardrelease.ts` card-release rule),
  pinned **from the web vitest suite** — plus source-text pins over the chrome-bound modules
  (`background.ts`, `content.ts`, `content-ui.ts`, `popup.ts`); the proof that the
  `@noble` + `tweetnacl` crypto is byte-identical to libsodium is the extension's own gated
  `src/crypto.vectors.test.ts` (`web/src/crypto/noble-extension-poc.test.ts` is an opt-in spike
  no default gate runs).
- **`extension/package.mjs`** self-defends before it zips: refuses on manifest version drift, runs
  the same test glob, and caps `content.js` size so the ~144 KB PSL blob can never leak into the
  per-page bundle.

`scripts/verify.sh` at the repo root runs the extension typecheck + tests together with both
engines' suites; that is the gate for every ship.

## Release & distribution

`npm run package` produces three zips (firefox, chrome-store and chrome), then `scripts/publish-extension.sh` uploads them:

- **Chrome Web Store**, unlisted (set in the store dashboard). Updates
  auto-install like any store extension. The store gets its own package,
  `andvari-extension-chrome-store-<version>.<n>.zip` (`CHROMESTORE` in `build.mjs`): the Chrome
  build without the self-update banner and its download link, and without `INSTALL.txt`. Its
  manifest's `version` is `<version>.<n>` and its `version_name` the release's `<version>`; `n`
  is `CHROME_STORE_PACKAGE` in `package.mjs`, raised by one for each further upload of a release.
- **Firefox AMO self-distribution** — `web-ext sign` returns a Mozilla-signed `.xpi`. The Firefox
  manifest bakes `browser_specific_settings.gecko.update_url` → the reference instance's
  `/downloads/firefox-updates.json`, which the publish script emits alongside the signed `.xpi`,
  so signed installs self-update (Firefox verifies the signature on every update).
- **Sideload zips** remain the fallback; each carries `INSTALL.txt`. Any instance can host builds
  in its `/downloads` dir: the web app's **Settings → Devices** hub reads that dir's
  `manifest.json` and renders whatever a `browserExtension` entry declares, preferring
  `chromeStoreUrl` and a signed `firefoxUrl` `.xpi` over plain zips. Merge that entry, never
  overwrite it — the desktop installer entries live in the same file. There is no origin gate:
  a self-host instance advertises its own `/downloads` exactly like the reference instance does.

Credentials and the full field kit live in
[`docs/runbooks/extension-store-publishing.md`](../docs/runbooks/extension-store-publishing.md).

## Load + verify (manual, on a real browser)

1. `chrome://extensions` → Developer mode → **Load unpacked** → select `extension/dist`.
2. Choose a server in the popup first (nothing is preconfigured: "andvari" is the public server at
   `https://vault.andvaripass.com`, or "Your own server"), then open the options page and choose **Test server connection**. Expect "Server reachable." — proves the granted
   host permission reaches the chosen server with **no CORS** (on Firefox grant the host permission first — see
   "Host permissions" below).
3. Service-worker console (chrome://extensions → "service worker"): **no CSP violation** — confirms
   the bundled `@noble` crypto loads (the spike's whole premise: no WASM, no eval).
4. Open a login page (e.g. https://fill.dev), unlock in the popup, then click a username/password
   field → the andvari fill dropdown appears; submit an unknown login → the "Save this login for
   {0} to andvari?" bar.

## What's wired

- **The extension unlocks and decrypts for real:**
  - `src/crypto.ts` — @noble Argon2id / HKDF / XChaCha20-Poly1305 envelope + the item/UVK/VK
    **associated-data** constructions (byte-exact vs core `Ad.kt`; vector-parity proven).
  - `src/api.ts` — prelogin / login / sync (+ `clientPolicy` smoke test), Bearer JSON, no CORS.
  - `src/background.ts` — the full **unlock flow**: prelogin → Argon2id → a signed sign-in (the
    sign-in key, made from the master password, stays in the extension and signs the request over
    the server's nonce and origin; the request carries that signature and the device's own random
    secret, and no key; as with any signature, a server that sees one can test guesses of the
    master password offline) → unwrap UVK from the returned accountKeys → sync → unwrap the
    personal vault key from `AccountKeys.personalWrap` and each shared vault's key from its grant
    row's wrap → **decrypt items under the VK**. Each item is kept closed between uses: its secrets
    are not kept, among them its notes, a login's password, its one-time code key and history, a
    passkey's private key, a card's holder, number, expiry, security code and postal code, each
    attachment's file key and every field the extension does not know; the whole item is opened from
    its envelope for one use. That closed set, with the tokens and vault keys, is also written to a snapshot in `storage.session`,
    encrypted with AES-GCM under a non-extractable key in the extension's own IndexedDB, one key per
    browser session, so the vault survives the worker stopping when idle; where there is no such key
    store, nothing secret is written, and a stopped worker means a locked vault. `matches` returns host-matching
    logins (name + username, never the password until a fill).
  - `src/popup.ts` + `popup.html` + `popup.css` — the **functional, treasury-themed vault surface**:
    current-site matches + search-all, per-row copy username/password + live TOTP, a password
    generator, open-web-vault, Lock. The unlock form shows the "Unsealing…" KDF state.
  - `src/theme.ts` + `theme-boot.js` + the `:root[data-theme=…]` blocks in `popup.css` — the
    **Auto / Light / Dark override** (Options → Appearance), the twin of the web vault's UI-audit #26
    mechanism. `theme-boot.js` is deliberately unbundled and classic: the page bundles are deferred
    modules, so stamping the theme there flashes the OS palette first every time the popup opens.
    The extension is its own origin and keeps its own preference — same mechanism, separate store.
  - `src/content.ts` + `src/detect.ts` + `src/content-ui.ts` — the **detection engine + in-page UI**:
    delegated focusin + a MutationObserver re-scan catch SPA/late-rendered/multi-step forms; fill uses
    the native value setter (React/Vue-safe); a fill dropdown (matches / strong-password, plus a
    search-all row that opens the popup — cross-site picks are confirmed there, never in-page)
    → SW `reveal` → fields set; every in-page activation passes an IntersectionObserver-v2
    visibility check (`src/visibilityguard.ts`) and is refused on engines without it; captured logins raise a
    "Save this login for {0} to andvari?" or "Update the password for {0} at {1} in “{2}”?" (or similar) banner
    that survives the post-login navigation. The UI renders in a **closed shadow root** styled by a
    constructed `CSSStyleSheet` (`adoptedStyleSheets`) — page-CSS-isolated AND immune to the site's
    `style-src`, so it works on strict-CSP sites (github.com, banks), not just fill.dev.
  - `src/background.ts` session custody: the unlocked vault survives MV3 SW death via
    `chrome.storage.session` (memory-backed, never disk), every secret-bearing record there sealed
    (`src/sessionseal.ts`: AES-GCM under a non-extractable key in the extension's own IndexedDB; a
    record that does not open reads as locked). Where the browser gives the extension no IndexedDB
    (Firefox "Never remember history") nothing secret is kept there: the vault locks whenever the
    worker stops, and quick unlock is off. `chrome.alarms` drive policy autolock + periodic resync. Secret egress stays `reveal`-only: host-bound for page frames, or by a click in the popup.
  - **KDF in a Web Worker** (`src/kdf-worker.ts`) — the ~5.8 s Argon2id runs off the SW event loop,
    with an inline fallback where nested workers aren't allowed.
  - **Member (shared-vault) grants** — no grant seal is opened: a shared vault's key comes only
    from a UVK wrap (the owner's wrap or the member's self-wrap), taken after the adoption check
    on a verified vault log (`src/grantkeys.ts`); a row with a grant but no wrap waits. Shared-vault
    logins fill too now.
  - **Token refresh** — a 401 rotates the single-use token pair and retries once.
  - **Live change-push (`src/events.ts` + `src/livemsg.ts`)** — an unlock-scoped dirty-bell
    WebSocket (spec 03 §6) so a peer's edit lands in ~1–2 s instead of waiting for the poll. The
    socket carries no vault data: it rings, the SW resyncs through the normal path. The
    `chrome.alarms` poll is retained underneath it as the backstop, because an MV3 worker can be
    evicted at any moment and a dead socket must not become a silent staleness.
  - **Save prompts that survive the lock (`src/knownlogins.ts` + `src/savetarget.ts`)** — the vault
    is usually locked at the moment a login form is submitted, and a locked SW has nothing to
    dedupe a captured credential against, so every re-login to an already-saved site used to
    banner "unlock to save". A locked-readable digest set — truncated HMACs over (site key,
    normalized username) pairs under a random per-install key, held in `storage.session` with the
    quick-unlock posture and wiped at sign-out — gives the locked state a membership test carrying
    **no password material**. A match captures quietly and resolves after unlock (unchanged ⇒ no
    prompt ever; changed ⇒ the Update offer); a genuinely new login still banners immediately, but
    re-offers at most once every ten minutes while locked, and a capture is discarded after thirty.
    A Save pressed while locked is counted (`src/heldsaves.ts`: a number, nothing of the login), so
    one that is lost before the unlock is told in the open vault's popup. The disclosure bound is
    named, not hidden: whoever can read that compartment can
    test *guessed* (site, username) pairs for membership — strictly less than the plaintext
    pendings the same compartment already holds, which is why it is a spec 01 §8.4 amendment
    rather than a quiet cache.
  - **Cards** — the popup lists `type:"card"` items in a "Cards" group beneath the logins as a
    masked identity line only ("Visa ••4242"; the full number/CVV never enter the popup DOM), with
    copy buttons for number / expiry / security code behind the same explicit-reveal path as
    passwords (`revealCardField`, popup-only — the SW refuses it from pages). **In-page fill** goes
    only into a payment provider's card form (owner decision 2026-11-14; threat model in
    `docs/design/2026-11-09-ios-app.md`, "Card fill threat model"): a document whose origin, as the
    browser reports it for that frame, is a listed provider card-entry origin (`src/cardproviders.ts`,
    each with its source), or a top-level page on one. A shop's own card form, its top frame and its
    same-origin frames never receive card data; the popup copies instead and says why. Every card
    value crosses into a provider's document only through a **one-shot `revealCardForFill` grant per
    frame, minted by a popup click and redeemable only by the frame it names, at the provider origin
    it was minted for** (`src/cardrelease.ts`), and only to frames where the person chose a card
    field: the newest choice and its quick chain of taps (same origin, same ancestor origins, each
    within 30 s; a choice stands 2 minutes). Nothing is filled while two provider card frames offer
    the same field or a provider frame the page shows has not reported, and every field written must
    show in the top-level viewport (IntersectionObserver). Inside the provider's form the
    fill engine (`src/cardfill.ts` + `src/content.ts`) handles `<select>` expiry/type dropdowns,
    split-PAN boxes, radio card types and billing ZIP. The C1 in-page chip carries zero data, mints
    no grant and shows only inside a provider's card form — a signpost that opens the popup (design
    `2026-07-26-in-page-card-chip`). Item read ceiling is fv 2 with
    per-item carried re-seal fv; new logins still seal at fv 1 (`src/format.ts`, pinned by
    `web/src/extension-pins.test.ts`). A lone password-typed field whose name/id token-matches
    `cvv`/`cvc`/`csc` suppresses the save/update banner, so a checkout security code can't be
    offered as an overwrite of a stored login password (the name and the id are each checked on
    their own).
  - **Signup reuse alert (`src/reusealert.ts`)** — when you type your own password into a
    registration form instead of taking the generated one, the extension says so if that password
    is already on another login in the vault: the toolbar badge shows **!** and the popup says how
    many other logins use it. The warning is never drawn in the page, which could otherwise read
    it back, and only a value your own keystrokes produced is ever checked. It fires on **blur**,
    never on input, so a typed value never streams to the SW keystroke by keystroke, and only for
    a signup form's new-password field — a sign-in re-typing its saved password is not reuse, and warning there
    would fire on every login the user ever performs. Never while *we* are filling (a generated
    password is unique by construction), never twice for the same settled value, and never below
    four characters. **Locked, it stays quiet rather than implying uniqueness:** answering the
    question with the vault locked would mean retaining something that could test guesses against
    every password in the vault, which is not a trade worth making for a convenience. The offer of
    a strong password needs no vault at all and is unaffected.
  - **Usage ledger (`src/usage.ts`)** — a fill records that the login was used, feeding the "last
    used" column the web vault's Staleness view ranks on. Twin of `web/src/vault/usage.ts`; the
    merge rules must stay identical across the two or the clients would clobber each other instead
    of converging (both fields take the **max**, so `useCount` is a floor rather than a true total
    — summing would re-count on every round trip and inflate without bound). One opaque blob per
    account, not a row per login, so the server cannot learn *which* login was used; uses are
    debounced ~15 s rather than flushed per fill (spec 03 §3), so the record's timing is not a log
    of the user's day. The blob is sealed under a key derived from the **personal vault key, not
    the UVK** — the extension's UVK is memory-only (spec 01 breaker B1) and an evicted MV3 worker
    restores a session holding `vaultKeys` but no UVK, so a UVK-bound ledger would have been
    unwritable from the client that does most of the filling.
  - **Any server, safely (`src/options.ts`, `serverurl`, `serverswitch`, `trustgate`)** — the
    options page repoints the extension at any andvari origin behind an anti-phishing Trust Gate
    that shows the **raw origin**, then the card line naming what the server calls itself (always
    beside the origin, never as a verified identity) and the operator key's 32-hex short form. A
    switch is origin-clean: locks, clears tokens, and namespaces storage per origin.
  - **Quick unlock (`src/quickunlock.ts`)** — an optional PIN (or platform passkey) that turns the
    idle relock's full sign-in + multi-second Argon2id into a short one. The UVK is **double**-wrapped:
    a PIN-derived key over a non-extractable WebCrypto key held in IndexedDB, so the blob alone is
    not offline-crackable. Session-scoped; never persisted to disk.
  - **Signed update channel (`src/updateverify.ts`)** — the SW checks a detached-signed
    `/downloads/manifest.json` with an anti-rollback sequence floor, fails closed and quiet, and
    runs **only** against the shipped default origin (the pinned key signs that instance's
    `/downloads` alone). A custom origin gets no fetch at all. Per-instance keys are later work.
- **Manifests (both):** branded icons (`icons/icon{16,32,48,128}.png` — the dark-background ᛅ brand
  mark shared with the desktop, phone and web surfaces. The sources are under
  **`assets/brand/`** (the tiles redrawn for 16 and 32 px, `andvari-mark.svg` for 48 px,
  `andvari-mark-gilded.svg` for 128 px) and `scripts/gen-brand-icons.sh` is the only way to produce
  these PNGs; never hand-edit one. `app-desktop/icons/andvari.svg` is a COPY of the small tile, not
  a source),
  extension-page CSP without `'wasm-unsafe-eval'` (nothing loads wasm). The autofill content script
  is **registered dynamically by the service worker** (`chrome.scripting.registerContentScripts`,
  all frames, `document_idle`) — there is deliberately **no static `content_scripts` entry**: a
  static entry's `exclude_matches` is immutable at runtime, so it would inject the autofill UI into
  every *self-hosted* vault origin (design 2026-07-15 §5.1/B2-5). The SW recomputes
  `excludeMatches` (configured server origin + the shipped default) on every start, install, and
  server change, and reconciles on every host-permission grant.

## Host permissions & the install-warning strategy (B2-10 — read before ANY host change)

- **Chrome (`manifest.json`):** `host_permissions` carries ONLY the public andvari server
  (`https://vault.andvaripass.com/*`); the broad patterns (`https://*/*`,
  `http://localhost/*`, `http://127.0.0.1/*`) live in `optional_host_permissions` and are granted
  **at runtime, per user gesture** (the wave-3 options page's Trust-Gate → `permissions.request`).
  Install shows only the public server's warning; autofill *injects* only on granted origins —
  until the broad grant, the dynamic registration is effective nowhere (the vault origins are
  excluded anyway).
- **Firefox (`manifest.firefox.json`):** MV3 host permissions are **optional-by-default**, so ALL
  patterns — including the default origin — sit in `host_permissions` as user-grantable toggles
  (laid out when the floor, 126, had no `optional_host_permissions`; kept as they are at our
  `strict_min_version`, 140, which Firefox needs to read `data_collection_permissions`). First run
  may hold NO grant at all: the popup detects this (`data-missing-host-grant` hook) and the wave-3
  options page routes the grant.
- **Why this is release-gated:** the 0.15.0→0.16.0 update *removes* the static all-URLs content
  script and *adds* new host patterns in the same release — a changed install-time warning set can
  **disable the extension on update**. Per design §5.1 (B2-10) this must be **observed, never
  reasoned**: before shipping any release that touches `host_permissions`/
  `optional_host_permissions`/content-script registration, load the previous store build in real
  Chrome + Firefox profiles, apply the new build as an in-place update, and assert it stays
  enabled, fetch works, and the Firefox first-run grant flow triggers.
- **Firefox:** `manifest.firefox.json` + `TARGET=firefox npm run build` (background event page instead
  of the SW; `browser_specific_settings`). The `chrome.*` calls work on both.

## Next

- More item types in-page beyond logins, cards and passkeys.
- Per-instance signing keys for the update channel, so a self-host origin can have one too.
- A real browser harness. On-browser behaviour is manual today; the B2-10 procedure above is the
  only thing standing between a host-permission change and a silently disabled extension, and it
  deserves automation.
