// Further courses of an answer to an invitation that closes a kept copy, on a copy that stopped after a jump of the
// server's counter (restorestop.ts): both answers in a row, copying the opened kept copy out, removing the kept copy
// from this device, a reload of the stopped copy, a later add served by the restored server, and a sign-out and
// sign-in. Each is run for a copy stopped at its own sync, by another tab's localStorage mark, and by another tab
// where the browser refused that mark. A stopped copy sends and writes nothing, in the server, the profile's records
// or the IndexedDB copy. Over the real store, copy and log store and the shared fake server.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, browser, type Browser, family, freshDb, heldOf } from "./fakesyncserver.testkit";
import { openVaultCache, vaultDbName } from "./idbcache";
import { clearRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { ReadOnlyCopyError, ServerCounterJumpedError } from "./store";

const RESTORE_JUMP = 1_000_000_000;

/** The browser's localStorage, one per test; [refuses]: keys whose writes it refuses. */
function webStorage(refuses: (key: string) => boolean = () => false): Storage {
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
      if (refuses(k)) throw new Error("QuotaExceededError");
      m.set(k, v);
    },
  } as Storage;
}

const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

type Wire = Record<string, (...a: unknown[]) => Promise<unknown>>;

/** Every request [who] makes from now on, by name (reads too). */
function requestsOf(who: Browser): string[] {
  const seen: string[] = [];
  const wire = (who.store as unknown as { wire: Wire }).wire;
  for (const name of Object.keys(wire)) {
    const f = wire[name];
    if (typeof f !== "function") continue;
    wire[name] = (...a: unknown[]) => {
      seen.push(name);
      return f.apply(wire, a);
    };
  }
  return seen;
}

/** Everything in [userId]'s IndexedDB copy, store by store. */
async function idbDump(userId: string): Promise<Record<string, unknown[]>> {
  const db: IDBDatabase = await new Promise((res, rej) => {
    const r = indexedDB.open(vaultDbName(userId));
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
  const out: Record<string, unknown[]> = {};
  for (const name of [...db.objectStoreNames]) {
    out[name] = await new Promise((res, rej) => {
      const r = db.transaction(name, "readonly").objectStore(name).getAll();
      r.onsuccess = () => res(r.result as unknown[]);
      r.onerror = () => rej(r.error);
    });
  }
  db.close();
  return out;
}

const asksOf = (who: Browser, vaultId: string) => who.shared.pendingAsks().filter((a) => a.vaultId === vaultId);

/** Bob keeps a copy of "Family" from before his removal, and Alice's invitation to it again closes that copy. */
async function scene() {
  const { server, alice, bob, old } = await family(await openVaultCache(BOB));
  await alice.store.removeVaultMember(old, BOB);
  await bob.store.sync();
  expect(heldOf(bob)).toEqual([old]);
  await alice.store.addVaultMember(old, BOB, "writer");
  await bob.store.sync();
  expect(asksOf(bob, old)).toHaveLength(1);
  expect(bob.shared.heldClosedByAsk(old)).toBe(true);
  return { server, alice, bob, old };
}
type Scene = Awaited<ReturnType<typeof scene>>;

/** What is at rest for Bob: the IndexedDB copy, the profile's records (the account's answers, the logs) and the server. */
async function atRest(s: Scene) {
  return { idb: await idbDump(BOB), storage: new Map(s.bob.profile.storage.map), server: s.server.snapshot(), writes: s.server.writes.length };
}

type How = "own" | "tab" | "copy";
const HOW: readonly (readonly [How, string])[] = [
  ["own", "stopped at its own sync"],
  ["tab", "stopped by another tab (the localStorage mark)"],
  ["copy", "stopped by another tab, known only by the mark the copy keeps"],
];

/** Bob's copy stops: at his own sync, or at another tab's (its localStorage mark written, or refused by the browser). */
async function stopBob(s: Scene, how: How): Promise<void> {
  const server = s.server;
  if (how === "own") {
    server.restoreTo(server.snapshot(), RESTORE_JUMP);
    expect(await outcomeOf(s.bob.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    return;
  }
  if (how === "copy") vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  const tab = await browser(server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile, sync: false });
  server.restoreTo(server.snapshot(), RESTORE_JUMP);
  expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  if (how === "copy") {
    // What the other tab holds for itself lives in that tab's memory; here both tabs share one module, so it is let go.
    resetRestoreStopHoldsForTest();
    expect(restoreStopped(BOB), "the browser refused the localStorage mark").toBe(false);
  }
}

const isStopRefusal = (e: unknown) => e instanceof ReadOnlyCopyError && e.reason === "restored";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

describe("on a stopped copy, an invitation that closes a kept copy", () => {
  for (const [how, label] of HOW) {
    describe(label, () => {
      it("is refused for a decline and then for an accept: nothing is sent or changed at rest, and the kept copy stays open", async () => {
        const s = await scene();
        const ask = asksOf(s.bob, s.old)[0]!;
        await stopBob(s, how);
        const before = await atRest(s);
        const req = requestsOf(s.bob);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(ask, false)))).toBe(true);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, true)))).toBe(true);
        expect(req).toEqual([]);
        expect(await atRest(s)).toEqual(before);
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
        expect(asksOf(s.bob, s.old)).toHaveLength(1);
      });

      it("is refused for an accept and then for a decline: nothing is sent or changed at rest, and the kept copy opens after the decline", async () => {
        const s = await scene();
        const ask = asksOf(s.bob, s.old)[0]!;
        await stopBob(s, how);
        const before = await atRest(s);
        const req = requestsOf(s.bob);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(ask, true)))).toBe(true);
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(true);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, false)))).toBe(true);
        expect(req).toEqual([]);
        expect(await atRest(s)).toEqual(before);
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
      });

      it("lets a declined kept copy be offered, and refuses copying it out before anything is sent or changed", async () => {
        const s = await scene();
        await stopBob(s, how);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, false)))).toBe(true);
        const h = s.bob.store.heldVaults()[0]!;
        expect({ addedAgain: h.addedAgain, canCopyOut: h.canCopyOut, asks: asksOf(s.bob, s.old).length }).toEqual({ addedAgain: false, canCopyOut: true, asks: 1 });
        const before = await atRest(s);
        const req = requestsOf(s.bob);
        expect(isStopRefusal(await outcomeOf(s.bob.store.copyHeldToPersonal(s.old)))).toBe(true);
        expect(req).toEqual([]);
        expect(await atRest(s)).toEqual(before);
      });

      it("leaves the kept copy closed after a refused accept, and the vault is shown as added again", async () => {
        const s = await scene();
        const ask = asksOf(s.bob, s.old)[0]!;
        await stopBob(s, how);
        const before = await atRest(s);
        const req = requestsOf(s.bob);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(ask, true)))).toBe(true);
        expect(req).toEqual([]);
        expect(await atRest(s)).toEqual(before);
        expect(s.bob.store.heldVaults()[0]!.addedAgain).toBe(true);
        expect(asksOf(s.bob, s.old)).toEqual([ask]);
      });

      it("lets the kept copy be removed from this device without sending anything", async () => {
        const s = await scene();
        await stopBob(s, how);
        const req = requestsOf(s.bob);
        const removed = await outcomeOf(s.bob.store.removeHeldCopy(s.old));
        expect({ removed, req, held: heldOf(s.bob) }).toEqual({ removed: "resolved", req: [], held: [] });
      });

      it("forgets a refused decline when the stopped copy is opened again: the kept copy is closed again, and a sync sends nothing", async () => {
        const s = await scene();
        await stopBob(s, how);
        expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, false)))).toBe(true);
        const req = requestsOf(s.bob);
        await outcomeOf(s.bob.store.sync());
        expect(req).toEqual([]);
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
        const again = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile, sync: false });
        expect({ readOnly: again.store.isReadOnlyCopy(), closed: again.shared.heldClosedByAsk(s.old), asks: asksOf(again, s.old).length }).toEqual({ readOnly: true, closed: true, asks: 1 });
      });
    });
  }

  it("is not taken by the stopped copy for a later add the restored server serves, and asks for that add after a sign-in", async () => {
    const s = await scene();
    const ask = asksOf(s.bob, s.old)[0]!;
    // The restored server serves a later add of Bob to the vault (removed and added again).
    await s.alice.store.removeVaultMember(s.old, BOB);
    await s.alice.store.addVaultMember(s.old, BOB, "writer");
    await stopBob(s, "own");
    expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(ask, false)))).toBe(true);
    expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
    const req = requestsOf(s.bob);
    await outcomeOf(s.bob.store.sync());
    expect(req).toEqual([]);
    expect(asksOf(s.bob, s.old).map((a) => a.addSeq)).toEqual([ask.addSeq]);
    clearRestoreStop(BOB);
    resetRestoreStopHoldsForTest();
    freshDb();
    const signedIn = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile });
    const later = asksOf(signedIn, s.old).map((a) => a.addSeq);
    expect(later).toHaveLength(1);
    expect(later[0]).toBeGreaterThan(ask.addSeq);
  });

  it("asks again after a sign-out and a sign-in, with nothing of the refused decline anywhere", async () => {
    const s = await scene();
    const ask = asksOf(s.bob, s.old)[0]!;
    await stopBob(s, "own");
    const storageBefore = new Map(s.bob.profile.storage.map);
    const serverBefore = s.server.snapshot();
    expect(isStopRefusal(await outcomeOf(s.bob.shared.answer(ask, false)))).toBe(true);
    // Sign-out: the copy and the marks are deleted.
    clearRestoreStop(BOB);
    resetRestoreStopHoldsForTest();
    freshDb();
    expect(new Map(s.bob.profile.storage.map)).toEqual(storageBefore);
    expect(s.server.snapshot()).toEqual(serverBefore);
    const signedIn = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile });
    expect(signedIn.store.isReadOnlyCopy()).toBe(false);
    const asks = asksOf(signedIn, s.old);
    expect(asks.map((a) => a.addSeq)).toEqual([ask.addSeq]);
    expect(signedIn.shared.accountState.local().accepted.get(s.old)?.addSeq).not.toBe(ask.addSeq);
    expect(heldOf(signedIn)).toEqual([]);
  });
});
