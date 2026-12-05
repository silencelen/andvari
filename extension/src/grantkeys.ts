import type { AcceptedRecord, VaultRecord } from "./accountstate.ts";
import { checkHeldKey, checkWrap, judgedState, memberAddOf, type RecordStanding, roleIn } from "./adoption.ts";
import { fromB64, open } from "./crypto.ts";
import type { VaultState } from "./vaultlogchain.ts";
import type { HeldJudgement } from "./vaultloghold.ts";

/**
 * Shared-vault keys in the extension (design 2026-11-15-onboarding-trust §3.6, §12.2 rule 1). LEAF module (no chrome),
 * so `node --test` grades the production code path.
 *
 * The extension takes UVK WRAPS ONLY: an owner wrap or a member self-wrap on the account's grant row. A wrap is taken
 * only by the web's adoption check (adoption.ts) on the state of the vault's log this browser holds as verified
 * (vaultloghold.ts), with the account state's records (served at or above the extension's high-water mark), and a key
 * held from an earlier wake is judged again on the standing held now. It NEVER opens a grant seal (`signedGrant`). A
 * row that carries a grant but no wrap, a vault whose log is not verified here yet, or a wrap the rule does not take, is
 * WAITING: the popup says so (errors.ts GRANTS_WAITING). After an MV3 eviction (no UVK in memory) nothing new is adopted.
 *
 * The personal vault's key comes from `AccountKeys.personalWrap` (wraps.ts personalVaultKey), never from a grant row.
 */

export interface GrantRow {
  vaultId: string;
  userId: string;
  role: string;
  wrappedVk: string;
  signedGrant?: string | null;
}

/** A shared vault's key held from an earlier wake, with the seq of the `add` it was adopted under (0: the creator). */
export interface HeldKey {
  readonly vk: Uint8Array;
  readonly addSeq: number;
}

/** What one judgement of the shared-vault keys works from. */
export interface SharedKeyInput {
  readonly grants: readonly GrantRow[];
  /** The UVK, or null (a session restored from its snapshot): then no new key is opened, held ones are judged. */
  readonly uvk: Uint8Array | null;
  readonly userId: string;
  readonly personalVaultId: string;
  /** The account's records of its vaults (spec 03 §3), by vault id: (e). */
  readonly records: Readonly<Record<string, VaultRecord>>;
  /** The account state's `accepted` records, or null while no usable account state is held: then no new key opens. */
  readonly accepted: Readonly<Record<string, AcceptedRecord>> | null;
  /** Each shared vault's held standing after the wake (vaultloghold.ts heldLogJudgement). */
  readonly logs: ReadonlyMap<string, HeldJudgement>;
  readonly held: ReadonlyMap<string, HeldKey>;
  /**
   * Whether a vault's first key still waits for a complete read of its log begun after the accept was seen
   * (acceptwait.ts `AcceptWaits.waits`, the web's `acceptWaits`); asked only for a wrap whose vault holds no key.
   */
  readonly waits?: (vaultId: string, state: VaultState) => boolean;
}

export interface SharedKeys {
  vaultKeys: Map<string, Uint8Array>;
  /** The role beside each key, from the VERIFIED state's members, never from a served grant row. */
  vaultRoles: Map<string, string>;
  /** A vault whose key (e) gives read-only: the record ahead of a withheld log, or beside a frozen one. */
  readOnly: Map<string, RecordStanding>;
  keyAdds: Map<string, number>;
  /** Held keys the standing no longer gives: the caller wipes and forgets them, with their items. */
  dropped: Set<string>;
  /** Rows whose log is not verified here yet (not read, read in part, unknown, unavailable, unreadable, failed). */
  notVerified: Set<string>;
  /** Rows whose key is not taken: a grant only, no usable account state, a vault not yet verified, or refused by §3.6. */
  waiting: Set<string>;
}

/**
 * The shared-vault keys after a wake (design §3.6, §12.2 rule 1): each key held from before is judged again on the
 * standing held now (adoption.ts `checkHeldKey`), and each wrap on a grant row not held is judged by `checkWrap` on the
 * held verified state ({@link judgedState}). The personal vault's row is skipped (its key is the personal wrap's). A key
 * refused is never opened another way: no grant seal, no served role.
 */
export function adoptVaultKeys(i: SharedKeyInput): SharedKeys {
  const out: SharedKeys = { vaultKeys: new Map(), vaultRoles: new Map(), readOnly: new Map(), keyAdds: new Map(), dropped: new Set(), notVerified: new Set(), waiting: new Set() };
  const rows = new Map(i.grants.filter((g) => g.vaultId !== i.personalVaultId).map((g) => [g.vaultId, g] as const));
  const ids = new Set([...rows.keys(), ...[...i.held.keys()].filter((id) => id !== i.personalVaultId)]);
  for (const vaultId of ids) {
    const j = i.logs.get(vaultId);
    const state = judgedState(j);
    const record = i.records[vaultId] ?? null;
    const log = j === undefined ? null : j.standing;
    const keep = (vk: Uint8Array, readOnly: RecordStanding | null, s: VaultState): void => {
      out.vaultKeys.set(vaultId, vk);
      out.vaultRoles.set(vaultId, roleIn(s, i.userId) ?? "reader");
      out.keyAdds.set(vaultId, memberAddOf(s, i.userId));
      if (readOnly !== null) out.readOnly.set(vaultId, readOnly);
    };
    if (state === null) out.notVerified.add(vaultId);
    const held = i.held.get(vaultId);
    if (held !== undefined) {
      const c = checkHeldKey(i.userId, held.vk, held.addSeq, state, j?.hashes ?? [], record, log);
      if (c.adopt && state !== null) keep(held.vk, c.readOnly, state);
      else out.dropped.add(vaultId);
      continue;
    }
    const g = rows.get(vaultId)!;
    if (!g.wrappedVk || i.uvk === null || i.accepted === null || state === null) {
      // A grant only is never opened here (§12.2 rules 1 and 8); a vault not yet verified waits for its log.
      if (g.wrappedVk || g.signedGrant) out.waiting.add(vaultId);
      continue;
    }
    // A first key waits, as on the web, until a read of the log begun after the accept was seen has completed: a state
    // verified before it, or a read since then that was refused or could not be fetched, opens nothing.
    if (i.waits?.(vaultId, state) === true) {
      out.waiting.add(vaultId);
      continue;
    }
    const c = checkWrap(i.userId, i.uvk, state, j!.hashes, g.wrappedVk, record, i.accepted[vaultId] ?? null, log);
    if (c.adopt) keep(c.vk, c.readOnly, state);
    else out.waiting.add(vaultId);
  }
  return out;
}

/** Rows still waiting for a full client, computed WITHOUT the UVK (a resync after an eviction can refresh it). */
export function waitingGrantCount(grants: readonly GrantRow[], held: ReadonlySet<string>, personalVaultId: string): number {
  let n = 0;
  for (const g of grants) if (g.vaultId !== personalVaultId && !held.has(g.vaultId) && (g.wrappedVk || g.signedGrant)) n++;
  return n;
}

/** A vault's display name from its meta blob under a HELD key (spec 02 §4: only a JSON string is a name). */
export function vaultNameFromMeta(vk: Uint8Array | undefined, vaultId: string, metaBlob: string | undefined): string | null {
  if (!vk || !metaBlob) return null;
  try {
    const plain = open(vk, fromB64(metaBlob), new TextEncoder().encode(`andvari/v1|vaultmeta|${vaultId}`));
    const obj = JSON.parse(new TextDecoder().decode(plain)) as { name?: unknown };
    return typeof obj?.name === "string" && obj.name.length > 0 ? obj.name : null;
  } catch {
    return null;
  }
}
