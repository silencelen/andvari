import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { type CopyAsItIs, openVaultCache, vaultDbName } from "../vault/idbcache";
import { COPY_BEING_REMOVED_PREFIX } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { clearRestoreStop, markRestoreStop, RESTORE_STOP_PREFIX, restoreStopped } from "../vault/restorestop";
import { App } from "./App";
import { RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED } from "./copy";
import { closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { createWebContext, endRestoreStopAtSignOut, readStopAtStart, START_STOP_READ_MS } from "./opensession";
import { markAt, webStorage } from "./restorestop.testkit";
import { applyOrgOfflineCachePolicy, saveSession, WIPE_OWED_PREFIX } from "./session";

/**
 * A start of the app (App's first effect) over a session record whose copy stopped after a jump of the server's counter
 * (vault/restorestop.ts), where the browser refused the stop's localStorage mark, so that only the copy holds its stop
 * ("A stopped device asks that server nothing more", and the device looks for the stop
 * before it reads the server's rules). App is drawn whole, over the real transport, its gate, the pin store, and the
 * real IndexedDB copy, with a server double that records every request and socket. These cases are about the honest
 * app with a server's data: a server that serves another page is out of reach of every one of them.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const POLICY_READ = "GET /api/v1/client-policy";
const INSTANCE_READ = "GET /api/v1/instance";
/** The device-wide opt-out of the offline copy (ui/session.ts setOfflineCopyEnabled writes it). */
const CACHE_OPT_OUT = "andvari.cacheOptOut";
/** What leaves over a stopped copy (api/sends.ts): the keys' read, the logout and the session's end. */
const THE_LIST = new Set(["GET /api/v1/account/keys", "POST /api/v1/auth/logout", "POST /api/v1/auth/end-session"]);

/** The server double: every request and socket, and how many opens of the copy were made when the policy was read. */
class RecordingServer {
  readonly traffic: string[] = [];
  /** The opens of the copy made from the start ([opensBase]) to the policy's read. */
  opensAtPolicy: number | null = null;
  opensBase = 0;
  install(opens: () => number): void {
    const self = this;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
      self.traffic.push(route);
      if (route === POLICY_READ && self.opensAtPolicy === null) self.opensAtPolicy = opens() - self.opensBase;
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
      if (route === POLICY_READ) return json({ kdfParams: KDF, offlineCacheAllowed: true, signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false } });
      return json({});
    });
    vi.stubGlobal(
      "WebSocket",
      class {
        constructor(url: string) {
          self.traffic.push(`WS ${new URL(url, ORIGIN).pathname}`);
        }
        send(): void {}
        close(): void {}
      },
    );
  }
}

/** The browser's IndexedDB, counting the opens of [name()]'s database. */
function countingOpens(real: IDBFactory, name: () => string | null): { factory: IDBFactory; opens: () => number } {
  let n = 0;
  const open = (db: string, version?: number): IDBOpenDBRequest => {
    if (db === name()) n++;
    return version === undefined ? real.open(db) : real.open(db, version);
  };
  const factory = { open, deleteDatabase: real.deleteDatabase.bind(real), cmp: real.cmp.bind(real), databases: real.databases?.bind(real) } as unknown as IDBFactory;
  return { factory, opens: () => n };
}

/** [real], whose next open of [name()] is answered [ms] late, once ([arm] sets it); every other open is [real]'s at once. */
function lateOpens(real: IDBFactory, name: () => string | null): { factory: IDBFactory; arm: (ms: number) => void } {
  let next = 0;
  const open = (db: string, version?: number): IDBOpenDBRequest => {
    const d = db === name() ? next : 0;
    if (d === 0) return version === undefined ? real.open(db) : real.open(db, version);
    next = 0;
    const req: Record<string, unknown> = { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null };
    let inner: IDBOpenDBRequest | null = null;
    for (const k of ["result", "error", "transaction", "readyState"]) Object.defineProperty(req, k, { get: () => (inner as unknown as Record<string, unknown> | null)?.[k] });
    setTimeout(() => {
      inner = version === undefined ? real.open(db) : real.open(db, version);
      for (const ev of ["onsuccess", "onerror", "onupgradeneeded", "onblocked"]) {
        (inner as unknown as Record<string, unknown>)[ev] = (e: Event) => (req[ev] as ((e: Event) => void) | null)?.call(req, e);
      }
    }, d);
    return req as unknown as IDBOpenDBRequest;
  };
  const factory = { open, deleteDatabase: real.deleteDatabase.bind(real), cmp: real.cmp.bind(real), databases: real.databases?.bind(real) } as unknown as IDBFactory;
  return { factory, arm: (ms) => (next = ms) };
}

type Copy = "stopped" | "not_stopped" | "none" | "unreadable";

let server: RecordingServer;
let drawn: Drawn[] = [];
let account: string | null = null;
let opens: () => number = () => 0;

/**
 * This browser as a start finds it: the origin's pin settled, Alice's session record with its tokens and her copy on
 * ([copy]: her copy with its keys and a cursor, holding its own stop or not; no copy; a copy at a schema this build
 * cannot read). [localMark]: the browser keeps the stop's localStorage mark (written); otherwise it refuses it.
 */
async function browserAtStart(copy: Copy, opts: { localMark?: boolean; optIn?: boolean; deviceOptOut?: boolean } = {}): Promise<string> {
  // A storage that refuses the stop's mark also refuses the mark of a wipe owed (the same full storage).
  vi.stubGlobal("localStorage", webStorage(opts.localMark === true ? () => false : (k) => k.startsWith(RESTORE_STOP_PREFIX) || (opts.deviceOptOut === true && k.startsWith(WIPE_OWED_PREFIX))));
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const userId = reg.userId;
  account = userId;
  if (opts.optIn !== false) localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${userId}`, "1");
  // The device-wide opt-out (the copy turned off in Settings, by this account or another one of this browser).
  if (opts.deviceOptOut === true) localStorage.setItem(CACHE_OPT_OUT, "1");
  saveSession({ baseUrl: ORIGIN, userId, personalVaultId: reg.personalVaultId, email: EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
  if (copy === "stopped" || copy === "not_stopped") {
    const cache = await openVaultCache(userId);
    expect(await cache.setAccountKeysV2(keys)).toBe(true);
    await cache.setCursor(10);
    if (copy === "stopped") expect(await cache.setRestoreStop(markAt(10))).toBe(true);
    cache.close();
  }
  if (copy === "unreadable") await unopenableCopy(userId);
  if (opts.localMark === true) expect(markRestoreStop(userId, markAt(10))).toBe(true);
  else expect(restoreStopped(userId), "the browser refused the localStorage mark").toBe(false);
  return userId;
}

function unopenableCopy(userId: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const r = indexedDB.open(vaultDbName(userId), 7);
    r.onupgradeneeded = () => {
      r.result.createObjectStore("queue", { keyPath: "seq", autoIncrement: true });
    };
    r.onsuccess = () => {
      r.result.close();
      resolve();
    };
    r.onerror = () => reject(r.error);
  });
}

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/** App drawn as the page's start, until the card of the kept session is drawn and the start's work has settled. */
async function start(): Promise<Drawn> {
  server.traffic.length = 0;
  server.opensAtPolicy = null;
  server.opensBase = opens();
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 30_000, interval: 10 });
  await settle(20);
  return app;
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  account = null;
  const counted = countingOpens(new FakeIDBFactory() as unknown as IDBFactory, () => (account === null ? null : vaultDbName(account)));
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = counted.factory;
  opens = counted.opens;
  server = new RecordingServer();
  server.install(() => opens());
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("a start over a session record whose copy only holds its stop (the browser refused the localStorage mark)", () => {
  it("nothing leaves but the list, neither the policy's read nor the instance's, and the card is the stopped one, as it is with the localStorage mark", async () => {
    await browserAtStart("stopped", { localMark: true });
    const withMark = await start();
    await vi.waitFor(() => expect(stopBlock(withMark.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(server.traffic.filter((r) => !THE_LIST.has(r)), "with the localStorage mark").toEqual([]);
    await withMark.unmount();
    drawn = [];

    await browserAtStart("stopped");
    const app = await start();
    await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(server.traffic.filter((r) => !THE_LIST.has(r))).toEqual([]);
  }, 120_000);
});

describe("a start whose read of the copy does not come back within its bound, over a copy that holds its stop", () => {
  it("the card's own read then finds the stop, and the tab holds it afterwards though the storage refuses the mark (a read in time holds it at the start)", async () => {
    const userId = await browserAtStart("stopped");
    const late = lateOpens(indexedDB, () => vaultDbName(userId));
    vi.stubGlobal("indexedDB", late.factory);
    late.arm(START_STOP_READ_MS + 500);
    const app = await start();
    await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
    expect(server.traffic, "the start went on as before past its bound").toEqual(expect.arrayContaining([POLICY_READ]));
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + userId), "the browser refused the localStorage mark").toBeNull();
    expect(restoreStopped(userId), "held for the tab").toBe(true);
    clearRestoreStop(userId);
  }, 120_000);
});

describe("a start whose read of the copy answers after its bound, over a copy that is not stopped", () => {
  it("the start goes on as before: the card is drawn and the policy's read and the instance's leave (the same read in time: both leave too)", async () => {
    const inTime = await browserAtStart("not_stopped");
    await start();
    expect(server.traffic, "the read in time").toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
    for (const d of drawn) await d.unmount();
    drawn = [];
    clearRestoreStop(inTime);

    const userId = await browserAtStart("not_stopped");
    const late = lateOpens(indexedDB, () => vaultDbName(userId));
    vi.stubGlobal("indexedDB", late.factory);
    late.arm(START_STOP_READ_MS + 500);
    const app = await start();
    await vi.waitFor(() => expect(server.traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ])), { timeout: 15_000, interval: 20 });
    expect(app.page.querySelector("form, [role=alert]")).not.toBeNull();
    expect(stopBlock(app.page)).toEqual([]);
    expect(restoreStopped(userId)).toBe(false);
  }, 120_000);
});

describe("the person's own sign-out ends a stop held for the tab", () => {
  it("the sign-out's step (App.signOut) ends it; an end of the session that is not the person's own keeps it", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    vi.stubGlobal("sessionStorage", webStorage());
    const U = "62626262-6262-4626-8626-626262626262";
    expect(await readStopAtStart(U, { read: async () => ({ kind: "read", stop: markAt(10), keys: null, pending: [] }) })).toBe("stopped");
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + U), "the browser refused the localStorage mark").toBeNull();
    for (const kind of ["revoked", "expired", "unconfirmed"] as const) {
      expect(endRestoreStopAtSignOut(U, kind)).toBe(false);
      expect(restoreStopped(U), `an end ${kind} keeps it`).toBe(true);
    }
    expect(endRestoreStopAtSignOut(U, "user")).toBe(true);
    expect(restoreStopped(U), "the person's sign-out ends it").toBe(false);
  });
});

describe("a start over a copy that holds its stop where the copy is no longer chosen for its account here", () => {
  const stillThere = async (state: { optIn: boolean; deviceOptOut: boolean }) => {
    const control = await browserAtStart("not_stopped", state);
    const before = await start();
    expect(server.traffic, "the same copy without its stop").toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
    expect(stopBlock(before.page)).toEqual([]);
    await before.unmount();
    drawn = [];
    clearRestoreStop(control);

    const userId = await browserAtStart("stopped", state);
    const app = await start();
    await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 10_000, interval: 10 });
    expect(server.traffic.filter((r) => !THE_LIST.has(r))).toEqual([]);
    clearRestoreStop(userId);
  };

  it("left behind the person's own opt-out whose wipe did not finish (the storage refused the mark of the wipe owed too): nothing leaves but the list, and the person reads the stop's block (the same copy without its stop: both reads leave)", async () => {
    await stillThere({ optIn: false, deviceOptOut: true });
  }, 120_000);

  it("beside another account's device-wide opt-out, which wiped only that account's copy: nothing leaves but the list, and the person reads the stop's block (the same copy without its stop: both reads leave)", async () => {
    await stillThere({ optIn: true, deviceOptOut: true });
  }, 120_000);
});

describe("the start's read of the copy's own stop (readStopAtStart)", () => {
  const U = "61616161-6161-4616-8616-616161616161";
  const stopped: CopyAsItIs = { kind: "read", stop: markAt(10), keys: null, pending: [] };
  const counted = (answer: () => Promise<CopyAsItIs>) => {
    const asked: string[] = [];
    return { asked, read: (u: string) => (asked.push(u), answer()) };
  };
  beforeEach(() => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  });
  afterEach(() => clearRestoreStop(U));

  it("a stop read from the copy is held for this tab though the storage refuses the mark, until the person's sign-out ends it (a copy without its stop holds nothing)", async () => {
    localStorage.setItem(`andvari.cacheOptIn.${U}`, "1");
    const none = counted(async () => ({ kind: "read", stop: null, keys: null, pending: [] }));
    expect(await readStopAtStart(U, { read: none.read })).toBe("not_stopped");
    expect(restoreStopped(U)).toBe(false);
    const c = counted(async () => stopped);
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect({ asked: c.asked, stopped: restoreStopped(U), mark: localStorage.getItem(RESTORE_STOP_PREFIX + U) }).toEqual({ asked: [U], stopped: true, mark: null });
    clearRestoreStop(U);
    expect(restoreStopped(U)).toBe(false);
  });

  it("where the storage takes the mark, a stop read from the copy is raised as the localStorage mark again; with that mark already there the copy is not read", async () => {
    vi.stubGlobal("localStorage", webStorage());
    localStorage.setItem(`andvari.cacheOptIn.${U}`, "1");
    const c = counted(async () => stopped);
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + U), "raised again").not.toBeNull();
    expect(c.asked).toEqual([U]);
    clearRestoreStop(U);
    expect(markRestoreStop(U, markAt(10))).toBe(true);
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect(c.asked, "the mark outside already says it").toEqual([U]);
  });

  it("no record, or no store the copy could be kept in: nothing is read (wherever the store can be used it is read: with no copy chosen for the account and no policy standing, a policy that forbids copies, or the copy chosen)", async () => {
    const c = counted(async () => stopped);
    expect(await readStopAtStart(null, { read: c.read })).toBe("not_read");
    const store = indexedDB;
    vi.stubGlobal("indexedDB", undefined);
    expect(await readStopAtStart(U, { read: c.read })).toBe("not_read");
    expect(c.asked).toEqual([]);
    vi.stubGlobal("indexedDB", store);
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    clearRestoreStop(U);
    localStorage.setItem("andvari.orgCacheOff", "1");
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    clearRestoreStop(U);
    localStorage.removeItem("andvari.orgCacheOff");
    localStorage.setItem(`andvari.cacheOptIn.${U}`, "1");
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect(c.asked).toEqual([U, U, U]);
  });

  it("a wipe of the copy owed: nothing is read; a removal of it marked under way: the copy is read all the same (without either the copy is read)", async () => {
    localStorage.setItem(`andvari.cacheOptIn.${U}`, "1");
    const c = counted(async () => stopped);
    localStorage.setItem(WIPE_OWED_PREFIX + U, "1");
    expect(await readStopAtStart(U, { read: c.read })).toBe("not_read");
    expect(c.asked).toEqual([]);
    localStorage.removeItem(WIPE_OWED_PREFIX + U);
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + U, "blocked");
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect(c.asked).toEqual([U]);
    localStorage.removeItem(COPY_BEING_REMOVED_PREFIX + U);
    clearRestoreStop(U); // the stop just read is held for this tab: let go, so that the copy is read again
    expect(await readStopAtStart(U, { read: c.read })).toBe("stopped");
    expect(c.asked).toEqual([U, U]);
  });

  it("a read that does not come back within its bound, and a copy that cannot be read: the start goes on as before (a read that comes back in time with the stop holds it)", async () => {
    localStorage.setItem(`andvari.cacheOptIn.${U}`, "1");
    let late: (c: CopyAsItIs) => void = () => {};
    const never = counted(() => new Promise<CopyAsItIs>((r) => (late = r)));
    const t0 = Date.now();
    expect(await readStopAtStart(U, { read: never.read, waitMs: 50 })).toBe("not_read");
    expect(Date.now() - t0).toBeLessThan(5_000);
    late(stopped); // the answer that comes after the bound is not taken
    await new Promise((r) => setTimeout(r, 10));
    expect(restoreStopped(U)).toBe(false);
    expect(await readStopAtStart(U, { read: async () => ({ kind: "unreadable" }) })).toBe("not_stopped");
    expect(await readStopAtStart(U, { read: () => Promise.reject(new Error("UnknownError")) })).toBe("not_stopped");
    expect(restoreStopped(U)).toBe(false);
    expect(await readStopAtStart(U, { read: async () => stopped, waitMs: 50 })).toBe("stopped");
  });

  it("over a copy here with nothing to find it costs one open of the copy and one read", async () => {
    vi.stubGlobal("sessionStorage", webStorage());
    const userId = await browserAtStart("not_stopped");
    const before = opens();
    const t0 = performance.now();
    expect(await readStopAtStart(userId)).toBe("not_stopped");
    const ms = performance.now() - t0;
    expect(opens() - before).toBe(1);
    expect(ms).toBeLessThan(START_STOP_READ_MS);
    console.info(`the start's read over a copy not stopped: ${ms.toFixed(1)} ms (fake-indexeddb)`);
  }, 120_000);

  it("where no copy stands and none is chosen here, it costs one open of the copy's name, which creates no database", async () => {
    vi.stubGlobal("sessionStorage", webStorage());
    const userId = await browserAtStart("none", { optIn: false });
    const named = async () => (await indexedDB.databases()).map((d) => d.name).filter((n) => n === vaultDbName(userId));
    expect(await named(), "no copy before the read").toEqual([]);
    const before = opens();
    const t0 = performance.now();
    expect(await readStopAtStart(userId)).toBe("not_stopped");
    const ms = performance.now() - t0;
    expect(opens() - before).toBe(1);
    expect(await named(), "none made by the read").toEqual([]);
    console.info(`the start's read where no copy stands: ${ms.toFixed(1)} ms (fake-indexeddb)`);
  }, 120_000);
});

describe("what a start keeps as it is", () => {
  it("a copy that is not stopped: the policy's read and the instance's leave", async () => {
    await browserAtStart("not_stopped");
    const app = await start();
    expect(server.traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
    expect(stopBlock(app.page)).toEqual([]);
  }, 120_000);

  it("no copy at all: the policy's read and the instance's leave", async () => {
    await browserAtStart("none");
    await start();
    expect(server.traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
  }, 120_000);

  it("a copy that cannot be read (only the localStorage mark makes such a copy a stopped one): the policy's read and the instance's leave", async () => {
    await browserAtStart("unreadable");
    await start();
    expect(server.traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
  }, 120_000);

  it("a copy whose removal is held up by a connection that does not close: the start comes up, opens the copy once before the policy's read (its read of the stop, within its bound), and both reads leave", async () => {
    const userId = await browserAtStart("not_stopped");
    // A connection that ignores the versionchange (no self-close): a policy's deletion of the copy stays held up.
    const blocker = await new Promise<IDBDatabase>((resolve) => {
      const r = indexedDB.open(vaultDbName(userId));
      r.onsuccess = () => resolve(r.result);
    });
    try {
      // Finite on purpose: the copy's database is held open above, so only this wait ends the deletion, as blocked.
      expect(await applyOrgOfflineCachePolicy(false, userId, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: 50 })).toBeNull();
      localStorage.removeItem("andvari.orgCacheOff"); // the server's policy allows the copy again by this start
      await start();
      expect(server.traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
      expect(server.opensAtPolicy, "one open of the copy before the policy's read: the start's bounded read of the stop").toBe(1);
    } finally {
      blocker.close();
    }
  }, 120_000);
});
