// Two settles of the shared-vault keys that meet (an unlock's and a resync's, or two resyncs'), forced into each order
// at a chosen await: one is held there while the other runs through. Whatever the order, a key one of them dropped and
// wiped is never put back, and no key buffer either of them made is left in memory unwiped and unheld.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import type { GrantRow, SharedKeyInput, SharedKeys } from "./grantkeys.ts";
import { type SettleSession, sharedKeySettler } from "./sharedsettle.ts";
import type { HeldJudgement } from "./vaultloghold.ts";

const V = "11111111-1111-4111-8111-111111111111";
const ME = "22222222-2222-4222-8222-222222222222";
const ROW: GrantRow = { vaultId: V, userId: ME, role: "writer", wrappedVk: "d3JhcA" };

interface Gate {
  readonly wait: Promise<void>;
  open(): void;
}
function gate(): Gate {
  let open = (): void => {};
  const wait = new Promise<void>((r) => {
    open = r;
  });
  return { wait, open };
}
const turns = async (n = 30): Promise<void> => {
  for (let i = 0; i < n; i++) await new Promise((r) => setImmediate(r));
};
const zero = (b: Uint8Array): boolean => b.every((x) => x === 0);

/**
 * A world of one shared vault whose standing the test moves ("verified" gives the key, "removed" drops it). A judgement
 * takes the standing as it is when the judgement is asked, as a read of the store does, and answers only when its gate
 * (if any) opens. Every key buffer a judgement opens is recorded.
 */
function world(standing: "verified" | "removed", heldKey: Uint8Array | null) {
  const s: SettleSession = { userId: ME, personalVaultId: "p", uvk: new Uint8Array(32), accepted: {}, vaultKeys: new Map(), vaultRoles: new Map(), keyAdds: new Map(), vaultReadOnly: new Map() };
  if (heldKey !== null) {
    s.vaultKeys.set(V, heldKey);
    s.vaultRoles.set(V, "writer");
    s.keyAdds!.set(V, 1);
  }
  const w = { s, standing, made: [] as Uint8Array[], refreshGates: [] as (Gate | null)[], judgeGates: [] as (Gate | null)[] };
  // Gates are by settle, in the order the settles were asked: a settle's log read comes first, its judgement next.
  let refreshes = 0;
  const ready: number[] = [];
  const settle = sharedKeySettler<SettleSession>({
    current: () => s,
    refresh: async () => {
      const n = refreshes++;
      const g = w.refreshGates[n] ?? null;
      if (g !== null) await g.wait;
      ready.push(n);
    },
    judgements: async () => {
      const seen = w.standing;
      const g = w.judgeGates[ready.shift()!] ?? null;
      if (g !== null) await g.wait;
      const j = { standing: { kind: seen, vaultId: V }, hashes: [], partRead: false } as unknown as HeldJudgement;
      return { records: {}, logs: new Map([[V, j]]) };
    },
    adopt: (i: SharedKeyInput): SharedKeys => {
      const out: SharedKeys = { vaultKeys: new Map(), vaultRoles: new Map(), readOnly: new Map(), keyAdds: new Map(), dropped: new Set(), notVerified: new Set(), waiting: new Set() };
      const ok = i.logs.get(V)?.standing.kind === "verified";
      const held = i.held.get(V);
      if (held !== undefined) {
        if (ok) out.vaultKeys.set(V, held.vk);
        else out.dropped.add(V);
      } else if (ok) {
        const vk = new Uint8Array(32).fill(7);
        w.made.push(vk);
        out.vaultKeys.set(V, vk);
      }
      if (out.vaultKeys.has(V)) {
        out.vaultRoles.set(V, "writer");
        out.keyAdds.set(V, 1);
      }
      return out;
    },
    settled: () => {},
  });
  return { ...w, w, settle };
}

/** Every buffer that held this vault's key is the one held now, or zero. */
function noStrayBuffer(w: { s: SettleSession; made: Uint8Array[] }, others: Uint8Array[]): void {
  for (const b of [...w.made, ...others]) assert.ok(w.s.vaultKeys.get(V) === b || zero(b), "a key buffer is neither held nor wiped");
}

for (const order of ["earlier", "later"] as const) {
  test(`a key one settle drops is not put back by the other (the ${order} settle held at its judgement)`, async () => {
    const k0 = new Uint8Array(32).fill(5);
    const t = world("verified", k0);
    const first = gate();
    const second = gate();
    let a: Promise<void>;
    let b: Promise<void>;
    if (order === "earlier") {
      // The earlier settle judges the vault verified and is held there; the vault is then removed, and the later settle
      // runs through and drops the key.
      t.w.judgeGates.push(first);
      a = t.settle(t.s, [ROW]);
      await turns();
      t.w.standing = "removed";
      b = t.settle(t.s, [ROW]);
      await turns();
      first.open();
    } else {
      // The earlier settle waits at its log read; the later one judges the vault verified and is held there; the vault is
      // then removed, and the earlier one runs through and drops the key.
      t.w.refreshGates.push(first);
      a = t.settle(t.s, [ROW]);
      await turns();
      t.w.judgeGates.push(null, second);
      b = t.settle(t.s, [ROW]);
      await turns();
      t.w.standing = "removed";
      first.open();
      await turns();
      second.open();
    }
    await turns();
    second.open();
    await Promise.all([a, b]);
    assert.equal(t.s.vaultKeys.has(V), false, "the dropped key is not held again");
    assert.equal(t.s.vaultRoles.has(V), false);
    assert.ok(zero(k0), "the dropped key's bytes are zero");
    noStrayBuffer(t, [k0]);
  });

  test(`two settles that each open a first key leave one key and wipe every other copy (the ${order} settle held)`, async () => {
    const t = world("verified", null);
    const first = gate();
    const second = gate();
    let a: Promise<void>;
    let b: Promise<void>;
    if (order === "earlier") {
      t.w.judgeGates.push(first);
      a = t.settle(t.s, [ROW]);
      await turns();
      b = t.settle(t.s, [ROW]);
      await turns();
      first.open();
    } else {
      t.w.refreshGates.push(first);
      a = t.settle(t.s, [ROW]);
      await turns();
      t.w.judgeGates.push(null, second);
      b = t.settle(t.s, [ROW]);
      await turns();
      first.open();
      await turns();
      second.open();
    }
    await turns();
    second.open();
    await Promise.all([a, b]);
    assert.ok(t.s.vaultKeys.has(V), "the vault is open");
    assert.ok(t.made.length >= 1);
    noStrayBuffer(t, []);
  });
}

test("a later settle judges on the standing left by the earlier one, never on what it saw before that ended", async () => {
  const k0 = new Uint8Array(32).fill(5);
  const t = world("verified", k0);
  const first = gate();
  t.w.judgeGates.push(first);
  const a = t.settle(t.s, [ROW]);
  await turns();
  t.w.standing = "removed";
  const b = t.settle(t.s, [ROW]);
  await turns();
  // The later settle has not judged yet: it waits for the earlier one to end.
  assert.ok(t.s.vaultKeys.has(V));
  first.open();
  await Promise.all([a, b]);
  assert.equal(t.s.vaultKeys.has(V), false);
});
