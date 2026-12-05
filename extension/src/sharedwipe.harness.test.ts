// A shared vault's key in the real worker: a first key waits for a complete read of the log begun after the accept was
// seen, and every road that drops a key buffer wipes its bytes first.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { originKeyFor } from "./serverurl.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const SITE = "https://shop.example";
const login = (name: string) => ({ type: "login", name, login: { username: name, password: `${name}-pw`, uris: [SITE] } });
type W = { popup(m: unknown): Promise<Record<string, unknown>>; alarm(n: string): Promise<void> };
type Acct = {
  userId: string;
  email: string;
  password: string;
  personalVaultId: string;
  grants: unknown[];
  vaultKeys: Map<string, Uint8Array>;
  state: { seq: number; accepted: Record<string, { decision: string }> };
  addSharedVault(o?: object): string;
  addItem(v: string, d: unknown): string;
};
const names = async (w: W): Promise<string[]> => ((await w.popup({ type: "allItems" })).items as { name: string }[]).map((i) => i.name).sort();
const LOG = /\/api\/v1\/vaults\/[0-9a-f-]{36}\/log/;

async function sharedWorld(decision = "accept") {
  let v = "";
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      v = acct.addSharedVault({ decision });
      acct.addItem(acct.personalVaultId, login("own"));
      acct.addItem(v, login("shared"));
    },
  });
  await settle(80);
  return { ...made, acct: made.acct as Acct, w: made.w as W, server: made.server as { origin: string; override: unknown }, v };
}

/** Records every Uint8Array that held [key]'s bytes when it was filled with zeros, while it runs. */
function wipesOf(key: Uint8Array) {
  const wiped: Uint8Array[] = [];
  const proto = Uint8Array.prototype as unknown as { fill: (this: Uint8Array, v: number, s?: number, e?: number) => Uint8Array };
  const fill = proto.fill;
  proto.fill = function (this: Uint8Array, v: number, s?: number, e?: number) {
    if (v === 0 && this.length === key.length && this.every((b, i) => b === key[i])) wiped.push(this);
    return fill.call(this, v, s, e);
  };
  return {
    wiped,
    stop: () => {
      proto.fill = fill;
    },
  };
}

test("a first key waits while this unlock's read of the log is refused, though a state verified before the accept is held, and opens after a complete read", async () => {
  const { server, acct, w } = await sharedWorld("decline");
  assert.deepEqual(await names(w), ["own"], "declined: nothing opens");
  // The account accepts on another device; this browser holds the log as verified from before that.
  acct.state.accepted[Object.keys(acct.state.accepted)[0]!]!.decision = "accept";
  acct.state.seq = 2;
  await w.popup({ type: "lock" });
  server.override = (_m: string, path: string) => (LOG.test(path) ? new Response("{}", { status: 404 }) : null);
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  await settle(80);
  assert.deepEqual(await names(w), ["own"], "no key while no read begun after the accept has completed");
  assert.equal((await w.popup({ type: "status" })).waitingGrants, 1, "the vault is shown as waiting");
  server.override = null;
  await w.alarm("resync");
  await settle(80);
  assert.deepEqual(await names(w), ["own", "shared"], "a complete read after the accept opens it");
  assert.equal((await w.popup({ type: "status" })).waitingGrants, 0);
});

test("a grant that vanished from a pull: its key's bytes are zero once it is dropped", async () => {
  const { acct, w, v } = await sharedWorld();
  assert.deepEqual(await names(w), ["own", "shared"]);
  const watch = wipesOf(acct.vaultKeys.get(v)!);
  try {
    acct.grants.length = 0;
    await w.alarm("resync");
    await settle(80);
  } finally {
    watch.stop();
  }
  assert.deepEqual(await names(w), ["own"]);
  assert.ok(watch.wiped.length >= 1, "the dropped key was wiped");
});

test("a restore stopped after its keys were judged leaves no judged key unwiped", async () => {
  const { world, server, acct, v } = await sharedWorld();
  const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, v);
  let release = (): void => {};
  const held = new Promise<void>((r) => {
    release = r;
  });
  const wd = world as unknown as { idbHold: unknown; start(): Promise<W> };
  let holding = false;
  wd.idbHold = (_db: string, op: string, key: unknown) => {
    if (op !== "get" || key !== name) return null;
    holding = true;
    return held;
  };
  const watch = wipesOf(acct.vaultKeys.get(v)!);
  try {
    const started = wd.start();
    // The new worker life loads its code first: wait, bounded, until its restore reads the vault's held log.
    for (let i = 0; i < 400 && !holding; i++) await new Promise((r) => setTimeout(r, 5));
    assert.ok(holding, "the restore is judging the snapshot's key");
    // The browser reports a new browser session while the restore judges: it installs nothing it read.
    const rt = (globalThis as unknown as { chrome: { runtime: { onStartup: { listeners: (() => void)[] } } } }).chrome.runtime;
    for (const l of rt.onStartup.listeners) l();
    wd.idbHold = null;
    release();
    const next = await started;
    await settle(40);
    assert.equal((await next.popup({ type: "status" })).unlocked, false, "nothing was restored");
  } finally {
    watch.stop();
  }
  assert.ok(watch.wiped.length >= 1, "the judged key was wiped");
});

test("a browser-start report drops the session: its personal and shared key buffers are zero", async () => {
  const { acct, w, v } = await sharedWorld();
  assert.deepEqual(await names(w), ["own", "shared"]);
  const own = acct.vaultKeys.get(acct.personalVaultId)!;
  const shared = acct.vaultKeys.get(v)!;
  const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
  // The session's own buffers, as a pull reads them to open the items: references kept past the report.
  const held: { own: Uint8Array[]; shared: Uint8Array[] } = { own: [], shared: [] };
  const proto = Map.prototype as unknown as { get: (this: Map<unknown, unknown>, k: unknown) => unknown };
  const get = proto.get;
  proto.get = function (this: Map<unknown, unknown>, k: unknown) {
    const r = get.call(this, k);
    if (r instanceof Uint8Array && same(r, own) && !held.own.includes(r)) held.own.push(r);
    if (r instanceof Uint8Array && same(r, shared) && !held.shared.includes(r)) held.shared.push(r);
    return r;
  };
  try {
    await w.alarm("resync");
    await settle(80);
  } finally {
    proto.get = get;
  }
  assert.ok(held.own.length >= 1 && held.shared.length >= 1, "both keys were read from the session");
  const rt = (globalThis as unknown as { chrome: { runtime: { onStartup: { listeners: (() => void)[] } } } }).chrome.runtime;
  for (const l of rt.onStartup.listeners) l();
  await settle(40);
  assert.equal((await w.popup({ type: "status" })).unlocked, false, "the session is gone");
  for (const b of [...held.own, ...held.shared]) assert.ok(b.every((x) => x === 0), "a dropped key buffer still holds its bytes");
});

const PIN = "Tq7#kw2pZ";
for (const road of ["password", "quick unlock"] as const) {
  test(`an unlock by ${road} stopped after its keys were built (a browser-start report mid-unlock): every key it built is zero`, async () => {
    const { acct, w, v, server } = await sharedWorld();
    assert.deepEqual(await names(w), ["own", "shared"]);
    const own = new Uint8Array(acct.vaultKeys.get(acct.personalVaultId)!);
    const shared = new Uint8Array(acct.vaultKeys.get(v)!);
    if (road === "quick unlock") assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
    await w.popup({ type: "lock" });
    // The quick road renews its pair first: the server answers the renewal.
    server.override = (m: string, path: string, body: { refreshToken?: string } | undefined) =>
      m === "POST" && path === "/api/v1/auth/refresh"
        ? new Response(JSON.stringify({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }), { status: 200, headers: { "content-type": "application/json" } })
        : null;
    const same = (a: unknown, b: Uint8Array) => a instanceof Uint8Array && a.length === b.length && a.every((x, i) => x === b[i]);
    // Each key buffer the unlock puts into a map; the first one it builds brings the report in at once.
    const caught: Uint8Array[] = [];
    const proto = Map.prototype as unknown as { set: (this: Map<unknown, unknown>, k: unknown, v: unknown) => unknown };
    const set = proto.set;
    proto.set = function (this: Map<unknown, unknown>, k: unknown, val: unknown) {
      if ((same(val, own) || same(val, shared)) && !caught.includes(val as Uint8Array)) {
        caught.push(val as Uint8Array);
        if (caught.length === 1) {
          const rt = (globalThis as unknown as { chrome: { runtime: { onStartup: { listeners: (() => void)[] } } } }).chrome.runtime;
          for (const l of rt.onStartup.listeners) l();
        }
      }
      return set.call(this, k, val);
    };
    let answer: Record<string, unknown>;
    try {
      answer = await w.popup(road === "password" ? { type: "unlock", email: acct.email, password: acct.password } : { type: "unlockWithPin", pin: PIN });
      await settle(80);
    } finally {
      proto.set = set;
    }
    assert.equal(answer.code, "aborted", "the unlock was stopped");
    assert.ok(caught.length >= 1, "the personal key was built");
    assert.equal((await w.popup({ type: "status" })).unlocked, false);
    const live = caught.filter((b) => b.some((x) => x !== 0)).length;
    assert.equal(live, 0, `${live} key buffer(s) of the stopped unlock still hold their bytes`);
  });
}

type MapProto = {
  set: (this: Map<unknown, unknown>, k: unknown, v: unknown) => unknown;
  get: (this: Map<unknown, unknown>, k: unknown) => unknown;
  has: (this: Map<unknown, unknown>, k: unknown) => boolean;
  keys: (this: Map<unknown, unknown>) => IterableIterator<unknown>;
};

/** While it runs: catches every buffer that [pick] takes from a Map.set made inside [maker], and throws once at the first
 *  read (get, has, keys) of a map that holds one, made inside [stage]. */
function throwAt(maker: string, pick: (v: unknown) => Uint8Array | null, stage: string) {
  const proto = Map.prototype as unknown as MapProto;
  const orig = { set: proto.set, get: proto.get, has: proto.has, keys: proto.keys };
  const caught: Uint8Array[] = [];
  const maps: Map<unknown, unknown>[] = [];
  let thrown = false;
  const inside = (name: string) => (new Error().stack ?? "").includes(name);
  proto.set = function (this: Map<unknown, unknown>, k: unknown, val: unknown) {
    const b = pick(val);
    if (b !== null && inside(maker)) {
      if (!caught.includes(b)) caught.push(b);
      if (!maps.includes(this)) maps.push(this);
    }
    return orig.set.call(this, k, val);
  };
  const trip = (m: Map<unknown, unknown>) => {
    if (!thrown && maps.includes(m) && inside(stage)) {
      thrown = true;
      throw new Error(`a fault injected in ${stage}`);
    }
  };
  proto.get = function (this: Map<unknown, unknown>, k: unknown) {
    trip(this);
    return orig.get.call(this, k);
  };
  proto.has = function (this: Map<unknown, unknown>, k: unknown) {
    trip(this);
    return orig.has.call(this, k);
  };
  proto.keys = function (this: Map<unknown, unknown>) {
    trip(this);
    return orig.keys.call(this);
  };
  return {
    caught,
    thrown: () => thrown,
    stop: () => Object.assign(proto, orig),
  };
}

const sameBytes = (a: unknown, b: Uint8Array) => a instanceof Uint8Array && a.length === b.length && a.every((x, i) => x === b[i]);

// Each place an unlock resumes after an await, from the personal key's build to the session's install: inside the build
// after the account state's read, in the homes' read and the items' opening, and in the install itself.
for (const road of ["password", "quick unlock"] as const) {
  for (const stage of ["buildUnlockKeys", "homeAndDecrypt", "itemsUnderHeldKeys"]) {
    test(`an unlock by ${road} that throws in ${stage}, after its keys were built: every key it built is zero`, async () => {
      const { acct, w, v, server } = await sharedWorld();
      assert.deepEqual(await names(w), ["own", "shared"]);
      const own = new Uint8Array(acct.vaultKeys.get(acct.personalVaultId)!);
      const shared = new Uint8Array(acct.vaultKeys.get(v)!);
      if (road === "quick unlock") assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
      await w.popup({ type: "lock" });
      server.override = (m: string, path: string, body: { refreshToken?: string } | undefined) =>
        m === "POST" && path === "/api/v1/auth/refresh"
          ? new Response(JSON.stringify({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }), { status: 200, headers: { "content-type": "application/json" } })
          : null;
      const hook = throwAt("buildUnlockKeys", (b) => (sameBytes(b, own) || sameBytes(b, shared) ? (b as Uint8Array) : null), stage);
      let answer: Record<string, unknown>;
      try {
        answer = await w.popup(road === "password" ? { type: "unlock", email: acct.email, password: acct.password } : { type: "unlockWithPin", pin: PIN });
        await settle(80);
      } finally {
        hook.stop();
      }
      assert.ok(hook.thrown(), `the fault ran in ${stage}`);
      assert.notEqual(answer.ok, true, "the unlock did not open the vault");
      assert.ok(hook.caught.length >= 1, "the personal key was built");
      assert.equal((await w.popup({ type: "status" })).unlocked, false);
      const live = hook.caught.filter((b) => b.some((x) => x !== 0)).length;
      assert.equal(live, 0, `${live} key buffer(s) of the unlock that threw still hold their bytes`);
    });
  }
}

test("a restore that throws while it judges the snapshot's keys leaves every buffer it decoded zero", async () => {
  const { world, acct, v } = await sharedWorld();
  const own = new Uint8Array(acct.vaultKeys.get(acct.personalVaultId)!);
  const shared = new Uint8Array(acct.vaultKeys.get(v)!);
  const pick = (val: unknown): Uint8Array | null => {
    const b = val instanceof Uint8Array ? val : ((val as { vk?: unknown } | null)?.vk ?? null);
    return sameBytes(b, own) || sameBytes(b, shared) ? (b as Uint8Array) : null;
  };
  const hook = throwAt("snapshotKeysJudged", pick, "adoptVaultKeys");
  const wd = world as unknown as { start(): Promise<W> };
  // The fault ends the worker life's load, and each caller left waiting on that load rejects with it: only those
  // rejections are taken here, while the worker starts; any other one fails the case.
  const runner = process.listeners("unhandledRejection");
  const other: unknown[] = [];
  process.removeAllListeners("unhandledRejection");
  process.on("unhandledRejection", (e) => {
    if (!(e instanceof Error && e.message.startsWith("a fault injected in"))) other.push(e);
  });
  let unlocked: unknown;
  try {
    const next = await wd.start().catch(() => null);
    await settle(40);
    unlocked = next === null ? false : (await next.popup({ type: "status" }))?.unlocked;
    await settle(40);
  } finally {
    hook.stop();
    process.removeAllListeners("unhandledRejection");
    for (const l of runner) process.on("unhandledRejection", l);
  }
  assert.deepEqual(other, [], "no other rejection");
  assert.ok(hook.thrown(), "the fault ran while the keys were judged");
  assert.notEqual(unlocked, true, "nothing was restored");
  assert.ok(hook.caught.length >= 2, "the personal and the shared key were decoded");
  const live = hook.caught.filter((b) => b.some((x) => x !== 0)).length;
  assert.equal(live, 0, `${live} decoded key buffer(s) still hold their bytes`);
});
