import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { b64Strict, type FrameParts, frameHash, isHex64, isUuid, type Parsed, type ParseVerdict, type Values } from "./statement.ts";
import { type LogKind, logSignatureValid, logSignerMapsTo, parseLogFrame } from "./vaultlogframe.ts";

/**
 * The shared vault log's chain (design 2026-11-15-onboarding-trust §3.2–§3.4, §3.9): the transition table of §3.3, the
 * replay of a log from its genesis, fork detection against the hashes a client holds, the checkpoint comparison and
 * the key commitment. The extension's own copy, sharing no code with core or the web; `vaultlog.json` is the arbiter,
 * and the verdicts carry the same names the web gives them.
 *
 * Every signer key comes from the log itself. An entry's signer is judged by ONE private step, {@link signedBy}: the
 * key the state names must be the image of the frame's signer key AND the frame's signature must verify under that
 * signer key. The map alone is not enough (A and -A share an image), so nothing here exports the map on its own.
 *
 * LEAF module: no chrome, so `node --test` grades the production code.
 */

export type MemberRole = "writer" | "reader";
export type VaultRole = "owner" | MemberRole;

interface EntryHead {
  readonly vaultId: string;
  /** 0 for `genesis`, the previous entry's plus one otherwise. */
  readonly seq: number;
  /** 64 zeros for `genesis`, `H(previous frame)` otherwise. */
  readonly prev: string;
  /** The account that signed the entry. */
  readonly actor: string;
  /** The signer's own clock, used only for the time rules of §3.3. */
  readonly at: number;
}

/** One entry as its statement says it (§3.1). Trusted only as the `entry` of a {@link VaultLogStep}. */
export type LogEntry =
  | (EntryHead & { readonly kind: "genesis"; readonly ownerKey: string; readonly vkCommit: string })
  | (EntryHead & { readonly kind: "add"; readonly member: string; readonly memberKey: string; readonly role: MemberRole; readonly grantId: string })
  | (EntryHead & { readonly kind: "role"; readonly member: string; readonly role: MemberRole })
  | (EntryHead & { readonly kind: "remove"; readonly member: string })
  | (EntryHead & { readonly kind: "leave" })
  | (EntryHead & { readonly kind: "offer"; readonly to: string; readonly toKey: string; readonly offerId: string; readonly expiresAt: number })
  | (EntryHead & { readonly kind: "cancel"; readonly offerId: string })
  | (EntryHead & { readonly kind: "accept"; readonly offerId: string })
  | (EntryHead & { readonly kind: "delete"; readonly deleteId: string })
  | (EntryHead & { readonly kind: "restore"; readonly deleteId: string });

type EntryOf<K extends LogKind> = Extract<LogEntry, { kind: K }>;

/** One member: `addSeq` is the seq of the `add` that made the account a member, null only for the creator never re-added. */
export interface VaultMember {
  readonly key: string;
  readonly role: VaultRole;
  readonly addSeq: number | null;
}

export interface PendingOffer {
  readonly offerId: string;
  readonly to: string;
  readonly toKey: string;
  readonly expiresAt: number;
}

/** One `add` entry of the verified log, with the owner key AT that entry (§3.5 step 6). */
export interface AddRecord {
  readonly seq: number;
  readonly actor: string;
  readonly ownerKey: string;
  readonly member: string;
  readonly memberKey: string;
  readonly role: MemberRole;
  readonly grantId: string;
}

declare const verifiedState: unique symbol;

/**
 * The vault state S after replaying entries 0..n (§3.3), plus `at` (the head entry's), `genesisHash`, `creator` and
 * `latestAdds` (each account's latest `add`). The brand means it came from {@link verifyLogEntry} or
 * {@link replayLog}; nothing a server sends is ever a state. It is frozen at every level.
 */
export interface VaultState {
  readonly [verifiedState]: true;
  readonly vaultId: string;
  readonly head: { readonly seq: number; readonly hash: string };
  readonly at: number;
  readonly genesisHash: string;
  readonly creator: string;
  readonly owner: string;
  readonly ownerKey: string;
  readonly vkCommit: string;
  readonly members: Readonly<Record<string, VaultMember>>;
  readonly pending: PendingOffer | null;
  /** The `deleteId` of the deletion in force, or null. */
  readonly deleteId: string | null;
  readonly latestAdds: Readonly<Record<string, AddRecord>>;
}

type StateFields = Omit<VaultState, typeof verifiedState>;

/** A type is erased at run time: what keeps a verified state verified is that nothing can change it, at any level. */
function brand(s: StateFields): VaultState {
  for (const userId of Object.keys(s.members)) Object.freeze(s.members[userId]);
  for (const userId of Object.keys(s.latestAdds)) Object.freeze(s.latestAdds[userId]);
  Object.freeze(s.members);
  Object.freeze(s.latestAdds);
  Object.freeze(s.head);
  if (s.pending !== null) Object.freeze(s.pending);
  return Object.freeze(s) as VaultState;
}

/**
 * What a client already holds for a log's positions, for fork detection (§3.9): the frame hash it holds for `seq` (an
 * entry it verified, a checkpoint, the account's vault record), or null / undefined for none. It has no default.
 */
export type KnownHashes = (seq: number) => string | null | undefined;

/** For a client that holds NO hash for any position of this log, so that `fork` cannot arise. */
export const NONE_HELD: KnownHashes = () => null;

function requireKnown(known: KnownHashes): void {
  if (typeof known !== "function") throw new Error("known: pass what this client holds for the log's positions, or NONE_HELD");
}

const has = (record: Readonly<Record<string, unknown>>, userId: string): boolean => Object.prototype.hasOwnProperty.call(record, userId);

/** The latest `add` of `userId` in a verified state, or null when the log never added that account. */
export function latestAddOf(state: VaultState, userId: string): AddRecord | null {
  return has(state.latestAdds, userId) ? state.latestAdds[userId]! : null;
}

/** The state while entries are applied: the same fields, the two maps changed in place. Members and records are replaced, never changed. */
interface Working {
  vaultId: string;
  head: { readonly seq: number; readonly hash: string };
  at: number;
  genesisHash: string;
  creator: string;
  owner: string;
  ownerKey: string;
  vkCommit: string;
  members: Record<string, VaultMember>;
  pending: PendingOffer | null;
  deleteId: string | null;
  latestAdds: Record<string, AddRecord>;
}

const thaw = (s: VaultState): Working => ({
  vaultId: s.vaultId, head: s.head, at: s.at, genesisHash: s.genesisHash, creator: s.creator, owner: s.owner, ownerKey: s.ownerKey,
  vkCommit: s.vkCommit, members: { ...s.members }, pending: s.pending, deleteId: s.deleteId, latestAdds: { ...s.latestAdds },
});

/** §3.3 "Verdicts, in check order". `not_authorized` and `fork` are client verdicts and never reach the wire. */
export type VaultLogVerdict = ParseVerdict | "wrong_vault" | "bad_seq" | "bad_prev" | "not_authorized" | "bad_signature" | "precondition" | "fork";

/** An entry that passed the strict parse only: NOT authenticated and not placed in any chain. */
export interface UnverifiedLogEntry {
  readonly entry: LogEntry;
  readonly hash: string;
  readonly parts: FrameParts;
}

/** One verified step: `entry` verified against the state before it, and `state` after it. */
export interface VaultLogStep {
  readonly state: VaultState;
  readonly entry: LogEntry;
  readonly hash: string;
}

/** §3.3 `offer`: `expiresAt <= at + 14 d + 10 min`. */
export const MAX_OFFER_WINDOW_MS = 14 * 24 * 60 * 60 * 1000 + 10 * 60 * 1000;

// ---- §3.4 key commitment ----

const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);
const isZero = (b: Uint8Array): boolean => b.every((x) => x === 0);

/** Equal byte strings, in time that depends only on their lengths. */
function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i]! ^ b[i]!;
  return diff === 0;
}

/**
 * `vkCommit = hexLower(HKDF-SHA-256(ikm = VK, salt = empty, info = "andvari/v2|vk-commit|" + vaultId, L = 32))`.
 * Throws for a key that is not 32 bytes, a key of zeros (a wiped key commits to nothing) or a vault id that is not a
 * lowercase uuid.
 */
export function vkCommit(vk: Uint8Array, vaultId: string): string {
  if (vk.length !== 32) throw new Error("vault key must be 32 bytes");
  if (!isUuid(vaultId)) throw new Error("vaultId is not a lowercase uuid");
  if (isZero(vk)) throw new Error("vault key is all zeros");
  return bytesToHex(hkdf(sha256, vk, new Uint8Array(0), utf8(`andvari/v2|vk-commit|${vaultId}`), 32));
}

/**
 * §3.4: every vault key, from any source, is checked against the state's `vkCommit` before use. False means the key
 * is REFUSED: nothing is decrypted or written under it. The commitment is compared as the exact text, so another
 * case, a cut or a lengthened commitment never matches.
 */
export function keyMatches(vaultId: string, commit: string, vk: Uint8Array): boolean {
  if (vk.length !== 32 || isZero(vk) || !isUuid(vaultId)) return false;
  return sameBytes(utf8(vkCommit(vk, vaultId)), utf8(commit));
}

// ---- parse ----

function entryOf(values: Values): LogEntry {
  const s = (k: string) => values[k] as string;
  const n = (k: string) => values[k] as number;
  const head: EntryHead = { vaultId: s("vaultId"), seq: n("seq"), prev: s("prev"), actor: s("actor"), at: n("at") };
  switch (values.kind as LogKind) {
    case "genesis": return { ...head, kind: "genesis", ownerKey: s("ownerKey"), vkCommit: s("vkCommit") };
    case "add": return { ...head, kind: "add", member: s("member"), memberKey: s("memberKey"), role: s("role") as MemberRole, grantId: s("grantId") };
    case "role": return { ...head, kind: "role", member: s("member"), role: s("role") as MemberRole };
    case "remove": return { ...head, kind: "remove", member: s("member") };
    case "leave": return { ...head, kind: "leave" };
    case "offer": return { ...head, kind: "offer", to: s("to"), toKey: s("toKey"), offerId: s("offerId"), expiresAt: n("expiresAt") };
    case "cancel": return { ...head, kind: "cancel", offerId: s("offerId") };
    case "accept": return { ...head, kind: "accept", offerId: s("offerId") };
    case "delete": return { ...head, kind: "delete", deleteId: s("deleteId") };
    case "restore": return { ...head, kind: "restore", deleteId: s("deleteId") };
  }
}

/** The §2 parse of one entry and nothing more (§3.3 verdict 1). No chain, no signer, no signature. */
export function parseLogEntry(frame: Uint8Array): Parsed<UnverifiedLogEntry, VaultLogVerdict> {
  const parsed = parseLogFrame(frame);
  if (!parsed.ok) return parsed;
  const { signerPub, signature, statement, values } = parsed.value;
  return { ok: true, value: { entry: entryOf(values), hash: frameHash(frame), parts: { signerPub, signature, statement } } };
}

// ---- the signer: the map and the signature, together ----

/**
 * Steps 6 and 7 of §3.3 as one: `not_authorized` unless the frame's signer key maps to `keyB64` (the X25519 key the
 * state names), then `bad_signature` unless the frame's signature verifies under that signer key. The only place
 * either check is made, so no caller can bind a signer without its signature.
 */
function signedBy(parts: FrameParts, keyB64: string): "ok" | "not_authorized" | "bad_signature" {
  const key = b64Strict(keyB64);
  if (key === null || key.length !== 32 || !logSignerMapsTo(parts, key)) return "not_authorized";
  if (!logSignatureValid(parts)) return "bad_signature";
  return "ok";
}

// ---- §3.3 the transition table ----

type Signer = { readonly key: string } | { readonly verdict: "not_authorized" | "precondition" };

/**
 * One row of §3.3's table. All three read the state BEFORE the entry, with an expired offer already cleared
 * (`pending`). `holds` and `apply` are apart so that a refused entry changes nothing.
 */
interface Rule<K extends LogKind> {
  /** The key the row names as signer; `precondition` when the state holds no such key. */
  signer(s: Working, e: EntryOf<K>, pending: PendingOffer | null): Signer;
  /** The row's conditions. */
  holds(s: Working, e: EntryOf<K>, pending: PendingOffer | null): boolean;
  /** The effect, in place. */
  apply(s: Working, e: EntryOf<K>, pending: PendingOffer | null): void;
}

/** "Signer key must be `S.ownerKey`, with `actor = S.owner`". */
const byOwner = (s: Working, e: EntryHead): Signer => (e.actor === s.owner ? { key: s.ownerKey } : { verdict: "not_authorized" });
/** "if `pending.to = member`, then `pending = none`". */
const unlessTo = (pending: PendingOffer | null, userId: string): PendingOffer | null => (pending !== null && pending.to === userId ? null : pending);

const RULES: { readonly [K in Exclude<LogKind, "genesis">]: Rule<K> } = {
  add: {
    signer: byOwner,
    holds: (s, e) => s.deleteId === null && !has(s.members, e.member),
    apply: (s, e) => {
      s.members[e.member] = { key: e.memberKey, role: e.role, addSeq: e.seq };
      s.latestAdds[e.member] = { seq: e.seq, actor: e.actor, ownerKey: s.ownerKey, member: e.member, memberKey: e.memberKey, role: e.role, grantId: e.grantId };
    },
  },
  role: {
    signer: byOwner,
    holds: (s, e) => s.deleteId === null && has(s.members, e.member) && e.member !== s.owner,
    apply: (s, e, pending) => {
      s.members[e.member] = { ...s.members[e.member]!, role: e.role };
      s.pending = unlessTo(pending, e.member);
    },
  },
  remove: {
    signer: byOwner,
    holds: (s, e) => s.deleteId === null && has(s.members, e.member) && e.member !== s.owner,
    apply: (s, e, pending) => {
      delete s.members[e.member];
      s.pending = unlessTo(pending, e.member);
    },
  },
  leave: {
    // The leaving member's own key; someone who is not a member has no key in the state.
    signer: (s, e) => (has(s.members, e.actor) ? { key: s.members[e.actor]!.key } : { verdict: "precondition" }),
    // Allowed while the vault is deleted. The owner cannot leave.
    holds: (s, e) => e.actor !== s.owner,
    apply: (s, e, pending) => {
      delete s.members[e.actor];
      s.pending = unlessTo(pending, e.actor);
    },
  },
  offer: {
    signer: byOwner,
    holds: (s, e, pending) => {
      if (s.deleteId !== null || !has(s.members, e.to) || e.to === s.owner || s.members[e.to]!.key !== e.toKey) return false;
      // at < expiresAt <= at + 14 d + 10 min, as a difference: both are below 2^53, so it is exact.
      if (e.expiresAt <= e.at || e.expiresAt - e.at > MAX_OFFER_WINDOW_MS) return false;
      return pending === null;
    },
    apply: (s, e) => {
      s.pending = { offerId: e.offerId, to: e.to, toKey: e.toKey, expiresAt: e.expiresAt };
    },
  },
  cancel: {
    signer: (s, e, pending) => {
      if (e.actor === s.owner) return { key: s.ownerKey };
      if (pending === null) return { verdict: "precondition" };
      return e.actor === pending.to ? { key: pending.toKey } : { verdict: "not_authorized" };
    },
    holds: (_s, e, pending) => pending !== null && pending.offerId === e.offerId,
    apply: (s) => {
      s.pending = null;
    },
  },
  accept: {
    signer: (_s, e, pending) => {
      if (pending === null) return { verdict: "precondition" };
      return e.actor === pending.to ? { key: pending.toKey } : { verdict: "not_authorized" };
    },
    holds: (s, e, pending) =>
      s.deleteId === null && pending !== null && pending.offerId === e.offerId && e.at <= pending.expiresAt &&
      has(s.members, s.owner) && has(s.members, pending.to),
    apply: (s, _e, pending) => {
      const target = pending!; // `holds` established it
      s.members[s.owner] = { ...s.members[s.owner]!, role: "writer" };
      s.members[target.to] = { ...s.members[target.to]!, role: "owner" };
      s.owner = target.to;
      s.ownerKey = target.toKey;
      s.pending = null;
    },
  },
  delete: {
    signer: byOwner,
    holds: (s) => s.deleteId === null,
    apply: (s, e) => {
      s.deleteId = e.deleteId;
      s.pending = null;
    },
  },
  restore: {
    signer: byOwner,
    holds: (s, e) => s.deleteId !== null && s.deleteId === e.deleteId,
    apply: (s) => {
      s.deleteId = null;
    },
  },
};

/**
 * Verify ONE entry against the state before it (§3.3). `prior` is the state after the previous entry, or null when
 * `frame` must be the genesis; `vaultId` is the vault being verified. Clock-free.
 *
 * The first failure is the verdict, in this order: the §2 parse; `wrong_vault`; `bad_seq`; `bad_prev`;
 * `not_authorized` (before it, an offer whose `expiresAt` is below the entry's `at` is cleared, and a row whose signer
 * key does not exist in the state is `precondition`); `bad_signature`; `precondition` (the time rule
 * `at >= previous.at`, then the row's conditions); `fork` when `known` holds another hash for this `seq`.
 */
export function verifyLogEntry(vaultId: string, prior: VaultState | null, frame: Uint8Array, known: KnownHashes): Parsed<VaultLogStep, VaultLogVerdict> {
  requireKnown(known);
  const step = advance(vaultId, prior === null ? null : thaw(prior), frame, known);
  if (!step.ok) return step;
  return { ok: true, value: Object.freeze({ state: brand(step.value.working), entry: Object.freeze(step.value.entry), hash: step.value.hash }) };
}

/**
 * Every check for one frame against the working state `w` (null: the frame must be the genesis). On success `w` has
 * become the state after the entry; on ANY refusal it is exactly as it was: every check comes before the first change.
 */
function advance(
  vaultId: string,
  w: Working | null,
  frame: Uint8Array,
  known: KnownHashes,
): Parsed<{ readonly working: Working; readonly entry: LogEntry; readonly hash: string }, VaultLogVerdict> {
  const parsed = parseLogEntry(frame);
  if (!parsed.ok) return parsed;
  const { entry: e, hash, parts } = parsed.value;
  const no = (verdict: VaultLogVerdict) => ({ ok: false as const, verdict });

  if (e.vaultId !== vaultId || (w !== null && w.vaultId !== vaultId)) return no("wrong_vault");
  if (e.seq !== (w === null ? 0 : w.head.seq + 1)) return no("bad_seq");
  if (w !== null && e.prev !== w.head.hash) return no("bad_prev");
  const forked = (): boolean => {
    const seen = known(e.seq);
    return seen !== null && seen !== undefined && seen !== hash;
  };

  if (w === null) {
    // A first entry sits at seq 0, which the template rule ties to `genesis`. It signs itself.
    if (e.kind !== "genesis") return no("bad_seq");
    const signer = signedBy(parts, e.ownerKey);
    if (signer !== "ok") return no(signer);
    if (forked()) return no("fork");
    const working: Working = {
      vaultId: e.vaultId, head: { seq: 0, hash }, at: e.at, genesisHash: hash, creator: e.actor, owner: e.actor,
      ownerKey: e.ownerKey, vkCommit: e.vkCommit, members: { [e.actor]: { key: e.ownerKey, role: "owner", addSeq: null } },
      pending: null, deleteId: null, latestAdds: {},
    };
    return { ok: true, value: { working, entry: e, hash } };
  }

  if (e.kind === "genesis") return no("bad_seq");
  // Clear an expired offer first; everything below sees the state without it.
  const pending = w.pending !== null && e.at <= w.pending.expiresAt ? w.pending : null;
  const rule = RULES[e.kind] as Rule<typeof e.kind>;
  const named = rule.signer(w, e as never, pending);
  if ("verdict" in named) return no(named.verdict);
  const signer = signedBy(parts, named.key);
  if (signer !== "ok") return no(signer);
  if (e.at < w.at) return no("precondition");
  if (!rule.holds(w, e as never, pending)) return no("precondition");
  if (forked()) return no("fork");
  // Every check passed: only now is the state changed.
  w.pending = pending;
  rule.apply(w, e as never, pending);
  w.head = { seq: e.seq, hash };
  w.at = e.at;
  return { ok: true, value: { working: w, entry: e, hash } };
}

/** The result of {@link replayLog}: the state after the last GOOD entry, how many frames verified, and the first failing frame's verdict (null: all verified). */
export interface VaultLogReplay {
  readonly state: VaultState | null;
  readonly accepted: number;
  readonly verdict: VaultLogVerdict | null;
}

/**
 * Verify `frames` in order from `from` (null: from the genesis), stopping at the first that fails (§3.9). One step per
 * entry: the state is built in place and frozen once. Neither `from` nor `known` has a default.
 */
export function replayLog(vaultId: string, frames: readonly Uint8Array[], from: VaultState | null, known: KnownHashes): VaultLogReplay {
  requireKnown(known);
  let working = from === null ? null : thaw(from);
  let applied = 0;
  const stateNow = (): VaultState | null => (applied === 0 ? from : brand(working!));
  for (let i = 0; i < frames.length; i++) {
    const step = advance(vaultId, working, frames[i]!, known);
    if (!step.ok) return { state: stateNow(), accepted: i, verdict: step.verdict };
    working = step.value.working;
    applied++;
  }
  return { state: stateNow(), accepted: frames.length, verdict: null };
}

// ---- checkpoints (§2.4, §3.9) ----

/** A `{seq, hash}` head a client HOLDS for a log it verified. */
export interface Checkpoint {
  readonly seq: number;
  readonly hash: string;
}

export type CheckpointVerdict = "ok" | "withheld" | "fork";

/**
 * `held` against a log served from its genesis (`servedHashes[i]` is the frame hash of the entry with `seq = i`):
 * `withheld` when it ends below `held.seq` (or nothing was served), `fork` when it has another hash at `held.seq`, `ok`
 * otherwise. Hashes only: whether the served entries verify is {@link replayLog}'s question, and a client asks both.
 */
export function compareCheckpoint(held: Checkpoint, servedHashes: readonly string[]): CheckpointVerdict {
  if (servedHashes.length <= held.seq) return "withheld";
  return servedHashes[held.seq] === held.hash ? "ok" : "fork";
}

// ---- the stored form of a state (the web's: same version, same keys, same rules) ----

/**
 * The version of the stored form: 2 keeps one latest `add` per account (`latestAdds`). A stored state of another version
 * decodes to null, and the client replays the log from its genesis.
 */
const STATE_VERSION = 2;

/** This browser's stored form of a state. Not a wire format. */
export function encodeVaultState(state: VaultState): string {
  return JSON.stringify({ v: STATE_VERSION, ...(state as StateFields) });
}

const STATE_KEYS = ["v", "vaultId", "head", "at", "genesisHash", "creator", "owner", "ownerKey", "vkCommit", "members", "pending", "deleteId", "latestAdds"];
const isObj = (x: unknown): x is Record<string, unknown> => typeof x === "object" && x !== null && !Array.isArray(x);
const exactKeys = (o: Record<string, unknown>, keys: readonly string[]): boolean =>
  Object.keys(o).length === keys.length && keys.every((k) => Object.prototype.hasOwnProperty.call(o, k));
const isSeq = (x: unknown): x is number => typeof x === "number" && Number.isSafeInteger(x) && x >= 0;
const isMs = (x: unknown): x is number => typeof x === "number" && Number.isSafeInteger(x) && x >= 1;
const b64Of = (len: number, chars: number) => (s: string): boolean => s.length === chars && b64Strict(s)?.length === len;
const isB64x32 = b64Of(32, 43);
const isB64x16 = b64Of(16, 22);
const str = (x: unknown, check: (s: string) => boolean): x is string => typeof x === "string" && check(x);

/**
 * Restore a state this browser stored with {@link encodeVaultState}: a new verified state, frozen at every level. Null
 * when [text] is not one (damaged, or from another build). Never call this on a value that came from a server: the
 * stored form is checked for shape, not verified, so it is only as trusted as the store that held it.
 */
export function decodeVaultState(text: string): VaultState | null {
  let d: unknown;
  try {
    d = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isObj(d) || !exactKeys(d, STATE_KEYS) || d.v !== STATE_VERSION) return null;
  const head = d.head;
  if (!isObj(head) || !exactKeys(head, ["seq", "hash"]) || !isSeq(head.seq) || !str(head.hash, isHex64) || !isMs(d.at)) return null;
  if (!str(d.vaultId, isUuid) || !str(d.genesisHash, isHex64) || !str(d.creator, isUuid) || !str(d.owner, isUuid)) return null;
  if (!str(d.ownerKey, isB64x32) || !str(d.vkCommit, isHex64)) return null;

  if (!isObj(d.members)) return null;
  const members: Record<string, VaultMember> = {};
  for (const [userId, m] of Object.entries(d.members)) {
    if (!isUuid(userId) || !isObj(m) || !exactKeys(m, ["key", "role", "addSeq"]) || !str(m.key, isB64x32)) return null;
    if (m.role !== "owner" && m.role !== "writer" && m.role !== "reader") return null;
    let addSeq: number | null = null;
    if (m.addSeq !== null) {
      if (!isSeq(m.addSeq) || m.addSeq < 1 || m.addSeq > head.seq) return null;
      addSeq = m.addSeq;
    }
    if ((m.role === "owner") !== (userId === d.owner)) return null;
    members[userId] = { key: m.key, role: m.role, addSeq };
  }
  if (!has(members, d.owner) || members[d.owner]!.key !== d.ownerKey) return null;

  let pending: PendingOffer | null = null;
  if (d.pending !== null) {
    const p = d.pending;
    if (!isObj(p) || !exactKeys(p, ["offerId", "to", "toKey", "expiresAt"])) return null;
    if (!str(p.offerId, isB64x16) || !str(p.to, isUuid) || !str(p.toKey, isB64x32) || !isMs(p.expiresAt)) return null;
    pending = { offerId: p.offerId, to: p.to, toKey: p.toKey, expiresAt: p.expiresAt };
  }
  if (d.deleteId !== null && !str(d.deleteId, isB64x16)) return null;

  if (!isObj(d.latestAdds)) return null;
  const latestAdds: Record<string, AddRecord> = {};
  for (const [member, a] of Object.entries(d.latestAdds)) {
    if (!isObj(a) || !exactKeys(a, ["seq", "actor", "ownerKey", "member", "memberKey", "role", "grantId"])) return null;
    if (!isSeq(a.seq) || a.seq < 1 || a.seq > head.seq) return null;
    if (!str(a.actor, isUuid) || !str(a.ownerKey, isB64x32) || !str(a.member, isUuid) || !str(a.memberKey, isB64x32) || !str(a.grantId, isB64x16)) return null;
    if (a.role !== "writer" && a.role !== "reader") return null;
    if (a.member !== member) return null; // filed under the account it adds
    latestAdds[member] = { seq: a.seq, actor: a.actor, ownerKey: a.ownerKey, member: a.member, memberKey: a.memberKey, role: a.role, grantId: a.grantId };
  }
  // A member's `addSeq` is its latest add; only the creator, while never added, has none.
  for (const [userId, m] of Object.entries(members)) {
    const add = has(latestAdds, userId) ? latestAdds[userId]! : null;
    if (m.addSeq === null ? userId !== d.creator || add !== null : add === null || add.seq !== m.addSeq || add.memberKey !== m.key) return null;
  }
  return brand({
    vaultId: d.vaultId, head: { seq: head.seq, hash: head.hash }, at: d.at, genesisHash: d.genesisHash, creator: d.creator,
    owner: d.owner, ownerKey: d.ownerKey, vkCommit: d.vkCommit, members, pending, deleteId: d.deleteId as string | null, latestAdds,
  });
}
