// Reading a shared vault's log as served, and judging it in memory: the strict page reader, the page loop and its
// cap, the sync row's head hint, and the judge's answers against what this client holds. Chains and rows are the
// spec's vaultlog.json (graded by name where a row fits); pages are built here around those frames.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterEach, test } from "node:test";
import { AndvariApi } from "./api.ts";
import { b64Strict, frameHash } from "./statement.ts";
import { NONE_HELD } from "./vaultlogchain.ts";
import {
  decodeLogPage,
  FRESH,
  holdOf,
  judgeServedLog,
  LOG_MAX_PAGES,
  LOG_PAGE_MAX_ENTRIES,
  LogReadRefused,
  logPagePath,
  readLogHeadHint,
  readServedLog,
  type Hold,
  type LogReading,
  type ServedLog,
} from "./vaultlogread.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));
const V: string = v.vaultId;
const OTHER_V: string = v.otherVaultId;
const user = (n: string): string => v.accounts[n].userId;

type ChainEntry = { frameB64: string; hash: string };
const chain = (name: string): ChainEntry[] => v.chains.find((c: { name: string }) => c.name === name).entries;
const LIFE = chain("lifecycle").map((e) => e.frameB64);
const DELETED = chain("deleted").map((e) => e.frameB64);
const reject = (name: string): string => v.reject.find((r: { name: string }) => r.name === name).frameB64;
const hashOf = (b64: string): string => frameHash(b64Strict(b64)!);
/** A frame that is valid base64url but no log entry (three zero bytes): the reader keeps it, the judge fails at it. */
const JUNK = "AAAA";

type Body = Record<string, unknown>;
const headAt = (frames: string[]): Body =>
  frames.length === 0 ? { seq: 0, hash: hashOf(LIFE[0]!), at: 1 } : { seq: frames.length - 1, hash: hashOf(frames[frames.length - 1]!), at: 1 };

/** A server that pages `frames` (seq i at index i) `per` to a page, with `extra` fields on every page. */
function pager(frames: string[], per: number, extra: Body = {}): (after: number | null) => Promise<unknown> {
  return async (after) => {
    const from = after === null ? 0 : after + 1;
    return { entries: frames.slice(from, from + per), head: headAt(frames), ...extra };
  };
}
const serve = (frames: string[], per = 4, extra: Body = {}): Promise<ServedLog> => readServedLog(V, null, pager(frames, per, extra));

const refused = async (p: Promise<unknown> | (() => unknown), why: string): Promise<void> => {
  const run = typeof p === "function" ? Promise.resolve().then(p) : p;
  await assert.rejects(run, (e: unknown) => e instanceof LogReadRefused, why);
};

/** The hold a verified read of `frames` leaves (what a client that verified them holds next). */
async function holdAfter(frames: string[]): Promise<Hold> {
  const r = judgeServedLog(V, user("bob"), FRESH, await serve(frames));
  assert.ok(r.kind === "verified" || r.kind === "removed", `the first ${frames.length} entries verify (${r.kind})`);
  return r.hold;
}

// ---- the page as served ----

test("a page as the web reads it decodes: frames in order, the head, purged and deleted absent or null", () => {
  const p = decodeLogPage({ entries: LIFE.slice(0, 3), head: headAt(LIFE.slice(0, 3)) }, V, null);
  assert.equal(p.entries.length, 3);
  assert.deepEqual(p.entries[2], b64Strict(LIFE[2]!));
  assert.deepEqual(p.head, { seq: 2, hash: hashOf(LIFE[2]!), at: 1 });
  assert.equal(p.purged, null);
  assert.equal(p.deleted, null);
  const q = decodeLogPage({ entries: LIFE.slice(3, 5), head: headAt(LIFE), purged: { purgedAt: 9 }, deleted: { deletedAt: 3, purgeAt: 4 } }, V, 2);
  assert.deepEqual(q.purged, { purgedAt: 9 });
  assert.deepEqual(q.deleted, { deletedAt: 3, purgeAt: 4 });
  assert.equal(decodeLogPage({ entries: [], head: headAt(LIFE), purged: null, deleted: null }, V, 12).entries.length, 0);
});

test("a page with a missing field, or a known field of the wrong type, is refused, never repaired", async () => {
  const head = headAt(LIFE.slice(0, 1));
  const entries = LIFE.slice(0, 1);
  const bad: [string, unknown][] = [
    ["no entries", { head }],
    ["no head", { entries }],
    ["entries not a list", { entries: LIFE[0], head }],
    ["an entry not a text", { entries: [7], head }],
    ["an entry with padding", { entries: [LIFE[0] + "="], head }],
    ["an entry in standard base64", { entries: [LIFE[0]!.replace(/-/g, "+")], head }],
    ["an entry over 1,500 characters", { entries: ["A".repeat(1504)], head }],
    ["a head without at", { entries, head: { seq: 0, hash: hashOf(LIFE[0]!) } }],
    ["a head hash in upper case", { entries, head: { ...head, hash: hashOf(LIFE[0]!).toUpperCase() } }],
    ["a head seq that is no whole number", { entries, head: { ...head, seq: 0.5 } }],
    ["a negative head seq", { entries, head: { ...head, seq: -1 } }],
    ["a head seq as text", { entries, head: { ...head, seq: "0" } }],
    ["purged without purgedAt", { entries, head, purged: { by: 2 } }],
    ["purged of the wrong type", { entries, head, purged: 5 }],
    ["purgedAt as text", { entries, head, purged: { purgedAt: "1" } }],
    ["deleted of the wrong type", { entries, head, deleted: "soon" }],
    ["deleted without purgeAt", { entries, head, deleted: { deletedAt: 5 } }],
    ["deleted with its grace ending before it began", { entries, head, deleted: { deletedAt: 5, purgeAt: 4 } }],
    ["a list for a body", [entries]],
    ["no body", null],
  ];
  for (const [why, body] of bad) await refused(() => decodeLogPage(body, V, null), why);
});

test("an unknown field on the page, the head, purged or deleted is ignored, and the verdict is unchanged", async () => {
  const plain = decodeLogPage({ entries: LIFE.slice(0, 3), head: headAt(LIFE.slice(0, 3)), purged: { purgedAt: 9 }, deleted: { deletedAt: 3, purgeAt: 4 } }, V, null);
  const more = decodeLogPage(
    { entries: LIFE.slice(0, 3), head: { ...headAt(LIFE.slice(0, 3)), extra: 1 }, purged: { purgedAt: 9, by: 2 }, deleted: { deletedAt: 3, purgeAt: 4, note: "x" }, more: [1] },
    V,
    null,
  );
  assert.deepEqual(more, plain, "the unknown fields are dropped");
  const unknownEverywhere: Body = { more: { a: 1 } };
  const withFields = judgeServedLog(V, user("bob"), FRESH, await readServedLog(V, null, async (after) => {
    const body = (await pager(LIFE, 4)(after)) as Body;
    return { ...body, ...unknownEverywhere, head: { ...(body.head as Body), extra: true } };
  }));
  const without = judgeServedLog(V, user("bob"), FRESH, await serve(LIFE));
  assert.equal(withFields.kind, without.kind);
  assert.deepEqual(withFields.kind === "verified" && withFields.state, without.kind === "verified" && without.state);
});

test("a page head whose hash differs from the entry at head.seq in that page is refused", async () => {
  const frames = LIFE.slice(0, 3);
  await refused(() => decodeLogPage({ entries: frames, head: { seq: 2, hash: hashOf(LIFE[1]!), at: 1 } }, V, null), "the last entry is the head");
  await refused(() => decodeLogPage({ entries: frames, head: { seq: 1, hash: hashOf(LIFE[2]!), at: 1 } }, V, null).entries, "an entry above the head, or the head inside the page");
  await refused(() => decodeLogPage({ entries: LIFE.slice(2, 4), head: { seq: 3, hash: hashOf(LIFE[2]!), at: 1 } }, V, 1), "from a cursor");
  // Through the reader: a server that names another head hash than its own entry.
  await refused(readServedLog(V, null, async (after) => ({ ...((await pager(frames, 4)(after)) as Body), head: { seq: 2, hash: "ab".repeat(32), at: 1 } })), "the reader");
  // The head beyond the page is not in hand, and is not compared here.
  assert.equal(decodeLogPage({ entries: frames, head: { seq: 9, hash: "ab".repeat(32), at: 1 } }, V, null).entries.length, 3);
});

test("a page of more than 500 entries is refused, not cut", async () => {
  assert.equal(LOG_PAGE_MAX_ENTRIES, 500);
  const many = Array.from({ length: 501 }, () => JUNK);
  await refused(() => decodeLogPage({ entries: many, head: { seq: 600, hash: hashOf(LIFE[0]!), at: 1 } }, V, null), "501 entries");
  assert.equal(decodeLogPage({ entries: many.slice(1), head: { seq: 600, hash: hashOf(LIFE[0]!), at: 1 } }, V, null).entries.length, 500);
});

test("a page that does not go on from the cursor is refused: a repeat, a gap, a start past the genesis, a swap", async () => {
  const head = headAt(LIFE);
  await refused(() => decodeLogPage({ entries: LIFE.slice(2, 4), head }, V, 2), "seq 2 again after 2 (a repeated page)");
  await refused(() => decodeLogPage({ entries: LIFE.slice(1, 3), head }, V, 2), "seq 1 after 2 (the cursor going back)");
  await refused(() => decodeLogPage({ entries: LIFE.slice(4, 6), head }, V, 2), "seq 4 after 2 (a gap)");
  await refused(() => decodeLogPage({ entries: LIFE.slice(1, 3), head }, V, null), "a first page that starts at seq 1");
  await refused(() => decodeLogPage({ entries: [LIFE[3], LIFE[4], LIFE[6], LIFE[5]], head }, V, 2), "entries out of order");
  await refused(() => decodeLogPage({ entries: LIFE.slice(0, 4), head: headAt(LIFE.slice(0, 3)) }, V, null), "an entry above the page's own head");
});

test("an entry of another vault than the one asked for is refused at the page", async () => {
  // The row's genesis names the spec's first vault; asked as the other vault's log, it is another vault's genesis.
  await refused(() => decodeLogPage({ entries: [reject("wrong-vault-genesis")], head: headAt(LIFE) }, OTHER_V, null), "another vault's genesis");
  await refused(() => decodeLogPage({ entries: [reject("wrong-vault")], head: headAt(LIFE) }, V, 2), "another vault's entry at seq 3");
  // The same page asked for as the other vault's is refused too: it holds this vault's entries.
  await refused(() => decodeLogPage({ entries: LIFE.slice(0, 2), head: headAt(LIFE) }, OTHER_V, null), "this vault's entries asked as the other's");
});

test("the loop pages from the cursor to the served head, and a page that repeats or a head that goes back is refused", async () => {
  const all = await serve(LIFE, 4);
  assert.equal(all.after, null);
  assert.equal(all.pages.length, 4);
  assert.equal(all.pages.flatMap((p) => p.entries).length, 13);
  const later = await readServedLog(V, 8, pager(LIFE, 4));
  assert.equal(later.pages.flatMap((p) => p.entries).length, 4);
  // The server ignores the cursor and serves its first page again.
  await refused(readServedLog(V, null, async () => ({ entries: LIFE.slice(0, 4), head: headAt(LIFE) })), "the same page twice");
  // The served head goes back between two pages.
  let n = 0;
  await refused(
    readServedLog(V, null, async (after) => {
      n++;
      const from = after === null ? 0 : after + 1;
      return { entries: LIFE.slice(from, from + 4), head: n === 1 ? headAt(LIFE) : headAt(LIFE.slice(0, 10)) };
    }),
    "a head lower than the page before's",
  );
});

test("a log longer than 64 pages is refused, never cut; exactly 64 pages to the head is read", async () => {
  assert.equal(LOG_MAX_PAGES, 64);
  // The head names the junk frame's own hash: a page's head is compared with the entry at its seq when that is in hand.
  const read = await readServedLog(V, null, async () => ({ entries: [JUNK], head: { seq: 63, hash: hashOf(JUNK), at: 1 } }));
  assert.equal(read.pages.length, 64);
  let calls = 0;
  await refused(
    readServedLog(V, null, async () => {
      calls++;
      assert.ok(calls <= LOG_MAX_PAGES, "the loop stops at its cap");
      return { entries: [JUNK], head: { seq: 64, hash: hashOf(JUNK), at: 1 } };
    }),
    "65 entries one to a page",
  );
  assert.equal(calls, LOG_MAX_PAGES);
});

// ---- the route ----

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

test("logPage asks GET /api/v1/vaults/{id}/log with the cursor, and refuses a bad vault id or cursor before sending", async () => {
  const urls: string[] = [];
  globalThis.fetch = (async (url: string, init: { method: string }) => {
    urls.push(`${init.method} ${url}`);
    return { ok: true, status: 200, statusText: "OK", json: async () => ({ entries: LIFE.slice(3, 5), head: headAt(LIFE) }) } as unknown as Response;
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.0.0");
  api.setTokens("a1", "r1");
  const p = await api.logPage(V, 2);
  assert.equal(p.entries.length, 2);
  assert.deepEqual(urls, [`GET https://x/api/v1/vaults/${V}/log?after=2`]);
  assert.equal(logPagePath(V, null), `/api/v1/vaults/${V}/log`);
  for (const [id, after] of [["../account", null], [V.toUpperCase(), null], [V, -1], [V, 1.5], [V, Number.MAX_SAFE_INTEGER + 1]] as const) {
    await refused(api.logPage(id, after), `${id} after ${after}`);
  }
  assert.equal(urls.length, 1, "nothing was sent for a bad id or cursor");
});

test("fullLog pages through the route and refuses the same page served for every cursor", async () => {
  globalThis.fetch = (async (url: string) => {
    const m = /after=(\d+)/.exec(url);
    const from = m === null ? 0 : Number(m[1]) + 1;
    return { ok: true, status: 200, statusText: "OK", json: async () => ({ entries: LIFE.slice(from, from + 5), head: headAt(LIFE) }) } as unknown as Response;
  }) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.0.0");
  api.setTokens("a1", "r1");
  const read = await api.fullLog(V, null);
  assert.equal(read.pages.flatMap((p) => p.entries).length, 13);
  globalThis.fetch = (async () =>
    ({ ok: true, status: 200, statusText: "OK", json: async () => ({ entries: LIFE.slice(0, 5), head: headAt(LIFE) }) }) as unknown as Response) as unknown as typeof fetch;
  await refused(api.fullLog(V, null), "the first page again for the cursor 4");
});

// ---- the sync row's head hint ----

test("a sync row's logHead is decoded as a hint: well formed it is kept, malformed it is null, absent it stays absent", async () => {
  const good = { seq: 12, hash: hashOf(LIFE[12]!) };
  assert.deepEqual(readLogHeadHint(good), good);
  for (const bad of [{ seq: -1, hash: good.hash }, { seq: 1, hash: good.hash.toUpperCase() }, { seq: 1 }, "12", null, { ...good, at: 1 }]) assert.equal(readLogHeadHint(bad), null);
  globalThis.fetch = (async () =>
    ({
      ok: true,
      status: 200,
      statusText: "OK",
      json: async () => ({
        rev: 1,
        grants: [],
        items: [],
        vaults: [
          { vaultId: V, type: "shared", logHead: good },
          { vaultId: OTHER_V, type: "shared", logHead: { seq: "x" } },
          { vaultId: user("alice"), type: "personal" },
        ],
      }),
    }) as unknown as Response) as unknown as typeof fetch;
  const api = new AndvariApi("https://x", "1.0.0");
  api.setTokens("a1", "r1");
  const s = await api.sync(0);
  assert.deepEqual(s.vaults[0]!.logHead, good);
  assert.equal(s.vaults[1]!.logHead, null);
  assert.equal("logHead" in s.vaults[2]!, false);
});

// ---- what the caller holds ----

test("the hold is required: NONE_HELD, a fresh hold that carries hashes, a copied hold or none at all throws", async () => {
  const served = await serve(LIFE.slice(0, 3));
  const held = await holdAfter(LIFE.slice(0, 3));
  const me = user("bob");
  assert.throws(() => judgeServedLog(V, me, NONE_HELD as unknown as Hold, served), "NONE_HELD is no hold");
  assert.throws(() => judgeServedLog(V, me, { kind: "fresh", hashes: new Map([[0, hashOf(LIFE[0]!)]]) } as unknown as Hold, served), "a fresh hold with hashes");
  assert.throws(() => judgeServedLog(V, me, { ...held } as Hold, served), "a copy of a hold is not one this module made");
  assert.throws(() => judgeServedLog(V, me, undefined as unknown as Hold, served), "no hold");
  assert.throws(() => judgeServedLog(V, me, { ...FRESH } as Hold, served), "a copy of FRESH");
  assert.equal(Object.isFrozen(FRESH), true);
});

test("holdOf refuses a hold that disagrees with itself", () => {
  const h0 = hashOf(LIFE[0]!);
  const h2 = hashOf(LIFE[2]!);
  assert.throws(() => holdOf({ seq: 2, hash: h2 }, h0, [[0, h0], [2, h0]]), "another hash at the head");
  assert.throws(() => holdOf({ seq: 2, hash: h2 }, h2, [[0, h0], [2, h2]]), "a genesis hash other than seq 0's");
  assert.throws(() => holdOf({ seq: 2, hash: h2 }, h0, [[0, h0], [2, h2], [5, h2]]), "a hash above the head");
  assert.throws(() => holdOf({ seq: 2, hash: h2.toUpperCase() }, h0, [[0, h0]]), "a head hash in upper case");
  assert.throws(() => holdOf({ seq: -1, hash: h2 }, h0, []), "a negative head");
  const ok = holdOf({ seq: 2, hash: h2 }, h0, [[1, hashOf(LIFE[1]!)]]);
  assert.equal(ok.kind, "held");
  assert.equal(Object.isFrozen(ok), true);
});

// ---- the judge: graded rows ----

const holdFromSeen = (seen: { seq: number; hash: string }[]): Hold => {
  const top = seen.reduce((a, b) => (b.seq > a.seq ? b : a));
  return holdOf(top, seen.find((s) => s.seq === 0)!.hash, seen.map((s) => [s.seq, s.hash] as [number, string]));
};

test("graded: every fork row of vaultlog.json reads as the web's status (ok verified, fork frozen, else failed)", async () => {
  for (const row of v.forks as { name: string; seen: { seq: number; hash: string }[]; frames: string[]; expect: { verdict: string; failedAt?: number } }[]) {
    const r = judgeServedLog(V, user("bob"), holdFromSeen(row.seen), await serve(row.frames, 2));
    if (row.expect.verdict === "ok") {
      assert.equal(r.kind, "verified", row.name);
      assert.equal(r.kind === "verified" && r.state.head.seq, row.frames.length - 1, row.name);
    } else if (row.expect.verdict === "fork") {
      assert.deepEqual([r.kind, r.kind === "frozen" && r.atSeq], ["frozen", row.expect.failedAt], row.name);
    } else {
      assert.deepEqual([r.kind, r.kind === "failed" && r.verdict, r.kind === "failed" && r.atSeq], ["failed", row.expect.verdict, row.expect.failedAt], row.name);
    }
  }
});

test("graded: every checkpoint row of vaultlog.json reads as the web's status (ok verified, withheld, fork frozen)", async () => {
  const genesis = hashOf(LIFE[0]!);
  for (const row of v.checkpoints as { name: string; held: { seq: number; hash: string }; frames: string[]; expect: { verdict: string } }[]) {
    const held = holdOf(row.held, genesis, [[row.held.seq, row.held.hash]]);
    const r = judgeServedLog(V, user("bob"), held, await serve(row.frames, 3));
    const want = { ok: "verified", withheld: "withheld", fork: "frozen" }[row.expect.verdict];
    assert.equal(r.kind, want, row.name);
    if (r.kind !== "verified") assert.equal(r.hold, held, `${row.name}: the hold is never lowered`);
  }
});

// ---- the judge: hostile and plain cases ----

test("a fresh read of the whole log verifies and hands back a hold of every seq's hash", async () => {
  const r = judgeServedLog(V, user("bob"), FRESH, await serve(LIFE));
  assert.equal(r.kind, "verified");
  if (r.kind !== "verified") return;
  assert.equal(r.state.head.seq, 12);
  assert.equal(r.servedSeq, 12);
  assert.equal(r.hold.kind, "held");
  if (r.hold.kind !== "held") return;
  assert.deepEqual(r.hold.head, { seq: 12, hash: hashOf(LIFE[12]!) });
  assert.equal(r.hold.genesisHash, hashOf(LIFE[0]!));
  assert.deepEqual([...r.hold.hashes.entries()].sort((a, b) => a[0] - b[0]), LIFE.map((f, i) => [i, hashOf(f)]));
  // Read again with what it handed back: the same answer.
  assert.equal(judgeServedLog(V, user("bob"), r.hold, await serve(LIFE)).kind, "verified");
});

test("a held head, then a served chain shorter than it, is withheld and never verified", async () => {
  const held = await holdAfter(LIFE.slice(0, 9));
  for (const n of [8, 5, 1]) {
    const r = judgeServedLog(V, user("bob"), held, await serve(LIFE.slice(0, n)));
    assert.deepEqual([r.kind, r.kind === "withheld" && r.servedSeq], ["withheld", n - 1], `served ${n} of 9 held`);
    assert.equal(r.hold, held, "the hold stays");
  }
  const none = judgeServedLog(V, user("bob"), held, await serve([]));
  assert.equal(none.kind, "withheld", "nothing served");
});

test("a served chain that forks below the held head is frozen at the fork, never a reset to the served chain", async () => {
  const held = await holdAfter(LIFE.slice(0, 6));
  const row = v.forks.find((f: { name: string }) => f.name === "fork-stops-the-replay");
  const r = judgeServedLog(V, user("bob"), held, await serve(row.frames));
  assert.deepEqual([r.kind, r.kind === "frozen" && r.atSeq], ["frozen", 2]);
  assert.equal(r.hold, held);
  // Another genesis against the held one: frozen at 0.
  const other = v.forks.find((f: { name: string }) => f.name === "different-genesis");
  const g = judgeServedLog(V, user("bob"), held, await serve(other.frames));
  assert.deepEqual([g.kind, g.kind === "frozen" && g.atSeq], ["frozen", 0]);
});

test("an entry that does not verify is failed at its seq, and the hold stays", async () => {
  const held = await holdAfter(LIFE.slice(0, 3));
  const r = judgeServedLog(V, user("bob"), held, await serve([...LIFE.slice(0, 5), JUNK]));
  assert.equal(r.kind, "failed");
  if (r.kind !== "failed") return;
  assert.equal(r.atSeq, 5);
  assert.equal(r.hold, held);
  assert.equal(r.state?.head.seq, 4);
});

test("a lying logHead hint, higher, lower or another vault's, leaves the verdict as it is", async () => {
  const held = await holdAfter(LIFE.slice(0, 6));
  const served = await serve(LIFE.slice(0, 9));
  const plain = judgeServedLog(V, user("bob"), held, served);
  assert.equal(plain.kind, "verified");
  assert.equal(judgeServedLog.length, 4, "the judge takes no hint");
  const lies = [
    { seq: 400, hash: hashOf(LIFE[3]!) },
    { seq: 2, hash: hashOf(LIFE[2]!) },
    { seq: 8, hash: hashOf(reject("wrong-vault")) },
  ];
  for (const hint of lies) {
    assert.deepEqual(readLogHeadHint(hint), hint, "the hint decodes");
    const withHint = (judgeServedLog as unknown as (...a: unknown[]) => LogReading)(V, user("bob"), held, served, hint);
    assert.deepEqual(withHint, plain);
  }
  const shortRead = judgeServedLog(V, user("bob"), held, await serve(LIFE.slice(0, 4)));
  for (const hint of lies) assert.deepEqual((judgeServedLog as unknown as (...a: unknown[]) => LogReading)(V, user("bob"), held, await serve(LIFE.slice(0, 4)), hint), shortRead);
});

test("purged: a verified delete at the served head with the server's purge; without the delete the purge is not believed", async () => {
  const me = user("alice");
  const r = judgeServedLog(V, me, FRESH, await serve(DELETED.slice(0, 5), 2, { purged: { purgedAt: 77 } }));
  assert.deepEqual([r.kind, r.kind === "purged" && r.purgedAt], ["purged", 77]);
  const restored = judgeServedLog(V, me, FRESH, await serve(DELETED.slice(0, 7), 2, { purged: { purgedAt: 77 } }));
  assert.equal(restored.kind, "verified");
});

test("removed: a verified log whose members no longer name this account", async () => {
  const r = judgeServedLog(V, user("alice"), FRESH, await serve(LIFE));
  assert.equal(r.kind, "removed");
  assert.equal(judgeServedLog(V, user("bob"), FRESH, await serve(LIFE)).kind, "verified");
});

test("unknown: a fresh hold and nothing served; the judge reads only a log served from its genesis", async () => {
  assert.equal(judgeServedLog(V, user("bob"), FRESH, await serve([])).kind, "unknown");
  const later = await readServedLog(V, 8, pager(LIFE, 4));
  assert.throws(() => judgeServedLog(V, user("bob"), FRESH, later), "a read after a cursor needs a stored state");
});

test("a served log the reader did not read, or read for another vault, is refused by the judge", async () => {
  const served = await serve(LIFE.slice(0, 3));
  assert.throws(() => judgeServedLog(OTHER_V, user("bob"), FRESH, served), "read for another vault");
  assert.throws(() => judgeServedLog(V, user("bob"), FRESH, { ...served }), "a copy, not the reader's");
  assert.throws(() => judgeServedLog(V, user("bob"), FRESH, { vaultId: V, after: null, pages: [] } as unknown as ServedLog), "built by hand");
});
