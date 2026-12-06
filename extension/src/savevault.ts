import * as T from "./copy.ts";
import type { RowReason, SaveVaultRow } from "./messages.ts";
import { sharedWriteHead, type WriteGateFacts } from "./writegate.ts";

/**
 * Where a new login is saved (decided on 4 December 2026): the toolbar popup's switch names the vault, the options page
 * holds the default. The default starts at the personal vault and is kept until changed; the switch starts at the
 * default and holds until andvari locks or the browser closes; changing the default also sets the switch. A vault the
 * write gate refuses is never swapped for another without a word: it is shown by its own name and the save waits for
 * the person's choice. LEAF module: no chrome.
 */

export type { RowReason, SaveVaultRow };

/** The gate's facts about one shared vault, with what the row needs besides. */
export interface RowFacts extends WriteGateFacts {
  /** The held log is still short of a head the server named (vaultloghold.ts `HeldJudgement.partRead`). */
  readonly partRead: boolean;
  /** A check of this vault can still end in this session ({@link CHECK_SETTLES}). */
  readonly checkOpen: boolean;
}

/** How many settles of the shared vaults a vault may stay "still checking" before its row is left out. */
export const CHECK_SETTLES = 3;

/** The extension's own standings for a log it could not read (vaultloghold.ts `LogStanding`). */
const OWN_UNREAD = new Set(["unavailable", "unreadable", "too_long", "refused", "unreachable"]);

/**
 * The row of one shared vault, from the gate's facts, in one fixed order; null where the vault gets no row. Under a fork
 * block or a session the server ended no vault is listed; a vault this account is not a member of, or one purged, gets
 * no row; then a waiting delete, a frozen log, a log that failed or could not be read, a check not ended yet, a
 * withheld log, the reader's role; a role the gate does not know gets no row. Only an owner or a writer the gate lets
 * write reads as choosable.
 */
export function vaultRowReason(f: RowFacts): RowReason | null {
  if (f.forkBlock || f.serverEnded) return null;
  const kind = f.standing?.kind ?? "unknown";
  if (kind === "purged" || kind === "removed") return null;
  const s = f.standing?.state ?? null;
  if (s !== null && !Object.prototype.hasOwnProperty.call(s.members, f.me)) return null;
  if (s !== null && s.deleteId !== null) return "deleted";
  if (kind === "frozen") return "frozen";
  if (kind === "failed" || OWN_UNREAD.has(kind)) return "failed";
  const m = s === null ? undefined : s.members[f.me];
  const keyPending = !f.keyHeld || f.keyAdd === undefined || (m !== undefined && f.keyAdd !== (m.addSeq ?? 0)) || f.readOnly !== undefined;
  if (kind === "unknown" || (kind === "withheld" && f.partRead) || keyPending) return f.checkOpen ? "checking" : null;
  if (kind === "withheld") return "withheld";
  if (kind !== "verified" || m === undefined) return null;
  if (m.role === "reader") return "reader";
  if (m.role !== "owner" && m.role !== "writer") return null;
  return sharedWriteHead(f) !== null ? m.role : null;
}

/** Whether a new login may be saved in a vault with this row. */
export function choosable(reason: RowReason | null): boolean {
  return reason === "owner" || reason === "writer";
}

/** A vault's name as andvari shows it (vaultname.ts). */
export { shownVaultName } from "./vaultname.ts";

const SECOND: Record<RowReason, string> = {
  owner: T.VAULT_ROW_OWNER,
  writer: T.VAULT_ROW_WRITER,
  reader: T.VAULT_ROW_READER,
  checking: T.VAULT_ROW_CHECKING,
  withheld: T.VAULT_ROW_WITHHELD,
  failed: T.VAULT_ROW_FAILED,
  frozen: T.VAULT_ROW_FROZEN,
  deleted: T.VAULT_ROW_DELETED,
};

/** A row's two lines: the personal row has its name only; every shared row says it is a shared vault, and why. */
export function rowLines(r: SaveVaultRow): { first: string; second: string | null } {
  if (r.personal) return { first: T.VAULT_ROW_PERSONAL, second: null };
  return { first: r.name ?? T.VAULT_ROW_NAME_UNKNOWN, second: SECOND[r.reason] };
}
