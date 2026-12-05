import type { AcceptedRecord } from "./accountstate.ts";
import { latestAddOf, type VaultState } from "./vaultlogchain.ts";

type Answer = Pick<AcceptedRecord, "addSeq" | "decision">;

/**
 * The wait of a first shared-vault key for a read of its own, as the web keeps it (web/src/vault/logstore.ts:752-803
 * `tick`, `firstSight`, `completeReads`, `sightOfAccept`, `readSinceAccept`; :828-836 `acceptWaits`; applied at :1260
 * in `adoption`). While the account records an accept of this account's latest `add` and no key is held for the
 * vault, the key is taken only after a read of the vault's log has completed (verified to the head the server served,
 * nothing withheld) that BEGAN after this browser first saw that accept. A state held as verified from before the
 * accept, and a read since then that was refused, could not be fetched, or was read in part, take no key: the vault
 * shows as waiting (errors.ts GRANTS_WAITING), with the words that line already has.
 *
 * A key already held is not judged here: it keeps the held-key rule (adoption.ts `checkHeldKey`). Where the web differs:
 *
 * - the web also ends the wait where a read begun after the accept was answered short or with a fork, and then takes
 *   the key read-only (logstore.ts:839-842 `shortReadEndsWait`); here only a complete read ends it (the safer reading);
 * - the web skips the wait where this browser recorded that it took the key under that `add` before (`adoptedAdd`,
 *   logstore.ts:833); the extension keeps no such record, so after a lock a vault waits again for a complete read;
 * - the web keeps a wait while a `leave` of this account may be stored (logstore.ts:810); the extension writes no log
 *   entry, so it never holds one.
 *
 * The sights and the reads live in memory, one ledger per session: a worker restarted, or a new unlock, sees the
 * accept again and waits for a read begun after that. LEAF module: no chrome.
 */
export class AcceptWaits {
  /** Counts each read's begin, and stamps a sight with the count as it stands (web logstore.ts:752). */
  private tick = 0;
  /** By vault: the `add` whose accept was first seen here, and the count when it was. */
  private readonly firstSight = new Map<string, { readonly add: number; readonly tick: number }>();
  /** By vault: the begin of the latest-begun read that completed. */
  private readonly completeReads = new Map<string, number>();

  /** A read of a vault's log begins: its stamp, taken before anything is fetched. */
  begin(): number {
    return ++this.tick;
  }

  /** The read of [vaultId] begun at [begun] completed: verified to the head served, nothing withheld. */
  completed(vaultId: string, begun: number): void {
    const had = this.completeReads.get(vaultId);
    if (had === undefined || had < begun) this.completeReads.set(vaultId, begun);
  }

  /**
   * Notes the first sight of the account's accept of [vaultId], at the count as it stands, so that only a read begun
   * after this moment counts for it; a decline ends the sight (web logstore.ts:787-796 `sightOfAccept`).
   */
  sight(vaultId: string, accepted: Answer | null | undefined): void {
    if (accepted === undefined || accepted === null) return;
    if (accepted.decision !== "accept") {
      this.firstSight.delete(vaultId);
      return;
    }
    if (this.firstSight.get(vaultId)?.add === accepted.addSeq) return;
    this.firstSight.set(vaultId, { add: accepted.addSeq, tick: this.tick });
  }

  /**
   * Whether a first key of [vaultId] still waits (web logstore.ts:828-836 `acceptWaits`): never for the vault's owner, a
   * state that does not name [me], or no accept of the latest `add` (the adoption rule refuses those itself); otherwise
   * until a read begun after the sight has completed. Notes the sight first.
   */
  waits(vaultId: string, state: VaultState, me: string, accepted: Answer | null): boolean {
    this.sight(vaultId, accepted);
    if (state.owner === me || !Object.prototype.hasOwnProperty.call(state.members, me)) return false;
    if (accepted === null || accepted.decision !== "accept" || accepted.addSeq !== (latestAddOf(state, me)?.seq ?? null)) return false;
    const r = this.completeReads.get(vaultId);
    const seen = this.firstSight.get(vaultId);
    return !(r !== undefined && seen !== undefined && seen.add === accepted.addSeq && r > seen.tick);
  }
}
