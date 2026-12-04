import { b64Strict, frameHash } from "./statement.ts";
import { NONE_HELD, parseLogEntry, replayLog, type KnownHashes, type VaultLogVerdict, type VaultState } from "./vaultlogchain.ts";
import { isUuid } from "./wireids.ts";

/**
 * Reading a shared vault's log as the server serves it (spec 03 §10.6), and judging what was read against what this
 * client holds (spec 02 §10.5, design §3.9). Two halves, both free of the browser:
 *
 * - The READ: {@link decodeLogPage} reads one page strictly and {@link readServedLog} pages from a cursor to the served
 *   head, as the web's wire client does (its route, its cursor, its page loop and its cap of 64 pages). A page is
 *   refused, never repaired: an unknown or missing field, a wrong type, more than 500 entries, an entry longer than a
 *   log entry may be, an entry of another vault, an entry above the page's own head, a page that does not go on from
 *   its cursor, a served head that goes back between pages, or a log that does not reach its head within the cap.
 * - The JUDGING: {@link judgeServedLog} replays a log read from its genesis with the chain verifier and answers the
 *   web's statuses for a read (verified, failed, withheld, frozen, purged, removed, unknown), in memory only. What the
 *   client holds ({@link Hold}) is required: a hold made by {@link holdOf}, or {@link FRESH} for a vault this client
 *   never verified. Keeping the hold between reads is the store's (it is not here).
 *
 * Bounds: one read is at most 64 pages of at most 500 entries, so at most 32,000 entries of at most 1,500 characters
 * each (about 48 MB of text over 64 requests); judging them is one strict parse, one SHA-256, one Ed25519 signature check
 * and one Montgomery map per entry, in one pass, with one hash per entry kept for the next hold.
 */

/** Entries in one page at most (spec 03 §10.6). */
export const LOG_PAGE_MAX_ENTRIES = 500;
/** Pages in one read at most: the web's wire client's cap for a whole log. */
export const LOG_MAX_PAGES = 64;
/** Characters in one served entry at most (spec 03 §10.3). */
export const LOG_ENTRY_MAX_CHARS = 1500;

/** A served page or read that is refused. `reason` is a code for the caller's log; nothing here is shown to a person. */
export class LogReadRefused extends Error {
  readonly reason: string;
  constructor(reason: string) {
    super(`vault log read refused: ${reason}`);
    this.name = "LogReadRefused";
    this.reason = reason;
  }
}

const refuse = (reason: string): never => {
  throw new LogReadRefused(reason);
};

/** `head` of a page: the last entry the caller may see (spec 03 §10.6). A hint for paging only. */
export interface ServedLogHead {
  readonly seq: number;
  readonly hash: string;
  readonly at: number;
}

/** One page as read: the entries' frames in order (not yet verified), the served head, and the server's advisory fields. */
export interface LogPage {
  readonly entries: readonly Uint8Array[];
  readonly head: ServedLogHead;
  readonly purged: { readonly purgedAt: number } | null;
  readonly deleted: { readonly deletedAt: number; readonly purgeAt: number } | null;
}

/** A vault row's `logHead` in `/sync` (spec 03 §4, spec 02 §10.5): a hint to fetch, never a verdict. */
export interface LogHeadHint {
  readonly seq: number;
  readonly hash: string;
}

const HEX64 = /^[0-9a-f]{64}$/;
const whole = (n: unknown): n is number => typeof n === "number" && Number.isSafeInteger(n) && n >= 0;
const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** [o]'s own keys are all of [required] and nothing outside [required] and [optional]. */
function keysExactly(o: Record<string, unknown>, required: readonly string[], optional: readonly string[]): boolean {
  const keys = Object.keys(o);
  return required.every((k) => Object.prototype.hasOwnProperty.call(o, k)) && keys.every((k) => required.includes(k) || optional.includes(k));
}

function checkCursor(vaultId: string, after: number | null): void {
  if (!isUuid(vaultId)) refuse("bad_vault_id");
  if (after !== null && !whole(after)) refuse("bad_after");
}

/** The route of one page of [vaultId]'s log after [after] (null: from the genesis). Refuses a bad id or cursor. */
export function logPagePath(vaultId: string, after: number | null): string {
  checkCursor(vaultId, after);
  return `/api/v1/vaults/${vaultId}/log${after === null ? "" : `?after=${after}`}`;
}

/**
 * One served page of [vaultId]'s log, asked for after [after] (null: from the genesis), read strictly. Each entry that
 * parses as a log entry must name [vaultId] and sit at its place (`after + 1`, then one more each); an entry that does
 * not parse is kept as it is, and the judge fails at it, as the web's read does.
 */
export function decodeLogPage(body: unknown, vaultId: string, after: number | null): LogPage {
  checkCursor(vaultId, after);
  if (!isRecord(body) || !keysExactly(body, ["entries", "head"], ["purged", "deleted"])) return refuse("page_fields");
  const h = body.head;
  if (!isRecord(h) || !keysExactly(h, ["seq", "hash", "at"], []) || !whole(h.seq) || typeof h.hash !== "string" || !HEX64.test(h.hash) || !whole(h.at)) {
    return refuse("page_head");
  }
  const head: ServedLogHead = Object.freeze({ seq: h.seq, hash: h.hash, at: h.at });
  const raw = body.entries;
  if (!Array.isArray(raw)) return refuse("page_entries");
  if (raw.length > LOG_PAGE_MAX_ENTRIES) return refuse("page_over_cap");
  const first = after === null ? 0 : after + 1;
  const entries = raw.map((e, i) => {
    if (typeof e !== "string" || e.length === 0 || e.length > LOG_ENTRY_MAX_CHARS) return refuse("page_entry");
    const frame = b64Strict(e);
    if (frame === null || frame.length === 0) return refuse("page_entry");
    const place = first + i;
    if (place > head.seq) return refuse("page_above_head");
    const parsed = parseLogEntry(frame);
    if (parsed.ok && parsed.value.entry.vaultId !== vaultId) return refuse("page_other_vault");
    if (parsed.ok && parsed.value.entry.seq !== place) return refuse("page_not_from_cursor");
    return frame;
  });
  let purged: LogPage["purged"] = null;
  if (body.purged !== undefined && body.purged !== null) {
    const p = body.purged;
    if (!isRecord(p) || !keysExactly(p, ["purgedAt"], []) || !whole(p.purgedAt)) return refuse("page_purged");
    purged = Object.freeze({ purgedAt: p.purgedAt });
  }
  let deleted: LogPage["deleted"] = null;
  if (body.deleted !== undefined && body.deleted !== null) {
    const d = body.deleted;
    if (!isRecord(d) || !keysExactly(d, ["deletedAt", "purgeAt"], []) || !whole(d.deletedAt) || !whole(d.purgeAt) || d.purgeAt < d.deletedAt) {
      return refuse("page_deleted");
    }
    deleted = Object.freeze({ deletedAt: d.deletedAt, purgeAt: d.purgeAt });
  }
  return Object.freeze({ entries: Object.freeze(entries), head, purged, deleted });
}

/** A log read by {@link readServedLog}: [vaultId]'s pages after [after] (null: from the genesis), in order. */
export interface ServedLog {
  readonly vaultId: string;
  readonly after: number | null;
  readonly pages: readonly LogPage[];
}

/** Every served log {@link readServedLog} made: the judge reads no other. */
const servedLogs = new WeakSet<ServedLog>();

/**
 * Every page of [vaultId]'s log after [after] up to the served head, through [fetchPage] (one GET of the route with the
 * cursor it is given, answering the parsed body). The loop of the web's wire client: it asks again after the last seq
 * it was given until a page is empty or reaches the head, and refuses a log that does not reach it within
 * {@link LOG_MAX_PAGES} pages, or whose served head goes back between pages.
 */
export async function readServedLog(vaultId: string, after: number | null, fetchPage: (after: number | null) => Promise<unknown>): Promise<ServedLog> {
  checkCursor(vaultId, after);
  const pages: LogPage[] = [];
  let cursor = after;
  let headSeq = -1;
  for (let n = 0; n < LOG_MAX_PAGES; n++) {
    const page = decodeLogPage(await fetchPage(cursor), vaultId, cursor);
    if (page.head.seq < headSeq) refuse("head_went_back");
    headSeq = page.head.seq;
    pages.push(page);
    const last = (cursor ?? -1) + page.entries.length;
    if (page.entries.length === 0 || last >= page.head.seq) {
      const read: ServedLog = Object.freeze({ vaultId, after, pages: Object.freeze(pages) });
      servedLogs.add(read);
      return read;
    }
    cursor = last;
  }
  return refuse("over_page_cap");
}

/** A sync row's `logHead`: `{seq, hash}` exactly, or null for anything else. A hint only: nothing judges by it. */
export function readLogHeadHint(v: unknown): LogHeadHint | null {
  if (!isRecord(v) || !keysExactly(v, ["seq", "hash"], []) || !whole(v.seq) || typeof v.hash !== "string" || !HEX64.test(v.hash)) return null;
  return Object.freeze({ seq: v.seq, hash: v.hash });
}

// ---- what the caller holds ----

/**
 * What this client holds for a vault's log: nothing ({@link FRESH}, a vault it never verified), or the head it last
 * verified, the genesis hash, and the hash of every seq it holds ({@link holdOf}). Required by the judge, with no
 * default: a fresh hold cannot see a fork, so it is only for a vault with nothing held.
 */
export type Hold =
  | { readonly kind: "fresh" }
  | {
      readonly kind: "held";
      readonly head: { readonly seq: number; readonly hash: string };
      readonly genesisHash: string;
      /** A copy: the judge reads its own, so a change made to this one changes no answer. */
      readonly hashes: ReadonlyMap<number, string>;
    };

/** The hashes of every hold made here, by hold: a hold built or copied elsewhere is refused. */
const heldHashes = new WeakMap<object, ReadonlyMap<number, string>>();

/** The hold of a vault this client has never verified. */
export const FRESH: Hold = Object.freeze({ kind: "fresh" as const });
heldHashes.set(FRESH, new Map());

/**
 * A hold of [head] (the head this client last verified), [genesisHash] and the [hashes] it holds by seq. Throws where
 * the three disagree: another hash at the head or at seq 0, a hash above the head, a seq or hash out of form.
 */
export function holdOf(head: { seq: number; hash: string }, genesisHash: string, hashes: Iterable<readonly [number, string]>): Hold {
  const map = new Map<number, string>();
  const put = (seq: unknown, hash: unknown): void => {
    if (!whole(seq) || typeof hash !== "string" || !HEX64.test(hash)) throw new TypeError("hold: a seq or hash out of form");
    if (seq > head.seq) throw new TypeError("hold: a hash above the held head");
    const had = map.get(seq);
    if (had !== undefined && had !== hash) throw new TypeError("hold: two hashes at one seq");
    map.set(seq, hash);
  };
  if (!isRecord(head) || !whole(head.seq)) throw new TypeError("hold: the head is out of form");
  put(head.seq, head.hash);
  put(0, genesisHash);
  for (const [seq, hash] of hashes) put(seq, hash);
  const hold: Hold = Object.freeze({
    kind: "held" as const,
    head: Object.freeze({ seq: head.seq, hash: head.hash }),
    genesisHash,
    hashes: new Map(map),
  });
  heldHashes.set(hold, map);
  return hold;
}

// ---- the judging ----

/**
 * The web's statuses for a read (logstore.ts `LogStatus`), each with [hold], what to hold next: the next hold after a
 * read that verified to the end, and the hold as it was after any other (a read never lowers it). [state] is the state
 * after the last entry this read verified, for showing only; nothing below the hold is written by it.
 */
export type LogReading =
  /** Nothing was verified and nothing is held: no state to show. */
  | { readonly kind: "unknown"; readonly vaultId: string; readonly hold: Hold }
  | { readonly kind: "verified"; readonly vaultId: string; readonly state: VaultState; readonly servedSeq: number; readonly hold: Hold }
  /** An entry at [atSeq] did not verify, and it is no fork. */
  | { readonly kind: "failed"; readonly vaultId: string; readonly state: VaultState | null; readonly verdict: VaultLogVerdict; readonly atSeq: number; readonly hold: Hold }
  /** The served log ends below what is held, or below what it served: read-only. */
  | { readonly kind: "withheld"; readonly vaultId: string; readonly state: VaultState | null; readonly servedSeq: number; readonly hold: Hold }
  /** Another entry at [atSeq] than the one held there (a fork, or another genesis): for good. */
  | { readonly kind: "frozen"; readonly vaultId: string; readonly state: VaultState | null; readonly atSeq: number; readonly hold: Hold }
  /** The verified log ends in a delete at the served head and the server says it purged the vault. */
  | { readonly kind: "purged"; readonly vaultId: string; readonly state: VaultState; readonly purgedAt: number; readonly hold: Hold }
  /** The verified log's members do not name this account. */
  | { readonly kind: "removed"; readonly vaultId: string; readonly state: VaultState; readonly hold: Hold };

/**
 * Judges [served], a log of [vaultId] read from its genesis by {@link readServedLog}, against [held], for the account
 * [me]. Every served entry is replayed with the chain verifier, the held hashes as what is known, so another entry at a
 * held seq that verifies is a fork, never a reset. In the web's order:
 *
 * - frozen: the replay found a fork (an entry at a held seq, or a genesis, other than the one held);
 * - failed: an entry that does not verify, with its verdict and seq;
 * - withheld: the verified chain ends below the held head, or above the head the server served (nothing verified with a
 *   hold: withheld too; with none: unknown);
 * - purged: the verified state holds a delete, its head is the served head, and the page says purged;
 * - removed: the verified members do not name [me];
 * - verified: otherwise, with the hold of every verified seq.
 *
 * Never trusted: the served head beyond where it ends the paging, `purged` without a verified delete, and the sync
 * row's `logHead` (the judge does not take it).
 */
export function judgeServedLog(vaultId: string, me: string, held: Hold, served: ServedLog): LogReading {
  const hashes = typeof held === "object" && held !== null ? heldHashes.get(held) : undefined;
  if (hashes === undefined) throw new TypeError("held: pass FRESH or a hold from holdOf");
  if (typeof served !== "object" || served === null || !servedLogs.has(served)) throw new TypeError("served: pass a log read by readServedLog");
  if (served.vaultId !== vaultId) throw new TypeError("served: a log read for another vault");
  if (served.after !== null || served.pages.length === 0) throw new TypeError("served: the judge replays a log read from its genesis");
  const known: KnownHashes = held.kind === "fresh" ? NONE_HELD : (seq) => hashes.get(seq);
  const heldSeq = held.kind === "held" ? held.head.seq : -1;
  const frames = served.pages.flatMap((p) => p.entries);
  const last = served.pages[served.pages.length - 1]!;
  const r = replayLog(vaultId, frames, null, known);
  const at = <T extends LogReading>(reading: T): T => Object.freeze(reading);
  if (r.verdict === "fork") return at({ kind: "frozen", vaultId, state: r.state, atSeq: r.accepted, hold: held });
  if (r.verdict !== null) return at({ kind: "failed", vaultId, state: r.state, verdict: r.verdict, atSeq: r.accepted, hold: held });
  const state = r.state;
  if (state === null) {
    return held.kind === "fresh" ? at({ kind: "unknown", vaultId, hold: held }) : at({ kind: "withheld", vaultId, state: null, servedSeq: last.head.seq, hold: held });
  }
  if (state.head.seq < heldSeq || last.head.seq < state.head.seq) return at({ kind: "withheld", vaultId, state, servedSeq: last.head.seq, hold: held });
  const next = new Map(hashes);
  frames.forEach((f, seq) => next.set(seq, frameHash(f)));
  const hold = holdOf(state.head, state.genesisHash, next);
  if (last.purged !== null && state.deleteId !== null && last.head.seq === state.head.seq) {
    return at({ kind: "purged", vaultId, state, purgedAt: last.purged.purgedAt, hold });
  }
  if (!Object.prototype.hasOwnProperty.call(state.members, me)) return at({ kind: "removed", vaultId, state, hold });
  return at({ kind: "verified", vaultId, state, servedSeq: last.head.seq, hold });
}
