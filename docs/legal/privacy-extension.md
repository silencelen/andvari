# andvari browser extension — Privacy Policy

_Last updated: 2026-12-05_

The andvari browser extension is the companion client to the andvari password manager — an
end-to-end-encrypted vault you or someone you trust runs. The extension talks to **one** andvari
server: the one you choose. It picks none by itself: its first screen offers the public andvari server (`https://vault.andvaripass.com`) or a server of your own, with neither chosen for you, and a server of your own can also be set in its Options page. This policy describes what the extension does and does not
do with your data.

## What the extension accesses

- **Your vault items** (logins and payment cards), to fill and save them. They travel to and from
  your configured server as ciphertext only. Decryption happens in your browser, in memory, while
  the vault is unlocked — the keys are derived from your master password on your device.
- **Web page form structure**, to detect sign-in, registration, and checkout fields. The extension
  looks at whether fields exist and what kind they are (username, password, card number, expiry,
  and so on). It does not read, store, or transmit page content.
- **A credential you type into a form**, when you submit one the vault does not yet know, so it can
  offer to save it. That offer is in-memory until you accept it.

## What leaves your device

Everything below goes to the single server you configured, over HTTPS, and nowhere else:

- your **email address**, to begin sign-in and to look up your key-derivation parameters;
- a **derived authentication value** — never your master password, never your keys — plus your
  one-time code if you have two-factor enabled;
- **encrypted vault data** in both directions (sync), plus session tokens;
- an **encrypted usage record** — a single end-to-end-encrypted blob noting when you last used
  each login, which powers the vault-health "stale logins" view. It is sealed with your keys
  before it leaves your device; the server stores it without being able to read it, and it goes
  nowhere else;
- a header naming the client and its version, so the server can refuse an incompatible build.

One exception, and it is narrow: the extension checks for a new version only when the server you chose is the public andvari server (`https://vault.andvaripass.com`), and then it fetches that server's signed update list. The Chrome Web Store build makes no such request, because the Chrome Web Store updates it, and neither does the build inside the iPhone app, which the App Store updates. With any other server, the extension makes no such request at all. Separately, Firefox itself asks the public server whether there is a new version of the add-on, whichever server you chose; that request carries nothing about your account or your vault.

## What the extension does NOT do

- It does **not** collect analytics or telemetry, and nothing about how you use it is ever
  readable by the extension's authors or by your server. The one usage record it keeps — the
  end-to-end-encrypted last-used record described above — can be read only by you, on your own
  devices.
- It does **not** send anything to the extension's authors, to any third party, or to any server
  other than the one you configured, apart from Firefox's own update check above.
- Your server never receives your master password, your keys, or any plaintext. It stores
  ciphertext it cannot read.
- It writes **no** vault secrets to disk. Unlocked vault data lives in memory-backed session
  storage, cleared when the vault locks or the browser closes. What it does keep on disk is
  non-secret: the server address you chose, the email you last signed in with, and interface
  preferences.
- The **context-menu item** and the **keyboard shortcut** only open the extension's popup. Neither
  reads the page.

## Permissions, and why

- **Site access** for the sites you visit: required to detect fields and fill them. On Chrome it is
  requested at runtime, by your explicit action, not at install; on Firefox it is a toggle you
  grant. Without it the extension does nothing on a page.
- **Site access for your andvari server**: required to reach it at all.
- **Storage / alarms / scripting / offscreen / context menus**: local session custody, the idle
  auto-lock and clipboard-clear timers, injecting the autofill helper into pages you granted, and
  the "andvari" entry in the right-click menu.

## Data sharing and sale

**None.** No data is sold, rented, or shared with any third party.

## Contact

Questions: the operator of your andvari server. For the software itself, see the project's
repository at <https://github.com/silencelen/andvari> — security reports go through the private
channel described in its `SECURITY.md`.
