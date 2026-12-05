// The durable hold of a shared vault's verified log: one record per server, account and vault in the trusted store,
// the incremental read from it, the frozen mark that never thaws, the account record as a lower bound, and the store
// refusing. Each test is one way the stored state or a served log could be wrong, and what this client answers.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import type { VaultRecord } from "./accountstate.ts";
import { isTrustRecord, purgeOriginRecords } from "./serverswitch.ts";
import { nsKey } from "./serverurl.ts";
import { b64Encode, b64Strict, frameHash, MAGIC, signedMessage } from "./statement.ts";
import { idbKv, type IdbFactoryLike, type KvArea, TrustedStoreUnavailable } from "./trustedkv.ts";
import { decodeVaultState, encodeVaultState, NONE_HELD, replayLog, type VaultState, verifyLogEntry } from "./vaultlogchain.ts";
import {
  decodeHeldLog,
  encodeHeldLog,
  heldLogStanding,
  refreshHeldLog,
  VAULT_LOG_RECORD,
  vaultLogRecordName,
  type LogIds,
  type LogStanding,
} from "./vaultloghold.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));
const V: string = v.vaultId;
const OTHER_V: string = v.otherVaultId;
type Name = "alice" | "bob" | "carol" | "dave" | "eve";
const user = (n: Name): string => v.accounts[n].userId;

type ChainEntry = { frameB64: string; hash: string; state: Record<string, unknown> & { head: { seq: number; at: number } } };
const chains: Record<string, ChainEntry[]> = Object.fromEntries(v.chains.map((c: { name: string; entries: ChainEntry[] }) => [c.name, c.entries]));
const LIFE = chains["lifecycle"]!.map((e) => e.frameB64);
const bytes = (b64: string): Uint8Array => b64Strict(b64)!;
const hashOf = (b64: string): string => frameHash(bytes(b64));
const JUNK = "AAAA";

const ORIGIN = "0123456789abcdef";
const BOB: LogIds = { originKey: ORIGIN, userId: user("bob"), vaultId: V };
const NAME = vaultLogRecordName(ORIGIN, user("bob"), V);

// ---- a store and a server for the tests ----

/** An in-memory trusted store that clones on the way in and out, as IndexedDB does; [fail] makes a call throw. */
function memArea(backing = new Map<string, unknown>()) {
  const fail = { get: false, set: false };
  const area: KvArea = {
    async get(keys) {
      if (fail.get) throw new TrustedStoreUnavailable("get refused");
      const out: Record<string, unknown> = {};
      const list = keys === null ? [...backing.keys()] : typeof keys === "string" ? [keys] : [...keys];
      for (const k of list) if (backing.has(k)) out[k] = structuredClone(backing.get(k));
      return out;
    },
    async set(items) {
      if (fail.set) throw new TrustedStoreUnavailable("set refused");
      for (const [k, val] of Object.entries(items)) backing.set(k, structuredClone(val));
    },
    async remove(keys) {
      for (const k of typeof keys === "string" ? [keys] : keys) backing.delete(k);
    },
  };
  return { area, backing, fail };
}

type Body = Record<string, unknown>;
const headOf = (frames: string[]): Body =>
  frames.length === 0 ? { seq: 0, hash: hashOf(LIFE[0]!), at: 1 } : { seq: frames.length - 1, hash: hashOf(frames[frames.length - 1]!), at: 1 };

/** A server that pages [frames] [per] to a page, noting every cursor it is asked for. */
function server(frames: string[], per = 4, extra: Body = {}) {
  const asked: (number | null)[] = [];
  const fetchPage = async (after: number | null): Promise<unknown> => {
    asked.push(after);
    assert.ok(asked.length <= 200, "the read stops");
    const from = after === null ? 0 : after + 1;
    return { entries: frames.slice(from, from + per), head: headOf(frames), ...extra };
  };
  return { fetchPage, asked };
}

const kindOf = (s: LogStanding): string => s.kind;

/** A record held after a verified first read of [frames]. */
async function heldAfter(frames: string[], area = memArea()) {
  const s = await refreshHeldLog(area.area, BOB, null, server(frames).fetchPage);
  assert.equal(s.kind === "verified" || s.kind === "removed" ? "ok" : s.kind, "ok", `the first ${frames.length} entries verify`);
  return area;
}

// ---- signing a longer log than the file holds ----

function keyPair(n: Name) {
  return nacl.sign.keyPair.fromSeed(bytes(v.accounts[n].seedB64));
}
function signed(by: Name, statement: string): string {
  const kp = keyPair(by);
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

/** The first four lifecycle entries, then [n] role changes of carol by the owner, each signed in turn. */
function longLog(n: number): string[] {
  const out = LIFE.slice(0, 4);
  let at = chains["lifecycle"]![3]!.state.head.at;
  for (let i = 0; i < n; i++) {
    at += 1000;
    const seq = out.length;
    const st = { v: 2, purpose: "vault-log", vaultId: V, seq, prev: hashOf(out[seq - 1]!), kind: "role", actor: user("alice"), at, member: user("carol"), role: i % 2 === 0 ? "reader" : "writer" };
    out.push(signed("alice", JSON.stringify(st)));
  }
  return out;
}

const frozenDeep = (s: VaultState): boolean =>
  Object.isFrozen(s) && Object.isFrozen(s.head) && Object.isFrozen(s.members) && Object.isFrozen(s.latestAdds) &&
  Object.values(s.members).every((m) => Object.isFrozen(m)) && Object.values(s.latestAdds).every((a) => Object.isFrozen(a)) &&
  (s.pending === null || Object.isFrozen(s.pending));

// ---- the stored state ----

test("graded: every chain entry's state of vaultlog.json comes back from the store equal and frozen, and the log goes on from it", async () => {
  let rows = 0;
  for (const [name, entries] of Object.entries(chains)) {
    let state: VaultState | null = null;
    const hashes: string[] = [];
    for (const e of entries) {
      const step = verifyLogEntry(V, state, bytes(e.frameB64), NONE_HELD);
      assert.ok(step.ok, `${name} ${e.state.head.seq}`);
      hashes.push(step.value.hash);
      const restored = decodeVaultState(encodeVaultState(step.value.state));
      assert.ok(restored !== null, `${name} ${e.state.head.seq}: restored`);
      assert.deepEqual(restored, step.value.state, `${name} ${e.state.head.seq}`);
      assert.ok(frozenDeep(restored), `${name} ${e.state.head.seq}: frozen at every level`);
      // Through a whole record, cloned on the way in and out as the store does.
      const { area } = memArea();
      await area.set({ [NAME]: encodeHeldLog({ ...BOB, state: step.value.state, hashes, flag: "", places: [] }) });
      const back = decodeHeldLog((await area.get(NAME))[NAME], BOB);
      assert.ok(back !== null, `${name} ${e.state.head.seq}: the record reads back`);
      assert.deepEqual(back.state, step.value.state);
      assert.ok(frozenDeep(back.state));
      assert.deepEqual([...back.hashes], hashes);
      state = restored; // the next entry is verified from the restored state
      rows++;
    }
    assert.equal(replayLog(V, entries.map((e) => bytes(e.frameB64)), null, NONE_HELD).state?.head.seq, state?.head.seq, name);
  }
  assert.equal(rows, 47);
});

test("a stored state is refused unless it is exactly what this client wrote", () => {
  const state = replayLog(V, LIFE.slice(0, 4).map(bytes), null, NONE_HELD).state!;
  const text = encodeVaultState(state);
  assert.deepEqual(decodeVaultState(text), state);
  for (const bad of ["", "{}", "[]", text.replace('"v":2', '"v":3'), text.replace('"v":2', '"v":1'), text.slice(0, -1) + ',"extra":1}', text.replace(V, "not-a-uuid")]) {
    assert.equal(decodeVaultState(bad), null, bad.slice(0, 40));
  }
  const bob = user("bob");
  const key = state.members[bob]!.key;
  assert.equal(decodeVaultState(text.replace(`"${bob}":{"key":"${key}","role":"writer","addSeq":1}`, `"${bob}":{"key":"${key}","role":"writer","addSeq":2}`)), null, "an add that names another seq");
});

test("a first read writes one record per server, account and vault: the state, the head, every seq's hash, the genesis and the status", async () => {
  const store = memArea();
  const s = await refreshHeldLog(store.area, BOB, null, server(LIFE).fetchPage);
  assert.equal(s.kind, "verified");
  assert.equal(NAME, nsKey(ORIGIN, `${VAULT_LOG_RECORD}${user("bob")}:${V}`));
  assert.deepEqual([...store.backing.keys()], [NAME]);
  const held = decodeHeldLog(store.backing.get(NAME), BOB)!;
  assert.equal(held.state.head.seq, 12);
  assert.deepEqual(held.hashes, LIFE.map(hashOf));
  assert.equal(held.state.genesisHash, hashOf(LIFE[0]!));
  assert.equal(held.flag, "");
  const raw = store.backing.get(NAME) as Body;
  assert.deepEqual(raw.head, { seq: 12, hash: hashOf(LIFE[12]!) });
  assert.equal(raw.genesisHash, hashOf(LIFE[0]!));
  const again = await heldLogStanding(store.area, BOB, null);
  assert.equal(again.kind, "verified");
  assert.deepEqual(again.kind === "verified" && again.state, held.state);
  // Size of the hash list at the cap (32,000 entries): one 64-character hash per seq.
  assert.equal(JSON.stringify(Array.from({ length: 32_000 }, () => hashOf(LIFE[0]!))).length, 32_000 * 67 + 1);
});

// ---- the incremental read ----

test("from a stored head only the pages after it are asked for and only the new entries judged: 1 and 500 new entries, timed", async (t) => {
  const log = longLog(500);
  for (const n of [1, 500]) {
    const store = await heldAfter(log.slice(0, 4));
    const srv = server(log.slice(0, 4 + n), 500);
    const began = performance.now();
    const s = await refreshHeldLog(store.area, BOB, null, srv.fetchPage);
    const ms = performance.now() - began;
    t.diagnostic(`${n} new entries: ${ms.toFixed(0)} ms`);
    assert.equal(s.kind, "verified", `${n} new`);
    assert.equal(srv.asked[0], 3, "the first page asked for is after the held head");
    assert.ok(!srv.asked.includes(null), "never from the genesis");
    const held = decodeHeldLog(store.backing.get(NAME), BOB)!;
    assert.equal(held.state.head.seq, 3 + n);
    assert.deepEqual(held.hashes, log.slice(0, 4 + n).map(hashOf));
  }
});

test("a new page whose first entry's prev is not the held head's hash is refused as bad_prev, and the held head stays", async () => {
  const store = await heldAfter(LIFE.slice(0, 4));
  const other = longLog(2); // seq 4 and 5 after the same first four entries, then a tail that names another prev
  const tail = longLog(3).slice(0, 5).concat(signed("alice", JSON.stringify({ v: 2, purpose: "vault-log", vaultId: V, seq: 5, prev: "ab".repeat(32), kind: "role", actor: user("alice"), at: 1_900_000_000_000, member: user("carol"), role: "writer" })));
  // Held up to 4 of the long log, then served a 5 whose prev names no held entry.
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(other.slice(0, 5)).fetchPage)).kind, "verified");
  const s = await refreshHeldLog(store.area, BOB, null, server(tail).fetchPage);
  assert.deepEqual([s.kind, s.kind === "failed" && s.verdict], ["failed", "bad_prev"]);
  const held = decodeHeldLog(store.backing.get(NAME), BOB)!;
  assert.equal(held.state.head.seq, 4);
  assert.equal(held.flag, "failed:bad_prev");
  // The next correct read clears a failed flag, as on the web.
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(other).fetchPage)).kind, "verified");
});

test("a served head at a held place with another hash is read again from the genesis: a signed fork freezes, never a reset", async () => {
  const store = await heldAfter(LIFE.slice(0, 6));
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  const srv = server(row.frames);
  const s = await refreshHeldLog(store.area, BOB, null, srv.fetchPage);
  assert.deepEqual([s.kind, s.kind === "frozen" && s.atSeq], ["frozen", 2]);
  assert.deepEqual(srv.asked.slice(0, 2), [5, null], "after the held head, then from the genesis");
  const held = decodeHeldLog(store.backing.get(NAME), BOB)!;
  assert.equal(held.flag, "frozen:2");
  assert.equal(held.state.head.seq, 5, "the held state is not lowered");
});

test("a served head below the held head, with the held hash, is withheld and never verified", async () => {
  const store = await heldAfter(LIFE.slice(0, 9));
  const s = await refreshHeldLog(store.area, BOB, null, server(LIFE.slice(0, 6)).fetchPage);
  assert.deepEqual([s.kind, s.kind === "withheld" && s.servedSeq], ["withheld", 5]);
  assert.equal(decodeHeldLog(store.backing.get(NAME), BOB)!.state.head.seq, 8);
});

// ---- frozen never thaws ----

test("frozen never thaws: no later read, correct chain, restart or standing clears it, and no page is asked for", async () => {
  const backing = new Map<string, unknown>();
  await heldAfter(LIFE.slice(0, 6), memArea(backing));
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  assert.equal((await refreshHeldLog(memArea(backing).area, BOB, null, server(row.frames).fetchPage)).kind, "frozen");
  for (let i = 0; i < 3; i++) {
    const restarted = memArea(backing); // a new worker over the same store
    const srv = server(LIFE);
    const s = await refreshHeldLog(restarted.area, BOB, null, srv.fetchPage);
    assert.deepEqual([s.kind, s.kind === "frozen" && s.atSeq], ["frozen", 2], `read ${i}`);
    assert.deepEqual(srv.asked, [], "a frozen vault asks for nothing");
    assert.equal((await heldLogStanding(restarted.area, BOB, null)).kind, "frozen");
  }
  // "Remove data for this server" keeps the record; forgetting the server removes it.
  assert.equal(isTrustRecord(`${VAULT_LOG_RECORD}${user("bob")}:${V}`), true);
  const kept = memArea(backing);
  await purgeOriginRecords(ORIGIN, [kept.area], isTrustRecord);
  assert.equal((await heldLogStanding(kept.area, BOB, null)).kind, "frozen");
  await purgeOriginRecords(ORIGIN, [kept.area]);
  assert.equal(backing.has(NAME), false);
});

// ---- a first read that ends unverified holds what the web holds ----

test("a first read that freezes with nothing verified holds the mark: no later read, record or restart verifies", async () => {
  const backing = new Map<string, unknown>();
  // The account's record names another entry at the genesis' place: a fork at 0, before anything verified.
  const atGenesis: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: 0, hash: "ab".repeat(32) };
  const first = await refreshHeldLog(memArea(backing).area, BOB, atGenesis, server(LIFE, 3).fetchPage);
  assert.deepEqual([first.kind, first.kind === "frozen" && first.atSeq, first.kind === "frozen" && first.state], ["frozen", 0, null]);
  assert.equal(backing.has(NAME), true, "the mark is written although nothing verified");
  const genuine: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: LIFE.length - 1, hash: hashOf(LIFE[LIFE.length - 1]!) };
  for (const record of [null, genuine, atGenesis]) {
    const restarted = memArea(backing);
    const srv = server(LIFE, 3);
    const s = await refreshHeldLog(restarted.area, BOB, record, srv.fetchPage);
    assert.deepEqual([s.kind, s.kind === "frozen" && s.atSeq], ["frozen", 0], "the next read stays frozen");
    assert.deepEqual(srv.asked, [], "a frozen vault asks for nothing");
    assert.equal((await heldLogStanding(restarted.area, BOB, record)).kind, "frozen");
  }
  // The stateless mark is read strictly: any other flag, a hash, a head or a missing genesis is damage, never nothing held.
  const mark = structuredClone(backing.get(NAME)) as Record<string, unknown>;
  for (const edit of [{ flag: "" }, { flag: "withheld:0" }, { hashes: [hashOf(LIFE[0]!)] }, { head: { seq: 0, hash: hashOf(LIFE[0]!) } }, { genesisHash: "zz" }]) {
    const area = memArea(new Map([[NAME, { ...mark, ...edit }]]));
    assert.equal((await heldLogStanding(area.area, BOB, null)).kind, "unreadable", JSON.stringify(edit));
    assert.equal((await refreshHeldLog(area.area, BOB, null, server(LIFE).fetchPage)).kind, "unreadable");
  }
});

test("a first read refused for a served head that names another entry holds what verified, so a later chain that differs is a fork", async () => {
  const store = memArea();
  const n = LIFE.length;
  // The served head is lowered by two and keeps the true head's hash: refused, and the entries served are held, withheld.
  const lowered = async (after: number | null): Promise<unknown> => {
    const from = after === null ? 0 : after + 1;
    return { entries: LIFE.slice(from, from + 3), head: { seq: n - 3, hash: hashOf(LIFE[n - 1]!), at: 1 } };
  };
  const first = await refreshHeldLog(store.area, BOB, null, lowered);
  assert.equal(first.kind, "refused");
  assert.notEqual((await heldLogStanding(store.area, BOB, null)).kind, "verified", "a refused read is never verified");
  assert.ok(decodeHeldLog(store.backing.get(NAME), BOB)!.state!.head.seq >= n - 3, "what verified is held");
  const later = await refreshHeldLog(store.area, BOB, null, server(chains["expiry"]!.map((e) => e.frameB64), 3).fetchPage);
  assert.equal(later.kind, "frozen", "another chain of the same genesis is a fork");
});

test("a first read that fails or is withheld holds what verified before it, so a later fork below it freezes", async () => {
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  const junk = LIFE.slice();
  junk[6] = JUNK;
  const failing = memArea();
  assert.equal((await refreshHeldLog(failing.area, BOB, null, server(junk).fetchPage)).kind, "failed");
  assert.equal(decodeHeldLog(failing.backing.get(NAME), BOB)!.state!.head.seq, 5, "the entries before the failure are held");
  assert.equal((await refreshHeldLog(failing.area, BOB, null, server(row.frames).fetchPage)).kind, "frozen");
  const short = memArea();
  const record: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: 9, hash: hashOf(LIFE[9]!) };
  assert.equal((await refreshHeldLog(short.area, BOB, record, server(LIFE.slice(0, 8)).fetchPage)).kind, "withheld");
  assert.equal(decodeHeldLog(short.backing.get(NAME), BOB)!.state!.head.seq, 7);
  assert.equal((await refreshHeldLog(short.area, BOB, null, server(row.frames).fetchPage)).kind, "frozen");
  // A first read that fails at the genesis verified nothing: the web keeps no state or hash then, and neither does this.
  const none = memArea();
  assert.equal((await refreshHeldLog(none.area, BOB, null, server([JUNK, ...LIFE.slice(1)]).fetchPage)).kind, "failed");
  assert.equal(none.backing.has(NAME), false);
});

// ---- the account record as a lower bound ----

test("a verified head below the account record's seq for the vault is withheld; a record of another genesis freezes at 0", async () => {
  const store = await heldAfter(LIFE.slice(0, 6));
  const record = (seq: number, genesisHash = hashOf(LIFE[0]!)): VaultRecord => ({ genesisHash, seq, hash: hashOf(LIFE[seq]!) });
  const s = await refreshHeldLog(store.area, BOB, record(9), server(LIFE.slice(0, 8)).fetchPage);
  assert.deepEqual([s.kind, s.kind === "withheld" && s.servedSeq], ["withheld", 7], "served head below the record");
  assert.equal(decodeHeldLog(store.backing.get(NAME), BOB)!.state.head.seq, 7, "what verified is held");
  assert.equal((await heldLogStanding(store.area, BOB, record(9))).kind, "withheld", "the stored head below the record");
  // The record's place stays held whatever the record says now, until a read verifies at or above it.
  assert.equal((await heldLogStanding(store.area, BOB, record(7))).kind, "withheld");
  assert.equal((await heldLogStanding(store.area, BOB, null)).kind, "withheld");
  assert.equal((await refreshHeldLog(store.area, BOB, record(7), server(LIFE.slice(0, 8)).fetchPage)).kind, "withheld");
  assert.equal((await refreshHeldLog(store.area, BOB, record(7), server(LIFE.slice(0, 10)).fetchPage)).kind, "verified");
  assert.equal((await heldLogStanding(store.area, BOB, null)).kind, "verified");
  // A record entry at a place the read reaches, with another hash: a fork.
  const forged: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: 9, hash: "cd".repeat(32) };
  const f = await refreshHeldLog(store.area, BOB, forged, server(LIFE).fetchPage);
  assert.deepEqual([f.kind, f.kind === "frozen" && f.atSeq], ["frozen", 9]);
  const g = await heldAfter(LIFE.slice(0, 3));
  const other = await refreshHeldLog(g.area, BOB, record(1, "ef".repeat(32)), server(LIFE).fetchPage);
  assert.deepEqual([other.kind, other.kind === "frozen" && other.atSeq], ["frozen", 0]);
});

test("a first read below a record of another genesis is withheld, whatever that genesis: its place is held", async () => {
  const otherRecord = (seq: number): VaultRecord => ({ genesisHash: "12".repeat(32), seq, hash: "34".repeat(32) });
  const cases: [number, number][] = [[2, 2], [2, 3], [2, 4], [2, 6], [2, 9], [2, 12], [5, 6], [5, 9], [5, 12]];
  for (const [len, seq] of cases) {
    const store = memArea();
    const s = await refreshHeldLog(store.area, BOB, otherRecord(seq), server(LIFE.slice(0, len)).fetchPage);
    assert.deepEqual([s.kind, s.kind === "withheld" && s.servedSeq], ["withheld", len - 1], `${len} entries, record at ${seq}`);
    assert.equal((await heldLogStanding(store.area, BOB, otherRecord(seq))).kind === "verified", false, `${len} entries, record at ${seq}: held`);
  }
  // At or below the served head, the record's other entry at its place is a fork.
  const f = await refreshHeldLog(memArea().area, BOB, otherRecord(2), server(LIFE).fetchPage);
  assert.deepEqual([f.kind, f.kind === "frozen" && f.atSeq], ["frozen", 2]);
});

// ---- the store refusing ----

test("the store refusing: IndexedDB missing, an open that never answers, a read that throws: nothing verified, no page asked", async () => {
  const hung: IdbFactoryLike = { open: () => ({}) as IDBOpenDBRequest };
  const cases: [string, KvArea, boolean][] = [
    ["no IndexedDB", idbKv(() => undefined), false],
    ["an open that never answers", idbKv(() => hung, "t", { timeoutMs: 20 }), true],
  ];
  const throwing = memArea();
  throwing.fail.get = true;
  cases.push(["a read that throws", throwing.area, false]);
  for (const [why, area, timedOut] of cases) {
    const srv = server(LIFE);
    const s = await refreshHeldLog(area, BOB, null, srv.fetchPage);
    assert.deepEqual([s.kind, s.kind === "unavailable" && s.timedOut], ["unavailable", timedOut], why);
    assert.deepEqual(srv.asked, [], `${why}: no page`);
    assert.equal((await heldLogStanding(area, BOB, null)).kind, "unavailable", why);
  }
});

test("a write that fails after a verified judgement leaves the old record and answers unavailable, never verified", async () => {
  const store = await heldAfter(LIFE.slice(0, 4));
  const before = structuredClone(store.backing.get(NAME));
  store.fail.set = true;
  const s = await refreshHeldLog(store.area, BOB, null, server(LIFE).fetchPage);
  assert.equal(s.kind, "unavailable");
  assert.deepEqual(store.backing.get(NAME), before);
  store.fail.set = false;
  assert.equal(decodeHeldLog(store.backing.get(NAME), BOB)!.state.head.seq, 3);
});

test("a page that cannot be fetched or is refused writes nothing and is never verified", async () => {
  const store = await heldAfter(LIFE.slice(0, 4));
  const before = structuredClone(store.backing.get(NAME));
  const down = await refreshHeldLog(store.area, BOB, null, async () => {
    throw new Error("offline");
  });
  assert.equal(down.kind, "unreachable");
  const bad = await refreshHeldLog(store.area, BOB, null, async () => ({ entries: 5, head: headOf(LIFE) }));
  assert.equal(bad.kind, "refused");
  assert.deepEqual(store.backing.get(NAME), before);
});

// ---- the cap ----

test("the 64-page cap counts from the held head: a first read past 32,000 entries is refused as too long, never cut short", async () => {
  const junk = (headSeq: number) => async () => ({ entries: [JUNK], head: { seq: headSeq, hash: hashOf(JUNK), at: 1 } });
  const first = memArea();
  assert.equal((await refreshHeldLog(first.area, BOB, null, junk(64))).kind, "too_long");
  // Nothing verified is written; the served head the read never reached is held as a place.
  assert.equal(decodeHeldLog(first.backing.get(NAME), BOB), null);
  assert.deepEqual((first.backing.get(NAME) as Body).places, [[64, hashOf(JUNK)]]);
  assert.equal((await heldLogStanding(first.area, BOB, null)).kind, "failed");
  const store = await heldAfter(LIFE.slice(0, 4));
  // 64 pages after the held head are read (and judged: junk fails), 65 are too long.
  assert.equal((await refreshHeldLog(store.area, BOB, null, junk(3 + 64))).kind, "failed");
  assert.equal((await refreshHeldLog(store.area, BOB, null, junk(3 + 65))).kind, "too_long");
  assert.equal(decodeHeldLog(store.backing.get(NAME), BOB)!.state.head.seq, 3);
});

test("a read past the cap holds what it saw: a later shorter chain is withheld, a fork of it frozen, never verified below the served head", async () => {
  // One entry a page, so 64 pages end at seq 63 of a log whose served head is 73.
  const long = longLog(70);
  const capped = async () => {
    const store = memArea();
    assert.equal((await refreshHeldLog(store.area, BOB, null, server(long, 1).fetchPage)).kind, "too_long");
    const held = decodeHeldLog(store.backing.get(NAME), BOB);
    assert.ok(held !== null, "what verified is held");
    assert.equal(held.state.head.seq, 63);
    assert.equal(held.state.genesisHash, hashOf(long[0]!));
    assert.equal(held.hashes[63], hashOf(long[63]!));
    assert.notEqual((await heldLogStanding(store.area, BOB, null)).kind, "verified");
    return store;
  };
  // The same log cut below the served head it saw: withheld, and still so on the next read.
  const cut = await capped();
  for (let i = 0; i < 2; i++) {
    const s = await refreshHeldLog(cut.area, BOB, null, server(long.slice(0, 70)).fetchPage);
    assert.deepEqual([s.kind, s.kind === "withheld" && s.servedSeq], ["withheld", 69], `read ${i}`);
    assert.notEqual((await heldLogStanding(cut.area, BOB, null)).kind, "verified");
  }
  // A shorter chain that forks from it below the held head: frozen.
  const forked = await capped();
  const f = await refreshHeldLog(forked.area, BOB, null, server(LIFE).fetchPage);
  assert.deepEqual([f.kind, f.kind === "frozen" && f.atSeq], ["frozen", 4]);
  // The whole log, read within the cap: verified, and the place is let go.
  const whole = await capped();
  assert.equal((await refreshHeldLog(whole.area, BOB, null, server(long).fetchPage)).kind, "verified");
  assert.equal((await heldLogStanding(whole.area, BOB, null)).kind, "verified");
});

// ---- a record edited in the store ----

test("a record edited in the store: another vault's, account's or server's record, or a head that disagrees, is unreadable and closed", async () => {
  const store = await heldAfter(LIFE.slice(0, 6));
  const raw = store.backing.get(NAME) as Body;
  const edits: [string, unknown][] = [
    ["another vault's record copied in", { ...raw, vaultId: OTHER_V }],
    ["another account's record copied in", { ...raw, userId: user("carol") }],
    ["another server's record copied in, its key out of form", { ...raw, originKey: "not-a-key" }],
    ["the head raised alone", { ...raw, head: { seq: 6, hash: hashOf(LIFE[6]!) } }],
    ["the head's hash changed alone", { ...raw, head: { seq: 5, hash: "ab".repeat(32) } }],
    ["a hash list shorter than the head", { ...raw, hashes: (raw.hashes as string[]).slice(0, 5) }],
    ["a hash list longer than the head", { ...raw, hashes: [...(raw.hashes as string[]), "ab".repeat(32)] }],
    ["the genesis hash changed", { ...raw, genesisHash: "ab".repeat(32) }],
    ["a flag out of form", { ...raw, flag: "frozen:" }],
    ["an unknown field", { ...raw, more: 1 }],
    ["the state damaged", { ...raw, state: "{}" }],
    ["no record object", "text"],
  ];
  for (const [why, edited] of edits) {
    store.backing.set(NAME, edited);
    const srv = server(LIFE);
    const s = await refreshHeldLog(store.area, BOB, null, srv.fetchPage);
    assert.equal(s.kind, "unreadable", why);
    assert.deepEqual(srv.asked, [], `${why}: nothing read on a damaged record`);
    assert.deepEqual(store.backing.get(NAME), edited, `${why}: the damaged record is kept, never replaced`);
  }
  // A record whose body names another server's key, and agrees with this name in all else, is what a server move left
  // before a move named the new key: it is read under the key it names (the log is signed by the vault's members, not
  // by the server), so its freeze and places hold rather than closing the vault for good.
  store.backing.set(NAME, raw);
  const asWritten = await heldLogStanding(store.area, BOB, null);
  store.backing.set(NAME, { ...raw, originKey: "fedcba9876543210" });
  assert.notEqual(asWritten.kind, "unreadable");
  assert.deepEqual(await heldLogStanding(store.area, BOB, null), asWritten, "read under the key it names");
  // A record of another vault, stored under its own name, is never read for this one.
  const otherStore = memArea();
  otherStore.backing.set(vaultLogRecordName(ORIGIN, user("bob"), OTHER_V), raw);
  assert.equal((await heldLogStanding(otherStore.area, { ...BOB, vaultId: OTHER_V }, null)).kind, "unreadable");
});

test("a record edited in the store, consistently: a middle hash changed or the head raised never lets a chain through", async () => {
  const store = await heldAfter(LIFE.slice(0, 6));
  const raw = store.backing.get(NAME) as Body & { hashes: string[] };
  // A middle hash changed: the new entries still chain from the held head, and a fork below it still freezes.
  store.backing.set(NAME, { ...raw, hashes: raw.hashes.map((h, i) => (i === 3 ? "ab".repeat(32) : h)) });
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(LIFE.slice(0, 8)).fetchPage)).kind, "verified");
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(row.frames).fetchPage)).kind, "frozen");
  // The head raised with a made-up entry: the real log ends below it, so it is withheld or fails, never verified.
  const raised = await heldAfter(LIFE.slice(0, 6));
  const r = raised.backing.get(NAME) as Body & { hashes: string[]; state: string };
  const made = "ab".repeat(32);
  const st = JSON.parse(r.state);
  st.head = { seq: 6, hash: made };
  raised.backing.set(NAME, { ...r, head: { seq: 6, hash: made }, hashes: [...r.hashes, made], state: JSON.stringify(st) });
  const after = await refreshHeldLog(raised.area, BOB, null, server(LIFE).fetchPage);
  assert.notEqual(after.kind, "verified");
});

test("the trusted store is trusted, as the web's storage is: a frozen mark cleared by someone who can write it is not seen", async () => {
  // The web keeps its flag in the profile's storage and reads it back as it finds it (logstore.ts lastReadStatus); a
  // writer of that storage can clear it too. Here the record lives in the extension origin's IndexedDB, out of reach of
  // pages and content scripts (trustedkv.ts); only the service worker writes it, and it never writes a frozen mark away.
  const store = await heldAfter(LIFE.slice(0, 6));
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(row.frames).fetchPage)).kind, "frozen");
  store.backing.set(NAME, { ...(store.backing.get(NAME) as Body), flag: "" });
  assert.equal(kindOf(await refreshHeldLog(store.area, BOB, null, server(LIFE).fetchPage)), "verified");
});

// ---- no read outcome lets a held place go ----

const frozenAt = (s: LogStanding): [string, number | false] => [s.kind, s.kind === "frozen" && s.atSeq];

test("a capped read served a head at the place of a record of another genesis, with another hash, freezes at once and stays so", async () => {
  // One entry a page: 64 pages end at seq 63, and the served head is 73, the place the account's record names.
  const long = longLog(70);
  const otherRecord: VaultRecord = { genesisHash: "12".repeat(32), seq: 73, hash: "34".repeat(32) };
  const store = memArea();
  assert.deepEqual(frozenAt(await refreshHeldLog(store.area, BOB, otherRecord, server(long, 1).fetchPage)), ["frozen", 73]);
  for (const record of [null, otherRecord]) {
    const srv = server(long, 500);
    assert.deepEqual(frozenAt(await refreshHeldLog(store.area, BOB, record, srv.fetchPage)), ["frozen", 73], "the whole log in one page");
    assert.deepEqual(srv.asked, [], "a frozen vault asks for nothing");
    assert.equal((await heldLogStanding(store.area, BOB, null)).kind, "frozen");
  }
});

test("a capped read holds the account record's place above the served head, through a refused write, until a read reaches it", async () => {
  const long = longLog(70);
  const longer = longLog(77); // the same entries, on to seq 80
  const record: VaultRecord = { genesisHash: hashOf(long[0]!), seq: 80, hash: "cd".repeat(32) };
  const store = memArea();
  assert.equal((await refreshHeldLog(store.area, BOB, record, server(long, 1).fetchPage)).kind, "too_long");
  const before = structuredClone(store.backing.get(NAME));
  store.fail.set = true;
  assert.equal((await refreshHeldLog(store.area, BOB, null, server(longLog(74), 500).fetchPage)).kind, "unavailable");
  assert.deepEqual(store.backing.get(NAME), before, "a refused write leaves every place held");
  store.fail.set = false;
  assert.notEqual((await heldLogStanding(store.area, BOB, null)).kind, "verified");
  // The record is gone from the account now; its place is not: another entry there is a fork.
  assert.deepEqual(frozenAt(await refreshHeldLog(store.area, BOB, null, server(longer, 500).fetchPage)), ["frozen", 80]);
});

test("a read that fails, is refused or cannot be fetched keeps the account record's place: a later chain with another entry there freezes", async () => {
  const record: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: 9, hash: "cd".repeat(32) };
  const failing = memArea();
  assert.equal((await refreshHeldLog(failing.area, BOB, record, server([JUNK, ...LIFE.slice(1)]).fetchPage)).kind, "failed");
  assert.deepEqual(frozenAt(await refreshHeldLog(failing.area, BOB, null, server(LIFE).fetchPage)), ["frozen", 9], "nothing verified, the place held");
  const refused = await heldAfter(LIFE.slice(0, 4));
  assert.equal((await refreshHeldLog(refused.area, BOB, record, async () => ({ entries: 5, head: headOf(LIFE) }))).kind, "refused");
  assert.deepEqual(frozenAt(await refreshHeldLog(refused.area, BOB, null, server(LIFE).fetchPage)), ["frozen", 9], "refused page");
  const down = await heldAfter(LIFE.slice(0, 4));
  const offline = async (): Promise<unknown> => {
    throw new Error("offline");
  };
  assert.equal((await refreshHeldLog(down.area, BOB, record, offline)).kind, "unreachable");
  assert.deepEqual(frozenAt(await refreshHeldLog(down.area, BOB, null, server(LIFE).fetchPage)), ["frozen", 9], "unreachable");
  // A place with the entry's own hash is let go only by a read that verifies at or above it.
  const genuine: VaultRecord = { genesisHash: hashOf(LIFE[0]!), seq: 9, hash: hashOf(LIFE[9]!) };
  const short = await heldAfter(LIFE.slice(0, 4));
  assert.equal((await refreshHeldLog(short.area, BOB, genuine, server(LIFE.slice(0, 8)).fetchPage)).kind, "withheld");
  assert.equal((await refreshHeldLog(short.area, BOB, null, server(LIFE.slice(0, 8)).fetchPage)).kind, "withheld", "the record gone, its place held");
  assert.equal((await refreshHeldLog(short.area, BOB, null, server(LIFE).fetchPage)).kind, "verified");
  assert.equal((await heldLogStanding(short.area, BOB, null)).kind, "verified");
});

test("a served head at a held seq with another hash freezes at once, whether the read from the genesis then fails or serves the held chain", async () => {
  // The first page after the held head names seq 3 with another hash than the one verified there.
  const clash = (then: (after: number | null) => Promise<unknown>) => {
    let n = 0;
    return async (after: number | null): Promise<unknown> => (n++ === 0 ? { entries: [], head: { seq: 3, hash: "ab".repeat(32), at: 1 } } : then(after));
  };
  const down = await heldAfter(LIFE.slice(0, 6));
  const offline = async (): Promise<unknown> => {
    throw new Error("offline");
  };
  assert.deepEqual(frozenAt(await refreshHeldLog(down.area, BOB, null, clash(offline))), ["frozen", 3], "the read from the genesis cannot be fetched");
  assert.equal(decodeHeldLog(down.backing.get(NAME), BOB)!.flag, "frozen:3");
  const honest = await heldAfter(LIFE.slice(0, 6));
  assert.deepEqual(frozenAt(await refreshHeldLog(honest.area, BOB, null, clash(server(LIFE).fetchPage))), ["frozen", 3], "the held chain served after it");
  assert.equal((await heldLogStanding(honest.area, BOB, null)).kind, "frozen");
});
