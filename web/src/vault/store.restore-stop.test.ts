import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import type { ItemDoc, SyncResponse } from "../api/types";
import type { Refusal } from "../api/wireids";
import { initSodium } from "../crypto/sodium";
import { wipeVaultCache } from "../ui/session";
import { useTabLocks, webLockRegistry } from "../ui/weblocks.testkit";
import { ALICE, BOB, browser, type Browser, contact, family, FakeSyncServer, type FakeSnapshot, freshDb, heldOf, listed, noticesOf, person } from "./fakesyncserver.testkit";
import { openVaultCache, vaultDbName, type VaultCache } from "./idbcache";
import { clearRestoreStop, counterJumped, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, ServerCounterJumpedError, SyncIntegrityError, type VaultStore } from "./store";

/**
 * A browser with its offline copy, after the operator put the server back from a backup (decided on 24 November 2026:
 * every browser with its copy stops, and the stop lasts until its person signs out). The restore command moves the
 * server's change counter far ahead; the browser notices the jump at its next sync, takes nothing of that answer, keeps
 * what it holds, and from then on sends nothing for that account. Over the real store, the real IndexedDB copy and the
 * shared fake server; nothing of the store is replaced. These tests are about what the honest app does with a server's
 * data: a server that serves another page is out of reach of every one of them.
 */

/** The browser's localStorage: one per test, as a fresh browser profile has. [refusesWrites]: one whose quota is spent. */
function webStorage(refusesWrites = false): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => {
      if (refusesWrites) throw new Error("QuotaExceededError");
      m.set(k, v);
    },
  } as Storage;
}

const DAY = 86_400_000;

/** The name of the copy's cross-tab lock (VaultStore.withCacheLock). */
const cacheLock = (userId: string): string => `andvari-cache-${userId}`;

/** What the copy holds, row by row: compared before and after a sync that must change nothing of it. */
async function copyRows(cache: VaultCache): Promise<unknown> {
  return {
    cursor: await cache.cursor(),
    items: (await cache.envelopes()).map((e) => [e.itemId, e.rev, e.deleted]).sort(),
    held: (await cache.heldVaults()).map((h) => [h.vault.vaultId, h.expungeAt, h.items.length]).sort(),
    pending: (await cache.pending()).map((m) => m.mutationId).sort(),
    staged: (await cache.stagedDenied()).map((m) => m.mutationId).sort(),
    stop: await cache.restoreStop(),
  };
}

/** A held copy of a vault this account was removed from, kept in the copy until [expungeAt]. */
function heldRecord(vaultId: string, expungeAt: number) {
  return { vault: { vaultId, type: "shared", rev: 1, metaBlob: "", createdAt: 0 }, grant: null, items: [], reason: "removed" as const, verified: false, parked: [], expungeAt, cachedName: "gone" };
}

/** The store's item wire (in this kit, the fake server's wire), on which the store installed its handler of refused ids. */
const wireOf = (store: VaultStore) => (store as unknown as { api: { onRefusedIds?: (endpoint: string, refused: Refusal[]) => void } }).api;

/** A fake server whose next append to a vault's history is neither stored nor answered (the network dropped it). */
class AppendLosingServer extends FakeSyncServer {
  loseNextAppend = false;
  override wireFor(userId: string) {
    const wire = super.wireFor(userId);
    const append = wire.appendLog.bind(wire);
    wire.appendLog = async (vaultId, req) => {
      if (this.loseNextAppend) {
        this.loseNextAppend = false;
        throw new ApiError(0, "network", "no answer");
      }
      return append(vaultId, req);
    };
    return wire;
  }
}

/**
 * Alice's browser with its copy owning a shared vault with Bob in it, and her removal of Bob held to be sent again: its
 * append went out and no answer came back (nothing was stored).
 */
async function aliceWithHeldRemoval() {
  const server = new AppendLosingServer();
  const a = person(ALICE);
  const b = person(BOB);
  await browser(server, b, [contact(a, "Alice")]);
  const cache = await openVaultCache(ALICE);
  const contacts = [contact(b, "Bob")];
  const alice = await browser(server, a, contacts, { cache });
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  server.loseNextAppend = true;
  expect(await outcomeOf(alice.store.removeVaultMember(old, BOB))).toMatchObject({ name: "ChangeNotStoredError" });
  expect(alice.shared.logs.holds(old)).toBe(true);
  return { server, cache, alice, old, contacts };
}

/** The appends to a vault's history among [writes]. */
const historyWrites = (writes: string[]): string[] => writes.filter((w) => w.startsWith("log-"));

const login = (name: string): ItemDoc => ({ type: "login", name, login: { username: "alice", password: `pw-${name}` } }) as ItemDoc;

/** The smallest jump the server's restore command makes. */
const RESTORE_JUMP = 1_000_000_000;

/** What a promise came to: "resolved", or what it rejected with. */
const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

const names = (b: Browser): string[] => b.store.list().map((i) => i.doc.name).sort();

/**
 * Alice's browser with its copy: two items saved and synced, the server's state then kept as a backup, and a third item
 * saved and synced after it (the restored server will not have it). [userId]: another account's browser brought to the
 * same state by the same steps, on a server of its own.
 */
async function aliceAfterBackup(userId: string = ALICE): Promise<{ server: FakeSyncServer; cache: VaultCache; alice: Browser; backup: FakeSnapshot; cursor: number; thirdId: string }> {
  const server = new FakeSyncServer();
  const cache = await openVaultCache(userId);
  const alice = await browser(server, person(userId), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.save(null, login("two"));
  await alice.store.sync();
  const backup = server.snapshot();
  await alice.store.save(null, login("three"));
  await alice.store.sync();
  const thirdId = alice.store.list().find((i) => i.doc.name === "three")!.itemId;
  return { server, cache, alice, backup, cursor: await cache.cursor(), thirdId };
}

/** The same browser profile opened again on the same copy: a reload, a second tab, or the browser opened again. */
async function again(server: FakeSyncServer, alice: Browser, sync = false): Promise<Browser> {
  return browser(server, alice.person, [], { cache: await openVaultCache(ALICE), again: alice.profile, sync });
}

/**
 * A second tab of Alice's, open before any stop, whose next pull gets an ordinary answer with a row its copy does not
 * hold yet (an item another browser of Alice's, one without a copy, saved). [heldUntil]: the copy also holds a held copy
 * of a vault until then, put there before the tab opened.
 */
async function secondTabWithNewRow(heldUntil?: number) {
  const base = await aliceAfterBackup();
  const heldId = crypto.randomUUID();
  if (heldUntil !== undefined) await base.cache.putHeld(heldRecord(heldId, heldUntil));
  const tab2 = await again(base.server, base.alice, true);
  const elsewhere = await browser(base.server, base.alice.person, [], { again: base.alice.profile });
  await elsewhere.store.save(null, login("remote"));
  const remoteId = elsewhere.store.list().find((i) => i.doc.name === "remote")!.itemId;
  return { ...base, tab2, remoteId, heldId };
}

/** Removes one row of the copy's kv store directly, as a browser that lost it would (only that row; the copy stays). */
async function dropCopyRow(userId: string, key: string): Promise<void> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = indexedDB.open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  await new Promise<void>((resolve, reject) => {
    const tx = db.transaction("kv", "readwrite");
    tx.objectStore("kv").delete(key);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
  db.close();
}

describe("a browser with its offline copy meets the jump of a restored server", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
    vi.stubGlobal("localStorage", webStorage());
  });
  afterEach(() => {
    resetRestoreStopHoldsForTest();
  });

  it("stops at the sync that meets the jump: takes nothing of it, keeps what it holds, and sends nothing more", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.save(null, login("two"));
    await alice.store.sync();
    const backup = server.snapshot();
    await alice.store.save(null, login("three"));
    await alice.store.sync();
    const cursorBefore = await cache.cursor();
    const third = alice.store.list().find((i) => i.doc.name === "three")!;
    expect(third).toBeDefined();

    server.restoreTo(backup, RESTORE_JUMP);
    const outcome = await alice.store.sync().then(
      () => "resolved",
      (e: unknown) => e,
    );

    expect(outcome).toMatchObject({ name: "ServerCounterJumpedError" });
    // Nothing of the answer was taken: the third item is still listed and still in the copy, and the copy's cursor stands.
    expect(alice.store.list().map((i) => i.doc.name).sort()).toEqual(["one", "three", "two"]);
    expect((await cache.envelopes()).map((e) => e.itemId)).toContain(third.itemId);
    expect(await cache.cursor()).toBe(cursorBefore);
    expect(alice.store.isReadOnlyCopy()).toBe(true);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    // Nothing more leaves: a save refuses with the stop's reason, and the server records no write after the stop.
    const writesAtStop = server.writes.length;
    const refused = await alice.store.save(null, login("four")).then(
      () => null,
      (e: unknown) => e,
    );
    expect(refused).toBeInstanceOf(ReadOnlyCopyError);
    expect((refused as ReadOnlyCopyError).reason).toBe("restored");
    await alice.store.sync();
    expect(server.writes.length).toBe(writesAtStop);
  });

  it("writes both marks: the localStorage mark every tab's transport reads, and the copy's own", async () => {
    const { server, cache, alice, backup, cursor } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    await outcomeOf(alice.store.sync());
    expect(restoreStopped(ALICE)).toBe(true);
    expect(JSON.parse(localStorage.getItem(RESTORE_STOP_PREFIX + ALICE)!)).toMatchObject({ cursor, served: backup.rev + RESTORE_JUMP });
    expect(await cache.restoreStop()).toMatchObject({ cursor, served: backup.rev + RESTORE_JUMP });
    // Another account of the same browser is not stopped.
    expect(restoreStopped(BOB)).toBe(false);
  });

  it("the 410 road: a cursor the server no longer keeps, then the full list at the jump, stops and applies nothing", async () => {
    const { server, cache, alice, backup, cursor, thirdId } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    server.oldest = server.rev; // the cursor is below what the server keeps: 410, then the full list
    const syncsBefore = server.syncs;
    expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(server.syncs - syncsBefore).toBe(2); // the 410 and the full list, nothing after
    expect(names(alice)).toEqual(["one", "three", "two"]);
    expect((await cache.envelopes()).map((e) => e.itemId)).toContain(thirdId);
    expect(await cache.cursor()).toBe(cursor);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
  });

  it("the 410 road keeps a shared vault as it was: nothing is taken aside, held or noticed", async () => {
    const bobCache = await openVaultCache(BOB);
    const { server, bob, old } = await family(bobCache);
    const backup = server.snapshot();
    server.restoreTo(backup, RESTORE_JUMP);
    server.oldest = server.rev;
    expect(await outcomeOf(bob.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(listed(bob.store, old)).toBe(true);
    expect(heldOf(bob)).toEqual([]);
    expect(noticesOf(bob, old)).toEqual([]);
    expect(bob.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(BOB)).toBe(true);
  });

  it("choice 3: a browser that synced only before the backup was taken stops too", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.sync();
    const backup = server.snapshot(); // this browser holds nothing newer than the backup
    server.restoreTo(backup, RESTORE_JUMP);
    expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    expect(names(alice)).toEqual(["one"]);
  });

  describe("the served number of the last jump", () => {
    it("the pure rule: a cursor above zero, and the served number a safe whole number above it", () => {
      expect(counterJumped(10, 11)).toBe(true);
      expect(counterJumped(10, Number.MAX_SAFE_INTEGER)).toBe(true);
      expect(counterJumped(10, 10)).toBe(false);
      expect(counterJumped(10, 9)).toBe(false);
      expect(counterJumped(10, 0)).toBe(false);
      expect(counterJumped(0, 2 * RESTORE_JUMP)).toBe(false);
      expect(counterJumped(0, 0)).toBe(false);
      for (const v of [null, undefined, 10.5, -1, Number.MAX_SAFE_INTEGER + 1, Infinity, NaN, "11"]) expect(counterJumped(10, v as never), String(v)).toBe(false);
    });

    it("the field at the cursor goes on; one above stops", async () => {
      const { server, cache, alice } = await aliceAfterBackup();
      const c1 = await cache.cursor();
      server.rev = c1 + 7;
      server.lastJumpRev = c1;
      await alice.store.sync();
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      const c2 = await cache.cursor();
      expect(c2).toBe(c1 + 7);
      server.rev = c2 + 7;
      server.lastJumpRev = c2 + 1;
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(await cache.cursor()).toBe(c2);
    });

    it("a counter that went back answers as today: the rollback guard, no stop", async () => {
      const { server, cache, alice, cursor } = await aliceAfterBackup();
      server.rev = cursor - 1;
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(SyncIntegrityError);
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
      expect(await cache.cursor()).toBe(cursor);
    });

    it("a pull from zero never stops, however high the server's counter", async () => {
      const server = new FakeSyncServer();
      server.jumpCounter(3 * RESTORE_JUMP);
      const alice = await browser(server, person(ALICE), [], { cache: await openVaultCache(ALICE) });
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      await alice.store.save(null, login("one"));
      expect(names(alice)).toEqual(["one"]);
      expect(restoreStopped(ALICE)).toBe(false);
    });

    it("a browser without its offline copy never stops: it takes what the server serves, as today", async () => {
      const server = new FakeSyncServer();
      const alice = await browser(server, person(ALICE), []); // no copy: a NullCache store
      await alice.store.save(null, login("one"));
      await alice.store.sync();
      server.jumpCounter(RESTORE_JUMP);
      await alice.store.sync();
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
    });
  });

  it("a reload: the store opened again on the stopped copy is frozen at hydrate and asks nothing of the server", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    await outcomeOf(alice.store.sync());
    const syncs = server.syncs;
    const writes = server.writes.length;
    const reloaded = await again(server, alice);
    expect(reloaded.store.isReadOnlyCopy()).toBe(true);
    expect(reloaded.store.readOnlyCopyReason()).toBe("restored");
    expect(names(reloaded)).toEqual(["one", "three", "two"]);
    await reloaded.store.sync();
    expect(await outcomeOf(reloaded.store.save(null, login("four")))).toBeInstanceOf(ReadOnlyCopyError);
    expect(server.syncs).toBe(syncs);
    expect(server.writes.length).toBe(writes);
  });

  it("a second tab of the same account, open before the stop: its next save and sync send nothing", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    const tab2 = await again(server, alice, true);
    expect(tab2.store.isReadOnlyCopy()).toBe(false);
    server.restoreTo(backup, RESTORE_JUMP);
    await outcomeOf(alice.store.sync());
    const syncs = server.syncs;
    const writes = server.writes.length;
    const refused = await outcomeOf(tab2.store.save(null, login("from tab 2")));
    expect(refused).toBeInstanceOf(ReadOnlyCopyError);
    expect((refused as ReadOnlyCopyError).reason).toBe("restored");
    await tab2.store.sync();
    expect(tab2.store.readOnlyCopyReason()).toBe("restored");
    expect(server.syncs).toBe(syncs);
    expect(server.writes.length).toBe(writes);
  });

  it("a second tab, with the localStorage mark lost: the copy's own mark, read under the lock, stops its queue", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    const tab2 = await again(server, alice, true);
    server.restoreTo(backup, RESTORE_JUMP);
    await outcomeOf(alice.store.sync());
    localStorage.removeItem(RESTORE_STOP_PREFIX + ALICE);
    const syncs = server.syncs;
    const writes = server.writes.length;
    await tab2.store.sync();
    expect(tab2.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(ALICE)).toBe(true); // raised again from the copy's mark
    expect(server.syncs).toBe(syncs);
    expect(server.writes.length).toBe(writes);
  });

  describe("a browser closed and opened again", () => {
    it("with its localStorage mark lost: frozen at hydrate by the copy's mark, which raises the localStorage mark again", async () => {
      const { server, alice, backup } = await aliceAfterBackup();
      server.restoreTo(backup, RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      localStorage.removeItem(RESTORE_STOP_PREFIX + ALICE);
      const syncs = server.syncs;
      const reopened = await again(server, alice);
      expect(reopened.store.readOnlyCopyReason()).toBe("restored");
      expect(restoreStopped(ALICE)).toBe(true);
      await reopened.store.sync();
      expect(server.syncs).toBe(syncs);
    });

    it("with its copy's mark lost: frozen at hydrate by the localStorage mark, which writes the copy's mark again", async () => {
      const { server, alice, backup } = await aliceAfterBackup();
      server.restoreTo(backup, RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      await dropCopyRow(ALICE, "restoreStop");
      const reopened = await again(server, alice);
      expect(reopened.store.readOnlyCopyReason()).toBe("restored");
      expect(await (await openVaultCache(ALICE)).restoreStop()).not.toBeNull();
    });

    it("with both marks lost: the cursor did not move, so the next pull meets the jump again and stops", async () => {
      const { server, alice, backup, cursor } = await aliceAfterBackup();
      server.restoreTo(backup, RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      localStorage.removeItem(RESTORE_STOP_PREFIX + ALICE);
      await dropCopyRow(ALICE, "restoreStop");
      const reopened = await again(server, alice);
      expect(reopened.store.isReadOnlyCopy()).toBe(false);
      expect(await (await openVaultCache(ALICE)).cursor()).toBe(cursor);
      expect(await outcomeOf(reopened.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(names(reopened)).toEqual(["one", "three", "two"]);
      expect(restoreStopped(ALICE)).toBe(true);
    });
  });

  it("choice 4: a save and a deletion the server took after the backup stay so in the copy after the stop", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.save(null, login("two"));
    await alice.store.sync();
    const backup = server.snapshot();
    const twoId = alice.store.list().find((i) => i.doc.name === "two")!.itemId;
    await alice.store.save(null, login("three")); // taken by the server, which then loses it
    await alice.store.remove(twoId); // taken by the server too
    expect([...server.items.values()].find((i) => i.itemId === twoId)?.deleted).toBe(true);
    const threeId = alice.store.list().find((i) => i.doc.name === "three")!.itemId;
    server.restoreTo(backup, RESTORE_JUMP); // the restored server holds "two" again and no "three"
    expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(names(alice)).toEqual(["one", "three"]);
    const held = (await cache.envelopes()).filter((e) => !e.deleted).map((e) => e.itemId);
    expect(held).toContain(threeId);
    expect(held).not.toContain(twoId);
    // A reload finds the same: the backup file is made from this list.
    expect(names(await again(server, alice))).toEqual(["one", "three"]);
  });

  describe("what must stay as it is", () => {
    it("a copy read-only because its identity forked keeps that reason, also when a jump follows", async () => {
      const { server, cache, alice, cursor } = await aliceAfterBackup();
      alice.store.freezeAsReadOnlyCopy("forked");
      server.jumpCounter(RESTORE_JUMP);
      await alice.store.sync(); // a forked copy asks nothing, so it cannot meet the jump
      expect(alice.store.readOnlyCopyReason()).toBe("forked");
      expect(await cache.cursor()).toBe(cursor);
      // And a stop mark found later (another tab's) leaves the fork's reason.
      alice.store.freezeAsReadOnlyCopy("restored");
      expect(alice.store.readOnlyCopyReason()).toBe("forked");
      const refused = await outcomeOf(alice.store.save(null, login("x")));
      expect((refused as ReadOnlyCopyError).reason).toBe("forked");
    });

    it("a copy whose session the server ended reads as today, and a stop that follows says more than the end", async () => {
      const { alice } = await aliceAfterBackup();
      alice.store.freezeAsReadOnlyCopy("ended");
      expect(alice.store.readOnlyCopyReason()).toBe("ended");
      expect(names(alice)).toEqual(["one", "three", "two"]);
      expect(restoreStopped(ALICE)).toBe(false);
      expect((await outcomeOf(alice.store.save(null, login("x"))) as ReadOnlyCopyError).reason).toBe("ended");
      alice.store.freezeAsReadOnlyCopy("restored");
      expect(alice.store.readOnlyCopyReason()).toBe("restored");
      alice.store.freezeAsReadOnlyCopy("ended");
      expect(alice.store.readOnlyCopyReason()).toBe("restored");
    });
  });

  describe("a dishonest server's data (the honest app's answers to it)", () => {
    it("1: a jump when nothing was restored stops the browser just the same", async () => {
      const { server, alice } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP); // nothing put back: only the counter moved
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(names(alice)).toEqual(["one", "three", "two"]);
    });

    it("2: a jump served to one tab's request and not to the next: the other tab sends nothing either", async () => {
      const { server, alice } = await aliceAfterBackup();
      const tab2 = await again(server, alice, true);
      let first = true;
      server.tamper = (r: SyncResponse) => {
        if (!first) return r;
        first = false;
        return { ...r, rev: r.rev + RESTORE_JUMP, lastJumpRev: r.rev + RESTORE_JUMP };
      };
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      const syncs = server.syncs;
      await tab2.store.sync();
      expect(server.syncs).toBe(syncs);
      expect(tab2.store.readOnlyCopyReason()).toBe("restored");
    });

    it("3: a jump served, then taken back: the stop holds whatever the server serves later", async () => {
      const { server, alice, cursor } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      server.rev = cursor; // the old number again
      server.lastJumpRev = 0; // and the field taken back
      const syncs = server.syncs;
      await alice.store.sync();
      expect(alice.store.readOnlyCopyReason()).toBe("restored");
      expect((await again(server, alice)).store.readOnlyCopyReason()).toBe("restored");
      expect(server.syncs).toBe(syncs);
    });

    it("4: a server put back without the command (no jump) answers as today: the rollback guard, no stop", async () => {
      const { server, alice, backup } = await aliceAfterBackup();
      server.restoreTo(backup, 0);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(SyncIntegrityError);
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
    });

    it("6: a long absence: the counter far above the cursor with the field at or below it, repeated, is an ordinary step each time; its twin stops", async () => {
      const twin = await aliceAfterBackup(BOB);
      twin.server.rev = twin.cursor + 3 * RESTORE_JUMP;
      twin.server.lastJumpRev = twin.cursor + 1;
      expect(await outcomeOf(twin.alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(await twin.cache.cursor()).toBe(twin.cursor);

      const { server, cache, alice, cursor } = await aliceAfterBackup();
      expect(cursor).toBe(twin.cursor);
      const fields = [(c: number) => c, () => 0, (c: number) => c - 1];
      for (const field of fields) {
        const c = await cache.cursor();
        server.rev = c + 3 * RESTORE_JUMP;
        server.lastJumpRev = field(c);
        await alice.store.sync();
        expect(alice.store.isReadOnlyCopy()).toBe(false);
        expect(await cache.cursor()).toBe(c + 3 * RESTORE_JUMP);
      }
      expect(restoreStopped(ALICE)).toBe(false);
    });

    it("7: a full answer at the jump that no 410 asked for stops (the rule stands before the guards)", async () => {
      const { server, cache, alice, cursor } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      server.tamper = (r: SyncResponse) => ({ ...r, full: true });
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(await cache.cursor()).toBe(cursor);
    });

    it("7: a 410 answered by less than the full list at the jump stops too, and applies nothing", async () => {
      const { server, cache, alice, cursor } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      server.oldest = server.rev;
      server.tamper = (r: SyncResponse) => ({ ...r, full: false, items: [] });
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(names(alice)).toEqual(["one", "three", "two"]);
      expect(await cache.cursor()).toBe(cursor);
    });

    it("8: a bell after the stop asks nothing", async () => {
      const { server, alice } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      const syncs = server.syncs;
      alice.store.noteRev(server.rev + 5);
      await alice.store.sync();
      expect(server.syncs).toBe(syncs);
    });

    it("9: two steps: after the sign-out a fresh sign-in at zero is not stopped; a second jump stops it again", async () => {
      const { server, alice } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      // The person's sign-out: the copy's wipe (owed from its first line), then the mark (as App.signOut does).
      await wipeVaultCache(ALICE);
      clearRestoreStop(ALICE);
      const cache = await openVaultCache(ALICE);
      expect(await cache.cursor()).toBe(0);
      const fresh = await browser(server, alice.person, [], { cache, again: alice.profile });
      expect(fresh.store.isReadOnlyCopy()).toBe(false);
      expect(names(fresh)).toEqual(["one", "three", "two"]);
      await fresh.store.save(null, login("after"));
      server.jumpCounter(RESTORE_JUMP);
      expect(await outcomeOf(fresh.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    });

    it("9: two steps: after the sign-out, a counter set back below the new cursor answers as today", async () => {
      const { server, alice } = await aliceAfterBackup();
      server.jumpCounter(RESTORE_JUMP);
      await outcomeOf(alice.store.sync());
      await wipeVaultCache(ALICE);
      clearRestoreStop(ALICE);
      const cache = await openVaultCache(ALICE);
      const fresh = await browser(server, alice.person, [], { cache, again: alice.profile });
      server.rev = (await cache.cursor()) - 1;
      expect(await outcomeOf(fresh.store.sync())).toBeInstanceOf(SyncIntegrityError);
      expect(fresh.store.isReadOnlyCopy()).toBe(false);
    });

    it("10: the stop made in one tab while another tab's push is on its way: that push was sent before; nothing after it", async () => {
      const { server, cache, alice, backup } = await aliceAfterBackup();
      const tab2 = await again(server, alice, true);
      let release: () => void = () => {};
      let arrived: () => void = () => {};
      const atPush = new Promise<void>((r) => (arrived = r));
      server.beforePush = () => {
        arrived();
        return new Promise<void>((r) => (release = r));
      };
      const saving = outcomeOf(tab2.store.save(null, login("from tab 2")));
      await atPush;
      server.beforePush = null;
      server.restoreTo(backup, RESTORE_JUMP);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      const syncs = server.syncs;
      const writes = server.writes.length;
      release();
      await saving;
      expect(server.writes.length).toBe(writes + 1); // the push that had left before the stop, and nothing after it
      await tab2.store.sync();
      expect(await outcomeOf(tab2.store.save(null, login("later")))).toBeInstanceOf(ReadOnlyCopyError);
      expect(server.syncs).toBe(syncs);
      expect(server.writes.length).toBe(writes + 1);
      expect(tab2.store.readOnlyCopyReason()).toBe("restored");
      // The save the server took is held in the copy.
      const fromTab2 = tab2.store.list().find((i) => i.doc.name === "from tab 2");
      expect(fromTab2).toBeDefined();
      expect((await cache.envelopes()).map((e) => e.itemId)).toContain(fromTab2!.itemId);
    });
  });

  describe("another tab's stop while this tab's ordinary answer is on its way", () => {
    it("its localStorage mark written then: the commit is refused under the copy's real lock, nothing of the answer is kept, and nothing more is sent", async () => {
      const locks = webLockRegistry();
      const back = useTabLocks(locks.tab());
      try {
        const { server, cache, tab2, remoteId } = await secondTabWithNewRow();
        const cursor = await cache.cursor();
        let fired = false;
        server.tamper = (r: SyncResponse) => {
          if (!fired) {
            fired = true;
            localStorage.setItem(RESTORE_STOP_PREFIX + ALICE, JSON.stringify({ at: 1, cursor, served: cursor + RESTORE_JUMP }));
          }
          return r;
        };
        expect(await outcomeOf(tab2.store.sync())).toBe("resolved");
        expect(fired).toBe(true);
        const syncs = server.syncs;
        const writes = server.writes.length;
        expect(tab2.store.readOnlyCopyReason()).toBe("restored");
        expect(await cache.cursor()).toBe(cursor);
        expect((await cache.envelopes()).map((e) => e.itemId)).not.toContain(remoteId);
        expect(await outcomeOf(tab2.store.save(null, login("later")))).toBeInstanceOf(ReadOnlyCopyError);
        await tab2.store.sync();
        expect(server.syncs).toBe(syncs);
        expect(server.writes.length).toBe(writes);
        expect(locks.holders(cacheLock(ALICE))).toBe(0);
        // A reload shows only what the copy holds.
        expect(names(await again(server, tab2))).toEqual(["one", "three", "two"]);
      } finally {
        back();
      }
    });

    it("only the copy's own mark, written by another tab under the copy's lock: this tab's commit waits for the lock, then is refused", async () => {
      const locks = webLockRegistry();
      const back = useTabLocks(locks.tab());
      const otherTab = locks.tab();
      try {
        const { server, cache, tab2, remoteId } = await secondTabWithNewRow();
        const cursor = await cache.cursor();
        let written: Promise<unknown> | null = null;
        server.tamper = (r: SyncResponse) => {
          written ??= otherTab.request(cacheLock(ALICE), async () => {
            const other = await openVaultCache(ALICE);
            expect(await other.setRestoreStop({ at: 1, cursor, served: cursor + RESTORE_JUMP })).toBe(true);
            other.close();
          });
          return r;
        };
        expect(await outcomeOf(tab2.store.sync())).toBe("resolved");
        expect(written).not.toBeNull();
        await written;
        const syncs = server.syncs;
        const writes = server.writes.length;
        expect(tab2.store.readOnlyCopyReason()).toBe("restored");
        expect(restoreStopped(ALICE)).toBe(true); // raised again from the copy's mark
        expect(await cache.cursor()).toBe(cursor);
        expect((await cache.envelopes()).map((e) => e.itemId)).not.toContain(remoteId);
        await tab2.store.sync();
        expect(server.syncs).toBe(syncs);
        expect(server.writes.length).toBe(writes);
      } finally {
        back();
      }
    });

    it("after the refused commit nothing more of that sync runs: a held copy past its date stays in the copy, and every row stays as it was", async () => {
      const { server, cache, tab2, heldId } = await secondTabWithNewRow(Date.now() + DAY);
      const cursor = await cache.cursor();
      vi.useFakeTimers({ toFake: ["Date"] });
      try {
        vi.setSystemTime(Date.now() + 2 * DAY); // the held copy is past its date now: the rest of a sync would drop it
        server.tamper = (r: SyncResponse) => {
          localStorage.setItem(RESTORE_STOP_PREFIX + ALICE, JSON.stringify({ at: 1, cursor, served: cursor + RESTORE_JUMP }));
          return r;
        };
        const before = await copyRows(cache);
        expect((await cache.heldVaults()).map((h) => h.vault.vaultId)).toContain(heldId);
        expect(await outcomeOf(tab2.store.sync())).toBe("resolved");
        expect(tab2.store.readOnlyCopyReason()).toBe("restored");
        expect(await copyRows(cache)).toEqual(before);
      } finally {
        vi.useRealTimers();
      }
    });

    it("a stop found under the copy's lock before the flush, its localStorage mark refused: the sync ends there and resolves, and every row stays as it was", async () => {
      const { server, cache, alice, backup, tab2, heldId } = await secondTabWithNewRow(Date.now() + DAY);
      vi.stubGlobal("localStorage", webStorage(true));
      server.restoreTo(backup, RESTORE_JUMP);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      // What the first tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
      resetRestoreStopHoldsForTest();
      expect(restoreStopped(ALICE)).toBe(false); // the browser's storage refused the mark
      expect(await cache.restoreStop()).not.toBeNull(); // the copy holds its own
      vi.useFakeTimers({ toFake: ["Date"] });
      try {
        vi.setSystemTime(Date.now() + 2 * DAY);
        const before = await copyRows(cache);
        expect((await cache.heldVaults()).map((h) => h.vault.vaultId)).toContain(heldId);
        const syncs = server.syncs;
        const writes = server.writes.length;
        expect(await outcomeOf(tab2.store.sync())).toBe("resolved");
        expect(tab2.store.readOnlyCopyReason()).toBe("restored");
        expect(await copyRows(cache)).toEqual(before);
        expect(server.syncs).toBe(syncs);
        expect(server.writes.length).toBe(writes);
      } finally {
        vi.useRealTimers();
      }
    });

    it("a second tab with the stop's mark set asks for no pin refresh: its sync ends before anything", async () => {
      const { server, alice, backup } = await aliceAfterBackup();
      const tab2 = await again(server, alice, true);
      let refreshes = 0;
      tab2.store.attachPinRefresh(async () => {
        refreshes++;
      });
      server.restoreTo(backup, RESTORE_JUMP);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      const syncs = server.syncs;
      await tab2.store.sync();
      expect(refreshes).toBe(0);
      expect(tab2.store.readOnlyCopyReason()).toBe("restored");
      expect(server.syncs).toBe(syncs);
    });
  });

  describe("a held change of a vault's history (its answer lost) when the stop comes", () => {
    it("on a copy that did not stop, the re-send sends it again (the road the next case closes)", async () => {
      const { server, alice, old } = await aliceWithHeldRemoval();
      const at = server.writes.length;
      await alice.store.resendHeldChanges();
      expect(historyWrites(server.writes.slice(at))).toEqual([`log-remove:${old}`]);
    });

    it("after the stop, neither the re-send nor a new store over the same profile sends anything of that vault's history", async () => {
      const { server, alice, old, contacts } = await aliceWithHeldRemoval();
      const snap = server.snapshot();
      server.restoreTo(snap, RESTORE_JUMP);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      const at = server.writes.length;
      expect(await alice.store.resendHeldChanges()).toEqual([]);
      expect(historyWrites(server.writes.slice(at))).toEqual([]);
      // A reload: hydrate, the unlock's re-send and a sync, over the same browser profile and copy.
      const reloaded = await browser(server, alice.person, contacts, { cache: await openVaultCache(ALICE), again: alice.profile });
      expect(reloaded.store.readOnlyCopyReason()).toBe("restored");
      expect(await reloaded.store.resendHeldChanges()).toEqual([]);
      expect(server.writes.slice(at)).toEqual([]);
      expect(reloaded.shared.logs.holds(old)).toBe(true); // kept, not sent and not dropped
    });
  });

  describe("small mends", () => {
    it("a refused id in an ordinary answer is noticed as today", async () => {
      const { server, alice } = await aliceAfterBackup();
      const wire = wireOf(alice.store);
      server.tamper = (r: SyncResponse) => {
        wire.onRefusedIds?.("sync", [{ field: "items.itemId", value: "not-an-id" }]);
        return r;
      };
      await alice.store.sync();
      expect(alice.store.notices().filter((n) => n.kind === "bad-id").map((n) => n.reason)).toEqual(["sync"]);
    });

    it("a refused id in the jump's answer gives no notice: nothing of that answer is taken", async () => {
      const { server, alice, backup } = await aliceAfterBackup();
      const wire = wireOf(alice.store);
      server.restoreTo(backup, RESTORE_JUMP);
      server.tamper = (r: SyncResponse) => {
        wire.onRefusedIds?.("sync", [{ field: "items.itemId", value: "not-an-id" }]);
        return r;
      };
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(alice.store.notices().filter((n) => n.kind === "bad-id")).toEqual([]);
    });

    it("a save in a second tab when the browser's storage refused the stop's mark: the same refusal as in the first tab, and nothing is queued", async () => {
      const { server, cache, alice, backup } = await aliceAfterBackup();
      const tab2 = await again(server, alice, true);
      vi.stubGlobal("localStorage", webStorage(true));
      server.restoreTo(backup, RESTORE_JUMP);
      expect(await outcomeOf(alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      // What the first tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
      resetRestoreStopHoldsForTest();
      expect(restoreStopped(ALICE)).toBe(false);
      const first = await outcomeOf(alice.store.save(null, login("first tab")));
      expect(first).toBeInstanceOf(ReadOnlyCopyError);
      const before = await copyRows(cache);
      const refused = await outcomeOf(tab2.store.save(null, login("second tab")));
      expect(refused).toBeInstanceOf(ReadOnlyCopyError);
      expect((refused as ReadOnlyCopyError).reason).toBe("restored");
      expect((refused as Error).message).toBe((first as Error).message);
      expect((refused as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
      expect(await copyRows(cache)).toEqual(before);
      expect(names(tab2)).not.toContain("second tab");
    });
  });
});
