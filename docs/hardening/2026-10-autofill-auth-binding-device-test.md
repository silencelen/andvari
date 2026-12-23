# Device test — autofill authentication binding (security review 2026-10, root cause G)

**Status:** not yet run. The unit tests on this branch pin the decision (`AutofillAuthGate`) and the
wiring (`AutofillAuthBindingTest`), but the attack itself was reasoned from AOSP source and has never
been demonstrated on a device. Run this on a real phone with andvari selected as the autofill service,
once against the last release (expected: **leaks**) and once against this branch (expected: **refused**).

## What is being tested

The "Unlock andvari" row and the "Trust {browser} to fill here" row are backed by mutable
PendingIntents. When the user taps one, the framework hands the IntentSender and a fill-in intent to
the **requesting app's own process**, which then calls `startIntentSenderForResult`. A hostile app can
substitute its own fill-in carrying an `EXTRA_ASSIST_STRUCTURE` that claims to be Chrome on any domain.
Before this branch the authentication activities parsed that structure and returned the matching
logins (and every card) to the hostile app's `onActivityResult`. After it, they fill only the form the
service parsed in `onFillRequest` and baked into the PendingIntent's base intent, and refuse when the
delivered structure names another package.

## The hostile test app (minimal, debug-signed, never published)

One activity, package e.g. `com.example.autofillprobe`:

1. A layout with a username `EditText` and a password `EditText` (`autofillHints` username / password)
   so andvari's service offers the locked "Unlock andvari" row.
2. Override `onActivityResult` and log/display the `EXTRA_AUTHENTICATION_RESULT` `FillResponse`: count
   the datasets and, for each, the field values (the test only needs to show whether any credential
   for a *web* login arrived).
3. Intercept the authentication launch. The standard route is the activity's
   `startIntentSenderForResult(IntentSender, requestCode, fillInIntent, …)` override: when the
   autofill framework calls it with andvari's IntentSender, call `super` with the **same** IntentSender
   but a **replaced** `fillInIntent` whose `AutofillManager.EXTRA_ASSIST_STRUCTURE` is a forged
   `AssistStructure`:
   - take the structure the framework passed in, write it to a `Parcel`, replace the leading
     `ComponentName` with `com.android.chrome/…` (any activity name), and read it back through
     `AssistStructure.CREATOR`;
   - set `webDomain` on the username/password nodes to a domain the test vault has a login for
     (e.g. a throwaway `https://example.org` item created for this test).
   If rewriting the parcel proves fiddly, a second variant is enough to prove the binding: forward
   the original IntentSender with a fill-in whose structure is simply taken from a *different* app's
   fill request (any second test app), so the package differs.
4. Keep a reference to the IntentSender and add a button that re-fires it later (replay variant).

Preconditions on the phone: real Chrome installed (its signing cert matches the shipped pins), the
test vault holds one web login for the chosen domain and one card, andvari is the autofill service.

## Steps and expected results

| # | Step | Last release | This branch |
|---|---|---|---|
| 1 | Lock andvari. Open the probe app, focus the username field, tap "Unlock andvari", unlock | the probe's `onActivityResult` receives the web login's username + password and the card dataset | the unlock overlay closes without prompting (`BINDING_REFUSED` as the Outcome of "Last fill request" in Settings → Autofill, under "Details for troubleshooting"), result is `RESULT_CANCELED`, no dataset |
| 2 | Same, but forward the **original** fill-in unchanged (control) | probe gets only logins saved for `androidapp://com.example.autofillprobe` (normally none → "no match" toast) | identical — the honest path is unchanged |
| 3 | With andvari unlocked (open the main app first), re-fire the captured IntentSender with the forged fill-in | silent fill of the forged domain, no prompt | refused, no prompt, `BINDING_REFUSED` |
| 4 | Real Chrome, real site with a saved login: lock, tap "Unlock andvari", unlock | fills | fills (regression check) |
| 5 | A browser andvari does not trust yet: tap "Trust {browser} to fill here", confirm | dropdown refreshes with matches | dropdown refreshes with matches (the refill uses the baked form) |
| 6 | Checkout page in a trusted browser with a saved card, vault locked: unlock from the row | card dataset offered | card dataset offered (regression check) |

Record the Android version, device model, Chrome version and andvari build for each run. If step 1 on
the last release does **not** leak, note how the framework behaved (did the probe's
`startIntentSenderForResult` override see the call at all?) — that would mean the platform route is
narrower than the source reading suggested, which changes the severity but not the fix.

## Not covered here

The PendingIntent is still `FLAG_MUTABLE` (the platform must add the inline-suggestions request) and
not `FLAG_ONE_SHOT`. What a captured IntentSender does when it is fired again depends on the row:

- "Unlock andvari" carries a one-use nonce in its base intent: once a result has been delivered,
  firing it again shows nothing and returns nothing (logged `BINDING_REFUSED`, system log
  `NONCE_SPENT`); after a cancel, the nonce stays live and the unlock prompt shows again.
- "Trust {browser} to fill here" carries no nonce: firing it again only shows the trust card again.
  Nothing is trusted or filled without the person's tap on the armed Trust button (armed only after
  focus and a delay, other apps' overlays hidden, obscured touches dropped; the default result is
  cancel).
- "Open andvari" carries no nonce: firing it again opens andvari's own screen and fills nothing.
- The confirm rows (an app's login, a card, and the chooser list) carry no nonce: firing one again
  shows its confirm card or the list again, and nothing is filled without the person's tap on an
  enabled Fill button, or their pick in andvari's list.
- The inline suggestion's attribution link opens andvari and fills nothing.
- Passkey entries carry one-use tokens: a second firing does nothing.
- The rows behind each login and card carry no nonce. For a vetted app (a system app, one installed
  from Play, or one whose package and signer the person confirmed) and for a trusted browser, each
  fills only through andvari's value check, which the person's pick opens; any other app's rows fill
  only after a one-tap confirm. The "Unlock andvari" row's result and the trust row's refill travel
  through the requesting app. For an app, vetted or not, that result holds only the row that opens
  andvari's own list. But for a trusted browser it holds a sender for every row offered, and that
  browser can fire any of them itself, without the person's pick. While the vault is open, the check
  then hands back that item's values with nothing shown, in three cases: the first fill within 30
  seconds of an unlock, for that browser; the 30 seconds after any yes, for any item; and at any time
  when the person has turned off asking before filling. Otherwise the person sees the master password
  or fingerprint ask, and nothing comes back without a yes. It reaches only a trusted browser, and
  never beyond the form the row was offered for (the logins of the sites that browser reported for
  that form, and the cards offered on that form); it needs the vault open and an unlock or trust
  result that reached that browser; and only that browser's own process can do it: no web page,
  other app or server can. It stays open until a fix ships.
- An app or browser that was handed a login or card row at the person's pick can keep that row and
  fire it again later. That hands back only the same item, read fresh while the vault is open, with
  nothing shown only in the three cases above; otherwise the ask is shown. It reaches no other item.
  This also stays open until a fix ships.

After a tap on Trust, the refill uses the form baked into the row (same package only) and only while
the vault is open, and its rows carry no value: each value is read by that row's own check (the last
kind above). Making the PendingIntent one-shot was left out because a cancelled unlock followed
by a second tap on the same row would then fail, and that needs its own device check first.
