import { UNTIL_ANSWERED } from "../testing/deletewait.testkit";
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, type Browser, browser, FakeSyncServer, freshDb, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import { COPY_BEING_REMOVED_PREFIX, copyIsBeingRemoved, keepPolicyWipeNotice, ORG_CACHE_OFF_KEY, POLICY_HELD_READ_MS, POLICY_WIPE_NOTICE_KEY, retryHeldPolicyWipes, senderForCopy, takePolicyWipeNotice } from "../vault/policywipe";
import { RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { START_STOP_READ_MS } from "./opensession";
import { login, webStorage } from "./restorestop.testkit";
import { applyOrgOfflineCachePolicy, policyWipeQuestion, saveSession } from "./session";

/**
 * A server's rule that forbids copies on devices, and the stop after a jump of the server's counter (vault/restorestop.ts: "the stop comes first: no copy goes without its person. A device looks for the jump before
 * it reads the server's rules, and the operator's rule waits for the sign-out"). Over the store's real copy, the policy's
 * real run as App.loadPolicy hands it over, and a fake sync server put back from a backup. The browser's storage refuses
 * the stop's localStorage mark, so that only the copy and the tab's hold keep a stop. These cases are about an honest
 * server: one that lies about its number, or serves another page, is out of reach of every one of them.
 */

type Wire = { pushMutations: (...a: never[]) => Promise<unknown> };
const wireOf = (b: Browser): Wire => (b.store as unknown as { wire: Wire }).wire;

/** Alice's copy holding one change that waits (saved while the server could not be reached), closed as at a start. */
async function waitingCopy(server: FakeSyncServer): Promise<Browser> {
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, person(ALICE), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.sync();
  const wire = wireOf(alice);
  const push = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    await alice.store.save(null, login("two"));
  } finally {
    wire.pushMutations = push;
  }
  expect(await alice.store.queuedMutationCount()).toBe(1);
  saveSession({ baseUrl: "", userId: ALICE, personalVaultId: alice.account.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  return alice;
}

/** App.loadPolicy's run at a start for a policy that forbids copies (no account open in the tab). */
async function policyForbidsCopies(alice: Browser): Promise<unknown> {
  const mayWrite = policyWipeQuestion(null, ALICE);
  const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite);
  return applyOrgOfflineCachePolicy(false, ALICE, { send, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED });
}

/**
 * A removal of Alice's copy that another live tab holds: an earlier run of that tab counted the copy and asked the browser
 * to delete it, and a connection that does not close (no self-close on the versionchange) holds that deletion up. The
 * deletion is the other tab's: this tab's own record of deletions it asked for does not hold it. [deletes] counts the
 * deletions asked from this moment on; [release] closes the connection, and the other tab's deletion then completes.
 */
async function removalHeldByAnotherTab(): Promise<{ release: () => void; deletes: () => number }> {
  keepPolicyWipeNotice(ALICE, { server: "srv", unsent: 0, unsure: 0 }, false);
  localStorage.setItem(COPY_BEING_REMOVED_PREFIX + ALICE, "blocked");
  const blocker = await new Promise<IDBDatabase>((resolve) => {
    const r = indexedDB.open(vaultDbName(ALICE));
    r.onsuccess = () => resolve(r.result);
  });
  const real = indexedDB;
  real.deleteDatabase(vaultDbName(ALICE)); // the other tab's deletion, held up by the connection above
  let n = 0;
  vi.stubGlobal(
    "indexedDB",
    new Proxy(real, {
      get(t, k) {
        if (k === "deleteDatabase") return (name: string) => (n++, t.deleteDatabase(name));
        const v = Reflect.get(t, k, t) as unknown;
        return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(t) : v;
      },
    }),
  );
  return { release: () => blocker.close(), deletes: () => n };
}

/** [p] settled within [ms]: its value, else "late". */
function within<T>(p: Promise<T>, ms: number): Promise<T | "late"> {
  return Promise.race([p, new Promise<"late">((r) => setTimeout(() => r("late"), ms))]);
}

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

describe("a held removal of an earlier run whose deletion another live tab holds up", () => {
  it("the policy's run comes back within its bound, sends nothing, asks no deletion, and the removal stays owed with its notice unsaid (without that other tab's deletion the same run deletes the copy)", async () => {
    const control = new FakeSyncServer();
    const open = await waitingCopy(control);
    open.store.close();
    keepPolicyWipeNotice(ALICE, { server: "srv", unsent: 0, unsure: 0 }, false);
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + ALICE, "blocked");
    expect(await within(policyForbidsCopies(open), 5_000), "nothing holds the copy up").not.toBe("late");
    expect((await readWaiting(ALICE)).kind, "deleted").toBe("none");

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const server = new FakeSyncServer();
    const alice = await waitingCopy(server);
    alice.store.close();
    const held = await removalHeldByAnotherTab();
    try {
      const sentBefore = server.writes.length;
      const t0 = Date.now();
      expect(await within(policyForbidsCopies(alice), 5_000), "the run comes back").not.toBe("late");
      expect(Date.now() - t0).toBeLessThan(5_000);
      expect(server.writes.slice(sentBefore), "nothing sent").toEqual([]);
      expect(held.deletes(), "no deletion asked by this run").toBe(0);
      expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY) !== null, owed: copyIsBeingRemoved(ALICE), said: takePolicyWipeNotice() }).toEqual({ kept: true, owed: true, said: null });
    } finally {
      held.release();
    }
  }, 120_000);

  it("its bound is the bound of a start's read of the copy's own stop", () => {
    expect(POLICY_HELD_READ_MS).toBe(START_STOP_READ_MS);
  });
});

/** A copy that synced "one" (the backup is made then), then "two" (only the copy holds it after the restore), then "three" offline (waiting). */
async function restoredServerAndCopy(): Promise<{ server: FakeSyncServer; alice: Browser; cursor: number }> {
  const server = new FakeSyncServer();
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, person(ALICE), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.sync();
  const backup = server.snapshot();
  await alice.store.save(null, login("two"));
  await alice.store.sync();
  const wire = wireOf(alice);
  const push = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    await alice.store.save(null, login("three"));
  } finally {
    wire.pushMutations = push;
  }
  expect(await alice.store.queuedMutationCount()).toBe(1);
  const c = await openVaultCache(ALICE);
  const cursor = await c.cursor();
  c.close();
  server.restoreTo(backup, 1_000_000_000);
  expect(server.items.size, "item two is held by the copy alone").toBe(1);
  expect(server.lastJumpRev).toBeGreaterThan(cursor);
  saveSession({ baseUrl: "", userId: ALICE, personalVaultId: alice.account.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  return { server, alice, cursor };
}

/** What Alice's copy holds now: its own stop, how many changes wait, and how many items (null: no copy). */
async function copyAsLeft(): Promise<{ stop: boolean; waiting: number; items: number } | null> {
  const w = await readWaiting(ALICE);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  const cache = await openVaultCache(ALICE);
  try {
    return { stop: w.stopped, waiting: w.pending.length, items: (await cache.envelopes()).length };
  } finally {
    cache.close();
  }
}

/** App.loadPolicy's run at a start for a policy that forbids copies, with the number its answer carried ([jump]). */
async function rulesForbidCopies(alice: Browser, jump: number | null): Promise<unknown> {
  const mayWrite = policyWipeQuestion(null, ALICE);
  const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite);
  return applyOrgOfflineCachePolicy(false, ALICE, { send, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED }, jump);
}

describe("the number in the rules' answer, held against the copy's own cursor before a rule that forbids copies acts", () => {
  it("above the cursor (a server put back, the jump not yet met): the copy stays with its change and with the item only it holds, nothing is sent, and it takes its stop as at a sync (its own mark, the tab's hold)", async () => {
    const { server, alice } = await restoredServerAndCopy();
    const before = server.writes.length;
    expect(await rulesForbidCopies(alice, server.lastJumpRev), "nothing is said").toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(server.writes.slice(before), "nothing sent").toEqual([]);
    expect(await copyAsLeft()).toEqual({ stop: true, waiting: 1, items: 3 });
    expect(restoreStopped(ALICE), "held for the tab (the storage refused the localStorage mark)").toBe(true);
    expect({ said: takePolicyWipeNotice(), owed: copyIsBeingRemoved(ALICE) }).toEqual({ said: null, owed: false });
  }, 120_000);

  it("above the cursor, where the copy's own mark cannot be written and every later open of the copy fails: the copy stays all the same with its change, nothing is sent, and the tab holds the stop (a number not above the cursor over the same failing opens: sent and deleted)", async () => {
    const run = async (above: boolean) => {
      const { server, alice, cursor } = await restoredServerAndCopy();
      const real = indexedDB;
      let opens = 0;
      vi.stubGlobal(
        "indexedDB",
        new Proxy(real, {
          get(t, k) {
            if (k === "open")
              return (name: string, version?: number) => {
                if (name === vaultDbName(ALICE) && ++opens > 1) throw new Error("UnknownError"); // only the run's first read opens
                return version === undefined ? t.open(name) : t.open(name, version);
              };
            const v = Reflect.get(t, k, t) as unknown;
            return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(t) : v;
          },
        }),
      );
      const before = server.writes.length;
      await rulesForbidCopies(alice, above ? server.lastJumpRev : cursor);
      vi.stubGlobal("indexedDB", real);
      return { sent: server.writes.slice(before).length, kind: (await readWaiting(ALICE)).kind, held: restoreStopped(ALICE) };
    };
    expect(await run(false), "not above the cursor").toEqual({ sent: 1, kind: "none", held: false });
    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    expect(await run(true)).toEqual({ sent: 0, kind: "read", held: true });
  }, 120_000);

  it("its twin, the jump met first by a sync: the same rule leaves the copy, with its stop and the item only it holds", async () => {
    const { server, alice } = await restoredServerAndCopy();
    expect(await alice.store.sync().then(() => null, (e: unknown) => (e as Error).constructor.name)).toBe("ServerCounterJumpedError");
    const before = server.writes.length;
    await rulesForbidCopies(alice, server.lastJumpRev);
    expect(server.writes.slice(before)).toEqual([]);
    expect((await copyAsLeft())?.stop).toBe(true);
  }, 120_000);

  for (const [what, at] of [
    ["equal to the cursor", (c: number) => c],
    ["below the cursor", (c: number) => c - 1],
    ["0 (the restore command never ran)", () => 0],
  ] as const) {
    it(`a number ${what}: the rule acts as today, the change is sent once and the copy is deleted`, async () => {
      const { server, alice, cursor } = await restoredServerAndCopy();
      const before = server.writes.length;
      await rulesForbidCopies(alice, at(cursor));
      expect(server.writes.slice(before)).toEqual([`push:${alice.account.personalVaultId}`]);
      expect(await copyAsLeft()).toBeNull();
      expect(restoreStopped(ALICE)).toBe(false);
    }, 120_000);
  }

  it("no number (a server older than this): the rule acts as today, the change is sent once and the copy is deleted", async () => {
    const { server, alice } = await restoredServerAndCopy();
    const before = server.writes.length;
    await rulesForbidCopies(alice, null);
    expect(server.writes.slice(before)).toEqual([`push:${alice.account.personalVaultId}`]);
    expect(await copyAsLeft()).toBeNull();
  }, 120_000);

  it("a held removal of an earlier run, the number above the cursor: the copy stays, takes its stop, and the removal ends (without the number the same retry deletes it)", async () => {
    const run = async (jumped: boolean) => {
      const { server, alice } = await restoredServerAndCopy();
      alice.store.close();
      keepPolicyWipeNotice(ALICE, { server: "srv", unsent: 0, unsure: 0 }, false);
      localStorage.setItem(ORG_CACHE_OFF_KEY, "1");
      const before = server.writes.length;
      await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED }, localStorage, jumped ? server.lastJumpRev : null);
      return { sent: server.writes.slice(before), left: await copyAsLeft() };
    };
    expect(await run(false), "without the number").toEqual({ sent: [], left: null });
    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    resetRestoreStopHoldsForTest();
    expect(await run(true)).toEqual({ sent: [], left: { stop: true, waiting: 1, items: 3 } });
    expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY), owed: copyIsBeingRemoved(ALICE), held: restoreStopped(ALICE) }).toEqual({ kept: null, owed: false, held: true });
  }, 120_000);

  it("a copy whose cursor cannot be read (a schema this build cannot open), a number served above 0: the copy stays as it is, not stopped and not deleted (without a number the same copy is deleted)", async () => {
    await unopenableCopy(ALICE);
    await applyOrgOfflineCachePolicy(false, ALICE, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: UNTIL_ANSWERED }, null);
    expect((await readWaiting(ALICE)).kind, "deleted without a number").toBe("none");
    expect(takePolicyWipeNotice()).not.toBeNull();

    await unopenableCopy(ALICE);
    expect(await applyOrgOfflineCachePolicy(false, ALICE, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: UNTIL_ANSWERED }, 1_000_000_010)).toBeNull();
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("unreadable");
    expect({ held: restoreStopped(ALICE), said: takePolicyWipeNotice() }).toEqual({ held: false, said: null });

    // The number 0 (the restore command never ran) says no jump: the same copy is deleted, as without a number.
    expect(await applyOrgOfflineCachePolicy(false, ALICE, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: UNTIL_ANSWERED }, 0)).not.toBeNull();
    expect((await readWaiting(ALICE)).kind, "deleted with the number 0").toBe("none");
  }, 120_000);

  it("a held removal of an earlier run over a copy whose cursor cannot be read, a number served above 0: the copy stays and the removal stays owed (without a number the same retry deletes it)", async () => {
    const retry = async (jump: number | null) => {
      await unopenableCopy(ALICE);
      keepPolicyWipeNotice(ALICE, { server: "srv", unsent: 0, unsure: 0 }, false);
      localStorage.setItem(ORG_CACHE_OFF_KEY, "1");
      await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED }, localStorage, jump);
      return (await readWaiting(ALICE)).kind;
    };
    expect(await retry(null), "without a number").toBe("none");
    expect(await retry(1_000_000_010)).toBe("unreadable");
    expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY) !== null, held: restoreStopped(ALICE) }).toEqual({ kept: true, held: false });
  }, 120_000);
});

/** A copy of Alice's at a schema this build cannot open. */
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
