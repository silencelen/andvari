import type { AcceptedRecord, VaultRecord } from "./accountstate.ts";
import type { RecordStanding } from "./adoption.ts";
import { adoptVaultKeys, type GrantRow, type HeldKey, type SharedKeyInput, type SharedKeys } from "./grantkeys.ts";
import type { VaultState } from "./vaultlogchain.ts";
import type { HeldJudgement } from "./vaultloghold.ts";

/**
 * The settle of the shared vaults' keys (design 2026-11-15-onboarding-trust §3.6, §12.2 rule 1), at unlock and at each
 * resync: the wake's log read, then each key judged on the standing it left (grantkeys.ts adoptVaultKeys), then the
 * answer put into the session. LEAF module (no chrome): background.ts gives it the session and the reads.
 *
 * One settle at a time: an unlock's and a resync's settle, or two resyncs', run one after the other, never interleaved
 * ({@link oneAfterAnother}). A later one starts only when the earlier one has ended, so it judges on the standing the
 * earlier one left and on the keys it left. Interleaved, one could put back a key the other had just wiped and
 * dropped, or write a fresh key buffer over another without wiping it.
 *
 * Every key buffer that leaves the session is wiped (`fill(0)`) first ({@link installSettled}).
 */

/** The session fields a settle reads and writes. */
export interface SettleSession {
  readonly userId: string;
  readonly personalVaultId: string;
  uvk?: Uint8Array | null;
  accepted?: Readonly<Record<string, AcceptedRecord>> | null;
  vaultKeys: Map<string, Uint8Array>;
  vaultRoles: Map<string, string>;
  keyAdds?: Map<string, number>;
  vaultReadOnly?: Map<string, RecordStanding>;
}

/** What a settle works with. */
export interface SettleDeps<S extends SettleSession> {
  /** The session open now, or null. */
  current(): S | null;
  /** The wake's read of each shared vault's log, for [s] (vaultlogwake.ts). */
  refresh(s: S): Promise<void>;
  /** Each vault's held standing and the account's records; null when the records cannot be read (no key then). */
  judgements(userId: string, ids: readonly string[]): Promise<{ records: Readonly<Record<string, VaultRecord>>; logs: Map<string, HeldJudgement> } | null>;
  /** The rule (adoptVaultKeys); a test may give its own. */
  adopt?(i: SharedKeyInput): SharedKeys;
  /** Whether a first key of a vault still waits for a read of its own (acceptwait.ts), for [s]. */
  waits?(s: S): ((vaultId: string, state: VaultState) => boolean) | undefined;
  /** Called after the keys are put into [s], with the standings they were judged on: the items, the waiting count, the
   *  write gate's standings, the snapshot and a pull follow from it. */
  settled(s: S, grants: readonly GrantRow[], r: { added: boolean; dropped: boolean }, logs: ReadonlyMap<string, HeldJudgement>): void;
}

/** A runner that runs each job after the one before it has ended (whatever its end), in the order they were asked. */
export function oneAfterAnother(): <T>(job: () => Promise<T>) => Promise<T> {
  let last: Promise<unknown> = Promise.resolve();
  return <T>(job: () => Promise<T>): Promise<T> => {
    const run = last.then(job, job);
    last = run.catch(() => {});
    return run;
  };
}

/**
 * Puts a settle's answer into [s], wiping every buffer that leaves it. [held] is what the settle judged as held:
 *
 * - a key dropped goes only while the session still holds that same buffer, and its bytes are zeroed;
 * - a held key kept stays only while the session still holds that same buffer: one dropped or replaced meanwhile is
 *   not put back;
 * - a key newly opened goes in only where the session holds no key for the vault; otherwise the new copy is wiped and
 *   the one held stays (it passed the same commitment, so it is the same key).
 *
 * The `add` and the read-only mark beside each key follow the keys left. Answers whether a key came in or went.
 */
export function installSettled(s: SettleSession, held: ReadonlyMap<string, HeldKey>, got: SharedKeys): { added: boolean; dropped: boolean } {
  let added = false;
  let dropped = false;
  for (const id of got.dropped) {
    const h = held.get(id);
    const cur = s.vaultKeys.get(id);
    if (h === undefined || cur !== h.vk) continue;
    cur.fill(0);
    s.vaultKeys.delete(id);
    s.vaultRoles.delete(id);
    dropped = true;
  }
  for (const [id, vk] of got.vaultKeys) {
    const h = held.get(id);
    const cur = s.vaultKeys.get(id);
    if (h !== undefined && h.vk === vk) {
      if (cur !== vk) continue;
    } else if (cur !== undefined) {
      if (cur !== vk) vk.fill(0);
      continue;
    } else {
      s.vaultKeys.set(id, vk);
      added = true;
    }
    s.vaultRoles.set(id, got.vaultRoles.get(id)!);
  }
  const keyAdds = new Map(s.keyAdds ?? []);
  const readOnly = new Map(s.vaultReadOnly ?? []);
  for (const id of new Set([...got.dropped, ...got.vaultKeys.keys(), ...keyAdds.keys(), ...readOnly.keys()])) {
    if (!s.vaultKeys.has(id)) {
      keyAdds.delete(id);
      readOnly.delete(id);
    } else if (got.vaultKeys.get(id) === s.vaultKeys.get(id)) {
      const add = got.keyAdds.get(id);
      if (add === undefined) keyAdds.delete(id);
      else keyAdds.set(id, add);
      const ro = got.readOnly.get(id);
      if (ro === undefined) readOnly.delete(id);
      else readOnly.set(id, ro);
    }
  }
  s.keyAdds = keyAdds;
  s.vaultReadOnly = readOnly;
  return { added, dropped };
}

/** The settle of the shared keys, one at a time: each call runs after every earlier one has ended. */
export function sharedKeySettler<S extends SettleSession>(deps: SettleDeps<S>): (asker: S, grants: readonly GrantRow[]) => Promise<void> {
  const adopt = deps.adopt ?? adoptVaultKeys;
  const inTurn = oneAfterAnother();
  const once = async (asker: S, grants: readonly GrantRow[]): Promise<void> => {
    await deps.refresh(asker);
    const s = deps.current();
    if (s === null || s !== asker) return;
    const held = new Map<string, HeldKey>();
    for (const [id, vk] of s.vaultKeys) if (id !== s.personalVaultId) held.set(id, { vk, addSeq: s.keyAdds?.get(id) ?? Number.NaN });
    const ids = [...new Set([...grants.map((g) => g.vaultId), ...held.keys()])].filter((id) => id !== s.personalVaultId);
    if (ids.length === 0) return;
    const judged = await deps.judgements(s.userId, ids);
    if (deps.current() !== s) return;
    const got = adopt({
      grants,
      uvk: s.uvk ?? null,
      userId: s.userId,
      personalVaultId: s.personalVaultId,
      records: judged?.records ?? {},
      accepted: s.accepted ?? null,
      logs: judged?.logs ?? new Map(),
      held,
      waits: deps.waits?.(s),
    });
    deps.settled(s, grants, installSettled(s, held, got), judged?.logs ?? new Map());
  };
  return (asker, grants) => inTurn(() => once(asker, grants));
}
