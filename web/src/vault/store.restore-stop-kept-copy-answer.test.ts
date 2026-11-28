// An answer to an invitation on a copy that stopped after a jump of the server's counter (restorestop.ts), where the
// person keeps a copy of the vault from before a removal and the invitation closes it. A stopped copy sends neither
// answer: an accept and a decline are both refused before anything is written or sent, and the refusal reaches the
// caller. A decline is still remembered for its add, in memory only, so the kept copy opens for that add; an accept
// remembers nothing, so the kept copy stays closed and the invitation can be answered again. The stop is met at the
// copy's own sync, from another tab's localStorage mark, and from the copy's own mark alone (another tab's stop where
// the browser refused the localStorage mark). Over the real store, copy and log store and the shared fake server.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, browser, type Browser, family, freshDb, heldOf } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, ServerCounterJumpedError } from "./store";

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

/** Every request that writes or sends something, by name, that [who] makes from now on. */
function sendsOf(who: Browser): string[] {
  const seen: string[] = [];
  const wire = (who.store as unknown as { wire: Wire }).wire;
  for (const name of ["pushMutations", "uploadAttachment", "appendLog", "putSelfWrap", "putAccountState", "updateVaultMeta", "restoreItem"]) {
    const f = wire[name]!;
    wire[name] = (...a: unknown[]) => {
      seen.push(name);
      return f.apply(wire, a);
    };
  }
  return seen;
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
    expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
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
  } else {
    expect(restoreStopped(BOB)).toBe(true);
  }
  expect(s.bob.store.isReadOnlyCopy(), "this tab has not met the stop yet").toBe(false);
}

const refusedByStop = (answer: unknown): void => {
  expect(answer).toBeInstanceOf(ReadOnlyCopyError);
  expect((answer as ReadOnlyCopyError).reason).toBe("restored");
  expect((answer as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
};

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

describe("an answer to an invitation that closes a kept copy, on a stopped copy", () => {
  for (const [how, label] of HOW) {
    describe(label, () => {
      it("a decline: nothing of it is written or sent, the stop's refusal reaches the caller, and the kept copy is open for that add", async () => {
        const s = await scene();
        const ask = asksOf(s.bob, s.old)[0]!;
        await stopBob(s, how);
        const writes = s.server.writes.length;
        const sent = sendsOf(s.bob);
        refusedByStop(await outcomeOf(s.bob.shared.answer(ask, false)));
        expect({ sent, writes: s.server.writes.length }).toEqual({ sent: [], writes });
        expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
        expect(heldOf(s.bob)).toEqual([s.old]);
      });

      it("an accept: nothing of it is written or sent, the stop's refusal reaches the caller, nothing is remembered: the kept copy stays closed and the invitation can be answered again", async () => {
        const s = await scene();
        const ask = asksOf(s.bob, s.old)[0]!;
        await stopBob(s, how);
        const writes = s.server.writes.length;
        const sent = sendsOf(s.bob);
        refusedByStop(await outcomeOf(s.bob.shared.answer(ask, true)));
        expect({ sent, writes: s.server.writes.length }).toEqual({ sent: [], writes });
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(true);
        expect(asksOf(s.bob, s.old)).toEqual([ask]);
        // Answered again, it meets the same refusal and still sends nothing.
        refusedByStop(await outcomeOf(s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, true)));
        expect(sent).toEqual([]);
        expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(true);
      });
    });
  }
});

describe("the same answers on a copy that is not stopped (the control)", () => {
  it("a decline is written and sent, and the kept copy opens", async () => {
    const s = await scene();
    const sent = sendsOf(s.bob);
    expect((await s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, false)).kind).toBe("declined");
    expect(sent).toEqual(expect.arrayContaining(["putAccountState", "appendLog"]));
    expect(s.bob.shared.heldClosedByAsk(s.old)).toBe(false);
  });

  it("an accept is written and sent, and the vault is adopted", async () => {
    const s = await scene();
    const sent = sendsOf(s.bob);
    expect((await s.bob.shared.answer(asksOf(s.bob, s.old)[0]!, true)).kind).toBe("adopted");
    expect(sent).toContain("putAccountState");
  });
});
