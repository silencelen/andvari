// A shared vault's key is taken only on the state this browser HOLDS as verified, by the web's adoption check
// (adoption.ts), and a key held from an earlier wake is judged again on the standing held now (grantkeys.ts
// adoptVaultKeys). The wrap rows are wrapad.json's; longer logs are signed here by the vectors' owner.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import { checkWrap, judgedState } from "./adoption.ts";
import { fromB64, toB64 } from "./crypto.ts";
import { adoptVaultKeys, type GrantRow, type HeldKey } from "./grantkeys.ts";
import { b64Encode, b64Strict, frameHash, MAGIC, signedMessage } from "./statement.ts";
import type { KvArea } from "./trustedkv.ts";
import { NONE_HELD, replayLog, type VaultState } from "./vaultlogchain.ts";
import { type HeldJudgement, heldLogJudgement, type LogIds, refreshHeldLog } from "./vaultloghold.ts";

const wa = JSON.parse(readFileSync(fileURLToPath(new URL("../../spec/test-vectors/wrapad.json", import.meta.url)), "utf-8"));
const V: string = wa.vaultId;
const BOB: string = wa.accounts.bob.userId;
const ALICE: string = wa.accounts.alice.userId;
const PERSONAL = "99999999-9999-4999-8999-999999999999";
const row = (name: string) => {
  const r = wa.adopt.find((x: { name: string }) => x.name === name);
  assert.ok(r, name);
  return r;
};
const OK = row("self-wrap-accepted");
const UVK = fromB64(OK.uvkB64);

function signed(statement: string): string {
  const kp = nacl.sign.keyPair.fromSeed(b64Strict(wa.accounts.alice.seedB64)!);
  const st = new TextEncoder().encode(statement);
  const sig = nacl.sign.detached(signedMessage(0x03, kp.publicKey, st), kp.secretKey);
  const out = new Uint8Array(101 + st.length);
  out.set(MAGIC, 0);
  out[4] = 0x03;
  out.set(kp.publicKey, 5);
  out.set(sig, 37);
  out.set(st, 101);
  return b64Encode(out);
}
const hashOf = (b64: string): string => frameHash(fromB64(b64));
/** Log A (genesis, add of bob as writer), then `role` entries of bob by the owner, the first to reader. */
function logA(roles: number): string[] {
  const out: string[] = [...wa.logs.A.frames];
  for (let i = 0; i < roles; i++) {
    const seq = out.length;
    const st = { v: 2, purpose: "vault-log", vaultId: V, seq, prev: hashOf(out[seq - 1]!), kind: "role", actor: ALICE, at: 1763164860000 + seq * 60000, member: BOB, role: i % 2 === 0 ? "reader" : "writer" };
    out.push(signed(JSON.stringify(st)));
  }
  return out;
}
function stateOf(frames: string[]): { state: VaultState; hashes: string[] } {
  const r = replayLog(V, frames.map(fromB64), null, NONE_HELD);
  assert.equal(r.verdict, null);
  return { state: r.state!, hashes: frames.map(hashOf) };
}
const judged = (kind: "verified" | "withheld" | "frozen" | "failed" | "removed", frames: string[], atSeq = 0): HeldJudgement => {
  const { state, hashes } = stateOf(frames);
  const standing =
    kind === "verified" ? { kind, vaultId: V, state } : kind === "withheld" ? { kind, vaultId: V, state, servedSeq: null } : kind === "frozen" ? { kind, vaultId: V, state, atSeq } : kind === "failed" ? { kind, vaultId: V, state, verdict: "bad_signature" } : { kind, vaultId: V, state };
  return { standing, hashes, partRead: false };
};
const grant = (role = "writer", wrappedVk: string = OK.wrappedVkB64): GrantRow => ({ vaultId: V, userId: BOB, role, wrappedVk });
const recordAt = (frames: string[], seq = frames.length - 1) => ({ [V]: { genesisHash: hashOf(frames[0]!), seq, hash: hashOf(frames[seq]!) } });
const acceptedOf = (addSeq = 1) => ({ [V]: { owner: ALICE, addSeq, at: 1, decision: "accept" as const } });
function adopt(o: { logs?: Map<string, HeldJudgement>; held?: Map<string, HeldKey>; grants?: GrantRow[]; records?: Record<string, never> | ReturnType<typeof recordAt>; accepted?: ReturnType<typeof acceptedOf> | null; uvk?: Uint8Array | null }) {
  return adoptVaultKeys({
    grants: o.grants ?? [grant()],
    uvk: o.uvk === undefined ? UVK : o.uvk,
    userId: BOB,
    personalVaultId: PERSONAL,
    records: o.records ?? recordAt(wa.logs.A.frames),
    accepted: o.accepted === undefined ? acceptedOf() : o.accepted,
    logs: o.logs ?? new Map([[V, judged("verified", wa.logs.A.frames)]]),
    held: o.held ?? new Map(),
  });
}
const vkB64 = (k: Uint8Array | undefined) => (k === undefined ? undefined : toB64(k));

/** An in-memory trusted store that clones as IndexedDB does. */
function memArea(): KvArea {
  const m = new Map<string, unknown>();
  return {
    async get(keys) {
      const out: Record<string, unknown> = {};
      for (const k of keys === null ? [...m.keys()] : typeof keys === "string" ? [keys] : [...keys]) if (m.has(k)) out[k] = structuredClone(m.get(k));
      return out;
    },
    async set(items) {
      for (const [k, v] of Object.entries(items)) m.set(k, structuredClone(v));
    },
    async remove(keys) {
      for (const k of typeof keys === "string" ? [keys] : keys) m.delete(k);
    },
  };
}
const serve = (frames: string[], per = 500) => async (after: number | null) => {
  const from = after === null ? 0 : after + 1;
  return { entries: frames.slice(from, from + per), head: { seq: frames.length - 1, hash: hashOf(frames[frames.length - 1]!), at: 1 } };
};
const IDS: LogIds = { originKey: "0123456789abcdef", userId: BOB, vaultId: V };

test("the ordinary road: an accepted self-wrap on a verified log opens, with the role and the add from the log", () => {
  const r = adopt({});
  assert.equal(vkB64(r.vaultKeys.get(V)), OK.expect.vkB64);
  assert.equal(r.vaultRoles.get(V), "writer");
  assert.equal(r.keyAdds.get(V), 1);
  assert.equal(r.readOnly.has(V), false);
});

test("a wrap that opens under the genesis AD but whose key fails the commitment is not adopted", () => {
  const bad = row("key-fails-the-commitment");
  const { state, hashes } = stateOf(wa.logs[bad.log].frames);
  assert.deepEqual(checkWrap(BOB, fromB64(bad.uvkB64), state, hashes, bad.wrappedVkB64, null, acceptedOf()[V]), { adopt: false, failed: ["c"] });
  assert.equal(adopt({ grants: [grant("writer", bad.wrappedVkB64)], uvk: fromB64(bad.uvkB64) }).vaultKeys.has(V), false);
});

test("a fabricated genesis is not adopted", () => {
  const bad = row("fabricated-genesis");
  const frames = bad.frames ?? wa.logs[bad.log].frames;
  const { state, hashes } = stateOf(frames);
  const got = checkWrap(wa.accounts[bad.me].userId, fromB64(bad.uvkB64), state, hashes, bad.wrappedVkB64, bad.accountState.vaults[V], bad.accountState.accepted[V]);
  assert.deepEqual(got, { adopt: false, failed: ["d", "e"] });
});

test("an accepted record older than the latest add is not adopted", () => {
  const bad = row("accepted-an-earlier-add");
  const { state, hashes } = stateOf(wa.logs[bad.log].frames);
  assert.deepEqual(checkWrap(BOB, fromB64(bad.uvkB64), state, hashes, bad.wrappedVkB64, null, bad.accountState.accepted[V]), { adopt: false, failed: ["d"] });
});

test("removed in the verified log: not adopted, and a key held from an earlier wake is dropped at the next", () => {
  const first = adopt({});
  const vk = first.vaultKeys.get(V)!;
  const removed = wa.logs["A-removed"].frames;
  const fresh = adopt({ logs: new Map([[V, judged("removed", removed)]]), records: recordAt(removed) });
  assert.equal(fresh.vaultKeys.has(V), false, "not adopted");
  const next = adopt({ logs: new Map([[V, judged("removed", removed)]]), records: recordAt(removed), held: new Map([[V, { vk, addSeq: 1 }]]) });
  assert.equal(next.vaultKeys.has(V), false);
  assert.deepEqual([...next.dropped], [V], "the held key is dropped");
  // Even were the standing read as verified, the log no longer names the account.
  const again = adopt({ logs: new Map([[V, judged("verified", removed)]]), records: recordAt(removed), held: new Map([[V, { vk, addSeq: 1 }]]) });
  assert.deepEqual([...again.dropped], [V]);
});

test("the record ahead of the served head (withheld): the key is taken read-only", () => {
  const ahead = { [V]: { genesisHash: hashOf(wa.logs.A.frames[0]), seq: 5, hash: "ab".repeat(32) } };
  const r = adopt({ logs: new Map([[V, judged("withheld", wa.logs.A.frames)]]), records: ahead });
  assert.equal(r.vaultKeys.has(V), true);
  assert.equal(r.readOnly.get(V), "ahead");
  // The same record against a log held as verified is refused (the store would never call it so; the rule says no).
  assert.equal(adopt({ records: ahead }).vaultKeys.has(V), false);
});

test("another hash at the record's seq (frozen): read-only, and for good", async () => {
  const frames = logA(1);
  const area = memArea();
  const record = { genesisHash: hashOf(frames[0]!), seq: 2, hash: "cd".repeat(32) };
  const s1 = await refreshHeldLog(area, IDS, record, serve(frames));
  assert.equal(s1.kind, "frozen");
  for (let wake = 0; wake < 3; wake++) {
    if (wake > 0) assert.equal((await refreshHeldLog(area, IDS, record, serve(frames))).kind, "frozen", "a freeze never thaws");
    const j = await heldLogJudgement(area, IDS, record);
    const r = adopt({ logs: new Map([[V, j]]), records: { [V]: record } });
    assert.equal(r.vaultKeys.has(V), true, `wake ${wake}`);
    assert.equal(r.readOnly.get(V), "fork", `wake ${wake}`);
  }
});

test("a part-read vault (a first read cut by the wake's bound) gives no key", async () => {
  const frames = logA(3);
  const area = memArea();
  const record = { genesisHash: hashOf(frames[0]!), seq: 1, hash: hashOf(frames[1]!) };
  const s = await refreshHeldLog(area, IDS, record, serve(frames, 2), 1);
  assert.equal(s.kind, "withheld");
  const j = await heldLogJudgement(area, IDS, record);
  assert.equal(j.partRead, true);
  assert.equal(judgedState(j), null);
  const r = adopt({ logs: new Map([[V, j]]), records: { [V]: record } });
  assert.equal(r.vaultKeys.has(V), false);
  assert.deepEqual([...r.notVerified], [V]);
  // Read to its head at a later wake, it opens.
  for (let i = 0; i < 3; i++) await refreshHeldLog(area, IDS, record, serve(frames, 2), 1);
  const done = await heldLogJudgement(area, IDS, record);
  assert.equal(done.standing.kind, "verified");
  assert.equal(adopt({ logs: new Map([[V, done]]), records: { [V]: record } }).vaultKeys.has(V), true);
});

test("a vault with no verified standing (unknown, unavailable, unreadable, failed) gives no key", () => {
  for (const standing of [{ kind: "unknown", vaultId: V }, { kind: "unavailable", vaultId: V, timedOut: false }, { kind: "unreadable", vaultId: V }] as const) {
    const r = adopt({ logs: new Map([[V, { standing, hashes: [], partRead: false }]]) });
    assert.equal(r.vaultKeys.has(V), false, standing.kind);
    assert.ok(r.notVerified.has(V), standing.kind);
  }
  assert.equal(adopt({ logs: new Map() }).vaultKeys.has(V), false, "no standing at all");
  assert.equal(adopt({ logs: new Map([[V, judged("failed", wa.logs.A.frames)]]) }).vaultKeys.has(V), false, "failed");
});

test("a served row saying writer while the verified state says reader: reader", () => {
  const frames = logA(1);
  const r = adopt({ grants: [grant("writer")], logs: new Map([[V, judged("verified", frames)]]), records: recordAt(frames) });
  assert.equal(r.vaultKeys.has(V), true);
  assert.equal(r.vaultRoles.get(V), "reader");
});

test("a held key after the vault turned failed is not used", () => {
  const vk = adopt({}).vaultKeys.get(V)!;
  const r = adopt({ logs: new Map([[V, judged("failed", wa.logs.A.frames)]]), held: new Map([[V, { vk, addSeq: 1 }]]), uvk: null, accepted: null, grants: [] });
  assert.equal(r.vaultKeys.has(V), false);
  assert.deepEqual([...r.dropped], [V]);
  // The same held key on a verified standing is kept, without the UVK or the account state's answers.
  const kept = adopt({ held: new Map([[V, { vk: adopt({}).vaultKeys.get(V)!, addSeq: 1 }]]), uvk: null, accepted: null, grants: [] });
  assert.equal(kept.vaultKeys.has(V), true);
  assert.equal(kept.vaultRoles.get(V), "writer");
});

test("a held key whose add the log no longer names (a re-add) is dropped", () => {
  const vk = adopt({}).vaultKeys.get(V)!;
  const r = adopt({ held: new Map([[V, { vk, addSeq: 7 }]]), uvk: null, accepted: null, grants: [] });
  assert.deepEqual([...r.dropped], [V]);
});

test("the genesis owner with no records is adopted (it was waiting before)", () => {
  const g = row("genesis-owner-no-records");
  assert.equal(g.expect.extensionOpens, false);
  const frames = wa.logs[g.log].frames;
  const r = adoptVaultKeys({
    grants: [{ vaultId: V, userId: wa.accounts[g.me].userId, role: "owner", wrappedVk: g.wrappedVkB64 }],
    uvk: fromB64(g.uvkB64),
    userId: wa.accounts[g.me].userId,
    personalVaultId: PERSONAL,
    records: {},
    accepted: {},
    logs: new Map([[V, judged("verified", frames)]]),
    held: new Map(),
  });
  assert.equal(vkB64(r.vaultKeys.get(V)), g.expect.vkB64);
  assert.equal(r.vaultRoles.get(V), "owner");
});

test("a grant only (no wrap) stays unopened, and no account state means nothing new is opened", () => {
  const onlyGrant = adopt({ grants: [{ vaultId: V, userId: BOB, role: "writer", wrappedVk: "", signedGrant: "AAAA" }] });
  assert.equal(onlyGrant.vaultKeys.has(V), false);
  assert.ok(onlyGrant.waiting.has(V));
  assert.equal(adopt({ accepted: null }).vaultKeys.has(V), false);
  assert.equal(adopt({ uvk: null }).vaultKeys.has(V), false);
});
