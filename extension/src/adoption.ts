import type { AcceptedRecord, VaultRecord } from "./accountstate.ts";
import { fromB64, open } from "./crypto.ts";
import type { HeldJudgement } from "./vaultloghold.ts";
import { compareCheckpoint, keyMatches, latestAddOf, type VaultRole, type VaultState } from "./vaultlogchain.ts";
import { adVkShared } from "./wraps.ts";

/**
 * Design 2026-11-15-onboarding-trust §3.6 for a key from this account's OWN wrap (an owner wrap or a member self-wrap),
 * as the web decides it: an own copy of web/src/vault/adoption.ts (behaviour twin of core `AdoptionRules`), graded by
 * `wrapad.json` `adopt`. Every condition is evaluated and reported, except that a log that does not verify ((a) fails)
 * makes the others meaningless and is reported alone:
 *
 * - (a) the log verifies: here, the state this browser HOLDS as verified (vaultloghold.ts), never a served log;
 * - (b) this account is in the verified members;
 * - (c) the key passes the commitment (checked only when a key was obtained);
 * - (d) the wrap opens under the AD that names THIS log's genesis hash (the open step), and either this account is the
 *   genesis owner with no `add` of itself in the log, or an `accepted` record with `accept` answers its latest `add`;
 * - (e) the account's vault record agrees: the same genesis, and the held chain holds its hash at its seq. No record
 *   passes. When (e) alone fails and the record names the held chain's genesis, the key is still taken read-only where
 *   the held standing is withheld with the record above the verified head, or frozen at a place after the genesis
 *   ({@link readOnlyStanding}); in every other way (e) can fail it refuses.
 *
 * A key from a grant only (`signedGrant`, no wrap) is never judged here: the extension opens no grant seal (§12.2
 * rules 1 and 8). LEAF module: no chrome.
 */
export type AdoptCondition = "a" | "b" | "c" | "d" | "e";

/** How the record stands when (e) fails in one of the two ways that still give a read-only key (web adoption.ts:43). */
export type RecordStanding = "ahead" | "fork";

/** The held standing of the vault, as far as the rule reads it: its kind, its vault, and where a frozen one froze. */
export interface AdoptionLog {
  readonly kind: string;
  readonly vaultId: string;
  readonly atSeq?: number;
}

/** The outcome of a check (web adoption.ts:53-55). */
export type AdoptCheck =
  | { readonly adopt: true; readonly vk: Uint8Array; readonly source: "owner_wrap" | "self_wrap"; readonly readOnly: RecordStanding | null }
  | { readonly adopt: false; readonly failed: readonly AdoptCondition[] };

/** A vault record's three fields (the vectors hand records in this form). */
export type RecordFields = Pick<VaultRecord, "genesisHash" | "seq" | "hash">;

/**
 * Whether a failing (e) still gives a read-only key (web adoption.ts:69-76): never without a record or a standing, nor
 * when the record or the held chain's first entry names another genesis; `ahead` when the log is withheld and the held
 * chain ends below the record; `fork` when the log is frozen after the genesis, beyond the verified head, and the record
 * is not on the held chain.
 */
export function readOnlyStanding(state: VaultState, hashes: readonly string[], record: RecordFields | null, log: AdoptionLog | null): RecordStanding | null {
  if (record === null || log === null || log.vaultId !== state.vaultId) return null;
  if (record.genesisHash !== state.genesisHash || hashes[0] !== state.genesisHash) return null;
  const verdict = compareCheckpoint({ seq: record.seq, hash: record.hash }, hashes);
  if (log.kind === "withheld" && verdict === "withheld") return "ahead";
  if (log.kind === "frozen" && log.atSeq !== undefined && log.atSeq >= 1 && log.atSeq > state.head.seq && verdict !== "ok") return "fork";
  return null;
}

/** The seq of this account's latest `add` in the verified log, or null when it has none (web adoption.ts:109-111). */
export function latestAddSeq(state: VaultState, me: string): number | null {
  return latestAddOf(state, me)?.seq ?? null;
}

/** (e): no record passes; otherwise the same genesis, and the held chain has the record's hash at its seq (web adoption.ts:114-118). */
export function recordAgrees(state: VaultState, hashes: readonly string[], record: RecordFields | null): boolean {
  if (record === null) return true;
  if (record.genesisHash !== state.genesisHash) return false;
  return compareCheckpoint({ seq: record.seq, hash: record.hash }, hashes) === "ok";
}

/** The second half of (d) for a wrap: the genesis owner never added, or an `accept` that answers the latest `add` (web adoption.ts:150-152). */
export function acceptAnswers(latest: number | null, genesisOwner: boolean, accepted: Pick<AcceptedRecord, "addSeq" | "decision"> | null): boolean {
  return (genesisOwner && latest === null) || (latest !== null && accepted !== null && accepted.decision === "accept" && accepted.addSeq === latest);
}

/** Conditions (b), (c), (d) and (e) on a key already obtained or not ([vk]); [answered] is (d)'s second half (web adoption.ts:138-160). */
function judge(me: string, vk: Uint8Array | null, state: VaultState, hashes: readonly string[], record: RecordFields | null, answered: boolean, log: AdoptionLog | null): AdoptCheck {
  const failed = new Set<AdoptCondition>();
  if (!Object.prototype.hasOwnProperty.call(state.members, me)) failed.add("b");
  if (vk !== null && !keyMatches(state.vaultId, state.vkCommit, vk)) failed.add("c");
  if (vk === null || !answered) failed.add("d");
  if (!recordAgrees(state, hashes, record)) failed.add("e");
  const readOnly = vk !== null && failed.size === 1 && failed.has("e") ? readOnlyStanding(state, hashes, record, log) : null;
  if ((failed.size > 0 && readOnly === null) || vk === null) return { adopt: false, failed: [...failed].sort() };
  return { adopt: true, vk, source: me === state.owner ? "owner_wrap" : "self_wrap", readOnly };
}

/**
 * §3.6 for this account's own wrap (web adoption.ts:127-161, `checkWrap`): [state] and [hashes] are the HELD verified
 * state and the hash of each seq up to its head, null when nothing verified holds ((a) fails). The wrap is opened under
 * the AD that names the held state's genesis (the open step of (d)); a key that does not open is wiped and refused.
 */
export function checkWrap(
  me: string,
  uvk: Uint8Array,
  state: VaultState | null,
  hashes: readonly string[],
  wrappedVkB64: string | null,
  record: RecordFields | null,
  accepted: Pick<AcceptedRecord, "addSeq" | "decision"> | null,
  log: AdoptionLog | null = null,
): AdoptCheck {
  if (state === null) return { adopt: false, failed: ["a"] };
  let vk: Uint8Array | null = null;
  if (wrappedVkB64 !== null) {
    try {
      vk = open(uvk, fromB64(wrappedVkB64), adVkShared(state.vaultId, me, state.genesisHash));
      if (vk.length !== 32) vk = null;
    } catch {
      vk = null;
    }
  }
  const latest = latestAddSeq(state, me);
  const got = judge(me, vk, state, hashes, record, acceptAnswers(latest, me === state.creator, accepted), log);
  if (!got.adopt) vk?.fill(0);
  return got;
}

/** The `add` through which [s] names [me]: its seq, 0 for the creator never added, NaN where [s] does not name it (web logstore.ts:87-90). */
export function memberAddOf(s: VaultState, me: string): number {
  const m = s.members[me];
  return m === undefined ? Number.NaN : (m.addSeq ?? 0);
}

/**
 * A key held from an earlier wake (or a worker's snapshot), judged again on the standing held now. The web's rule for
 * a key in its ring (web/src/vault/account.ts:861-865 `keyWorks`, store.ts:1779-1786 `memberAddNow`): it works only
 * while the verified log names this account through the same `add` it was adopted under ([adoptedAdd]), and never
 * while the log reads unknown, removed, purged, or a deletion is in force. The commitment and the record are judged as
 * for a wrap. [state] is null where the standing gives no key ({@link judgedState}).
 */
export function checkHeldKey(me: string, vk: Uint8Array, adoptedAdd: number, state: VaultState | null, hashes: readonly string[], record: RecordFields | null, log: AdoptionLog | null): AdoptCheck {
  if (state === null) return { adopt: false, failed: ["a"] };
  const works = state.deleteId === null && memberAddOf(state, me) === adoptedAdd;
  return judge(me, vk, state, hashes, record, works, log);
}

/**
 * The state a key may be judged on, from what this browser holds of the log; null where no key may be used:
 *
 * - verified: its state (web sharedlogs.ts:182-195, `adoption` on a verified log);
 * - withheld or frozen with a state: that last verified state, the standing an input of (e) (web logstore.ts:1314-1329
 *   `readOnlyAdoption`); except a withheld log still short of a head the server named (`partRead`: a first read cut by
 *   a wake's bound, or one the server stopped), which is not yet verified here;
 * - failed: none. The web refuses to adopt under it (logstore.ts:1256) although a key it already holds keeps working
 *   while the failed state still names it (store.ts:1779-1786); here neither, the safer reading;
 * - removed, purged, unknown, and the extension's own unavailable and unreadable: none (store.ts:1781).
 */
export function judgedState(j: Pick<HeldJudgement, "standing" | "partRead"> | undefined): VaultState | null {
  if (j === undefined) return null;
  const s = j.standing;
  if (s.kind === "verified") return s.state;
  if (s.kind === "withheld" && !j.partRead) return s.state;
  if (s.kind === "frozen") return s.state;
  return null;
}

/** This account's role in a verified state, or null when it is not a member. */
export function roleIn(state: VaultState, me: string): VaultRole | null {
  return Object.prototype.hasOwnProperty.call(state.members, me) ? state.members[me]!.role : null;
}
