# Security policy

andvari is an open-source password manager. Your vault is locked and unlocked on your devices with your master password, and the server keeps it
encrypted and can't open it. Someone with a copy of the server's data can still try to guess a weak
master password offline, so choose a strong one. A family server may offer operator recovery, and an
account can turn it on. Then the operator, or anyone who has the recovery sheet and a copy of the
server's data, can open that account's vault, act as that account, and read every shared vault it
belongs to, including vaults other people share with it. The public server doesn't offer operator
recovery. The apps, the extension and the command-line client run no code the server sends, and the apps and
the extension check the server's identity card, which its operator signs, and stay pinned to it. The
web version is sent by the server each time, so on the web you trust the server, and any proxy or
CDN in front of it, to send honest code. Cryptographic soundness and
client-side confidentiality are the whole product, so security reports are taken
seriously and we'd genuinely rather hear from you.

## Reporting a vulnerability

**Please report privately — do not open a public issue for a security bug.**

- Preferred: **GitHub private vulnerability reporting** —
  <https://github.com/silencelen/andvari/security/advisories/new>
  (this opens a private advisory visible only to the maintainers and you).
- Or write to <support@andvaripass.com>.

Please include, as far as you can:

- the component and version/commit (server / web / Android / desktop / iPhone / extension / CLI / core),
- a description of the issue and its impact,
- a minimal proof of concept or reproduction steps,
- any suggested remediation.

Encrypted reports are welcome; if you need a key, ask in the advisory and we'll provide
one.

## Scope

**In scope** — the andvari source in this repository: the server, the clients (web,
Android, desktop, iPhone, extension, andvari-cli), the shared `core` crypto/protocol,
the `tools`, and the specs/test-vectors that define the wire and crypto contracts. We
are especially interested in:

- anything that lets a **server** (including a hostile or compromised one) learn or
  weaken a client's secrets: that boundary matters most (see `docs/design/` and
  `spec/`);
- cross-tenant / cross-origin data exposure, namespace or token bleed across a server
  switch, and the anti-phishing trust gate;
- key-at-rest, quick-unlock, recovery/escrow, and offline-cache handling;
- authentication, invite/enrollment, and rate-limit bypasses.

**Out of scope** — the operation of any *particular* deployment (a self-hoster's
server hardening, TLS/reverse-proxy config, or infrastructure), third-party
dependencies' own vulnerabilities (report those upstream; tell us if andvari uses them
unsafely), spam/DoS that requires implausible resources, and reports generated solely
by automated scanners without a demonstrated impact.

## Supported versions

Only the latest release of each app and of the server is supported. Security fixes go
out in the next release. (Version fields: `ANDVARI_CLIENT_VERSION` in `core/`, which the server uses and the desktop, Android and
web versions must match, as `scripts/verify.sh` checks; `extension/manifest.json` for the extension;
`MARKETING_VERSION` in `app-ios/project.yml` for the iPhone app.)

## Disclosure

This is a small project — we aim to acknowledge a report within a few days and to fix
confirmed issues promptly, but cannot commit to enterprise SLAs. We support
**coordinated disclosure**: we'll agree a timeline with you and credit you (if you
want credit) when the fix ships. Please give us a reasonable window before any public
write-up.

## Safe harbor

We consider good-faith security research that respects this policy — not accessing or
modifying other users' data beyond what a proof of concept needs, not degrading the
service for others, and not exfiltrating data — to be authorized, and we will not
pursue or support legal action against it. If in doubt, ask first in a private
advisory.

A machine-readable summary is served at `/.well-known/security.txt` (RFC 9116).
