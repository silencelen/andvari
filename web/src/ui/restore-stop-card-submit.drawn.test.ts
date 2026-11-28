import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { openVaultCache } from "../vault/idbcache";
import { resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { openFromCopy } from "../vault/onboardflow";
import { copyStopWithin, enterVault, START_STOP_READ_MS } from "./opensession";
import { markAt } from "./restorestop.testkit";
import { copyAsLeft, copyWithItems, INSTANCE_READ, install, LINES, net, notAllowed, ORIGIN, PASSWORD, POLICY_READ, PUSH, start, stopBlock, SYNC, TAKEN } from "./restorestop-course.testkit";

/**
 * The ordinary unlock card of a kept session, drawn while its copy was not stopped, and the copy stopped by another tab
 * meanwhile in a browser whose storage refuses the stop's localStorage mark: that tab holds its stop in its own memory,
 * which this tab does not share, so only the copy's own mark tells it here. The card's submit reads the copy's stop again
 * before it unlocks (decided on 23 November 2026: a stopped device asks that server nothing more).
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
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

/** The card's password typed and submitted; waits for the stop's block, a refusal, or the open vault. */
async function submit(app: Drawn): Promise<void> {
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(stopBlock(app.page).length > 0 || app.page.querySelector(".msg.err") !== null || (app.page.textContent ?? "").includes(TAKEN)).toBe(true), { timeout: 60_000, interval: 20 });
  await settle(300);
}

describe("the ordinary unlock card's submit over a copy that another tab stopped while the card was drawn", () => {
  it("sends nothing and turns into the stopped card; the copy is kept with its stop and its change", async () => {
    const c = await copyWithItems(true);
    const app = await start(drawn);
    expect(stopBlock(app.page), "the ordinary card").toEqual([]);
    await settle(300); // the card's own read of the copy's stop has answered: not stopped
    const cache = await openVaultCache(c.userId);
    expect(await cache.setRestoreStop(markAt(c.cursor))).toBe(true);
    cache.close();
    expect(restoreStopped(c.userId), "nothing in this tab knows of the other tab's stop").toBe(false);
    const before = net.traffic.length;
    await submit(app);
    const after = net.traffic.slice(before);
    expect(after, "nothing leaves after the submit").toEqual([]);
    expect(notAllowed(after)).toEqual([]);
    expect(stopBlock(app.page), "the stopped card").toEqual(LINES);
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
  }, 180_000);

  it("its twin, a copy that no tab stopped: the submit unlocks as before, and the instance's read leaves", async () => {
    const c = await copyWithItems(true);
    const app = await start(drawn);
    expect(stopBlock(app.page)).toEqual([]);
    await settle(300);
    const before = net.traffic.length;
    await submit(app);
    expect(net.traffic.slice(before)).toContain(INSTANCE_READ);
    expect(stopBlock(app.page)).toEqual([]);
    expect((await copyAsLeft(c.userId))?.stop).toBe(false);
  }, 180_000);

  it("the other order, the other tab's stop landing after the submit's read, as the instance's read leaves: the instance's and the keys' reads leave, then the vault opens read-only with the stop, the copy is kept with its stop and its change, and no sync, push or rules' read is sent", async () => {
    const c = await copyWithItems(true);
    net.answer = (route) => (route === "GET /api/v1/account/keys" ? new Response(JSON.stringify(c.keys), { status: 200, headers: { "Content-Type": "application/json" } }) : undefined);
    const app = await start(drawn);
    expect(stopBlock(app.page), "the ordinary card").toEqual([]);
    await settle(300);
    const inner = globalThis.fetch;
    let armed = true;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url, "https://vault.example.org").pathname}`;
      if (armed && route === INSTANCE_READ) {
        armed = false;
        // The other tab's sync met the jump just now: only the copy's own mark records it here.
        const cache = await openVaultCache(c.userId);
        expect(await cache.setRestoreStop(markAt(c.cursor))).toBe(true);
        cache.close();
      }
      return inner(url, init);
    });
    const before = net.traffic.length;
    await submit(app);
    await settle(1200);
    const after = net.traffic.slice(before);
    expect(armed, "the stop landed at the instance's read").toBe(false);
    // The open stopped vault then reads the account's reset requests, which a stopped copy still sends (decided on 26 November 2026).
    expect(after, "what leaves in this order").toEqual([INSTANCE_READ, "GET /api/v1/account/keys", "GET /api/v1/account/recovery-requests"]);
    expect(after.filter((r) => r === SYNC || r === PUSH || r === POLICY_READ)).toEqual([]);
    expect(app.page.textContent ?? "", "the vault opens").toContain(TAKEN);
    expect(stopBlock(app.page), "with the stop").toEqual(LINES);
    expect(await copyAsLeft(c.userId), "kept with its stop and its change").toEqual({ stop: true, waiting: 1 });
  }, 180_000);

  it("the vault's own opening in that order (asked to open online, the copy's own mark found as it opens): it opens as the stopped copy, so the vault says it was opened from a stopped copy and its settings carry no keeper of the copy", async () => {
    const c = await copyWithItems(true);
    const cache = await openVaultCache(c.userId);
    expect(await cache.setRestoreStop(markAt(c.cursor))).toBe(true);
    cache.close();
    expect(restoreStopped(c.userId), "only the copy's own mark tells it").toBe(false);
    const copy = await openFromCopy({ keys: c.keys, pins: c.ctx.pins, origin: ORIGIN, userId: c.userId, password: PASSWORD, knownIdentityPub: null });
    if (copy.kind !== "opened") throw new Error(copy.kind);
    const r = await enterVault(c.ctx, { opened: copy.opened, keys: copy.keys, wrap: copy.wrap, email: "alice@example.org", pin: copy.pin, cardNotice: null, mode: "online" });
    try {
      expect(r.meta.openedFrom, "opened from the stopped copy").toBe("restored_copy");
      expect(r.meta.settings.copy, "no keeper of the copy").toBeUndefined();
      expect(r.store.readOnlyCopyReason()).toBe("restored");
    } finally {
      r.store.close();
    }
    expect(await copyAsLeft(c.userId), "kept with its stop and its change").toEqual({ stop: true, waiting: 1 });
  }, 180_000);
});

describe("the submit's read of the copy's stop is bounded as the start's read is", () => {
  it("a read that does not come back within its bound answers that nothing was read (the submit then unlocks, as the start goes on); a read in time answers what it read", async () => {
    vi.useFakeTimers();
    try {
      let settled: string | null = null;
      const never = copyStopWithin("u", { read: () => new Promise(() => {}) });
      void never.then((s) => (settled = s));
      await vi.advanceTimersByTimeAsync(START_STOP_READ_MS - 1);
      expect(settled, "not before its bound").toBeNull();
      await vi.advanceTimersByTimeAsync(1);
      expect(await never).toBe("not_read");
    } finally {
      vi.useRealTimers();
    }
    expect(await copyStopWithin("u", { read: async () => "stopped" })).toBe("stopped");
    expect(await copyStopWithin("u", { read: async () => "not_stopped" })).toBe("not_stopped");
    expect(await copyStopWithin("u", { read: () => Promise.reject(new Error("x")) }), "a read that fails: as a copy that cannot be read").toBe("not_stopped");
  });
});
