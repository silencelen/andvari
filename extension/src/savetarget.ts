/** Save-vs-update target selection for a captured credential — the CAPTURE-time decision, kept as a
 *  pure, dependency-free function so it is node-testable (background.ts is chrome-bound). The resolve
 *  path (resolvePendingSave) applies a STRICTER rule and deliberately does NOT reuse the 2b fallback
 *  (a locked-at-capture password-only submit must never silently update a lone host login → clobber).
 *
 *  `matches` is the already-host-filtered login set (matchesFor). With a username, an exact
 *  (host ∧ username) match is the target. A password-only submit (username === "") has no username
 *  to key on, so:
 *   - 2a: a host login whose password EQUALS the submitted one is the SAME login being re-entered —
 *         its unchanged-password path suppresses the banner (never a duplicate);
 *   - 2b: else a LONE host login is the update target (a password change, shown for user consent);
 *   - 2c: an ambiguous multi-login host with no password match stays a NEW item — never silently
 *         overwrite the wrong account (a duplicate is recoverable; a clobbered password is not).
 *  Fixes the dup-registration bug: a password-only re-login no longer mints a password-only twin. */
export interface LoginLike {
  /** The vault the item lives in (A11, q14); optional only so the pure tests can omit it. */
  vaultId?: string;
  doc: { login?: { username?: string | null; password?: string | null } | null };
}

/** Security review 2026-10, branch A11 (q14): matches in the in-force PERSONAL vault first (stable otherwise). The
 *  match set spans every held vault, and an item's uris/username are authored by whoever can write its vault: a
 *  co-member's decoy matching the user's own account must never outrank the user's personal item. */
export function personalFirst<T extends LoginLike>(matches: readonly T[], personalVaultId: string | undefined): T[] {
  if (!personalVaultId) return [...matches];
  return [...matches.filter((i) => i.vaultId === personalVaultId), ...matches.filter((i) => i.vaultId !== personalVaultId)];
}

export function saveTargetFor<T extends LoginLike>(hostMatches: readonly T[], username: string, password: string, personalVaultId?: string): T | undefined {
  const matches = personalFirst(hostMatches, personalVaultId);
  if (username !== "") return matches.find((i) => (i.doc.login?.username ?? "") === username);
  const byPassword = matches.find((i) => (i.doc.login?.password ?? "") === password);
  if (byPassword) return byPassword;
  return matches.length === 1 ? matches[0] : undefined;
}

export type ResolveAction<T> =
  | { kind: "update"; target: T }
  | { kind: "suppress" }
  | { kind: "create" };

/** The RESOLVE-time (post-unlock) save decision — STRICTER than saveTargetFor: it only auto-updates
 *  on UNAMBIGUOUS same-account signals, never the ambiguous "lone host login" (2b) fallback (a
 *  locked-at-capture password-only submit for a DIFFERENT account only ever showed a "Save new"
 *  banner, so silently updating the host's single login would clobber the wrong account). Rules,
 *  in order:
 *   1. `frozen` (the pending.updatesItemId item the user saw an Update banner for; undefined if it
 *      vanished or was never set) → update it;
 *   2. a NON-empty username with an exact (host∧username) match → update that account (A11: personal-vault match
 *      first; a match in ANOTHER vault that the banner never named → CREATE in the personal vault); a non-empty
 *      username with NO match → CREATE a new account — even if its password is reused from another
 *      host login (never suppress-on-shared-password: that would silently drop a real new account);
 *   3. a password-only submit whose password already belongs to a host login → a 2a re-login →
 *      SUPPRESS (nothing to save);
 *   4. otherwise → CREATE (a recoverable new item). Pure over the passed items → unit-pinned. */
export function resolveSaveAction<T extends LoginLike>(
  frozen: T | undefined,
  hostMatches: readonly T[],
  username: string,
  password: string,
  personalVaultId?: string,
): ResolveAction<T> {
  // A login that already holds the caught password has nothing to save: no update ever writes an unchanged password.
  const holds = (i: T): boolean => (i.doc.login?.password ?? "") === password;
  if (frozen) return holds(frozen) ? { kind: "suppress" } : { kind: "update", target: frozen };
  if (username !== "") {
    // A11 (q14): a personal-vault match first; and a match the banner never named (no frozen target) in ANOTHER vault
    // is not updated silently: the user saw "Save" with the personal vault as the destination, so it lands there.
    const byUser = personalFirst(hostMatches, personalVaultId).find((i) => (i.doc.login?.username ?? "") === username);
    if (byUser && personalVaultId !== undefined && byUser.vaultId !== personalVaultId) return { kind: "create" };
    if (byUser && holds(byUser)) return { kind: "suppress" };
    return byUser ? { kind: "update", target: byUser } : { kind: "create" };
  }
  if (hostMatches.some((i) => (i.doc.login?.password ?? "") === password)) return { kind: "suppress" };
  return { kind: "create" };
}

/** H13 (2026-09-13 audit): the multi-step step-1 username, as the SW remembers it per TAB. It
 *  carries the SITE it was captured on because a tab outlives a site: a username-step on A followed
 *  by a password-only submit on B in the same tab used to inherit A's username, so B's re-login
 *  (2a) or password change (2b) became a wrong-account "Save new" — a duplicate under a foreign
 *  username with B's real item left stale. `site` is the knownlogins siteKey (registrable domain),
 *  so login.example.com step 1 → account.example.com step 2 still joins. */
export interface StepUsername {
  username: string;
  site: string;
}

/** The remembered step-1 username to merge into a capture on `site`, or "" when there is none for
 *  THIS site. Takes `unknown` on purpose: the record rides storage.session and a pre-H13 snapshot
 *  holds a bare string there — an unshaped value must read as "nothing remembered", never as a
 *  username for every site. */
export function stepUsernameFor(remembered: unknown, site: string | null): string {
  if (site === null || site === "") return "";
  if (typeof remembered !== "object" || remembered === null) return "";
  const r = remembered as Partial<StepUsername>;
  if (typeof r.username !== "string" || typeof r.site !== "string") return "";
  return r.site === site ? r.username : "";
}
