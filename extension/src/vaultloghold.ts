import type { VaultRecord } from "./accountstate.ts";
import { nsKey } from "./serverurl.ts";
import { frameHash, isHex64, isUuid } from "./statement.ts";
import { type KvArea, TrustedStoreUnavailable } from "./trustedkv.ts";
import { decodeVaultState, encodeVaultState, type VaultState } from "./vaultlogchain.ts";
import {
  FRESH,
  type HeldPlace,
  type Hold,
  holdOf,
  judgeServedLogHolding,
  judgeServedTail,
  LOG_MAX_PAGES,
  LogReadRefused,
  type LogReading,
  readServedLog,
  type ServedLog,
} from "./vaultlogread.ts";

/**
 * What this browser holds of a shared vault's log between reads (design 2026-11-15-onboarding-trust §3.9), and the read
 * that goes on from it. One record per server, account and vault in the trusted store (trustedkv.ts: the extension
 * origin's IndexedDB, which only the service worker reads and writes), named `ns.<originKey>.vaultLog:<userId>:<vaultId>`.
 * It holds the web's stored standing (logstore.ts: its state, its hashes and its flag) in one record:
 *
 * - the verified state, in the web's stored form ({@link encodeVaultState});
 * - the head seq and hash, and the genesis hash, which must agree with the state;
 * - the hash of EVERY verified seq, as a list by seq (the web keeps them all too, as a map): about 2.1 MB of text at
 *   32,000 entries (67 characters each);
 * - the flag, in the web's words: "" (as the state says), `failed:<verdict>`, `withheld:<seq>`, `purged:<at>`, or
 *   `frozen:<seq>`, the frozen mark, which nothing here ever writes away;
 * - the places held above the head (`places`, `[seq, hash]` pairs by seq, then hash): every place the account's record
 *   named and every head the server served, whatever a read's outcome was, until a read verifies at or above one with
 *   the same hash there. A served entry or head at one with another hash is a fork.
 *
 * {@link refreshHeldLog} asks the server only for what follows the held head, judges only those entries, and writes the
 * record after the judge's answer; nothing else writes it. A record that does not read back exactly as written (another
 * vault's, account's or server's, or a head, genesis or hash list that disagrees with its state) is damaged: the vault
 * stays closed and the record is kept as it is, never replaced by a fresh read (a fresh read cannot see a fork, and
 * would thaw a freeze). The store is trusted as the web's storage is: someone who can write it can write a record that
 * reads back well, which no check here can tell from one this client wrote.
 *
 * A followed server move carries the record to the new server's namespace and names the new key in its body in the
 * same write (serverswitch.ts `moveNamespaceRecords`), so a freeze and every held place survive the move; a record a
 * move left naming the old key is read under the key it names (`movedBefore`).
 *
 * The record goes only when the server's records go: "Forget this server" removes every `ns.<originKey>.` record;
 * "Remove data for this server" keeps it, as a trust record (serverswitch.ts `isTrustRecord`); "Forget the earlier
 * account" removes that account's records at the server ({@link vaultLogRecordsOf}).
 *
 * LEAF module: no chrome. Called at unlock and at each resync through vaultlogwake.ts; after each wake the worker
 * judges every shared vault's key on the held standing ({@link heldLogJudgement}, adoption.ts); no write path reads it yet.
 */

/** The start of a record's name after its server's namespace. */
export const VAULT_LOG_RECORD = "vaultLog:";

/** Whose record: the server (its origin key), the account and the vault. */
export interface LogIds {
  readonly originKey: string;
  readonly userId: string;
  readonly vaultId: string;
}

/** A held log as read back from its record. */
export interface HeldLog extends LogIds {
  readonly state: VaultState;
  /** The hash of every verified seq, by seq: `hashes[0]` is the genesis, the last one the head. */
  readonly hashes: readonly string[];
  readonly flag: string;
  /** The places held above the head, by seq, then hash. */
  readonly places: readonly HeldPlace[];
}

/**
 * A record with nothing verified, of one of two kinds:
 *
 * - a frozen mark: a first read that froze before anything verified (the account's record names another entry at the
 *   genesis' place, or a served head names another hash at a held place). The web writes its frozen flag then with no
 *   state (logstore.ts `refresh`, the fork's `writeStanding` with a null state, and `writeStanding` keeping a frozen
 *   flag for good), so a later read never verifies there; this mark does the same. It holds the frozen seq (its flag)
 *   and the hash of the genesis the fork was found at (null when no entry was served). Its standing is frozen, with no
 *   state: the web's `lastReadStatus` reads a flag with no state as unknown until a later read stores one, and then as
 *   frozen; frozen at once is the safer reading, and nothing is read again;
 * - the places a read held although nothing verified (it failed at the genesis, ended withheld, or could not be read):
 *   flag "", `failed:<verdict>` or `withheld:<seq>`, no genesis, and one place at least. The next read is a first read
 *   that holds them.
 */
export interface UnverifiedMark extends LogIds {
  readonly state: null;
  readonly genesisHash: string | null;
  readonly hashes: readonly string[];
  readonly flag: string;
  readonly places: readonly HeldPlace[];
}

type Held = HeldLog | UnverifiedMark;

/**
 * Where a vault's log stands for this browser. The web's statuses (logstore.ts `LogStatus`), and five of its own, none
 * of which lets anything be written: `unavailable` (the trusted store refused or did not answer), `unreadable` (the
 * record is damaged), `too_long` (a read past the cap of 64 pages after the held head, so past 32,000 entries on a
 * first read), `refused` (a page was refused) and `unreachable` (a page could not be fetched).
 */
export type LogStanding =
  | { readonly kind: "unknown"; readonly vaultId: string }
  | { readonly kind: "unavailable"; readonly vaultId: string; readonly timedOut: boolean }
  | { readonly kind: "unreadable"; readonly vaultId: string }
  | { readonly kind: "too_long"; readonly vaultId: string }
  | { readonly kind: "refused"; readonly vaultId: string; readonly reason: string }
  | { readonly kind: "unreachable"; readonly vaultId: string }
  | { readonly kind: "verified"; readonly vaultId: string; readonly state: VaultState }
  | { readonly kind: "failed"; readonly vaultId: string; readonly state: VaultState | null; readonly verdict: string }
  | { readonly kind: "withheld"; readonly vaultId: string; readonly state: VaultState | null; readonly servedSeq: number | null }
  | { readonly kind: "frozen"; readonly vaultId: string; readonly state: VaultState | null; readonly atSeq: number }
  | { readonly kind: "purged"; readonly vaultId: string; readonly state: VaultState; readonly purgedAt: number }
  | { readonly kind: "removed"; readonly vaultId: string; readonly state: VaultState };

/** The record's name in the trusted store. */
export function vaultLogRecordName(originKey: string, userId: string, vaultId: string): string {
  if (!/^[0-9a-f]{16}$/.test(originKey) || !isUuid(userId) || !isUuid(vaultId)) throw new TypeError("vault log record: an id out of form");
  return nsKey(originKey, `${VAULT_LOG_RECORD}${userId}:${vaultId}`);
}

/** The names among [names] of every held log of the account [userId] at the server [originKey], whatever the vault. */
export function vaultLogRecordsOf(names: Iterable<string>, originKey: string, userId: string): string[] {
  const prefix = nsKey(originKey, `${VAULT_LOG_RECORD}${userId}:`);
  return [...names].filter((n) => n.startsWith(prefix));
}

const RECORD_VERSION = 1;
const RECORD_KEYS = ["v", "originKey", "userId", "vaultId", "head", "genesisHash", "hashes", "state", "flag", "places"];
const FLAG = /^(?:failed:[a-z_]+|(?:frozen|withheld|purged):(?:0|[1-9][0-9]{0,15}))?$/;

/** [places] above the seq [head], each once, by seq, then hash. */
function placesAbove(places: readonly HeldPlace[], head: number): HeldPlace[] {
  const byKey = new Map<string, HeldPlace>();
  for (const p of places) if (p.seq > head) byKey.set(`${p.seq}:${p.hash}`, Object.freeze({ seq: p.seq, hash: p.hash }));
  return [...byKey.values()].sort((a, b) => a.seq - b.seq || (a.hash < b.hash ? -1 : a.hash > b.hash ? 1 : 0));
}

/** The stored places in [raw], all above the seq [above], strictly by seq then hash; null when out of form. */
function decodePlaces(raw: unknown, above: number): HeldPlace[] | null {
  if (!Array.isArray(raw)) return null;
  const out: HeldPlace[] = [];
  for (const p of raw as unknown[]) {
    if (!Array.isArray(p) || p.length !== 2) return null;
    const [seq, hash] = p as unknown[];
    if (typeof seq !== "number" || !Number.isSafeInteger(seq) || seq <= above || typeof hash !== "string" || !isHex64(hash)) return null;
    const prev = out[out.length - 1];
    if (prev !== undefined && !(prev.seq < seq || (prev.seq === seq && prev.hash < hash))) return null;
    out.push(Object.freeze({ seq, hash }));
  }
  return out;
}
const isObj = (x: unknown): x is Record<string, unknown> => typeof x === "object" && x !== null && !Array.isArray(x);
const exactKeys = (o: Record<string, unknown>, keys: readonly string[]): boolean =>
  Object.keys(o).length === keys.length && keys.every((k) => Object.prototype.hasOwnProperty.call(o, k));
const flagNumber = (flag: string): number => Number(flag.slice(flag.indexOf(":") + 1));

/** The stored form of [h]: a plain object of texts and numbers, as IndexedDB clones it. */
export function encodeHeldLog(h: Held): Record<string, unknown> {
  const places = h.places.map((p) => [p.seq, p.hash]);
  if (h.state === null) {
    const { originKey, userId, vaultId, genesisHash, hashes, flag } = h;
    return { v: RECORD_VERSION, originKey, userId, vaultId, head: null, genesisHash, hashes: [...hashes], state: null, flag, places };
  }
  return {
    v: RECORD_VERSION,
    originKey: h.originKey,
    userId: h.userId,
    vaultId: h.vaultId,
    head: { seq: h.state.head.seq, hash: h.state.head.hash },
    genesisHash: h.state.genesisHash,
    hashes: [...h.hashes],
    state: encodeVaultState(h.state),
    flag: h.flag,
    places,
  };
}

/**
 * The held log in [raw], the value stored under [ids]' record name, or null when it is not exactly a record this client
 * wrote for [ids]: another server's, account's or vault's, a state that does not restore, a head or genesis hash that is
 * not the state's, a hash list that is not one hash per seq from the genesis to the head, a flag out of form, or a
 * place out of form or not above the head.
 */
export function decodeHeldLog(raw: unknown, ids: LogIds): HeldLog | null {
  if (!isObj(raw) || !exactKeys(raw, RECORD_KEYS) || raw.v !== RECORD_VERSION) return null;
  if (raw.originKey !== ids.originKey || raw.userId !== ids.userId || raw.vaultId !== ids.vaultId) return null;
  if (typeof raw.state !== "string" || typeof raw.flag !== "string" || !FLAG.test(raw.flag) || !Array.isArray(raw.hashes)) return null;
  if (raw.flag.includes(":") && !raw.flag.startsWith("failed:") && !Number.isSafeInteger(flagNumber(raw.flag))) return null;
  const state = decodeVaultState(raw.state);
  if (state === null || state.vaultId !== ids.vaultId) return null;
  const places = decodePlaces(raw.places, state.head.seq);
  if (places === null) return null;
  const head = raw.head;
  if (!isObj(head) || !exactKeys(head, ["seq", "hash"]) || head.seq !== state.head.seq || head.hash !== state.head.hash) return null;
  if (raw.genesisHash !== state.genesisHash) return null;
  const hashes: unknown[] = raw.hashes;
  if (hashes.length !== state.head.seq + 1 || !hashes.every((h) => typeof h === "string" && isHex64(h))) return null;
  if (hashes[0] !== state.genesisHash || hashes[state.head.seq] !== state.head.hash) return null;
  return Object.freeze({ originKey: ids.originKey, userId: ids.userId, vaultId: ids.vaultId, state, hashes: Object.freeze([...(hashes as string[])]), flag: raw.flag, places: Object.freeze(places) });
}

/**
 * The record with nothing verified in [raw], or null when it is not exactly one this client wrote for [ids]: no state,
 * no head and no hash; a frozen mark with a genesis hash in form or null; or a flag "", `failed:` or `withheld:` with no
 * genesis and one place at least; places in form.
 */
export function decodeUnverifiedMark(raw: unknown, ids: LogIds): UnverifiedMark | null {
  if (!isObj(raw) || !exactKeys(raw, RECORD_KEYS) || raw.v !== RECORD_VERSION) return null;
  if (raw.originKey !== ids.originKey || raw.userId !== ids.userId || raw.vaultId !== ids.vaultId) return null;
  if (raw.state !== null || raw.head !== null || typeof raw.flag !== "string" || !FLAG.test(raw.flag) || raw.flag.startsWith("purged:")) return null;
  if (raw.flag.includes(":") && !raw.flag.startsWith("failed:") && !Number.isSafeInteger(flagNumber(raw.flag))) return null;
  if (!Array.isArray(raw.hashes) || raw.hashes.length !== 0) return null;
  const places = decodePlaces(raw.places, -1);
  if (places === null) return null;
  const genesisHash = raw.genesisHash;
  if (raw.flag.startsWith("frozen:")) {
    if (genesisHash !== null && (typeof genesisHash !== "string" || !isHex64(genesisHash))) return null;
  } else if (genesisHash !== null || places.length === 0) return null;
  return Object.freeze({ originKey: ids.originKey, userId: ids.userId, vaultId: ids.vaultId, state: null, genesisHash: genesisHash as string | null, hashes: Object.freeze([]), flag: raw.flag, places: Object.freeze(places) });
}

/** The account's record of the vault names its genesis at a place above [s]'s head (the web's `recordAboveHead`). */
const belowRecord = (record: VaultRecord | null, s: VaultState): boolean => record !== null && record.genesisHash === s.genesisHash && record.seq > s.head.seq;

/** The standing a held log reads as (the web's `status`: its flag, then the members, then the account's record). */
function standingOf(h: Held, record: VaultRecord | null): LogStanding {
  const { vaultId, state, flag } = h;
  if (flag.startsWith("frozen:")) return { kind: "frozen", vaultId, state, atSeq: flagNumber(flag) };
  if (flag.startsWith("failed:")) return { kind: "failed", vaultId, state, verdict: flag.slice("failed:".length) };
  if (flag.startsWith("withheld:")) return { kind: "withheld", vaultId, state, servedSeq: flagNumber(flag) };
  // A place held above what verified: the log must still reach it.
  if (state === null || h.places.length > 0) return { kind: "withheld", vaultId, state, servedSeq: null };
  if (flag.startsWith("purged:")) return { kind: "purged", vaultId, state, purgedAt: flagNumber(flag) };
  if (!Object.prototype.hasOwnProperty.call(state.members, h.userId)) return { kind: "removed", vaultId, state };
  if (belowRecord(record, state)) return { kind: "withheld", vaultId, state, servedSeq: null };
  return { kind: "verified", vaultId, state };
}

const unavailable = (vaultId: string, e: unknown): LogStanding => ({ kind: "unavailable", vaultId, timedOut: e instanceof TrustedStoreUnavailable && e.timedOut });

/** The held log under [ids], null for none, or the standing that ends the read (the store refused, or the record is damaged). */
async function readHeld(area: KvArea, ids: LogIds): Promise<{ held: Held | null } | { standing: LogStanding }> {
  const name = vaultLogRecordName(ids.originKey, ids.userId, ids.vaultId);
  let got: Record<string, unknown>;
  try {
    got = await area.get(name);
  } catch (e) {
    return { standing: unavailable(ids.vaultId, e) };
  }
  if (!isObj(got) || !Object.prototype.hasOwnProperty.call(got, name) || got[name] === undefined) return { held: null };
  const held = decodeHeldLog(got[name], ids) ?? decodeUnverifiedMark(got[name], ids) ?? movedBefore(got[name], ids);
  return held === null ? { standing: { kind: "unreadable", vaultId: ids.vaultId } } : { held };
}

/**
 * A record carried by a server move before a move named the new key in its body (serverswitch.ts
 * `moveNamespaceRecords`): it sits under [ids]' name but its body names the server key it was written at. It is read
 * under the key it names, so its freeze and its places hold; anything else in it must agree with [ids] exactly. It is
 * answered as [ids]' own, so the next write names the key it now sits under (a frozen record is never written again,
 * and is read this way at every wake).
 */
function movedBefore(raw: unknown, ids: LogIds): Held | null {
  if (!isObj(raw) || typeof raw.originKey !== "string" || raw.originKey === ids.originKey || !/^[0-9a-f]{16}$/.test(raw.originKey)) return null;
  const named = { ...ids, originKey: raw.originKey };
  const held = decodeHeldLog(raw, named) ?? decodeUnverifiedMark(raw, named);
  return held === null ? null : Object.freeze({ ...held, originKey: ids.originKey });
}

/** Where [ids]' log stands as held, without asking the server; [record] is the account's record of the vault, or null. */
export async function heldLogStanding(area: KvArea, ids: LogIds, record: VaultRecord | null): Promise<LogStanding> {
  const r = await readHeld(area, ids);
  if ("standing" in r) return r.standing;
  return r.held === null ? { kind: "unknown", vaultId: ids.vaultId } : standingOf(r.held, record);
}

/**
 * What a shared vault's key is judged on (adoption.ts): the held standing, the hash of every verified seq up to the held
 * head, and whether the log is still short of a head the server named (`partRead`: a place held above the head other
 * than the account record's own, as a first read cut by a wake's bound leaves it).
 */
export interface HeldJudgement {
  readonly standing: LogStanding;
  readonly hashes: readonly string[];
  readonly partRead: boolean;
}

/** [ids]' held standing with its hashes ({@link HeldJudgement}), without asking the server. */
export async function heldLogJudgement(area: KvArea, ids: LogIds, record: VaultRecord | null): Promise<HeldJudgement> {
  const r = await readHeld(area, ids);
  if ("standing" in r) return { standing: r.standing, hashes: [], partRead: false };
  if (r.held === null) return { standing: { kind: "unknown", vaultId: ids.vaultId }, hashes: [], partRead: false };
  const h = r.held;
  const partRead = h.places.some((p) => record === null || p.seq !== record.seq || p.hash !== record.hash);
  return { standing: standingOf(h, record), hashes: h.hashes, partRead };
}

/** Writes [next] as [ids]' record; false when the store refused (the record is then as it was). Never over a frozen record. */
async function writeHeld(area: KvArea, next: Held, held: Held | null): Promise<boolean> {
  if (held !== null && held.flag.startsWith("frozen:")) return next.flag === held.flag;
  try {
    await area.set({ [vaultLogRecordName(next.originKey, next.userId, next.vaultId)]: encodeHeldLog(next) });
    return true;
  } catch {
    return false;
  }
}

/** The hashes of a hold from {@link holdOf}, as a list by seq up to its head. */
function hashList(hold: Hold, state: VaultState): string[] {
  if (hold.kind !== "held") throw new TypeError("hold: a verified read holds its head");
  return Array.from({ length: state.head.seq + 1 }, (_, seq) => hold.hashes.get(seq) ?? "");
}

/**
 * The hashes by seq up to [state]'s head, which a read of [served] verified: the held ones below the read's first
 * place, and the served entries' own from there (the web's `writeStanding` joins its stored hashes with the read's).
 */
function readHashes(state: VaultState, served: ServedLog, held: HeldLog | null): string[] {
  const base = served.after === null ? 0 : served.after + 1;
  const frames = served.pages.flatMap((p) => p.entries);
  return Array.from({ length: state.head.seq + 1 }, (_, seq) => (seq < base ? (held?.hashes[seq] ?? "") : frameHash(frames[seq - base]!)));
}

/**
 * Reads [ids]' log from the server through [fetchPage] (one GET of the log route after the cursor it is given, answering
 * the parsed body) and judges it against what is held, then writes what the judge answered. [record] is the account's
 * record of the vault (spec 03 §3), or null: its place is held for fork detection, and a verified head below it is
 * withheld. In the web's order (logstore.ts `refresh`):
 *
 * - the store refusing, or a damaged record: `unavailable` / `unreadable`, and nothing is asked of the server;
 * - a frozen record: frozen, and nothing is asked (a freeze never thaws: no read, chain, unlock or restart clears it);
 * - a record of the account naming another genesis than the held one: frozen at 0;
 * - nothing held: the log is read from its genesis; held: only the pages after the held head are read, and only their
 *   entries judged (the first must chain from the held head). A served head at a held place with another hash than the
 *   held one makes the log be read again from the genesis and replayed with every held hash, so that a signed fork
 *   freezes and is never a reset;
 * - a read past the cap of 64 pages after the held head is `too_long`: what verified is held;
 * - THE RULE for held places (the head, every verified seq's hash, every place the account's record named whatever its
 *   genesis, every head the server served): whatever a read's outcome (verified, withheld, failed, refused, too long,
 *   unreachable, frozen, or the store refusing the write), no place it held, was given or saw is let go, except where a
 *   read verifies at or above it with the same hash there. A served entry or a served head at a held place with
 *   another hash freezes at once, capped or not, and so does a place at or below what a read verified with another
 *   hash than the one verified there. Where: the judges (vaultlogread.ts `knownOf`, `headClash`), the tail's clash
 *   with the hold (`clashAt` below), {@link placesAbove} and the `settle` step below, and the writes of every outcome;
 * - a refused page is `refused`, a page that cannot be
 *   fetched `unreachable`: none is verified, and nothing is written, except where the page was refused for a check the
 *   web's reader does not make (`LogReadRefused.served`): the pages read are judged then, and what verified is held as
 *   the web holds it, a freeze frozen and anything else withheld or failed, while the read answers `refused`;
 * - the judge's answer is written (a verified state with its hashes, or the flag on the held state), and a write the
 *   store refuses answers `unavailable` (frozen stays frozen), leaving the record as it was;
 * - [maxPages] below the cap bounds the pages one read asks for (a worker's life): a read that ends short of the served
 *   head holds what verified and the served head as a place, exactly as a read past the cap does, and answers what is
 *   held then (withheld, never verified); the next read goes on from the held head.
 */
export async function refreshHeldLog(
  area: KvArea,
  ids: LogIds,
  record: VaultRecord | null,
  fetchPage: (after: number | null) => Promise<unknown>,
  maxPages: number = LOG_MAX_PAGES,
): Promise<LogStanding> {
  const { vaultId, userId: me } = ids;
  const r = await readHeld(area, ids);
  if ("standing" in r) return r.standing;
  const stored = r.held;
  if (stored !== null && stored.flag.startsWith("frozen:")) return standingOf(stored, record);
  // A verified hold; a record with places and nothing verified is read as a first read that holds them.
  const held: HeldLog | null = stored !== null && stored.state !== null ? stored : null;
  if (held !== null && record !== null && record.genesisHash !== held.state.genesisHash) {
    await writeHeld(area, { ...held, flag: "frozen:0" }, held);
    return { kind: "frozen", vaultId, state: held.state, atSeq: 0 };
  }
  // The places held besides the verified hashes: the ones stored and the account's record (whatever its genesis, as the
  // web holds it on a first read). Every head the server serves in this refresh joins them as it is seen.
  const given: HeldPlace[] = [...(stored?.places ?? [])];
  if (record !== null) given.push({ seq: record.seq, hash: record.hash });
  const seenHeads: HeldPlace[] = [];
  const allPlaces = (): HeldPlace[] => [...given, ...seenHeads];

  let lastRead: ServedLog | null = null;
  // The refusal of the last read where the web's reader would have taken its pages: they are judged for what to hold,
  // and the read answers refused, never verified.
  let refusal: string | null = null;
  // A served head is held where its read served no entry at its seq (a read past the cap, a log that ends short of its
  // head); where an entry was served there, that entry is judged itself (an entry that does not verify is no fork).
  const took = (s: ServedLog): ServedLog => {
    lastRead = s;
    const base = s.after === null ? 0 : s.after + 1;
    const count = s.pages.reduce((n, p) => n + p.entries.length, 0);
    for (const p of s.pages) if (p.head.seq < base || p.head.seq >= base + count) seenHeads.push({ seq: p.head.seq, hash: p.head.hash });
    return s;
  };
  const read = async (after: number | null): Promise<ServedLog | LogStanding> => {
    refusal = null;
    try {
      return took(await readServedLog(vaultId, after, fetchPage, maxPages));
    } catch (e) {
      if (e instanceof LogReadRefused && e.served !== null) {
        refusal = e.reason;
        return took(e.served);
      }
      if (e instanceof LogReadRefused) return { kind: "refused", vaultId, reason: e.reason };
      return { kind: "unreachable", vaultId };
    }
  };
  const isStanding = (x: ServedLog | LogStanding): x is LogStanding => "kind" in x;
  /** The frames served on a first read, for the genesis of a mark. */
  const firstFrames = (): readonly Uint8Array[] => {
    const s = lastRead as ServedLog | null;
    return s === null || s.after !== null ? [] : s.pages.flatMap((p) => p.entries);
  };

  // Every freeze is written, with or without a verified state (logstore.ts `writeStanding`: a fork's frozen flag is
  // stored whatever the state, and stays), with every place held. Held: the mark on the held state. A first read: what
  // verified before the fork is held with the mark ([first]); nothing verified: the mark alone ({@link UnverifiedMark}).
  const freeze = async (atSeq: number, first: { state: VaultState; hashes: string[] } | null): Promise<LogStanding> => {
    const flag = `frozen:${atSeq}`;
    let next: Held;
    if (held !== null) next = { ...held, flag, places: placesAbove(allPlaces(), held.state.head.seq) };
    else if (first !== null) next = { ...ids, ...first, flag, places: placesAbove(allPlaces(), first.state.head.seq) };
    else {
      const frames = firstFrames();
      next = { ...ids, state: null, genesisHash: frames.length > 0 ? frameHash(frames[0]!) : null, hashes: [], flag, places: placesAbove(allPlaces(), -1) };
    }
    await writeHeld(area, next, stored);
    return { kind: "frozen", vaultId, state: next.state, atSeq };
  };
  // Settle or freeze: a place at or below the head of what is held after this read is let go when the hash verified
  // there is its own, and is a fork otherwise; the places above the head stay.
  const settle = (state: VaultState | null, hashes: readonly string[]): { clash: number | null; places: HeldPlace[] } => {
    const head = state?.head.seq ?? -1;
    let clash: number | null = null;
    for (const p of allPlaces()) if (p.seq <= head && hashes[p.seq] !== p.hash && (clash === null || p.seq < clash)) clash = p.seq;
    return { clash, places: placesAbove(allPlaces(), head) };
  };
  // A read that ended before any judgement (a page that cannot be fetched, or one refused whole) holds every place it
  // was given or saw; its answer stands whether or not the store takes them.
  const unjudged = async (answer: LogStanding): Promise<LogStanding> => {
    const places = placesAbove(allPlaces(), held?.state.head.seq ?? -1);
    if (places.length > (stored?.places.length ?? 0)) {
      const next: Held = held !== null ? { ...held, places } : { ...ids, state: null, genesisHash: null, hashes: [], flag: stored?.flag ?? "", places };
      await writeHeld(area, next, stored);
    }
    return answer;
  };

  let reading: LogReading;
  if (held === null) {
    const served = await read(null);
    if (isStanding(served)) return unjudged(served);
    reading = judgeServedLogHolding(vaultId, me, FRESH, served, given);
  } else {
    const hold = holdOf(held.state.head, held.state.genesisHash, held.hashes.map((h, seq) => [seq, h] as const));
    const tail = await read(held.state.head.seq);
    if (isStanding(tail)) return unjudged(tail);
    const judged = judgeServedTail(vaultId, me, held.state, hold, tail, given);
    if (judged !== null) reading = judged;
    else {
      // A served head names a seq this client verified with another hash: the log is read again from the genesis and
      // replayed, so a fork lower down is found where it begins; the head is held as a place (`took`), so the read is
      // frozen at it whatever that read serves, and at once when it cannot be read.
      let clashAt = Number.MAX_SAFE_INTEGER;
      for (const p of tail.pages) if (p.head.seq <= held.state.head.seq && held.hashes[p.head.seq] !== p.head.hash) clashAt = Math.min(clashAt, p.head.seq);
      const whole = await read(null);
      if (isStanding(whole)) return freeze(clashAt, null);
      reading = judgeServedLogHolding(vaultId, me, hold, whole, given);
    }
  }

  const served = lastRead as ServedLog | null;
  const refused = refusal as string | null;
  // A read cut at its page budget answers what it held (withheld below the served head), never a refusal.
  const refusedStanding: LogStanding | null =
    refused === null || refused === "page_budget" ? null : refused === "over_page_cap" ? { kind: "too_long", vaultId } : { kind: "refused", vaultId, reason: refused };
  const servedSeq = served === null ? null : served.pages[served.pages.length - 1]!.head.seq;
  switch (reading.kind) {
    case "unknown": {
      // Nothing served to verify: the heads served are held all the same.
      const places = placesAbove(allPlaces(), -1);
      if (places.length > 0) {
        const next: UnverifiedMark = { ...ids, state: null, genesisHash: null, hashes: [], flag: servedSeq === null ? "" : `withheld:${servedSeq}`, places };
        if (!(await writeHeld(area, next, stored))) return unavailable(vaultId, null);
      }
      return refusedStanding ?? { kind: "unknown", vaultId };
    }
    case "frozen":
      return freeze(reading.atSeq, held === null && reading.state !== null && served !== null ? { state: reading.state, hashes: readHashes(reading.state, served, null) } : null);
    case "failed":
    case "withheld": {
      // What verified before the entry that failed, or up to where the served log ends, is held with the flag, joined
      // with what was held (logstore.ts `writeStanding`: the higher state of one genesis stands, every verified hash
      // stands, and an entry that does not verify lowers nothing), and so is every place above it. A first read that
      // verified nothing holds its places alone ({@link UnverifiedMark}).
      const flag = reading.kind === "failed" ? `failed:${reading.verdict}` : `withheld:${reading.servedSeq}`;
      let base: { state: VaultState; hashes: readonly string[] } | null = held;
      if (reading.state !== null && served !== null && (held === null || reading.state.head.seq > held.state.head.seq)) {
        base = { state: reading.state, hashes: readHashes(reading.state, served, held) };
      }
      const s = settle(base?.state ?? null, base?.hashes ?? []);
      if (s.clash !== null) return freeze(s.clash, held === null && base !== null ? { state: base.state, hashes: [...base.hashes] } : null);
      let next: Held | null = null;
      if (base !== null) next = { ...ids, state: base.state, hashes: base.hashes, flag, places: s.places };
      else if (s.places.length > 0) next = { ...ids, state: null, genesisHash: null, hashes: [], flag, places: s.places };
      if (next !== null && !(await writeHeld(area, next, stored))) return unavailable(vaultId, null);
      if (refusedStanding !== null) return refusedStanding;
      return reading.kind === "failed"
        ? { kind: "failed", vaultId, state: next?.state ?? null, verdict: reading.verdict }
        : { kind: "withheld", vaultId, state: next?.state ?? null, servedSeq: reading.servedSeq };
    }
    default: {
      const hashes = hashList(reading.hold, reading.state);
      const s = settle(reading.state, hashes);
      if (s.clash !== null) return freeze(s.clash, held === null ? { state: reading.state, hashes } : null);
      // A refused read that would otherwise verify holds what it verified, withheld at the head the server served, and is
      // never verified (the web, which makes none of these refusals, would store it as read). A read past the cap, or one
      // served a head above what it verified, holds that head as a place: withheld until a read verifies at or above it.
      const flag = s.places.length > 0 || refused !== null ? `withheld:${servedSeq ?? reading.state.head.seq}` : reading.kind === "purged" ? `purged:${reading.purgedAt}` : "";
      const next: HeldLog = { ...ids, state: reading.state, hashes, flag, places: s.places };
      if (!(await writeHeld(area, next, stored))) return unavailable(vaultId, null);
      if (refusedStanding !== null) return refusedStanding;
      const standing = standingOf(next, record);
      return standing.kind === "withheld" && reading.kind === "verified" ? { ...standing, servedSeq: reading.servedSeq } : standing;
    }
  }
}
