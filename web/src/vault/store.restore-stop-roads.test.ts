// The store's roads on a copy stopped after a jump of the server's counter (restorestop.ts; decided on 24 November
// 2026), with a shared vault frozen or withheld here: a save, "Copy all to Personal", "Move everything", the copy-only
// copy out and the late copy into a move each answer the stop's refusal, and the stop is asked before the write gate of
// the shared vault. Built as store.restore-stop-write-gate.test.ts is built: the real store, copy and log store over
// the shared fake server. A server that serves another page is out of reach of every case here.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AttachmentRef } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "./restorestop";
import { MoveStoppedError, READ_ONLY_RESTORED_REFUSED, ReadOnlyCopyError, ServerCounterJumpedError } from "./store";

const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const RESTORE_JUMP = 1_000_000_000;

/** A fake server that counts the attached files asked of it (a person's own vault's files included). */
class CountingServer extends FakeSyncServer {
  downloads = 0;
  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const s = this;
    return {
      ...w,
      async downloadAttachment(id: string): Promise<Uint8Array> {
        s.downloads++;
        const a = s.attachments.get(id);
        if (a !== undefined && s.personals.get(a.vaultId) === userId) return a.body.slice();
        return w.downloadAttachment(id);
      },
    };
  }
}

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

const itemOf = (who: Browser, name: string) => who.store.list().find((i) => i.doc.name === name)!;
const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

async function saveWithFile(who: Browser, name: string, vaultId: string): Promise<void> {
  const data = utf8(`the file of ${name}`);
  const ref: AttachmentRef = { id: crypto.randomUUID(), name: "f", size: data.length, fileKey: toB64(randomBytes(32)) };
  await who.store.save(null, { type: "note", name, attachments: [ref] }, [{ id: ref.id, data }], undefined, vaultId);
}

/**
 * Alice's shared vault "Family", with Bob a writer and Carol a reader who then leaves; Bob holds "bank" and "deeds"
 * (with a file) in it, and his browser keeps its copy.
 */
async function scene() {
  const server = new CountingServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const c = person(CAROL);
  const alice = await browser(server, a, [contact(b, "Bob"), contact(c, "Carol")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await alice.store.addVaultMember(old, CAROL, "reader");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, old);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  const carol = await browser(server, c, [contact(a, "Alice")]);
  expect((await carol.shared.answer(carol.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  const personal = bob.account.personalVaultId;
  await saveWithFile(bob, "deeds", old);
  await bob.store.sync();
  const at = server.logs.get(old)!.length;
  await carol.store.leaveSharedVault(old);
  await bob.store.sync();
  expect(bob.shared.logs.verifiedState(old)?.head.seq).toBe(at);
  return { server, alice, bob, old, personal, at };
}
type Scene = Awaited<ReturnType<typeof scene>>;

/** The shared vault turns frozen (its log cut back, then a change after the cut) or withheld here; the personal stays writable. */
async function close(s: Scene, standing: "frozen" | "withheld"): Promise<void> {
  if (standing === "frozen") {
    s.server.logs.set(s.old, s.server.logs.get(s.old)!.slice(0, s.at));
    await s.alice.store.setMemberRole(s.old, CAROL, "writer");
  } else {
    s.server.logCut.set(s.old, s.at - 1);
  }
  await s.bob.store.sync();
  expect(s.bob.shared.logs.status(s.old).kind).toBe(standing);
  expect(listed(s.bob.store, s.old)).toBe(true);
  expect(s.bob.store.mayWrite(s.old)).toBe(false);
  expect(s.bob.store.mayWrite(s.personal)).toBe(true);
}

const rowsOf = (s: Scene): string[] => [...s.server.items.entries()].map(([id, row]) => JSON.stringify([id, row])).sort();

const refusedByStop = (answer: unknown): void => {
  expect(answer).toBeInstanceOf(ReadOnlyCopyError);
  expect((answer as ReadOnlyCopyError).reason).toBe("restored");
  expect((answer as Error).message).toBe(READ_ONLY_RESTORED_REFUSED);
};

/** Bob's copy stopped: at his own sync with the restored server, or by another tab of this browser (the localStorage mark). */
async function stopHere(s: Scene, how: "own" | "tab"): Promise<void> {
  if (how === "own") {
    s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
    expect(await outcomeOf(s.bob.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(s.bob.store.readOnlyCopyReason()).toBe("restored");
  } else {
    const tab = await browser(s.server, s.bob.person, s.bob.contacts, { cache: await openVaultCache(BOB), again: s.bob.profile, sync: false });
    s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
    expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    expect(restoreStopped(BOB)).toBe(true);
    expect(s.bob.store.isReadOnlyCopy()).toBe(false);
  }
}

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

describe("a save on a copy stopped in another tab whose browser refused the localStorage mark (only the copy's own mark)", () => {
  for (const standing of ["frozen", "withheld"] as const) {
    it(`an edit of an item of a vault ${standing} here: the stop's refusal, not the write gate's, and nothing is sent or queued`, async () => {
      const s = await scene();
      await close(s, standing);
      vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
      const other = await openVaultCache(BOB);
      const cursor = await other.cursor();
      expect(await other.setRestoreStop({ at: 1, cursor, served: cursor + RESTORE_JUMP })).toBe(true);
      expect(restoreStopped(BOB)).toBe(false);
      expect(s.bob.store.isReadOnlyCopy()).toBe(false);
      const bank = itemOf(s.bob, "bank");
      const writes = s.server.writes.length;
      const answer = await outcomeOf(s.bob.store.save(bank.itemId, { ...bank.doc, name: "bank-2" }, [], undefined, s.old));
      refusedByStop(answer);
      expect(s.server.writes.slice(writes)).toEqual([]);
      expect(await (await openVaultCache(BOB)).pending()).toEqual([]);
    });
  }
});

/** The roads that read a vault that may not be written here and write elsewhere (or sign its log). */
const ROADS: readonly (readonly [string, (s: Scene) => () => Promise<unknown>])[] = [
  ['"Copy all to Personal" of it', (s) => () => s.bob.store.copyAllToPersonal(s.old)],
  ['"Move everything to a new vault" of it', (s) => () => s.bob.store.moveEverything(s.old, { name: "Family 2", add: [] })],
  [
    "a copy of an item with a file out of it to the personal vault (the copy-only control)",
    (s) => {
      const g = s.bob.store.newMoveGesture(itemOf(s.bob, "deeds").itemId, s.personal, false);
      return () => s.bob.store.runGesture(g);
    },
  ],
  ["the late copy into a move of it", (s) => () => s.bob.store.copyLateIntoMove(s.old)],
];

describe("the roads out of a closed shared vault on a stopped copy", () => {
  for (const standing of ["frozen", "withheld"] as const) {
    for (const how of ["own", "tab"] as const) {
      describe(`${standing}, stopped ${how === "own" ? "at its own sync" : "by another tab (the localStorage mark)"}`, () => {
        for (const [what, prepare] of ROADS) {
          it(`${what}: the stop's refusal; nothing written, synced or downloaded, no file added, no item row or log changed`, async () => {
            const s = await scene();
            const road = prepare(s);
            await close(s, standing);
            await stopHere(s, how);
            const rows = rowsOf(s);
            const files = s.server.attachments.size;
            const writes = s.server.writes.length;
            const syncs = s.server.syncs;
            const logs = JSON.stringify([...s.server.logs.entries()]);
            const downloads = s.server.downloads;
            const answer = await outcomeOf(road());
            await s.bob.store.sync();
            refusedByStop(answer);
            expect(s.server.writes.slice(writes)).toEqual([]);
            expect(s.server.syncs).toBe(syncs);
            expect(s.server.downloads).toBe(downloads);
            expect(s.server.attachments.size).toBe(files);
            expect(rowsOf(s)).toEqual(rows);
            expect(JSON.stringify([...s.server.logs.entries()])).toBe(logs);
          });
        }
      });
    }
  }
});

/** What the server holds or was asked, as one value: writes, syncs, downloads, files, item rows and logs. */
const sentOf = (server: CountingServer): string =>
  JSON.stringify([server.writes, server.syncs, server.downloads, server.attachments.size, [...server.items.entries()].map(([id, row]) => JSON.stringify([id, row])).sort(), [...server.logs.entries()]]);

describe("the same roads on a copy that is not stopped write, sync or download (what the stopped cases above refuse)", () => {
  for (const standing of ["frozen", "withheld"] as const) {
    for (const [what, prepare] of ROADS.slice(0, 3)) {
      it(`${standing}: ${what} sends`, async () => {
        const s = await scene();
        const road = prepare(s);
        await close(s, standing);
        expect(restoreStopped(BOB)).toBe(false);
        const before = sentOf(s.server);
        await outcomeOf(road());
        expect(s.bob.store.isReadOnlyCopy()).toBe(false);
        expect(sentOf(s.server)).not.toBe(before);
      });
    }
  }
});

/**
 * Alice, the owner of "Family" (with "bank"), keeps her copy; Bob is a writer of it, without a copy. Alice's browser is
 * the one whose roads are taken.
 */
async function ownerScene() {
  const server = new CountingServer();
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, a, [contact(b, "Bob")], { cache });
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, old);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  return { server, alice, bob, old, cache };
}
type OwnerScene = Awaited<ReturnType<typeof ownerScene>>;

/**
 * [ownerScene], then Alice's "Move everything" stops at the old vault's deletion, whose answer never came; Bob saves
 * "late" into the old vault; the server stores the held deletion afterwards. Alice's browser then holds the old vault
 * as her own deletion, with one item due for the late copy into the move.
 */
async function lateCopyScene(): Promise<OwnerScene> {
  const s = await ownerScene();
  s.server.unanswered = "delete";
  expect(await outcomeOf(s.alice.store.moveEverything(s.old, { name: "Family 2", add: [BOB] }))).toBeInstanceOf(MoveStoppedError);
  s.server.unanswered = null;
  await s.bob.store.sync();
  await s.bob.store.save(null, { type: "note", name: "late", notes: "added after the copies" }, [], undefined, s.old);
  await s.alice.store.sync();
  const frame = (JSON.parse(s.alice.profile.storage.get(`andvari.log2.${ALICE}.${s.old}.pending`)!) as { frame: string }).frame;
  await s.server.wireFor(ALICE).appendLog(s.old, { entry: frame });
  await s.alice.store.sync();
  expect(s.alice.store.moveLate(s.old)).toMatchObject({ added: 1 });
  return s;
}

/**
 * Alice's copy frozen as "restored" at her own sync while both marks failed to be written: the browser refuses the
 * localStorage mark, and the copy refuses its own. Neither mark exists afterwards; only the frozen store and the tab's
 * hold of the stop know.
 */
async function frozenWithNoMarks(s: OwnerScene): Promise<void> {
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  (s.cache as { setRestoreStop: unknown }).setRestoreStop = async () => false;
  s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
  expect(await outcomeOf(s.alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  expect(s.alice.store.readOnlyCopyReason()).toBe("restored");
  expect(restoreStopped(ALICE), "held for the tab").toBe(true);
  expect(await (await openVaultCache(ALICE)).restoreStop()).toBeNull();
}

/** Alice's copy stopped at her own sync (both marks), or by another tab of hers (the localStorage mark). */
async function ownerStopped(s: OwnerScene, how: "own" | "tab"): Promise<void> {
  if (how === "own") {
    s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
    expect(await outcomeOf(s.alice.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
    return;
  }
  const tab = await browser(s.server, s.alice.person, s.alice.contacts, { cache: await openVaultCache(ALICE), again: s.alice.profile, sync: false });
  s.server.restoreTo(s.server.snapshot(), RESTORE_JUMP);
  expect(await outcomeOf(tab.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  expect(restoreStopped(ALICE)).toBe(true);
  expect(s.alice.store.isReadOnlyCopy()).toBe(false);
}

/**
 * The road's answer is the stop's refusal, given before the road began (it reported no progress), and the server was
 * neither asked nor sent anything, a later sync included.
 */
async function refusedSendingNothing(s: OwnerScene, road: (onProgress: (done: number, total: number) => void) => Promise<unknown>): Promise<void> {
  const before = sentOf(s.server);
  const progress: string[] = [];
  const answer = await outcomeOf(road((done, total) => progress.push(`${done}/${total}`)));
  await s.alice.store.sync();
  refusedByStop(answer);
  expect(progress).toEqual([]);
  expect(sentOf(s.server)).toBe(before);
}

describe("the late copy into a move and \"Move everything\", where the vault really is in a move", () => {
  it("not stopped: the late copy copies the late item into the new vault (it writes)", async () => {
    const s = await lateCopyScene();
    const before = sentOf(s.server);
    const progress: string[] = [];
    expect(await s.alice.store.copyLateIntoMove(s.old, (done, total) => progress.push(`${done}/${total}`))).toMatchObject({ copied: 1 });
    expect(progress).toEqual(["0/1", "1/1"]);
    expect(sentOf(s.server)).not.toBe(before);
  });

  for (const how of ["own", "tab"] as const) {
    it(`stopped ${how === "own" ? "at its own sync" : "by another tab"}: the late copy answers the stop's refusal and sends nothing`, async () => {
      const s = await lateCopyScene();
      await ownerStopped(s, how);
      await refusedSendingNothing(s, (p) => s.alice.store.copyLateIntoMove(s.old, p));
    });
  }

  it("frozen as \"restored\" at its own sync with both marks refused: the late copy answers the stop's refusal and sends nothing", async () => {
    const s = await lateCopyScene();
    await frozenWithNoMarks(s);
    await refusedSendingNothing(s, (p) => s.alice.store.copyLateIntoMove(s.old, p));
  });

  it("not stopped: \"Move everything\" of the owner's vault goes on (it syncs and writes)", async () => {
    const s = await ownerScene();
    const before = sentOf(s.server);
    const progress: string[] = [];
    expect(await outcomeOf(s.alice.store.moveEverything(s.old, { name: "Family 2", add: [BOB] }, (done, total) => progress.push(`${done}/${total}`)))).toBe("resolved");
    expect(progress.length).toBeGreaterThan(0);
    expect(sentOf(s.server)).not.toBe(before);
  });

  it("frozen as \"restored\" at its own sync with both marks refused: \"Move everything\" answers the stop's refusal and sends nothing", async () => {
    const s = await ownerScene();
    await frozenWithNoMarks(s);
    await refusedSendingNothing(s, (p) => s.alice.store.moveEverything(s.old, { name: "Family 2", add: [BOB] }, p));
  });
});
