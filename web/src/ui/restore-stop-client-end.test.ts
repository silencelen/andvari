import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { readFileSync } from "node:fs";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { ApiClient } from "../api/client";
import { ALICE, BOB, browser, FakeSyncServer, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { markRestoreStop, onRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { ServerCounterJumpedError, type VaultStore } from "../vault/store";
import { clientEndWaitsForStop, listenForRestoreStop } from "./opensession";
import { aliceAfterBackup, failingOpens, login, markAt, RESTORE_JUMP, webStorage } from "./restorestop.testkit";

/**
 * An end of the session this browser makes by itself (App's endByClient: the pinned card names the account as the
 * operator, a recovery kit not confirmed in time) over a copy stopped after a jump of the server's counter
 * (vault/restorestop.ts): it waits for the stop, so nothing is revoked, signed out or deleted, and the open store freezes
 * as the stopped copy. Over a real copy and a real store. No case draws App: the chain from App's handlers to its
 * sign-out is held by these cases of the function and by the pin of App's source below.
 */
const g = globalThis as { indexedDB?: IDBFactory };

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

/** Alice's open vault over her copy (its keys row and an item), the copy's own mark and the localStorage mark as asked. */
async function openCopy(opts: { copyMark: boolean; localMark: boolean }) {
  const server = new FakeSyncServer();
  localStorage.setItem(`andvari.cacheOptIn.${ALICE}`, "1"); // the copy on for this account here
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, person(ALICE), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.sync();
  if (opts.copyMark) expect(await cache.setRestoreStop(markAt(10))).toBe(true);
  if (opts.localMark) markRestoreStop(ALICE, markAt(10));
  return { server, store: alice.store, cache, writes: server.writes.length };
}

async function copyHolds(): Promise<{ items: number; mark: boolean }> {
  const c = await openVaultCache(ALICE);
  try {
    return { items: (await c.envelopes()).length, mark: (await c.restoreStop()) !== null };
  } finally {
    c.close();
  }
}

describe("an end this browser makes by itself waits for a stop", () => {
  it("both marks: the end waits and the store freezes as the stopped copy", async () => {
    const s = await openCopy({ copyMark: true, localMark: true });
    expect(await clientEndWaitsForStop(ALICE, s.store)).toBe(true);
    expect(s.store.readOnlyCopyReason()).toBe("restored");
    expect(s.server.writes.length).toBe(s.writes);
  });

  it("the copy's mark only, the browser refusing the localStorage key, the store not frozen: the end waits, the store freezes as restored and this tab's listeners are told, the copy keeps its items and its mark, nothing is sent", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const s = await openCopy({ copyMark: true, localMark: false });
    expect(s.store.isReadOnlyCopy()).toBe(false);
    expect(restoreStopped(ALICE)).toBe(false);
    const told: string[] = [];
    const stop = onRestoreStop((u) => told.push(u));
    try {
      expect(await clientEndWaitsForStop(ALICE, s.store)).toBe(true);
    } finally {
      stop();
    }
    expect(s.store.readOnlyCopyReason()).toBe("restored");
    expect(told).toEqual([ALICE]);
    s.cache.close();
    expect(await copyHolds()).toEqual({ items: 1, mark: true });
    expect(s.server.writes.length).toBe(s.writes);
  });

  it("a copy whose opens fail, no localStorage mark: the end goes on (only the browser's own mark makes a copy that cannot be read a stopped one), the store is not frozen, and the wait itself deletes nothing", async () => {
    const real = g.indexedDB!;
    const s = await openCopy({ copyMark: true, localMark: false });
    const failing = failingOpens(real);
    g.indexedDB = failing.factory;
    expect(await clientEndWaitsForStop(ALICE, s.store)).toBe(false);
    expect(failing.opens()).toBeGreaterThan(0);
    g.indexedDB = real;
    expect(s.store.isReadOnlyCopy()).toBe(false);
    s.cache.close();
    expect(await copyHolds()).toEqual({ items: 1, mark: true });
  });

  it("an account that is not stopped (the control): the end goes on, the store as it was", async () => {
    const s = await openCopy({ copyMark: false, localMark: false });
    expect(await clientEndWaitsForStop(ALICE, s.store)).toBe(false);
    expect(s.store.isReadOnlyCopy()).toBe(false);
    expect(await clientEndWaitsForStop(null, null)).toBe(false);
  });
});

/** A store as far as the wait sees it: it only records the freezes it is told. */
function freezesOnly(): { store: Pick<VaultStore, "freezeAsReadOnlyCopy">; freezes: string[] } {
  const freezes: string[] = [];
  return { store: { freezeAsReadOnlyCopy: (r?: string) => void freezes.push(r ?? "forked") } as Pick<VaultStore, "freezeAsReadOnlyCopy">, freezes };
}

describe("only the browser's own mark makes a copy that cannot be read a stopped one", () => {
  it("an end by itself with no localStorage mark, over a copy whose opens fail: the end goes on and the store stays as it was (with the localStorage mark, the same end waits and freezes the store)", async () => {
    const real = g.indexedDB!;
    const s = await openCopy({ copyMark: false, localMark: true });
    const failing = failingOpens(real);
    g.indexedDB = failing.factory;
    // Control: with the localStorage mark, the end waits and freezes the open store as the stopped copy.
    const control = freezesOnly();
    expect(await clientEndWaitsForStop(ALICE, control.store)).toBe(true);
    expect(control.freezes).toEqual(["restored"]);

    localStorage.removeItem(RESTORE_STOP_PREFIX + ALICE);
    expect(restoreStopped(ALICE)).toBe(false);
    expect(await clientEndWaitsForStop(ALICE, s.store)).toBe(false);
    expect(failing.opens()).toBeGreaterThan(0);
    g.indexedDB = real;
    expect(s.store.isReadOnlyCopy()).toBe(false);
  });
});

/**
 * A second tab of the same browser over the same copy, whose storage refuses the localStorage mark, opened before the first
 * tab's stop: the first tab stops by its own sync (the stop's course: a server put back from a backup with a jump).
 */
async function secondTabBeforeTheStop() {
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  localStorage.setItem(`andvari.cacheOptIn.${ALICE}`, "1"); // the copy on for this account here
  const { server, alice, backup } = await aliceAfterBackup();
  const second = await browser(server, alice.person, alice.contacts, { cache: await openVaultCache(ALICE), again: alice.profile });
  const stop = async () => {
    server.restoreTo(backup, RESTORE_JUMP);
    expect(await alice.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    // What the first tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
    resetRestoreStopHoldsForTest();
    expect(restoreStopped(ALICE), "the browser refuses the mark").toBe(false);
  };
  return { server, first: alice, second, stop };
}

describe("a second tab's end by itself after the first tab's stop, its storage refusing the mark", () => {
  it("while its copy reads: before the stop the end goes on; after it the end waits, the second tab's store freezes as the stopped copy, and nothing is sent (so already)", async () => {
    const t = await secondTabBeforeTheStop();
    // Before the stop: the same tab's end goes on.
    expect(await clientEndWaitsForStop(ALICE, t.second.store)).toBe(false);
    expect(t.second.store.isReadOnlyCopy()).toBe(false);
    await t.stop();
    const writes = t.server.writes.length;
    expect(await clientEndWaitsForStop(ALICE, t.second.store)).toBe(true);
    expect(t.second.store.readOnlyCopyReason()).toBe("restored");
    expect(t.server.writes.length).toBe(writes);
  });

  it("while its copy cannot be read (the opens fail): the end goes on, and its store stays as it was (with the copy readable, the same end waits and freezes)", async () => {
    const real = g.indexedDB!;
    const t = await secondTabBeforeTheStop();
    await t.stop();
    // Control: the copy readable, the end waits and freezes.
    const control = freezesOnly();
    expect(await clientEndWaitsForStop(ALICE, control.store)).toBe(true);
    expect(control.freezes).toEqual(["restored"]);
    // The control read the copy's stop and holds it for its tab; the course below is a tab that never read it.
    resetRestoreStopHoldsForTest();

    const failing = failingOpens(real);
    g.indexedDB = failing.factory;
    expect(await clientEndWaitsForStop(ALICE, t.second.store)).toBe(false);
    expect(failing.opens()).toBeGreaterThan(0);
    g.indexedDB = real;
    expect(t.second.store.isReadOnlyCopy()).toBe(false);
  });
});

describe("a stopped copy beside an account that is not stopped", () => {
  it("Alice's stop told in a tab where Bob's vault is open does not freeze Bob's store and cuts nothing (Bob's own stop told there freezes it) (so already)", async () => {
    await openCopy({ copyMark: true, localMark: false });
    const bob = await browser(new FakeSyncServer(), person(BOB), []);
    let cuts = 0;
    const client = { cutLiveTraffic: () => void cuts++ } as unknown as ApiClient;
    const told: VaultStore[] = [];
    const stop = listenForRestoreStop({ client }, BOB, () => bob.store, (s) => told.push(s));
    try {
      markRestoreStop(ALICE, markAt(10));
      expect(restoreStopped(ALICE)).toBe(true);
      expect(bob.store.isReadOnlyCopy()).toBe(false);
      expect({ told: told.length, cuts }).toEqual({ told: 0, cuts: 0 });
      // Control: Bob's own stop told in the same tab.
      markRestoreStop(BOB, markAt(10));
      expect(bob.store.readOnlyCopyReason()).toBe("restored");
      expect({ told: told.length, cuts }).toEqual({ told: 1, cuts: 1 });
    } finally {
      stop();
    }
  });

  it("Bob's end by himself goes on while Alice's two marks stand (Alice's own end waits) (so already)", async () => {
    const alice = await openCopy({ copyMark: true, localMark: true });
    localStorage.setItem(`andvari.cacheOptIn.${BOB}`, "1");
    const bob = await browser(alice.server, person(BOB), [], { cache: await openVaultCache(BOB) });
    await bob.store.save(null, login("bob's"));
    await bob.store.sync();
    expect(await clientEndWaitsForStop(BOB, bob.store)).toBe(false);
    expect(bob.store.isReadOnlyCopy()).toBe(false);
    // Control: Alice's own end waits.
    expect(await clientEndWaitsForStop(ALICE, alice.store)).toBe(true);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
  });
});

describe("App's end by itself asks for the stop before it counts or signs out", () => {
  it("inside endByClient the wait stands after the open vault's freeze, before the count and before every sign-out", () => {
    const app = readFileSync(new URL("./App.tsx", import.meta.url), "utf8");
    const body = app.slice(app.indexOf("const endByClient = useCallback("), app.indexOf("const liveUserId = "));
    const wait = body.indexOf('if (await clientEndWaitsForStop(uid, p.kind === "vault" ? p.store : null)) return;');
    expect(wait).toBeGreaterThan(-1);
    expect(body.indexOf('p.store.freezeAsReadOnlyCopy("ended");')).toBeLessThan(wait);
    expect(wait).toBeLessThan(body.indexOf("await unsentChangeCount(uid)"));
    const signOuts = [...body.matchAll(/signOut\(/g)].map((m) => m.index ?? -1);
    expect(signOuts.length).toBeGreaterThan(0);
    for (const at of signOuts) expect(wait).toBeLessThan(at);
    expect(wait).toBeLessThan(body.indexOf("revokeForSignOut("));
  });
});
