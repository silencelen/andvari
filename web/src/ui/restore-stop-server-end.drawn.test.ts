import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import type { CopyAsItIs } from "../vault/idbcache";
import { clearRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { ANOTHER_ACCOUNT_SIGNED_IN, FORKED_COPY_OPEN, FORKED_NO_COPY, UNSENT_LOST_ONE } from "./copy";
import { buttonNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { serverEndStopWithin, START_STOP_READ_MS } from "./opensession";
import { cardReadsCarriedNothing, RESTORE_JUMP, watchCardReads, webStorage } from "./restorestop.testkit";
import { copyAsLeft, type Course, copyWithItems, INSTANCE_READ, install, LINES, net, notAllowed, ORIGIN, PASSWORD, PUSH, REFRESH, rules, start, stopBlock, TAKEN } from "./restorestop-course.testkit";
import { loadSession, saveSession, SESSION_STORAGE_KEY, TAB_TOKENS_KEY, tokensKeptAcrossLock } from "./session";
import { endSessionByServer, sessionEndLine } from "./sessionend";

/**
 * An end of the session that the server orders (App's endByServer: a refused renewing of the tokens), over an open copy
 * stopped after a jump of the server's counter, under a rule that forbids copies, so that the pair of tokens is kept per
 * tab and such an end would be the ordinary sign-out, which deletes the copy. Only its person's sign-out ends a stop:
 * the tab's session ends and the copy stays.
 *
 * No screen of an open stopped copy sends a request that can be answered with a refused renewing (its reads are the
 * keys' read, the logout and the session's end, and none of its screens reads the keys). So the case sends the keys'
 * read itself, through App's own transport (found by its cut of the live traffic when the stopped vault opens), and the
 * server double refuses it and the renewing behind it: the transport then raises the end as it raises any refused renewing.
 */
let drawn: Drawn[] = [];

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

const refused = (): Response => new Response(JSON.stringify({ error: "unauthorized", message: "expired" }), { status: 401, headers: { "Content-Type": "application/json" } });

/**
 * A start whose rules forbid copies and carry a number above the copy's cursor (a server put back): the rule is applied,
 * the copy takes its stop and is kept with its change. Then a reload (App taken down, the tab's hold let go: only the
 * copy's own mark tells the stop), the stopped card, and its open form: the stopped copy is open, read-only.
 */
async function openStoppedUnderTheRule(c: Course): Promise<Drawn> {
  net.served = rules(c.cursor + RESTORE_JUMP);
  await start(drawn);
  await vi.waitFor(() => expect(restoreStopped(c.userId)).toBe(true), { timeout: 15_000, interval: 20 });
  await settle(200);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
  expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
  for (const d of drawn) await d.unmount();
  drawn = [];
  resetRestoreStopHoldsForTest();
  net.traffic = []; // from the reload on: the first start's reads were made before the stop
  const app = await start(drawn);
  await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
  const fields = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(fields[0]!, PASSWORD);
  await click(buttonNamed(app.page, FORKED_COPY_OPEN));
  await vi.waitFor(() => expect((app.page.textContent ?? "").includes(TAKEN) || (app.page.textContent ?? "").includes(FORKED_NO_COPY)).toBe(true), { timeout: 60_000, interval: 20 });
  await settle(50);
  expect(app.page.textContent).not.toContain(FORKED_NO_COPY);
  return app;
}

describe("an end the server orders over an open stopped copy, under a rule that forbids copies", () => {
  it("a refused renewing: the tab's session ends, and the copy, its change and its stop stay; the card is the stopped one", async () => {
    const reads = watchCardReads();
    const c = await copyWithItems(true);
    const clients = new Set<ApiClient>();
    const cut = ApiClient.prototype.cutLiveTraffic;
    vi.spyOn(ApiClient.prototype, "cutLiveTraffic").mockImplementation(function (this: ApiClient) {
      clients.add(this);
      cut.call(this);
    });
    const app = await openStoppedUnderTheRule(c);
    expect(tokensKeptAcrossLock(c.userId), "under the rule the pair is kept per tab").toBe(false);
    expect(clients.size, "App's one transport").toBe(1);
    const client = [...clients][0]!;
    expect(client.getTokens(), "the tab holds a pair").not.toBeNull();

    net.answer = (route) => (route === "GET /api/v1/account/keys" || route === REFRESH ? refused() : undefined);
    const before = net.traffic.length;
    await client.accountKeys().catch(() => null);
    await settle(300);
    const sent = net.traffic.slice(before);
    expect(sent, "the keys' read, refused, and the renewing behind it, refused").toEqual(["GET /api/v1/account/keys", REFRESH]);
    expect(notAllowed(net.traffic)).toEqual([INSTANCE_READ]);
    cardReadsCarriedNothing(reads);
    expect(net.traffic).not.toContain(PUSH);

    await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 }); // the vault has closed
    await settle(500);
    expect(await copyAsLeft(c.userId), "the copy is kept with its stop and its change").toEqual({ stop: true, waiting: 1 });
    expect(stopBlock(app.page), "the stopped card").toEqual(LINES);
    expect(restoreStopped(c.userId), "the stop stands").toBe(true);
    expect(client.getTokens(), "the tab's session ended").toBeNull();
    expect(loadSession()?.userId, "the session record stays").toBe(c.userId);
    expect(loadSession()?.tokens ?? null).toBeNull();
  }, 240_000);

  it("an end raised while the tab still holds its pair (App's hook of the server's end called directly, as an end that no refused renewing raised): the pair goes, and the copy and its stop stay", async () => {
    const reads = watchCardReads();
    const c = await copyWithItems(true);
    const clients = new Set<ApiClient>();
    const cut = ApiClient.prototype.cutLiveTraffic;
    vi.spyOn(ApiClient.prototype, "cutLiveTraffic").mockImplementation(function (this: ApiClient) {
      clients.add(this);
      cut.call(this);
    });
    const app = await openStoppedUnderTheRule(c);
    const client = [...clients][0]!;
    expect(client.getTokens(), "the tab holds a pair").not.toBeNull();
    client.onRefreshRefused?.("refused");
    await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
    await settle(500);
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
    expect(stopBlock(app.page)).toEqual(LINES);
    expect(client.getTokens(), "the tab's session ended").toBeNull();
    expect(loadSession()?.tokens ?? null).toBeNull();
    expect(notAllowed(net.traffic)).toEqual([INSTANCE_READ]);
    cardReadsCarriedNothing(reads);
  }, 240_000);

  it("the same end where this tab's memory holds nothing of the stop at that moment (its hold let go: only the copy's own mark tells it): the copy and its stop stay", async () => {
    const c = await copyWithItems(true);
    const clients = new Set<ApiClient>();
    const cut = ApiClient.prototype.cutLiveTraffic;
    vi.spyOn(ApiClient.prototype, "cutLiveTraffic").mockImplementation(function (this: ApiClient) {
      clients.add(this);
      cut.call(this);
    });
    const app = await openStoppedUnderTheRule(c);
    const client = [...clients][0]!;
    resetRestoreStopHoldsForTest();
    expect(restoreStopped(c.userId), "nothing outside the copy tells the stop").toBe(false);
    client.onRefreshRefused?.("refused");
    await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
    await settle(500);
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
    expect(stopBlock(app.page)).toEqual(LINES);
    expect(restoreStopped(c.userId), "read from the copy and held again").toBe(true);
  }, 240_000);
});

const json = (body: unknown, status = 200): Response => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
/** A browser storage whose opens never answer: no success, no error, no block. */
const hanging = { open: () => ({}) as unknown as IDBOpenDBRequest, deleteDatabase: () => ({}) as unknown as IDBOpenDBRequest, cmp: () => 0, databases: async () => [] } as unknown as IDBFactory;
const OTHER = "99999999-8888-7777-6666-555555555555";

/**
 * setTimeout held for exactly [ms] (the bound of the end's read of the copy's stop) until the case calls `move()`; every
 * other timer runs as it is.
 */
function movedClock(ms: number): { armed: () => number; move: () => void; restore: () => void } {
  const realSet = globalThis.setTimeout;
  const realClear = globalThis.clearTimeout;
  const held = new Map<object, () => void>();
  const set = vi.spyOn(globalThis, "setTimeout").mockImplementation(((fn: (...a: unknown[]) => void, delay?: number, ...args: unknown[]) => {
    if (delay !== ms) return realSet(fn, delay, ...args);
    const handle = {};
    held.set(handle, () => fn(...args));
    return handle;
  }) as unknown as typeof setTimeout);
  const clear = vi.spyOn(globalThis, "clearTimeout").mockImplementation(((handle?: unknown) => {
    if (typeof handle === "object" && handle !== null && held.has(handle)) {
      held.delete(handle);
      return;
    }
    realClear(handle as Parameters<typeof clearTimeout>[0]);
  }) as typeof clearTimeout);
  return {
    armed: () => held.size,
    move: () => {
      const due = [...held.values()];
      held.clear();
      for (const fire of due) fire();
    },
    restore: () => {
      set.mockRestore();
      clear.mockRestore();
    },
  };
}

/**
 * An ordinary open vault over a copy that is not stopped, opened at the unlock card, and App's own transport (found by its
 * pair). [chosen] false: this account's opt-in is taken away once the vault is open, so that the pair is kept per tab and
 * an end with no copy to keep is the ordinary sign-out.
 */
async function openOrdinary(chosen: boolean): Promise<{ c: Course; app: Drawn; client: ApiClient; tokensOf: (x: ApiClient) => ReturnType<ApiClient["getTokens"]> }> {
  const c = await copyWithItems(false);
  net.sync = () => ({ rev: c.cursor, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [] });
  net.answer = (route) => (route === "GET /api/v1/account/keys" ? json(c.keys) : undefined);
  const seen = new Set<ApiClient>();
  const getT = ApiClient.prototype.getTokens;
  vi.spyOn(ApiClient.prototype, "getTokens").mockImplementation(function (this: ApiClient) {
    seen.add(this);
    return getT.call(this);
  });
  const app = await start(drawn);
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(TAKEN), { timeout: 60_000, interval: 20 });
  await settle(500);
  expect(restoreStopped(c.userId), "the copy is not stopped").toBe(false);
  if (!chosen) localStorage.removeItem(`andvari.cacheOptIn.${c.userId}`);
  expect(tokensKeptAcrossLock(c.userId), chosen ? "the copy chosen: the pair is shared" : "the copy not chosen: the pair is the tab's").toBe(chosen);
  const client = [...seen].find((x) => x.onRefreshRefused !== undefined && getT.call(x) !== null)!;
  expect(client, "App's transport").toBeDefined();
  return { c, app, client, tokensOf: (x) => getT.call(x) };
}

describe("an end the server orders over a browser storage that does not answer", () => {
  for (const chosen of [true, false]) {
    it(`the copy ${chosen ? "chosen here" : "not chosen here"}, a storage whose opens never answer: the end waits for its read of the copy's stop only until the read's bound, then ends the session as over a stopped copy (the pair goes, the vault closes, the record stays), and nothing of the copy is deleted`, async () => {
      const { c, app, client, tokensOf } = await openOrdinary(chosen);
      const g = globalThis as { indexedDB?: IDBFactory };
      const real = g.indexedDB;
      const clock = movedClock(START_STOP_READ_MS);
      try {
        g.indexedDB = hanging;
        const before = net.traffic.length;
        client.onRefreshRefused?.("refused");
        await vi.waitFor(() => expect(clock.armed(), "the end's read of the copy's stop waits, within its bound").toBe(1), { timeout: 15_000, interval: 10 });
        await settle(300);
        expect(tokensOf(client), "before the bound the end still waits").not.toBeNull();
        clock.move();
        await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
        await settle(300);
        expect(tokensOf(client), "the tab's pair is gone").toBeNull();
        expect(loadSession()?.userId, "the session record stays").toBe(c.userId);
        expect(loadSession()?.tokens ?? null, "without its pair").toBeNull();
        expect(net.traffic.slice(before).filter((r) => r !== INSTANCE_READ), "nothing sent after the end but the unlock card's own read of the pins").toEqual([]);
      } finally {
        clock.restore();
        g.indexedDB = real;
      }
      expect(await copyAsLeft(c.userId), "the copy and its change stay").toEqual({ stop: false, waiting: 1 });
    }, 240_000);
  }

  for (const chosen of [true, false]) {
    it(`the copy ${chosen ? "chosen here" : "not chosen here"}, a storage whose opens never answer, and another tab signs the account out while the end's read waits (the record goes): the tab lands within the bound, its pair and its slot go, nothing is sent and nothing of the copy is deleted`, async () => {
      const { c, app, client, tokensOf } = await openOrdinary(chosen);
      sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "this-tab", userId: c.userId, tokens: tokensOf(client) }));
      const g = globalThis as { indexedDB?: IDBFactory };
      const real = g.indexedDB;
      const clock = movedClock(START_STOP_READ_MS);
      try {
        g.indexedDB = hanging;
        const before = net.traffic.length;
        client.onRefreshRefused?.("refused");
        await vi.waitFor(() => expect(clock.armed(), "the end's read waits").toBe(1), { timeout: 15_000, interval: 10 });
        localStorage.removeItem(SESSION_STORAGE_KEY); // the other tab's sign-out
        clock.move();
        await vi.waitFor(() => expect(app.page.textContent ?? "", "the tab lands, although the storage still hangs").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
        await settle(300);
        expect(app.page.textContent ?? "", "the landing of a tab whose session another tab ended, not the sign-out of this end").not.toContain(sessionEndLine("expired"));
        expect(loadSession(), "the record stays gone").toBeNull();
        expect(tokensOf(client), "this tab's pair is gone").toBeNull();
        expect(sessionStorage.getItem(TAB_TOKENS_KEY), "and its slot").toBeNull();
        expect(net.traffic.slice(before).filter((r) => r !== INSTANCE_READ), "nothing sent").toEqual([]);
      } finally {
        clock.restore();
        g.indexedDB = real;
      }
      expect(await copyAsLeft(c.userId), "nothing of the copy is deleted").toEqual({ stop: false, waiting: 1 });
    }, 240_000);
  }

  it("the copy chosen, a storage that answers (not stopped): the end goes on without waiting for the bound, the pair goes and the copy stays, as before", async () => {
    const { c, app, client, tokensOf } = await openOrdinary(true);
    const clock = movedClock(START_STOP_READ_MS);
    try {
      client.onRefreshRefused?.("refused");
      await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
      await settle(300);
      expect(clock.armed(), "the read answered before its bound").toBe(0);
      expect(tokensOf(client)).toBeNull();
      expect(loadSession()?.userId).toBe(c.userId);
      expect(loadSession()?.tokens ?? null).toBeNull();
    } finally {
      clock.restore();
    }
    expect(await copyAsLeft(c.userId)).toEqual({ stop: false, waiting: 1 });
  }, 240_000);

  it("the copy not chosen, a storage that answers (not stopped): the end is the ordinary sign-out without waiting for the bound, as before", async () => {
    const { app, client, tokensOf } = await openOrdinary(false);
    const clock = movedClock(START_STOP_READ_MS);
    try {
      client.onRefreshRefused?.("refused");
      await vi.waitFor(() => expect(loadSession(), "signed out: the record is gone").toBeNull(), { timeout: 15_000, interval: 20 });
      await settle(300);
      expect(clock.armed(), "the read answered before its bound").toBe(0);
      expect(app.page.textContent ?? "").not.toContain(TAKEN);
      expect(tokensOf(client)).toBeNull();
    } finally {
      clock.restore();
    }
  }, 240_000);

  for (const chosen of [true, false]) it(`the copy ${chosen ? "chosen here" : "not chosen here"}, another tab signs another account in while the end's read waits: that account's record and its pair stay, this tab's pair goes from its client and its slot, the tab says that another account is signed in, and nothing of the copy is deleted`, async () => {
    const { c, app, client, tokensOf } = await openOrdinary(chosen);
    // With the copy not chosen the pair lives per tab: it stands in this tab's slot, as a pair taken while it was not chosen would.
    if (!chosen) sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "this-tab", userId: c.userId, tokens: tokensOf(client) }));
    const g = globalThis as { indexedDB?: IDBFactory };
    const real = g.indexedDB;
    const clock = movedClock(START_STOP_READ_MS);
    const theirs = { baseUrl: ORIGIN, userId: OTHER, personalVaultId: "other-vault", email: "other@example.org", tokens: { accessToken: "their-access", refreshToken: "their-refresh" } };
    try {
      g.indexedDB = hanging;
      const before = net.traffic.length;
      client.onRefreshRefused?.("refused");
      await vi.waitFor(() => expect(clock.armed(), "the end's read waits").toBe(1), { timeout: 15_000, interval: 10 });
      // The other tab's sign-in: the copy on for that account (so a browser holds one account's session), and its record,
      // written to the storage every tab shares (that tab's own session storage is not this tab's).
      localStorage.setItem(`andvari.cacheOptIn.${OTHER}`, "1");
      localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(theirs));
      clock.move();
      await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
      await settle(300);
      expect(loadSession(), "the other account's record and its pair stay").toEqual(theirs);
      expect(tokensOf(client), "this tab's pair is gone").toBeNull();
      expect(sessionStorage.getItem(TAB_TOKENS_KEY), "and its slot").toBeNull();
      expect(app.page.textContent ?? "").toContain(ANOTHER_ACCOUNT_SIGNED_IN);
      expect(net.traffic.slice(before).filter((r) => r !== INSTANCE_READ), "nothing sent").toEqual([]);
    } finally {
      clock.restore();
      g.indexedDB = real;
    }
    expect(await copyAsLeft(c.userId), "this account's copy and its change stay").toEqual({ stop: false, waiting: 1 });
  }, 240_000);

  it("the copy chosen here, another tab signs the SAME account in afresh while the end's read waits: that tab's fresh pair stays in the record, this tab lets go of its own pair and its slot, and nothing is sent or deleted", async () => {
    const { c, client, tokensOf } = await openOrdinary(true);
    const old = tokensOf(client)!;
    sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "this-tab", userId: c.userId, tokens: old }));
    const g = globalThis as { indexedDB?: IDBFactory };
    const real = g.indexedDB;
    const clock = movedClock(START_STOP_READ_MS);
    const fresh = { accessToken: "fresh-access", refreshToken: "fresh-refresh" };
    try {
      g.indexedDB = hanging;
      const before = net.traffic.length;
      client.onRefreshRefused?.("refused");
      await vi.waitFor(() => expect(clock.armed(), "the end's read waits").toBe(1), { timeout: 15_000, interval: 10 });
      // The other tab's sign-in of the same account: its record, with a pair of its own, in the storage every tab shares.
      const record = { ...loadSession()!, tokens: fresh };
      localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(record));
      clock.move();
      await vi.waitFor(() => expect(tokensOf(client)?.refreshToken, "this tab let go of its own pair").not.toBe(old.refreshToken), { timeout: 15_000, interval: 20 });
      await settle(300);
      expect(loadSession(), "the other tab's record and its fresh pair stay").toEqual(record);
      expect(tokensOf(client), "this tab holds no pair of its own: only the record's, which that sign-in's own write has every tab of the account adopt").toEqual(fresh);
      expect(sessionStorage.getItem(TAB_TOKENS_KEY), "its slot is gone").toBeNull();
      expect(net.traffic.slice(before).filter((r) => r !== INSTANCE_READ), "nothing sent").toEqual([]);
    } finally {
      clock.restore();
      g.indexedDB = real;
    }
    expect(await copyAsLeft(c.userId), "the copy and its change stay").toEqual({ stop: false, waiting: 1 });
  }, 240_000);
});

describe("a revocation the server's socket says, on a browser where the copy is no longer chosen", () => {
  it("the copy still holds a change not sent (the choice was taken away while the vault was open): the sign-out that deletes it says the revocation and the change lost with it", async () => {
    // The server's socket, rung by the case: it records itself and hands its frames to the page.
    const sockets: { onmessage: ((e: { data: string }) => void) | null }[] = [];
    vi.stubGlobal(
      "WebSocket",
      class {
        onopen: (() => void) | null = null;
        onmessage: ((e: { data: string }) => void) | null = null;
        onclose: (() => void) | null = null;
        constructor(url: string) {
          net.traffic.push(`WS ${new URL(url, ORIGIN).pathname}`);
          sockets.push(this);
        }
        send(): void {}
        close(): void {}
      },
    );
    const { c, app } = await openOrdinary(false);
    expect(await copyAsLeft(c.userId), "the copy holds its change").toEqual({ stop: false, waiting: 1 });
    await vi.waitFor(() => expect(sockets.length).toBeGreaterThan(0), { timeout: 10_000, interval: 20 });
    await act(async () => sockets[sockets.length - 1]!.onmessage?.({ data: JSON.stringify({ type: "revoked" }) }));
    await vi.waitFor(() => expect(loadSession(), "signed out: the record is gone").toBeNull(), { timeout: 15_000, interval: 20 });
    await vi.waitFor(() => expect(app.page.textContent ?? "").not.toContain(TAKEN), { timeout: 15_000, interval: 20 });
    await settle(300);
    const text = app.page.textContent ?? "";
    expect(text).toContain(sessionEndLine("revoked"));
    expect(text, "the change lost with the copy").toContain(UNSENT_LOST_ONE);
  }, 240_000);
});

describe("the end's read of the copy's stop is bounded as the start's read is", () => {
  it("a read that does not come back within its bound answers that nothing was read; a read in time answers what it read; a read that fails answers that nothing was read", async () => {
    vi.stubGlobal("localStorage", webStorage());
    vi.useFakeTimers();
    try {
      let settled: string | null = null;
      const never = serverEndStopWithin("u", null, { read: () => new Promise(() => {}) });
      void never.then((s) => (settled = s));
      await vi.advanceTimersByTimeAsync(START_STOP_READ_MS - 1);
      expect(settled, "not before its bound").toBeNull();
      await vi.advanceTimersByTimeAsync(1);
      expect(await never).toBe("not_read");
    } finally {
      vi.useRealTimers();
    }
    const frozen: string[] = [];
    const store = { freezeAsReadOnlyCopy: (r: string) => void frozen.push(r) } as unknown as Parameters<typeof serverEndStopWithin>[1];
    expect(await serverEndStopWithin("u", store, { read: async () => ({ kind: "none" }) })).toBe("not_stopped");
    expect(frozen, "not stopped: the store as it was").toEqual([]);
    expect(await serverEndStopWithin("u", null, { read: () => Promise.reject(new Error("x")) }), "a read that fails").toBe("not_read");
    expect(await serverEndStopWithin(null, null), "no session record: nothing to read").toBe("not_stopped");
  });

  it("a read that answers a stop after its bound: where the session record no longer names the account (its sign-out removed it meanwhile), nothing is frozen and no mark is raised; where it still does, the store freezes and the mark is raised as before; in time, as before", async () => {
    vi.stubGlobal("localStorage", webStorage());
    const U = "11111111-2222-3333-4444-555555555555";
    const stopOf = { kind: "read", stop: { at: 1, cursor: 1, served: 2 }, keys: null, pending: [] } as unknown as CopyAsItIs;
    const frozenBy = (into: string[]) => ({ freezeAsReadOnlyCopy: (r: string) => void into.push(r) }) as unknown as Parameters<typeof serverEndStopWithin>[1];
    const lands = () => new Promise((r) => setTimeout(r, 20));
    const record = { baseUrl: ORIGIN, userId: U, personalVaultId: "v", email: "a@example.org", tokens: null };

    // The record went before the late answer landed.
    saveSession(record);
    let answer!: (c: typeof stopOf) => void;
    const gone: string[] = [];
    expect(await serverEndStopWithin(U, frozenBy(gone), { waitMs: 5, read: () => new Promise((r) => (answer = r)) })).toBe("not_read");
    localStorage.removeItem(SESSION_STORAGE_KEY); // the person's own sign-out
    answer(stopOf);
    await lands();
    expect(gone, "nothing frozen").toEqual([]);
    expect(restoreStopped(U), "no mark").toBe(false);

    // The record still there when the late answer lands.
    saveSession(record);
    const kept: string[] = [];
    expect(await serverEndStopWithin(U, frozenBy(kept), { waitMs: 5, read: () => new Promise((r) => (answer = r)) })).toBe("not_read");
    answer(stopOf);
    await lands();
    expect(kept, "frozen once, late").toEqual(["restored"]);
    expect(restoreStopped(U), "the mark, as before").toBe(true);

    // In time, without a record: as before.
    localStorage.removeItem(SESSION_STORAGE_KEY);
    clearRestoreStop(U);
    expect(restoreStopped(U)).toBe(false);
    const inTime: string[] = [];
    expect(await serverEndStopWithin(U, frozenBy(inTime), { read: async () => stopOf })).toBe("stopped");
    expect(inTime).toEqual(["restored"]);
    expect(restoreStopped(U)).toBe(true);
  });

  it("a stop not read in time is passed to the end as its argument, and keeps the copy only for its own account", () => {
    vi.stubGlobal("localStorage", webStorage());
    vi.stubGlobal("sessionStorage", webStorage());
    const mine = { baseUrl: ORIGIN, userId: "11111111-2222-3333-4444-555555555555", personalVaultId: "v", email: "a@example.org", tokens: { accessToken: "a", refreshToken: "r" } };
    saveSession(mine);
    expect(tokensKeptAcrossLock(mine.userId), "the copy not chosen: an end with nothing to keep signs out").toBe(false);
    expect(endSessionByServer(null, "expired", OTHER).kind, "another account's: not this end's").toBe("sign_out");
    expect(loadSession()?.tokens ?? null, "a sign-out answer touches nothing here").toEqual(mine.tokens);
    const end = endSessionByServer(null, "expired", mine.userId);
    expect(end.kind).toBe("kept");
    expect(loadSession()?.tokens ?? null, "the pair went").toBeNull();
    expect(loadSession()?.userId, "the record stays").toBe(mine.userId);
    saveSession(mine);
    expect(endSessionByServer(null, "expired").kind, "a call without it reads the copy again").toBe("sign_out");
  });
});
