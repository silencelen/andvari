# Android autofill — diagnosing "nothing filled" with the Autofill status screen

**Status: current-facing, last verified against the shipped app 2026-09-13.** This started life in
2026-07 as a one-off protocol for bringing autofill up on a single Fold (batch B2: package
visibility, a truncated Chrome cert pin, missing inline suggestions, and total silence on failure).
The screen it drives is now a permanent part of the app, so the file is kept as a general guide —
what it says about the *product* is checked at each audit rather than frozen at the bring-up. Two
claims that had rotted are corrected below and called out, because a stale sentence in a debugging
guide sends the reader looking for the wrong bug.

**Autofill both fills and saves.** An earlier version of this page opened "the autofill service is
fill-only," which was false well before **0.25.0** (the 0.9.0 notes already name the autofill save flow): andvari takes
a new login from the sign-in screen you just used, seals it and queues it (with a toast) for the app
to save or list at the next unlock or when it returns to the foreground, including — this was the
0.25.0 fix — screens whose username box you leave empty, which andvari would previously offer to
*fill* and never offer to *save*. If saving does not work for you, that is a bug worth reporting,
not the documented behaviour.

**Getting the app.** Install the current APK from your instance's *Settings → Your devices →
Android* (or however the person who runs your instance distributes it). There is no `scripts/ship.sh`
in this repository — the old instruction to run one was a leftover from a private bring-up script and
never worked for anybody else.

## The screen: Settings → **Autofill**

The page opens with a state line (for example "andvari isn't your autofill service."), then, only
while andvari is not the service on a phone that supports autofill, the **"Use andvari for
autofill"** button, and the Chrome set-up line. Under **Details for troubleshooting** come up to five
cards, unnumbered:

- **Service** — signed-in, vault locked/unlocked, the auto-lock window + idle time. The state line
  is in normal ink, and a "no" is in plain ink; only "This is not {browser}" and the line saying the
  browser's signer changed use the error ink. No item count is
  shown; with the vault locked the page says "Unlock andvari to see how many items it has."
- **Last fill request** — the most recent fill request: which app asked, the **trust verdict**
  (and, on a mismatch, the browser's **observed cert digest**), each field we saw (kind, site host,
  why we classified it), how many items matched, and the **terminal reason** (a plain-English
  "why nothing filled" line).
- **Trusted browsers** — only once a browser is trusted on this device.
- **Browser support**.
- **Debug log** — a **"Record autofill events for 24 hours"** switch (self-expires) that keeps the
  last 50 entries, fill requests and non-fill engine events alike, and **Copy log**. No passwords,
  usernames, item names, or full web addresses are ever logged. Besides field types, counts, host
  names and the reason codes, an entry holds a timestamp, the calling app's package id, the trust
  verdict, the browser's signing-cert digest, each field's classifier signal, an inline-UI flag and
  exception class names; the card itself says the log keeps "which apps and sites".

## Ordered steps

Take a screenshot after each step marked ⇒; the sequence is what makes an unhelpful "autofill
doesn't work" into something diagnosable.

1. Open Settings → **Autofill**. ⇒ **Screenshot the top of the page and the Service card.**
   - If the page says "andvari isn't your autofill service.", tap **Use andvari for autofill** at the
     top of the page, pick
     andvari, come back. With an empty vault, the fallback "Open andvari" row will still prove
     the service is being called.
2. Turn on **Record autofill events for 24 hours** (the **Debug log** card).
3. **Chrome must be told to use us.** Chrome → ⋮ → Settings → **Autofill and passwords** →
   **Autofill settings** (older Chrome: **Autofill services**) → choose
   **"Autofill using another service"** → restart Chrome when it asks. (By default Chrome
   routes everything to Google Password Manager and never calls a third-party service — this
   is the single most common "nothing pops up" cause.)
4. In Chrome open any login page (e.g. github.com/login) and **tap the username field**.
   - If nothing appears, **long-press** the field → **Autofill**.
5. Switch back to andvari → Settings → **Autofill** → **Last fill request** (under **Details for troubleshooting**). ⇒ **Screenshot that card.**
   - "No autofill request seen yet" ⇒ Chrome still isn't dispatching → recheck step 3 / try
     the long-press.
   - Trust verdict **NO_PIN_DIGEST** with an **observed digest** shown ⇒ that is your browser's
     real signing digest. If Google Play installed the browser or it came with your phone, the page
     offers **"Trust {browser} on this device"**, which opens a separate trust screen where you
     approve it on this device (see below); for any other install it says "andvari trusts only
     browsers installed from Google Play or that came with your phone…" and offers no press.
     ⇒ **Screenshot it** (the digest is selectable).
   - Trust verdict **CERT_MISMATCH** ⇒ an app using the name of a browser andvari ships a pin for
     (Chrome) is not signed to match it. The page says "This is not {browser}" and offers no way
     to trust it.
   - Terminal reason **NO_URI_MATCH / NO_ITEMS** ⇒ the service works; there is just no saved
     login for that site yet (expected with an empty vault — the "Open andvari" row appears).
6. Repeat 4–5 in your **default browser** if it is not Chrome — Samsung Internet, Brave and
   Firefox do not publish a digest andvari can ship a pin for, so you trust them on this device
   yourself: from the page's trust press, or from the **"Trust {browser} to fill here"** row the
   fill dropdown offers in a known browser not yet trusted. Both open the same trust screen; the
   **Browser support** card says "Trust it the first time you fill there."
7. Optional: repeat 4–5 on one **native app** login screen.
8. Section 3 → **Copy log** and attach it to your report (safe to paste — no secrets).

## "Trust {browser} on this device" — the self-service digest path

You do not have to wait for a new release to pin a browser. A browser's real signing-cert digest is
**install-source specific** (Play App Signing, a pre-install from the phone vendor, and a direct APK
all differ), so a digest shipped blind in the app would silently never match on many phones. Instead,
**Settings → Autofill → "Trust {browser} on this device"** opens a separate trust screen, where
you approve the digest that is actually on *your* device.

Two properties worth knowing, because they are the reason this is safe:

- The stored digest is re-read from the **live** installed browser on **every** fill request. If
  that browser is re-signed — or a hostile app takes over the package name — trust drops
  immediately and you are asked again.
- It is **per-device and never synced**, and it is not a secret (a public certificate hash). Revoking
  is one tap.

## What each result tells us

| Section 2 says | Meaning | Next |
|---|---|---|
| "No request seen yet" | The browser never called us | Chrome toggle (step 3) / compat mode |
| Trust **TRUSTED**, reason **NO_URI_MATCH** | Working (a browser with a shipped pin that matches, such as Chrome) — just no matching saved login | Nothing; add an item and retry |
| Trust **CERT_MISMATCH** + digest | An app using a pinned browser's name (Chrome) whose signer doesn't match the shipped pin | Nothing to approve: the page says "This is not {browser}", and it can't be trusted |
| Trust **NO_PIN_DIGEST** + digest | A browser with no shippable pin (e.g. Samsung), trusted on this device or not: the verdict stays NO_PIN_DIGEST after you trust it, and the line under it ("You trust {browser} on this device…") says which | If it is not trusted yet: **"Trust {browser} on this device"**, shown only for a browser from Google Play or that came with your phone, opens the trust screen |
| Reason **EXCEPTION** | The fill path threw | Report it with the screenshot; that is a code bug |
| Fields list empty | The form's fields were not recognised | Report it — classifier tuning |

## Reporting

Send the screenshots and the copied log to whoever maintains your instance, the same way you would
report anything else (`docs/user-test-guide-0.6.0.md` § "Found something? Tell us"). The Section 2
verdict plus the copied log is almost always enough to tell "the browser never called us" apart from
"we were called and could not match", which are completely different bugs.
