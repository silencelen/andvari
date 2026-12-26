# Runbook — Wave-4 endpoint promotion + release (owner-gated)

> **Read this whole file, §5 included, as a record:** it matches the server and the clients of the run it
> records (0.19.0, July 2026), not today's.
>
> **EXECUTED 2026-07-17 with 0.19.0.** The promotion this runbook gates has happened: the reference
> origin `andvari.monahanhosting.com` runs in full service and the shipped clients default to it
> (`CHANGELOG.md` 0.19.0 — "the reference instance … is promoted to full service; updating the apps
> moves them there"). **§0–§4 below are the record of what was run, not an outstanding gate** — their
> unticked checkboxes are historical, including the CF tunnel-token rotation, which was done in the
> same window. The one part of this file that is still live is **§5, the tailnet-front retirement**,
> which is a separate, later, deliberate owner step (earliest 2026-10-15).
>
> The banner is here because for two months this file opened with "Nothing in the committed tree
> ships until you run this" and a preconditions list reading as overdue — a maintainer walking
> `docs/runbooks/` had no way to see from the file that both had been resolved in July (audit H119,
> the G05/G42 class: a runbook that outlives its gate has to say so in its first paragraph).

**Purpose (as written for the run):** promote the reference public origin
`andvari.monahanhosting.com` from the break-glass régime to full service, then release the clients
that default to it. This was the single owner-gated step the endpoint pivot (design
`docs/design/2026-07-15-multi-tenant-endpoints.md` §6/§7) left outstanding.

**Why it's gated (§6.3):** the Wave-4 build swaps the native `DEFAULT_BASE_URL` to the public origin
and `migrateDefaultOnce` v2 rewrites existing installs from the old home/tailnet default to it. If a
client lands on the public origin **before** it serves full policy, members hit a server that refuses
refresh/recovery/sharing and demands TOTP. So: promote the origin first, verify with a live probe,
*then* release.

---

---

# The executed record (§0–§4) — done 2026-07-17, retained for the reasoning

## 0. Preconditions (verify before touching anything)

- [ ] Local `main` carries Waves 1–4 (endpoint pivot), gate-green. `grep -rnE "<the tailnet's name>|<the old LAN address>" app-android/src app-desktop/src extension/src web/src`, with the deployment's own two values put in, returns **only** the two `LEGACY_` match-target constants (both in Session.kt).
- [ ] **CF tunnel token rotated** (secret-scan §4 #1 — independently overdue): CF Zero Trust → regenerate the andvari tunnel token → write to `<config dir>/cloudflared.env` (0600) on the reference server → `systemctl restart cloudflared-andvari` → confirm `andvari.monahanhosting.com` still serves. Do this whether or not you release today.
- [ ] Confirm the fleet: no member device on a pre-namespacing build depends on the tailnet front being the *only* front (it stays up regardless — see §5).

## 1. Flip the server env (§7.4) — one maintenance window on the reference server

On the server (`server/deploy/env` or wherever `ANDVARI_*` is set), change:

```
# REMOVE (or leave unset) — this is what selects the break-glass/dual-origin régime:
#   ANDVARI_PUBLIC_HOSTNAME=...
ANDVARI_SIGNUP_MODE=landing
ANDVARI_CANONICAL_ORIGIN=https://andvari.monahanhosting.com
ANDVARI_INSTANCE_NAME="andvari (reference instance)"
ANDVARI_TOTP_REQUIRED=false
ANDVARI_FORCE_HSTS=1
```

Then restart the server. (Env names are the §2.1 canonical set — `ANDVARI_CANONICAL_ORIGIN`
supersedes the deprecated `ANDVARI_INVITE_BASE_URL` alias.)

## 2. Release gate — the live probe (BLOCKING, §6.3)

```
curl -s -H 'X-Andvari-Client: cli/<your andvari-cli version>' https://andvari.monahanhosting.com/api/v1/client-policy | jq
```

Must show the new fields with **`"signupMode": "landing"`** (not `closed`), a `canonicalOrigin` of
`https://andvari.monahanhosting.com`, and `totpRequired: false`. Then smoke the full surface against
the public origin: **register-with-invite, refresh, sharing, and recovery all work**, and an
enrolled-TOTP account is prompted on every origin. If any of these fail, STOP — do not release; the
origin is not fully promoted.

## 3. Release the clients (only after §2 is green)

The clients are already coded for the public default; releasing = bump + build + publish.

- [ ] Bump `ANDVARI_CLIENT_VERSION` (and the Gradle-side `versionName`/`packageVersion`, web
      `CLIENT_VERSION`, ext manifest/package versions) in lockstep — `scripts/verify.sh` asserts they match.
- [ ] Build + **string-scan every published artifact**: `strings <apk/deb/zip> | grep -E "ts\.net|192\.168\.2\.122"` → zero (the tailnet/LAN literals survive only as never-dialed migration match-targets in the binary, which is acceptable, but verify nothing is a *dialed* default).
- [ ] Publish per the artifact plan. **F3 vs B2-4 — RESOLVED (2026-07-16): they are different layers,
      not a conflict.** **GitHub Releases is canonical** for the *official reference* build — that's where
      the signed `SHA256SUMS` + SLSA/attestations live and where strangers download (F3, discoverable +
      verifiable). **`/downloads/manifest.json` stays the per-instance in-app source** the web Devices
      card fetches same-origin (B2-4): on the reference instance it simply mirrors/points at the GitHub
      Release; on a self-host instance it serves *that operator's* own builds. **No client code change** —
      `Devices.tsx` already fetches same-origin `/downloads/manifest.json` correctly. The only action is
      the reference build/publish step: cut the GitHub Release (canonical) and populate the reference
      instance's `/downloads` from it.
- [ ] Web + server deploy to the reference server (byte-verify, as prior deploys).

## 4. Verify the migration on a real device

On a phone/desktop still on the old default, apply the update and confirm: the app now talks to
`andvari.monahanhosting.com`, and the offline copy / saved logins / quick-unlock are intact (the
`migrateDefaultOnce` v2 + §4.2 adoption carried them). A hand-set custom server address must be
untouched.

---

# STILL LIVE

## 5. Tailnet front lifetime (§6.5 / B2-11 — do NOT retire early)

Keep the `tailscale serve` front for `andvari.<tailnet-domain>` **active ≥ 90 days AND until fleet
telemetry shows no pre-migration clients** (un-updated 0.17/0.18 natives + 0.14/0.15 ext point at it
forever). Retiring it is a *later, deliberate* owner step — never a side effect of this release.

The 90 days ran from the 2026-07-17 promotion, so the **earliest** retirement date is
**2026-10-15** — and the date alone is not the condition. The second clause is the binding one: no
pre-migration client may still be pointed at that front. Those builds have the old default compiled
in and cannot be steered; retiring the front strands them with no error a user can act on.

## Rollback (spent — the §2 gate passed on 2026-07-17)

If §2 fails or members break post-release: restore `ANDVARI_PUBLIC_HOSTNAME` (back to the break-glass
régime) and restart the server; un-updated clients are unaffected (they still use the tailnet front).
Updated clients that already migrated will retry the public origin — which, restored to break-glass,
still serves sign-in/read; hold the client release until the origin is re-promoted.
