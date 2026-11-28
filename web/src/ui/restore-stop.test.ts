import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, type SessionEndKind, TrafficStoppedError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ALICE, BOB, browser, FakeSyncServer, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { markRestoreStop, onRestoreStop, RESTORE_STOP, RESTORE_STOP_PREFIX, restoreStopped } from "../vault/restorestop";
import { READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, type VaultStore } from "../vault/store";
import { createWebContext, endRestoreStopAtSignOut, listenForRestoreStop, restoreStopGate, stopForRestore, type WebContext } from "./opensession";
import { clearSession, dropKeptAtSignOut, wipeVaultCache } from "./session";
import { useTabLocks, webLockRegistry } from "./weblocks.testkit";
import { forgetHeldSession } from "./Welcome";

/**
 * A browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts; decided on 24 November 2026)
 * sends nothing more for that account: the transport's gate refuses every request of it and drops an answer already on
 * its way, and a refusal never ends the session or deletes the copy. Only the person's sign-out and forgetting the
 * server end the stop. What the gate holds is code the server serves: it holds against an honest server's data only.
 */

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const OTHER: string[] = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const MARK = { at: 1, cursor: 10, served: 1_000_000_010 };

function webStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => void m.set(k, v),
  } as Storage;
}

/** The server double: every request and socket the web client makes; [onRequest] can answer one itself. */
class CountingServer {
  readonly requests: string[] = [];
  readonly sockets: { url: string; closed: boolean }[] = [];
  onRequest: ((url: string) => Response | null) | null = null;

  install(): void {
    const self = this;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      self.requests.push(`${init?.method ?? "GET"} ${url}`);
      const own = self.onRequest?.(url) ?? null;
      if (own !== null) return own;
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (url.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
      if (url.endsWith("/events/ticket")) return json({ ticket: "t" });
      return json({});
    });
    vi.stubGlobal(
      "WebSocket",
      class {
        onopen: (() => void) | null = null;
        onmessage: ((e: { data: string }) => void) | null = null;
        onclose: (() => void) | null = null;
        onerror: (() => void) | null = null;
        private readonly rec: { url: string; closed: boolean };
        constructor(url: string) {
          this.rec = { url, closed: false };
          self.sockets.push(this.rec);
        }
        send(): void {}
        close(): void {
          this.rec.closed = true;
        }
      },
    );
  }
}

/** A context as App builds it, with the origin's pin settled, and the transport bound to [userId]. */
async function pinnedContext(server: CountingServer, userId: string): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  ctx.client.boundUserId = userId;
  server.requests.length = 0;
  return ctx;
}

/** Calls every route of the transport and the wire client once (dummy arguments), as every screen could. */
async function sweepRoutes(ctx: WebContext): Promise<{ routes: number; reasons: Set<string> }> {
  const id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
  const args = [id, id, id, id, id];
  const skip = new Set(["constructor", "setTokens", "useSessionTokens", "getTokens", "assertTrafficAllowed", "cutLiveTraffic"]);
  let routes = 0;
  const reasons = new Set<string>();
  for (const target of [ctx.client, ctx.wire] as object[]) {
    const proto = Object.getPrototypeOf(target) as object;
    for (const name of Object.getOwnPropertyNames(proto)) {
      const d = Object.getOwnPropertyDescriptor(proto, name)!;
      if (skip.has(name) || typeof d.value !== "function") continue;
      routes++;
      try {
        const r: unknown = (d.value as (...a: unknown[]) => unknown).apply(target, args);
        if (typeof r === "function") (r as () => void)();
        else await Promise.race([Promise.resolve(r), new Promise((res) => setTimeout(res, 2_000))]);
      } catch (e) {
        if (e instanceof TrafficStoppedError) reasons.add(e.reason);
      }
    }
  }
  await new Promise((r) => setTimeout(r, 0));
  return { routes, reasons };
}

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));

describe("the transport's gate of a stopped account", () => {
  let server: CountingServer;
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    vi.stubGlobal("localStorage", webStorage());
    vi.stubGlobal("sessionStorage", webStorage());
    server = new CountingServer();
    server.install();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("refuses every request and socket of the stopped account before anything leaves, credential or none, but for the list: the keys' read, the logout, the session's end and the read of the reset requests (the sweep's Cancel names an id that is no request's, and is refused)", async () => {
    const ctx = await pinnedContext(server, ALICE);
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    markRestoreStop(ALICE, MARK);
    const { routes, reasons } = await sweepRoutes(ctx);
    expect(routes).toBeGreaterThan(100);
    expect(new Set(server.requests)).toEqual(
      new Set([`GET ${ORIGIN}/api/v1/account/keys`, `POST ${ORIGIN}/api/v1/auth/logout`, `POST ${ORIGIN}/api/v1/auth/end-session`, `GET ${ORIGIN}/api/v1/account/recovery-requests`]),
    );
    expect(server.sockets).toEqual([]);
    expect(reasons).toEqual(new Set([RESTORE_STOP]));
    server.requests.length = 0;
    await expect(ctx.client.fetchStatic("/downloads/manifest.json")).rejects.toBeInstanceOf(TrafficStoppedError);
    expect(server.requests).toEqual([]);
    expect((await ctx.client.logout()).ok).toBe(true);
    expect(server.requests).toEqual([`POST ${ORIGIN}/api/v1/auth/logout`]);
  });

  it("refuses nothing of another account on the same browser", async () => {
    markRestoreStop(ALICE, MARK);
    expect(restoreStopGate(ALICE)).toBe(RESTORE_STOP);
    expect(restoreStopGate(BOB)).toBeNull();
    expect(restoreStopGate(null)).toBeNull();
    const ctx = await pinnedContext(server, BOB);
    await ctx.client.fetchStatic("/downloads/manifest.json");
    expect(server.requests).toEqual([`GET /downloads/manifest.json`]);
  });

  it("a fork's reason comes first: under a forked pin with the stop's mark set, the gate refuses with the fork's reason", async () => {
    const ctx = await pinnedContext(server, ALICE);
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    server.onRequest = (url) => (url.endsWith("/instance") ? new Response(JSON.stringify({ cards: OTHER, rotations: [] }), { status: 200, headers: { "Content-Type": "application/json" } }) : null);
    expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("fork");
    markRestoreStop(ALICE, MARK);
    server.requests.length = 0;
    const credentialed = await ctx.wire.devices().catch((e: unknown) => e);
    expect(credentialed).toBeInstanceOf(TrafficStoppedError);
    expect((credentialed as TrafficStoppedError).reason).toBe("forked");
    const plain = await ctx.client.fetchStatic("/downloads/manifest.json").catch((e: unknown) => e);
    expect(plain).toBeInstanceOf(TrafficStoppedError);
    expect((plain as TrafficStoppedError).reason).toBe("forked");
    expect(server.requests).toEqual([]);
  });

  it("a refusal never ends the session: no refresh is sent, no end is raised, and the pair stays", async () => {
    const ctx = await pinnedContext(server, ALICE);
    const ends: string[] = [];
    ctx.client.onRefreshRefused = (why) => ends.push(why);
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    markRestoreStop(ALICE, MARK);
    await expect(ctx.wire.devices()).rejects.toBeInstanceOf(TrafficStoppedError);
    expect(server.requests).toEqual([]);
    expect(ends).toEqual([]);
    expect(ctx.client.getTokens()).toMatchObject({ accessToken: "a", refreshToken: "r" });
  });

  it("8: an answer on its way when the mark is written is dropped unread, a 401 included: no refresh, no end", async () => {
    const ctx = await pinnedContext(server, ALICE);
    const ends: string[] = [];
    ctx.client.onRefreshRefused = (why) => ends.push(why);
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    server.onRequest = (url) => {
      if (!url.includes("/account/devices")) return null;
      markRestoreStop(ALICE, MARK); // another tab stops while this answer is on its way
      return new Response(JSON.stringify({ error: "unauthorized" }), { status: 401, headers: { "Content-Type": "application/json" } });
    };
    const late = await ctx.wire.devices().catch((e: unknown) => e);
    expect(late).toBeInstanceOf(TrafficStoppedError);
    expect((late as TrafficStoppedError).sent).toBe(true);
    expect(server.requests.filter((r) => r.includes("/auth/refresh"))).toEqual([]);
    expect(ends).toEqual([]);
    expect(ctx.client.getTokens()).not.toBeNull();
  });

  it("at the stop the live socket closes and the open store freezes as the read-only copy", async () => {
    const ctx = await pinnedContext(server, ALICE);
    ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
    const close = ctx.client.events(() => {}, () => {}, () => {}, () => {});
    await vi.waitFor(() => expect(server.sockets.length).toBe(1));
    const alice = await browser(new FakeSyncServer(), person(ALICE), []);
    expect(stopForRestore(ctx, alice.store, ALICE)).toBe(false); // no mark: nothing happens
    expect(server.sockets[0]!.closed).toBe(false);
    markRestoreStop(ALICE, MARK);
    expect(stopForRestore(ctx, alice.store, ALICE)).toBe(true);
    expect(server.sockets[0]!.closed).toBe(true);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    const refused = await alice.store.save(null, { type: "note", name: "n" }).catch((e: unknown) => e);
    expect(refused).toBeInstanceOf(ReadOnlyCopyError);
    expect((refused as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
    close();
  });

  describe("an open tab hears a stop (App's listener)", () => {
    /** A context bound to Alice with its events socket open, and Alice's open store. */
    async function openTab() {
      const win = new EventTarget();
      vi.stubGlobal("window", win);
      const ctx = await pinnedContext(server, ALICE);
      ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
      const close = ctx.client.events(() => {}, () => {}, () => {}, () => {});
      await vi.waitFor(() => expect(server.sockets.length).toBe(1));
      const alice = await browser(new FakeSyncServer(), person(ALICE), []);
      return { win, ctx, close, store: alice.store };
    }
    const storageEvent = (userId: string) => Object.assign(new Event("storage"), { key: RESTORE_STOP_PREFIX + userId, newValue: JSON.stringify(MARK) });

    it("another account's stop, raised here or in another tab, does nothing", async () => {
      const { win, ctx, close, store } = await openTab();
      const stopped: VaultStore[] = [];
      const stop = listenForRestoreStop(ctx, ALICE, () => store, (s) => stopped.push(s));
      try {
        markRestoreStop(BOB, MARK);
        win.dispatchEvent(storageEvent(BOB));
        expect(stopped).toEqual([]);
        expect(store.isReadOnlyCopy()).toBe(false);
        expect(server.sockets[0]!.closed).toBe(false);
      } finally {
        stop();
        close();
      }
    });

    it("this account's stop raised in another tab freezes the store, cuts the live traffic and sets the read-only state", async () => {
      const { win, ctx, close, store } = await openTab();
      const stopped: VaultStore[] = [];
      const stop = listenForRestoreStop(ctx, ALICE, () => store, (s) => stopped.push(s));
      try {
        expect(stopped).toEqual([]);
        localStorage.setItem(RESTORE_STOP_PREFIX + ALICE, JSON.stringify(MARK)); // the other tab's write, then its event here
        win.dispatchEvent(storageEvent(ALICE));
        expect(stopped).toEqual([store]);
        expect(store.readOnlyCopyReason()).toBe("restored");
        expect(server.sockets[0]!.closed).toBe(true);
      } finally {
        stop();
        close();
      }
    });

    it("a mark written before the listener was set is acted on at once; with no vault open, nothing happens", async () => {
      const { ctx, close, store } = await openTab();
      markRestoreStop(ALICE, MARK);
      const none: VaultStore[] = [];
      const stopNone = listenForRestoreStop(ctx, ALICE, () => null, (s) => none.push(s));
      stopNone();
      expect(none).toEqual([]);
      expect(server.sockets[0]!.closed).toBe(false);
      const stopped: VaultStore[] = [];
      const stop = listenForRestoreStop(ctx, ALICE, () => store, (s) => stopped.push(s));
      try {
        expect(stopped).toEqual([store]);
        expect(store.readOnlyCopyReason()).toBe("restored");
        expect(server.sockets[0]!.closed).toBe(true);
      } finally {
        stop();
        close();
      }
    });
  });
});

describe("the stop's listeners and its end", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    vi.stubGlobal("localStorage", webStorage());
    vi.stubGlobal("sessionStorage", webStorage());
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("a listener hears a mark raised in this tab, and one raised in another tab (the browser's storage event)", () => {
    const win = new EventTarget();
    vi.stubGlobal("window", win);
    const heard: string[] = [];
    const stop = onRestoreStop((u) => heard.push(u));
    markRestoreStop(ALICE, MARK);
    const other = Object.assign(new Event("storage"), { key: RESTORE_STOP_PREFIX + BOB, newValue: "{}" });
    win.dispatchEvent(other);
    const removed = Object.assign(new Event("storage"), { key: RESTORE_STOP_PREFIX + BOB, newValue: null });
    win.dispatchEvent(removed); // a mark removed elsewhere stops nothing
    const unrelated = Object.assign(new Event("storage"), { key: "andvari.somethingElse", newValue: "x" });
    win.dispatchEvent(unrelated);
    expect(heard).toEqual([ALICE, BOB]);
    stop();
    markRestoreStop(BOB, MARK);
    expect(heard).toEqual([ALICE, BOB]);
  });

  it("the person's sign-out ends it: the copy and the mark go, and the trust records stay (choice 1)", async () => {
    const trust: Record<string, string> = {
      [`andvari.cs.${ALICE}.trust`]: "t",
      [`andvari.log2.${ALICE}.v1.head`]: "h",
      [`andvari.selfIdentityPub.${ALICE}`]: "p",
      "andvari.selfIdentityByEmail.alice@example.org": ALICE,
      [`andvari.recmirror.${ALICE}`]: "r",
    };
    for (const [k, v] of Object.entries(trust)) localStorage.setItem(k, v);
    const cache = await openVaultCache(ALICE);
    await cache.setRestoreStop(MARK);
    await cache.setCursor(10);
    cache.close();
    markRestoreStop(ALICE, MARK);
    // App.signOut's own steps for the person's sign-out, in its order (its closure has no seam; the order is pinned below).
    dropKeptAtSignOut(ALICE);
    clearSession();
    void wipeVaultCache(ALICE);
    expect(endRestoreStopAtSignOut(ALICE, "user")).toBe(true);
    expect(restoreStopped(ALICE)).toBe(false);
    await vi.waitFor(async () => expect(await (await openVaultCache(ALICE)).restoreStop()).toBeNull());
    expect(await (await openVaultCache(ALICE)).cursor()).toBe(0);
    for (const [k, v] of Object.entries(trust)) expect(localStorage.getItem(k)).toBe(v);
  });

  it("which end of a session ends the stop: the person's own sign-out, and no other kind", () => {
    // Every kind of end App.signOut is called with; the type makes a new kind a compile error here until it is decided.
    const ends: Record<"user" | SessionEndKind, boolean> = { user: true, revoked: false, expired: false, unconfirmed: false };
    for (const [kind, ended] of Object.entries(ends) as ["user" | SessionEndKind, boolean][]) {
      markRestoreStop(ALICE, MARK);
      markRestoreStop(BOB, MARK);
      expect(endRestoreStopAtSignOut(ALICE, kind), kind).toBe(ended);
      expect(restoreStopped(ALICE), kind).toBe(!ended);
      expect(restoreStopped(BOB), `${kind}: another account's stop stays`).toBe(true);
    }
    // A sign-out with no account bound ends nothing.
    expect(endRestoreStopAtSignOut(null, "user")).toBe(false);
    expect(restoreStopped(BOB)).toBe(true);
  });

  it("App.signOut removes the mark only at the person's own sign-out, after the copy's wipe is owed", () => {
    const app = readFileSync(here("./App.tsx"), "utf8");
    const start = app.indexOf("const signOut = useCallback");
    expect(start, "signOut moved or is no longer a useCallback: update the pin").toBeGreaterThan(-1);
    const body = app.slice(start, app.indexOf("}, []);", start)); // the closure, to its own end
    // Which kind ends the stop is endRestoreStopAtSignOut's, held by the case above; App asks it with the end's own kind,
    // and removes no mark by any other road.
    expect(body).toMatch(/\n {4}endRestoreStopAtSignOut\(uid, kind\);\n/); // a statement of its own, under no condition
    expect(app.split("endRestoreStopAtSignOut(").length - 1).toBe(1);
    expect(app).not.toContain("clearRestoreStop(");
    expect(body.indexOf("void wipeVaultCache(uid)")).toBeGreaterThan(-1);
    expect(body.indexOf("void wipeVaultCache(uid)")).toBeLessThan(body.indexOf("endRestoreStopAtSignOut(uid, kind)"));
    // An open tab of the account freezes when any tab raises the mark: App's effect is listenForRestoreStop (held by the
    // cases of "an open tab hears a stop"), for the account its vault is open for.
    expect(app).toContain("return listenForRestoreStop(ctx, vaultUserId, openStore, (store) => {");
  });

  it("forgetting the server ends it: the copy, the mark and the session record go, and nothing is sent", async () => {
    const cache = await openVaultCache(ALICE);
    await cache.setRestoreStop(MARK);
    cache.close();
    markRestoreStop(ALICE, MARK);
    const client = new ApiClient(ORIGIN);
    client.setTokens({ accessToken: "a", refreshToken: "r" });
    const fetched: string[] = [];
    vi.stubGlobal("fetch", async (url: string) => {
      fetched.push(url);
      return new Response("{}");
    });
    // A stopped copy goes under the account's lock (session.ts removeStoppedCopy): a browser with Web Locks.
    const back = useTabLocks(webLockRegistry().tab());
    try {
      expect(await forgetHeldSession({ client }, { session: { userId: ALICE } as never })).toBe("forgotten");
    } finally {
      back();
    }
    expect(restoreStopped(ALICE)).toBe(false);
    expect(await (await openVaultCache(ALICE)).restoreStop()).toBeNull();
    expect(client.getTokens()).toBeNull();
    expect(fetched).toEqual([]);
  });
});
