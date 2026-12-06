import type { RecordStanding } from "./adoption.ts";
import type { VaultState } from "./vaultlogchain.ts";

/**
 * The one write gate for a shared vault (design 2026-11-15-onboarding-trust §3.9, §12.2): an own copy of the web's rule,
 * which no build path lets this extension import. A change of an item of a shared vault leaves this browser only when
 * every condition the web asks holds, each read from what this browser holds:
 *
 * - the vault's held log standing is `verified` (web store.ts:1590-1595 `mayWrite`: a log frozen, withheld, failed, or
 *   still short of a head the server named takes no write);
 * - this account is a member of the verified state (web logstore.ts:1650-1653 `writeAllowed`), as owner or writer: the
 *   role comes from the verified state, never from a served grant row (web account.ts:934-937 `canSealUnder`, which
 *   refuses a reader; here a role the gate does not know is refused too);
 * - no deletion is in force: the state's `deleteId` is null (web store.ts:1786-1788 `memberAddNow` answers null for
 *   it, so the key works for nothing);
 * - the key is held and works: adopted under the `add` the verified state names now (web account.ts:861-865
 *   `keyWorks`, account.ts:874-877 `mayWrite`), and taken with no read-only mark (§3.6 (e): `ahead` or `fork`);
 * - nothing is written under a fork block or while a session the server ended stands (§4.4).
 *
 * Its answer is the head every write to the vault carries (web store.ts:1772-1775 `attachLogHeads`), or null for a
 * refusal. LEAF module: no chrome.
 */

/** The vault log head an item carries (spec 02 §3 `logHead`; web itemhead.ts:9-12). */
export interface ItemLogHead {
  readonly seq: number;
  readonly hash: string;
}

/** What the gate reads of a vault's held log standing (vaultloghold.ts `LogStanding`). */
export interface GateStanding {
  readonly kind: string;
  readonly state?: Pick<VaultState, "head" | "members" | "deleteId"> | null;
}

/** Everything the gate asks about one shared vault. */
export interface WriteGateFacts {
  /** This account. */
  readonly me: string;
  /** The vault's held log standing, or undefined where none is known. */
  readonly standing: GateStanding | undefined;
  /** Whether this session holds the vault's key. */
  readonly keyHeld: boolean;
  /** The seq of the `add` the key was adopted under (0: the creator never added). */
  readonly keyAdd: number | undefined;
  /** The key's read-only mark (§3.6 (e)), if it has one. */
  readonly readOnly: RecordStanding | undefined;
  readonly forkBlock: boolean;
  readonly serverEnded: boolean;
}

/** The verified head a write to the vault carries, or null where the gate refuses the write. */
export function sharedWriteHead(f: WriteGateFacts): ItemLogHead | null {
  if (f.forkBlock || f.serverEnded) return null;
  const st = f.standing;
  if (st === undefined || st.kind !== "verified" || st.state === undefined || st.state === null) return null;
  const s = st.state;
  if (!Object.prototype.hasOwnProperty.call(s.members, f.me)) return null;
  const m = s.members[f.me]!;
  if (m.role !== "owner" && m.role !== "writer") return null;
  if (s.deleteId !== null) return null;
  if (!f.keyHeld || f.keyAdd === undefined || f.keyAdd !== (m.addSeq ?? 0)) return null;
  if (f.readOnly !== undefined) return null;
  return { seq: s.head.seq, hash: s.head.hash };
}

/**
 * [doc] as a writer seals it (web itemhead.ts:30-35 `stampLogHead`, spec 02 §3 `logHead`): carrying [head], the
 * verified head of the shared vault it is written to, or no head at all. Every other field, known or not, is kept.
 */
export function stampLogHead<D extends object>(doc: D, head: ItemLogHead | null): D {
  const rest = { ...(doc as unknown as Record<string, unknown>) };
  delete rest.logHead;
  if (head !== null) rest.logHead = { seq: head.seq, hash: head.hash };
  return rest as unknown as D;
}
