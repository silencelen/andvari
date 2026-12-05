// node --test. Each shared vault's held log is brought up at unlock and at each resync, one vault at a time, and within
// a worker's life: at most one page of entries is judged per vault per wake, what was judged is held, and the next wake
// goes on from it. A part-read is never verified, a stopped worker loses at most the page it was reading, and a store
// that refuses sends nothing and is not asked again in a loop.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import type { VaultRecord } from "./accountstate.ts";
import { b64Encode, b64Strict, frameHash, MAGIC, signedMessage } from "./statement.ts";
import { type KvArea, TrustedStoreUnavailable } from "./trustedkv.ts";
import { AndvariApi } from "./api.ts";
import { decodeHeldLog, decodeUnverifiedMark, refreshHeldLog, vaultLogRecordName, vaultLogRecordsOf } from "./vaultloghold.ts";
import { LOG_PAGE_MAX_ENTRIES } from "./vaultlogread.ts";
import { LOG_WAKE_MAX_ENTRIES, LOG_WAKE_MAX_PAGES, oneRunAtATime, refreshSharedLogs, type SharedLogWake } from "./vaultlogwake.ts";
import * as wakeModule from "./vaultlogwake.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));
const V: string = v.vaultId;
const OTHER_V: string = v.otherVaultId;
type Name = "alice" | "bob" | "carol";
const user = (n: Name): string => v.accounts[n].userId;
type ChainEntry = { frameB64: string; state: { head: { seq: number; at: number } } };
const lifecycle: ChainEntry[] = v.chains.find((c: { name: string }) => c.name === "lifecycle").entries;
const LIFE = lifecycle.map((e) => e.frameB64);
const bytes = (b64: string): Uint8Array => b64Strict(b64)!;
const hashOf = (b64: string): string => frameHash(bytes(b64));

const ORIGIN = "0123456789abcdef";
const ME = user("bob");
const PERSONAL = "0b0b0b0b-0000-4000-8000-000000000001";

function signed(by: Name, statement: string): string {
  const kp = nacl.sign.keyPair.fromSeed(bytes(v.accounts[by].seedB64));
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

/** The first four lifecycle entries, then [n] role changes signed by the vault's owner, each in turn. */
function longLog(n: number): string[] {
  const out = LIFE.slice(0, 4);
  let at = lifecycle[3]!.state.head.at;
  for (let i = 0; i < n; i++) {
    at += 1000;
    const seq = out.length;
    const st = { v: 2, purpose: "vault-log", vaultId: V, seq, prev: hashOf(out[seq - 1]!), kind: "role", actor: user("alice"), at, member: user("carol"), role: i % 2 === 0 ? "reader" : "writer" };
    out.push(signed("alice", JSON.stringify(st)));
  }
  return out;
}

/** An in-memory trusted store that clones as IndexedDB does; counts every call, and [fail] / [hold] make calls throw or wait. */
function memArea(backing = new Map<string, unknown>()) {
  const fail = { get: false, set: false };
  const calls = { get: 0, set: 0 };
  const hold: { set: Promise<void> | null } = { set: null };
  const area: KvArea = {
    async get(keys) {
      calls.get++;
      assert.ok(calls.get <= 500, "the store is not asked in a loop");
      if (fail.get) throw new TrustedStoreUnavailable("get refused");
      const out: Record<string, unknown> = {};
      const list = keys === null ? [...backing.keys()] : typeof keys === "string" ? [keys] : [...keys];
      for (const k of list) if (backing.has(k)) out[k] = structuredClone(backing.get(k));
      return out;
    },
    async set(items) {
      calls.set++;
      if (hold.set !== null) await hold.set;
      if (fail.set) throw new TrustedStoreUnavailable("set refused");
      for (const [k, val] of Object.entries(items)) backing.set(k, structuredClone(val));
    },
    async remove(keys) {
      for (const k of typeof keys === "string" ? [keys] : keys) backing.delete(k);
    },
  };
  return { area, backing, fail, calls, hold };
}

type Asked = { vaultId: string; after: number | null };

/** A server that pages each vault's frames [per] to a page and notes every page asked, with how many were out at once. */
function server(logs: Record<string, string[]>, per = 4) {
  const asked: Asked[] = [];
  const out = { now: 0, most: 0 };
  const stall: { at: number | null } = { at: null };
  const fetchPage = async (vaultId: string, after: number | null): Promise<unknown> => {
    asked.push({ vaultId, after });
    assert.ok(asked.length <= 400, "the reads stop");
    out.now++;
    out.most = Math.max(out.most, out.now);
    try {
      // A page that never comes: the worker is stopped while it is out.
      if (stall.at !== null && asked.length === stall.at) await new Promise<never>(() => {});
      await new Promise((r) => setImmediate(r));
      const frames = logs[vaultId];
      if (frames === undefined) throw new TypeError("fetch failed");
      const from = after === null ? 0 : after + 1;
      return { entries: frames.slice(from, from + per), head: { seq: frames.length - 1, hash: hashOf(frames[frames.length - 1]!), at: 1 } };
    } finally {
      out.now--;
    }
  };
  return { fetchPage, asked, out, stall };
}

const recordOf = (frames: string[]): VaultRecord => ({ genesisHash: hashOf(frames[0]!), seq: 0, hash: hashOf(frames[0]!) });

function wake(area: KvArea, fetchPage: SharedLogWake["fetchPage"], records: Record<string, VaultRecord>, stillOpen = () => true): SharedLogWake {
  return { area, originKey: ORIGIN, userId: ME, personalVaultId: PERSONAL, records, stillOpen, fetchPage };
}

const held = (backing: Map<string, unknown>, vaultId = V) => decodeHeldLog(backing.get(vaultLogRecordName(ORIGIN, ME, vaultId)), { originKey: ORIGIN, userId: ME, vaultId });

test("the bound per wake: one page of at most 500 entries per vault, the server's largest page", () => {
  assert.equal(LOG_WAKE_MAX_PAGES, 1);
  assert.equal(LOG_WAKE_MAX_ENTRIES, LOG_PAGE_MAX_ENTRIES);
  assert.equal(LOG_WAKE_MAX_ENTRIES, 500);
});

test("a long log is read one page per wake, held as it goes, and verified only at the wake that reaches the head", async () => {
  const frames = longLog(10); // 14 entries, 4 to a page: four wakes
  const st = memArea();
  const srv = server({ [V]: frames });
  const records = { [V]: recordOf(frames) };
  const kinds: string[] = [];
  const heads: number[] = [];
  for (let n = 0; n < 4; n++) {
    const before = srv.asked.length;
    const out = await refreshSharedLogs(wake(st.area, srv.fetchPage, records));
    assert.equal(srv.asked.length - before, 1, `wake ${n + 1}: one page`);
    kinds.push(out.get(V)!.kind);
    heads.push(held(st.backing)!.state.head.seq);
  }
  assert.deepEqual(kinds, ["withheld", "withheld", "withheld", "verified"], "never verified before the head is reached");
  assert.deepEqual(heads, [3, 7, 11, 13], "what was judged is held, and the next wake goes on from it");
  assert.deepEqual(srv.asked.map((a) => a.after), [null, 3, 7, 11]);
});

test("an eviction mid-read: the page out is lost, nothing held is dropped, the next life resumes, never verified early", async () => {
  const frames = longLog(10);
  const st = memArea();
  const srv = server({ [V]: frames });
  const records = { [V]: recordOf(frames) };
  assert.equal((await refreshSharedLogs(wake(st.area, srv.fetchPage, records))).get(V)!.kind, "withheld");
  const before = structuredClone(st.backing.get(vaultLogRecordName(ORIGIN, ME, V)));
  // The worker stops while the second page is out: its run never ends.
  srv.stall.at = srv.asked.length + 1;
  void refreshSharedLogs(wake(st.area, srv.fetchPage, records));
  await new Promise((r) => setImmediate(r));
  assert.deepEqual(st.backing.get(vaultLogRecordName(ORIGIN, ME, V)), before, "the record as it was: head, hashes and places");
  // The worker stops while the third read's record is being written: that page is lost, the held one stays.
  srv.stall.at = null;
  st.hold.set = new Promise<void>(() => {});
  void refreshSharedLogs(wake(st.area, srv.fetchPage, records));
  for (let i = 0; i < 5; i++) await new Promise((r) => setImmediate(r));
  assert.deepEqual(st.backing.get(vaultLogRecordName(ORIGIN, ME, V)), before, "a write cut off leaves the record as it was");
  st.hold.set = null;
  // A new life goes on from the held head.
  const from = srv.asked.length;
  const kinds: string[] = [];
  for (let n = 0; n < 3; n++) kinds.push((await refreshSharedLogs(wake(st.area, srv.fetchPage, records))).get(V)!.kind);
  assert.equal(srv.asked[from]!.after, 3, "resumes after the held head");
  assert.deepEqual(kinds, ["withheld", "withheld", "verified"]);
  assert.equal(held(st.backing)!.hashes.length, frames.length, "every seq's hash held");
});

test("the personal vault's log is never asked for", async () => {
  const frames = longLog(0);
  const st = memArea();
  const srv = server({ [V]: frames, [PERSONAL]: frames });
  await refreshSharedLogs(wake(st.area, srv.fetchPage, { [PERSONAL]: recordOf(frames), [V]: recordOf(frames) }));
  assert.deepEqual([...new Set(srv.asked.map((a) => a.vaultId))], [V]);
  assert.equal(st.backing.has(vaultLogRecordName(ORIGIN, ME, PERSONAL)), false);
});

test("locked: no page is asked; a lock between two vaults stops the second", async () => {
  const frames = longLog(0);
  const st = memArea();
  const srv = server({ [V]: frames, [OTHER_V]: frames });
  const records = { [V]: recordOf(frames), [OTHER_V]: recordOf(frames) };
  await refreshSharedLogs(wake(st.area, srv.fetchPage, records, () => false));
  assert.deepEqual(srv.asked, [], "locked: nothing asked");
  let open = true;
  await refreshSharedLogs(
    wake(
      st.area,
      async (vaultId, after) => {
        const body = await srv.fetchPage(vaultId, after);
        open = false; // locked while the first page was out
        return body;
      },
      records,
      () => open,
    ),
  );
  assert.equal(srv.asked.length, 1, "the second vault is not asked after the lock");
});

test("two shared vaults: one at a time, never in parallel, and two runs at once are one run", async () => {
  const frames = longLog(10);
  const st = memArea();
  const srv = server({ [V]: frames, [OTHER_V]: frames });
  const records = { [V]: recordOf(frames), [OTHER_V]: recordOf(frames) };
  const run = oneRunAtATime();
  await Promise.all([run(wake(st.area, srv.fetchPage, records)), run(wake(st.area, srv.fetchPage, records))]);
  assert.equal(srv.out.most, 1, "never two pages out at once");
  assert.deepEqual(
    srv.asked.map((a) => a.vaultId),
    [OTHER_V, V].sort(),
    "each vault once, in turn",
  );
  await run(wake(st.area, srv.fetchPage, records));
  assert.equal(srv.asked.length, 4, "a later wake runs again");
  assert.equal(srv.out.most, 1);
});

test("a store that refuses: no page is asked, the standing is unavailable, and the store is asked once per vault per wake", async () => {
  const frames = longLog(0);
  const st = memArea();
  st.fail.get = true;
  const srv = server({ [V]: frames, [OTHER_V]: frames });
  const records = { [V]: recordOf(frames), [OTHER_V]: recordOf(frames) };
  const out = await refreshSharedLogs(wake(st.area, srv.fetchPage, records));
  assert.deepEqual(srv.asked, []);
  assert.deepEqual([...out.values()].map((s) => s.kind), ["unavailable", "unavailable"]);
  assert.equal(st.calls.get, 2, "one read per vault, no retry");
  assert.equal(st.calls.set, 0);
});

test("a store whose writes fail: the page read is not asked again in this wake", async () => {
  const frames = longLog(10);
  const st = memArea();
  st.fail.set = true;
  const srv = server({ [V]: frames });
  const out = await refreshSharedLogs(wake(st.area, srv.fetchPage, { [V]: recordOf(frames) }));
  assert.equal(out.get(V)!.kind, "unavailable");
  assert.equal(srv.asked.length, 1, "one page, no retry");
});

test("thirty shared vaults: one wake asks at most the total, and every vault is reached within three wakes, in turn", async () => {
  const total = (wakeModule as Record<string, unknown>).LOG_WAKE_TOTAL_PAGES;
  assert.equal(total, 10, "ten pages per wake, at most 5,000 entries");
  const ids = Array.from({ length: 30 }, (_, i) => `c0c0c0c0-0000-4000-8000-${String(i).padStart(12, "0")}`);
  const st = memArea();
  const srv = server({}); // no page comes: each vault is asked once and stays unreachable
  const records = Object.fromEntries([[PERSONAL, recordOf(LIFE)], ...ids.map((id) => [id, recordOf(LIFE)])]);
  const reached = new Set<string>();
  const perWake: string[][] = [];
  for (let n = 0; n < 4; n++) {
    const before = srv.asked.length;
    await refreshSharedLogs(wake(st.area, srv.fetchPage, records));
    const asked = srv.asked.slice(before).map((a) => a.vaultId);
    assert.ok(asked.length <= 10, `wake ${n + 1}: within the total (${asked.length})`);
    assert.equal(new Set(asked).size, asked.length, "a vault once per wake");
    perWake.push(asked);
    for (const id of asked) reached.add(id);
    if (n === 2) assert.equal(reached.size, 30, "every vault reached within three wakes");
  }
  assert.ok(!reached.has(PERSONAL));
  assert.deepEqual(perWake[3], perWake[0], "the fourth wake starts the round again");
});

test("the records of one account at one server, by name: another account's and another server's are not among them", () => {
  const other = user("carol");
  const names = [
    vaultLogRecordName(ORIGIN, ME, V),
    vaultLogRecordName(ORIGIN, ME, OTHER_V),
    vaultLogRecordName(ORIGIN, other, V),
    vaultLogRecordName("fedcba9876543210", ME, V),
    `ns.${ORIGIN}.accountStateMemory:${ME}`,
  ];
  assert.deepEqual(vaultLogRecordsOf(names, ORIGIN, ME), names.slice(0, 2));
});

// ---- A page that never comes, through the extension's own road (AndvariApi.logPageBody), is ended by its limit ----

/** [p], or a failure once [ms] pass without it settling: the test's own bound (its timer also keeps the run alive). */
async function within<T>(ms: number, p: Promise<T>): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      p,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`still waiting after ${ms} ms`)), ms);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

/** Runs [f] with [srv] served over fetch to a client whose log page limit is [ms]; [f] gets the client's page road. */
async function throughApi<T>(srv: ReturnType<typeof server>, ms: number, f: (fetchPage: SharedLogWake["fetchPage"]) => Promise<T>): Promise<T> {
  const api = new AndvariApi("https://s.test", "1.2.3");
  api.setTokens("a1", "r1");
  api.logPageTimeoutMs = ms;
  const realFetch = globalThis.fetch;
  globalThis.fetch = (async (url: string) => {
    const m = /\/api\/v1\/vaults\/([0-9a-f-]{36})\/log(?:\?after=(\d+))?$/.exec(url)!;
    const body = await srv.fetchPage(m[1]!, m[2] === undefined ? null : Number(m[2]));
    return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
  }) as unknown as typeof fetch;
  try {
    return await f((vaultId, after) => api.logPageBody(vaultId, after));
  } finally {
    globalThis.fetch = realFetch;
  }
}

test("a page that never comes ends its run: that vault is unreachable and stays waiting, the next vault is read, and the next run is fresh", async () => {
  const frames = longLog(10);
  const st = memArea();
  const srv = server({ [V]: frames, [OTHER_V]: frames });
  const records = { [V]: recordOf(frames), [OTHER_V]: recordOf(frames) };
  const [first, second] = [V, OTHER_V].sort() as [string, string];
  const run = oneRunAtATime();
  const completed: string[] = [];
  let stamps = 0;
  const reads = { begin: () => ++stamps, completed: (vaultId: string) => void completed.push(vaultId) };
  await throughApi(srv, 50, async (fetchPage) => {
    const w: SharedLogWake = { ...wake(st.area, fetchPage, records), reads };
    await within(2000, run(w));
    const before = structuredClone(st.backing.get(vaultLogRecordName(ORIGIN, ME, first)));
    // The first vault's next page never comes.
    srv.stall.at = srv.asked.length + 1;
    const out = await within(2000, run(w));
    assert.equal(out.get(first)!.kind, "unreachable");
    assert.deepEqual(st.backing.get(vaultLogRecordName(ORIGIN, ME, first)), before, "its record as it was");
    assert.ok(out.has(second) && srv.asked.at(-1)!.vaultId === second, "the next vault was read");
    assert.ok(!completed.includes(first), "a read cut off by the limit never ends a wait");
    srv.stall.at = null;
    const from = srv.asked.length;
    await within(2000, run(w));
    assert.equal(srv.asked.length - from, 2, "a later run runs again, not the stalled one");
    assert.equal(srv.asked.find((a, i) => i >= from && a.vaultId === first)!.after, 3, "it goes on from the held head");
  });
});

test("a trip after good pages of one read drops the whole read: unreachable, none of its pages held or counted", async () => {
  const frames = longLog(10); // 14 entries, 4 to a page: four pages
  const st = memArea();
  const srv = server({ [V]: frames });
  const ids = { originKey: ORIGIN, userId: ME, vaultId: V };
  await throughApi(srv, 50, async (fetchPage) => {
    srv.stall.at = 3; // two good pages, then one that never comes
    const standing = await within(2000, refreshHeldLog(st.area, ids, recordOf(frames), (after) => fetchPage(V, after), 10));
    assert.equal(standing.kind, "unreachable");
    assert.equal(srv.asked.length, 3);
    // Only the place the account's record gave is held, as for any read that could not be fetched: nothing it served.
    const raw = st.backing.get(vaultLogRecordName(ORIGIN, ME, V));
    assert.equal(held(st.backing), null, "nothing of the read is held as verified");
    const kept = decodeUnverifiedMark(raw, ids)!;
    assert.deepEqual(kept.hashes, []);
    assert.deepEqual(kept.places, [{ seq: 0, hash: recordOf(frames).hash }], "no head the read was served is held");
    srv.stall.at = null;
    const again = await within(2000, refreshHeldLog(st.area, ids, recordOf(frames), (after) => fetchPage(V, after), 10));
    assert.equal(again.kind, "verified", "a whole later read verifies from the genesis on its own");
    assert.equal(srv.asked[3]!.after, null);
  });
});
