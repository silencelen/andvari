import type { VaultRecord } from "./accountstate.ts";
import { nsKey } from "./serverurl.ts";
import type { KvArea } from "./trustedkv.ts";
import { type LogStanding, refreshHeldLog } from "./vaultloghold.ts";
import { LOG_PAGE_MAX_ENTRIES } from "./vaultlogread.ts";

/**
 * When the extension brings each shared vault's held log up (vaultloghold.ts `refreshHeldLog`): at unlock and at each
 * resync, for every shared vault the account's records list, never the personal vault. The web does the same at every
 * pull: web/src/vault/store.ts brings each shared vault row's log up before the pull is applied (`shared.refreshLog`,
 * one vault after another), and its hydrate decides from the last verified state with nothing fetched. The standing is
 * only held here; no write path reads it yet.
 *
 * What may leave, and when: a log page request goes only while the session that asked is open (unlocked, the same
 * session, its server not blocked), checked before each page, and only through the client's one road to the network
 * (api.ts `send`), which sends a request that carries a credential only after the server's identity card verified in
 * this worker life (`cardFirst`). One vault at a time, one page at a time, and one run at a time in a worker
 * ({@link oneRunAtATime}).
 *
 * A worker's life: an MV3 service worker is stopped after about 30 seconds with no event, and one event may not run
 * past 5 minutes. Judging an entry takes about 22 to 27 ms, so a first read of a log near the cap of 32,000 entries is
 * about 12 minutes. One wake therefore judges at most {@link LOG_WAKE_MAX_ENTRIES} entries per vault: one page of the
 * server's largest, about 11 to 14 seconds, well inside the 30 seconds. What was judged is held (its state, every hash
 * and the served head as a place), and the next wake goes on from the held head; a vault read in part is withheld,
 * never verified. A worker stopped mid-read loses at most the page it was reading: the record is written once, after
 * the judge's answer, and a write cut off leaves the record as it was.
 *
 * One wake also asks at most {@link LOG_WAKE_TOTAL_PAGES} pages across all vaults, so that 20 or more shared vaults
 * never run one event past its 5 minutes. When the account holds more shared vaults than that reaches, the vaults
 * are taken in turn: in the order of their ids from the one the last wake did not reach, round to the start again,
 * and that place is kept in the trusted store ({@link vaultLogTurnName}). Every vault is so reached within
 * ceil(vaults / 10) wakes. A turn that cannot be read starts at the first id; one that cannot be written is
 * asked again from where it stood.
 *
 * A trusted store that refuses or fails leaves the standing `unavailable`: nothing is asked for that vault, and the
 * store is read once per vault per wake, never again in a loop.
 *
 * LEAF module: no chrome.
 */

/** Entries one wake judges at most per vault: one page of the server's largest (spec 03 §10.6). */
export const LOG_WAKE_MAX_ENTRIES = LOG_PAGE_MAX_ENTRIES;
/** Pages one wake asks for at most per vault. */
export const LOG_WAKE_MAX_PAGES = LOG_WAKE_MAX_ENTRIES / LOG_PAGE_MAX_ENTRIES;
/**
 * Pages one wake asks for at most across all vaults: 10, so at most 5,000 entries, about 110 to 135 seconds of judging.
 * That is under half of the 5 minutes one event may run, so a machine twice as slow, and the pages' round trips, still
 * end inside it. Each vault asks one page at most, so a wake reaches 10 vaults at most; the rest wait their turn.
 */
export const LOG_WAKE_TOTAL_PAGES = 10;

/** The record of which vault the next wake starts at, when an account holds more shared vaults than one wake reaches. */
export function vaultLogTurnName(originKey: string, userId: string): string {
  return nsKey(originKey, `vaultLogTurn:${userId}`);
}

/** One wake's refresh: whose logs, where they are held, and how a page is asked for. */
export interface SharedLogWake {
  readonly area: KvArea;
  readonly originKey: string;
  readonly userId: string;
  readonly personalVaultId: string;
  /** The account's records of its vaults (spec 03 §3), by vault id. */
  readonly records: Readonly<Record<string, VaultRecord>>;
  /** Whether the session that asked is still the open one; asked before each vault and each page. */
  readonly stillOpen: () => boolean;
  /** One GET of the vault's log route after the cursor, answering the parsed body (through the card-first road). */
  readonly fetchPage: (vaultId: string, after: number | null) => Promise<unknown>;
  /** Told when each vault's read begins and whether it completed (acceptwait.ts `AcceptWaits`): a verified standing. */
  readonly reads?: { begin(): number; completed(vaultId: string, begun: number): void };
}

/** Thrown into a read whose session closed: no page is asked after it. */
class SessionClosed extends Error {
  constructor() {
    super("the session closed");
    this.name = "SessionClosed";
  }
}

/** [ids] (sorted) from the first id at or after [turn], round to the start again; all of them from the first when none. */
function inTurn(ids: readonly string[], turn: unknown): string[] {
  const at = typeof turn === "string" ? ids.findIndex((id) => id >= turn) : -1;
  return at <= 0 ? [...ids] : [...ids.slice(at), ...ids.slice(0, at)];
}

/**
 * Brings each shared vault's held log up by one wake's bound, one vault after another, in the order of their ids (in
 * turn, when there are more than one wake reaches), and stops once the next vault could pass the wake's total of pages.
 * Answers each vault's standing after it; a vault not reached (the session closed, or the total) is not in the answer.
 * Never throws.
 */
export async function refreshSharedLogs(w: SharedLogWake): Promise<ReadonlyMap<string, LogStanding>> {
  const out = new Map<string, LogStanding>();
  let shared = Object.keys(w.records)
    .filter((id) => id !== w.personalVaultId)
    .sort();
  // Only an account with more shared vaults than one wake can reach keeps a turn: the rest never read or write it.
  const turnName = shared.length * LOG_WAKE_MAX_PAGES > LOG_WAKE_TOTAL_PAGES ? vaultLogTurnName(w.originKey, w.userId) : null;
  if (turnName !== null) {
    let turn: unknown = null;
    try {
      turn = (await w.area.get(turnName))[turnName];
    } catch {
      // The store refused: this wake starts at the first id.
    }
    shared = inTurn(shared, turn);
  }
  let pages = 0;
  let next: string | null = null;
  for (const vaultId of shared) {
    if (!w.stillOpen()) break;
    if (pages + LOG_WAKE_MAX_PAGES > LOG_WAKE_TOTAL_PAGES) {
      next = vaultId;
      break;
    }
    const fetchPage = (after: number | null): Promise<unknown> => {
      if (!w.stillOpen()) return Promise.reject(new SessionClosed());
      pages++;
      return w.fetchPage(vaultId, after);
    };
    try {
      // Stamped before anything is fetched: only a read begun after an accept was seen ends that accept's wait.
      const begun = w.reads?.begin() ?? 0;
      const standing = await refreshHeldLog(w.area, { originKey: w.originKey, userId: w.userId, vaultId }, w.records[vaultId] ?? null, fetchPage, LOG_WAKE_MAX_PAGES);
      out.set(vaultId, standing);
      if (standing.kind === "verified") w.reads?.completed(vaultId, begun);
    } catch {
      // An id out of form, or a fault of the judge: that vault stays as held, and the next goes on.
    }
  }
  if (turnName !== null && next !== null) {
    try {
      await w.area.set({ [turnName]: next });
    } catch {
      // Not kept: the next wake starts where this one did.
    }
  }
  return out;
}

/** A runner of {@link refreshSharedLogs} that runs one at a time: a call while one runs answers that run. */
export function oneRunAtATime(): (w: SharedLogWake) => Promise<ReadonlyMap<string, LogStanding>> {
  let running: Promise<ReadonlyMap<string, LogStanding>> | null = null;
  return (w) => {
    if (running !== null) return running;
    const run = refreshSharedLogs(w).finally(() => {
      running = null;
    });
    running = run;
    return run;
  };
}
