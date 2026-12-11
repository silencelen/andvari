import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc, Mutation, PushResponse, SyncResponse } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, type Browser, FakeSyncServer, freshDb, person } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "./idbcache";
import { RESTORE_STOP_PREFIX, restoreStopped } from "./restorestop";
import { ApiClient } from "../api/client";
import type { QuotaUse } from "../api/wire";
import { WireApi } from "../api/wireclient";
import { randomBytes } from "../crypto/provider";
import { Account } from "./account";
import { accountIdOfSeed } from "./accountopen";
import { type ItemWire, ReadOnlyCopyError, ServerCounterJumpedError, SyncIntegrityError, VaultStore } from "./store";

/**
 * A browser with its offline copy stops at a sync whose answer serves `lastJumpRev`, the number of the server's last run
 * of its restore command, above the copy's cursor, and only then: the size of a step of
 * the server's counter is no way to stop. Over the real store, the real IndexedDB copy and the shared fake server.
 *
 * Each case that shows a browser going on first shows its twin stopping: a browser of another account on a server of its
 * own, brought to the same state by the same steps, served the same answer with only `lastJumpRev` above its cursor.
 */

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

const login = (name: string): ItemDoc => ({ type: "login", name, login: { username: "u", password: `pw-${name}` } }) as ItemDoc;

/** The smallest jump the server's restore command makes. */
const RESTORE_JUMP = 1_000_000_000;

const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

const names = (b: Browser): string[] => b.store.list().map((i) => i.doc.name).sort();

interface Synced {
  server: FakeSyncServer;
  cache: VaultCache;
  b: Browser;
  cursor: number;
}

/** [userId]'s browser with its copy on a server of its own: two items saved and synced. */
async function synced(userId: string, server: FakeSyncServer = new FakeSyncServer()): Promise<Synced> {
  const cache = await openVaultCache(userId);
  const b = await browser(server, person(userId), [], { cache });
  await b.store.save(null, login("one"));
  await b.store.save(null, login("two"));
  await b.store.sync();
  return { server, cache, b, cursor: await cache.cursor() };
}

/** Alice's browser and its twin, Bob's, in the same state: the same steps on two servers, so the same cursor. */
async function twins(): Promise<{ a: Synced; t: Synced }> {
  const a = await synced(ALICE);
  const t = await synced(BOB);
  expect(t.cursor).toBe(a.cursor);
  return { a, t };
}

/** [s] stops at its next sync: nothing of the answer taken, its cursor where it was. */
async function stopsAtNextSync(s: Synced): Promise<void> {
  expect(await outcomeOf(s.b.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
  expect(s.b.store.readOnlyCopyReason()).toBe("restored");
  expect(await s.cache.cursor()).toBe(s.cursor);
}

/** A fake server whose push answers carry `lastJumpRev` (a field no browser reads there). */
class PushCarriesFieldServer extends FakeSyncServer {
  override wireFor(userId: string) {
    const wire = super.wireFor(userId);
    const push = wire.pushMutations.bind(wire);
    wire.pushMutations = async (m: Mutation[]) => ({ ...(await push(m)), lastJumpRev: Number.MAX_SAFE_INTEGER }) as PushResponse;
    return wire;
  }
}

/** A fake server that names every call made on a browser's wire, in the order made (a read included). */
class CallsServer extends FakeSyncServer {
  calls: string[] = [];
  override wireFor(userId: string) {
    const wire = super.wireFor(userId);
    const calls = this.calls;
    return new Proxy(wire, {
      get(target, prop, receiver) {
        const v = Reflect.get(target, prop, receiver) as unknown;
        if (typeof v !== "function") return v;
        return (...a: unknown[]) => {
          calls.push(String(prop));
          return (v as (...x: unknown[]) => unknown).apply(target, a);
        };
      },
    });
  }
}

/**
 * What a server that lies or replays may answer once a browser stopped by the field alone: the field taken back to 0,
 * made null, left out, or a full list after a 410 (an answer an honest server gives a browser away for long). Each is
 * set on the server after another browser of the account saved "remote" there.
 */
const LIES: readonly (readonly [string, (server: FakeSyncServer) => void])[] = [
  ["the field at 0", (server) => (server.tamper = (r) => ({ ...r, lastJumpRev: 0 }))],
  ["the field null", (server) => (server.tamper = (r) => ({ ...r, lastJumpRev: null }) as unknown as SyncResponse)],
  [
    "the field absent",
    (server) =>
      (server.tamper = (r) => {
        const { lastJumpRev: _gone, ...rest } = r;
        return rest as SyncResponse;
      }),
  ],
  [
    "a full list after a 410, the field at 0",
    (server) => {
      server.oldest = server.rev + 1;
      server.tamper = (r) => ({ ...r, lastJumpRev: 0 });
    },
  ],
];

/** Another browser of [s]'s account, with no copy of its own, saves "remote" on [s]'s server. */
async function remoteSave(s: Synced): Promise<void> {
  const elsewhere = await browser(s.server, s.b.person, [], { again: s.b.profile });
  await elsewhere.store.save(null, login("remote"));
}

/** The sync answers' raw JSON texts, as a server writes them: a first full list at 5, then a delta at 6 with [field]. */
const FIRST = '{"rev":5,"full":true,"vaults":[],"grants":[],"items":[],"removedGrants":[],"removedGrantsInfo":[],"lastJumpRev":0}';
const deltaAt6 = (field: string): string => `{"rev":6,"full":false,"vaults":[],"grants":[],"items":[],"removedGrants":[],"removedGrantsInfo":[]${field}}`;

/**
 * [userId]'s store with its IndexedDB copy over the real ApiClient and WireApi, `fetch` answering each `GET /sync` with
 * the next of [answers] as raw text (anything else: 404). Returns the paths asked, in order.
 */
async function overTheRealWire(userId: string, answers: string[]) {
  const asked: string[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: string | URL | Request) => {
      const url = input instanceof Request ? input.url : String(input);
      const path = url.replace(/^https?:\/\/[^/]+/, "");
      asked.push(path);
      const text = /\/sync\?since=\d+$/.test(path) ? answers.shift() : undefined;
      if (text === undefined) return new Response('{"error":"not_found"}', { status: 404, headers: { "content-type": "application/json" } });
      return new Response(text, { status: 200, headers: { "content-type": "application/json" } });
    }),
  );
  const p = person(userId);
  const account = Account.fromOpened({ userId, uvk: p.uvk, identity: p.identity, signing: p.signing, genesis: null as never, personalVaultId: crypto.randomUUID(), personalVk: randomBytes(32), accountId: await accountIdOfSeed(p.seed) }, null);
  const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
  const cache = await openVaultCache(userId);
  const store = new VaultStore(client, account, cache, undefined, new WireApi(client) as unknown as ItemWire);
  await store.hydrate();
  return { store, cache, asked };
}

const QUOTA = (items: number): QuotaUse => ({
  accountBytes: { used: 10, limit: 1000 },
  items: { used: items, limit: 100 },
  ownedSharedVaults: { used: 0, limit: 5 },
  openLinks: { used: 0, limit: 5 },
});

describe("a browser with its offline copy and the served number of the last jump", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
    vi.stubGlobal("localStorage", webStorage());
  });

  describe("the long absence: the server's counter far above the cursor", () => {
    it("with the field at the cursor: an ordinary step; its twin, served the field one above, stops", async () => {
      const { a, t } = await twins();
      t.server.rev = t.cursor + 3 * RESTORE_JUMP;
      t.server.lastJumpRev = t.cursor + 1;
      await stopsAtNextSync(t);

      a.server.rev = a.cursor + 3 * RESTORE_JUMP;
      a.server.lastJumpRev = a.cursor;
      expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
      expect(await a.cache.restoreStop()).toBeNull();
      expect(await a.cache.cursor()).toBe(a.cursor + 3 * RESTORE_JUMP);
    });

    it("with the field 0 (the command never ran there): an ordinary step; its twin stops", async () => {
      const { a, t } = await twins();
      t.server.rev = t.cursor + 3 * RESTORE_JUMP;
      t.server.lastJumpRev = t.cursor + 1;
      await stopsAtNextSync(t);

      a.server.rev = a.cursor + 3 * RESTORE_JUMP;
      expect(a.server.lastJumpRev).toBe(0);
      expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
      expect(await a.cache.cursor()).toBe(a.cursor + 3 * RESTORE_JUMP);
    });

    it("withheld, the field stripped from the answer: an ordinary step; its twin, served it, stops", async () => {
      const { a, t } = await twins();
      t.server.rev = t.cursor + 3 * RESTORE_JUMP;
      t.server.lastJumpRev = t.server.rev;
      await stopsAtNextSync(t);

      a.server.jumpCounter(3 * RESTORE_JUMP);
      a.server.tamper = (r: SyncResponse) => {
        const { lastJumpRev: _gone, ...rest } = r;
        return rest as SyncResponse;
      };
      expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
      expect(await a.cache.cursor()).toBe(a.cursor + 3 * RESTORE_JUMP);
    });

    it("what the browser sends next is its cursor, the answer's rev: never the served field", async () => {
      const { a, t } = await twins();
      t.server.rev = t.cursor + 3 * RESTORE_JUMP;
      t.server.lastJumpRev = t.cursor + 1;
      await stopsAtNextSync(t);

      const sent: number[] = [];
      a.server.tamper = (r: SyncResponse, since: number) => {
        sent.push(since);
        return r;
      };
      a.server.rev = a.cursor + 3 * RESTORE_JUMP;
      a.server.lastJumpRev = a.cursor - 1;
      await a.b.store.sync();
      await a.b.store.sync();
      expect(sent).toEqual([a.cursor, a.cursor + 3 * RESTORE_JUMP]);
    });
  });

  describe("the field alone", () => {
    it("the counter one step on, the field above the cursor: a stop, both marks written, nothing of the answer applied", async () => {
      const a = await synced(ALICE);
      const elsewhere = await browser(a.server, a.b.person, [], { again: a.b.profile }); // no copy of its own
      await elsewhere.store.save(null, login("remote"));
      const remoteId = elsewhere.store.list().find((i) => i.doc.name === "remote")!.itemId;
      expect(a.server.rev).toBe(a.cursor + 1);
      a.server.lastJumpRev = a.cursor + 1;
      await stopsAtNextSync(a);
      expect(names(a.b)).toEqual(["one", "two"]);
      expect((await a.cache.envelopes()).map((e) => e.itemId)).not.toContain(remoteId);
      expect(JSON.parse(localStorage.getItem(RESTORE_STOP_PREFIX + ALICE)!)).toMatchObject({ cursor: a.cursor, served: a.cursor + 1 });
      expect(await a.cache.restoreStop()).toMatchObject({ cursor: a.cursor, served: a.cursor + 1 });
    });

    it("the field above the cursor with the answer's rev below it: a stop, not the older copy's warning", async () => {
      const a = await synced(ALICE);
      a.server.rev = a.cursor - 1;
      a.server.lastJumpRev = a.cursor + 1;
      const outcome = await outcomeOf(a.b.store.sync());
      expect(outcome).toBeInstanceOf(ServerCounterJumpedError);
      expect(outcome).not.toBeInstanceOf(SyncIntegrityError);
      expect(a.b.store.readOnlyCopyReason()).toBe("restored");
      expect(await a.cache.cursor()).toBe(a.cursor);
      expect(await a.cache.restoreStop()).toMatchObject({ cursor: a.cursor, served: a.cursor - 1 });
    });

    it("the field above the answer's own rev: a stop", async () => {
      const a = await synced(ALICE);
      a.server.rev = a.cursor + 5;
      a.server.lastJumpRev = a.cursor + 5 + RESTORE_JUMP;
      await stopsAtNextSync(a);
    });

    it("the largest whole number the browser reads, Number.MAX_SAFE_INTEGER, stops", async () => {
      const a = await synced(ALICE);
      a.server.lastJumpRev = Number.MAX_SAFE_INTEGER;
      await stopsAtNextSync(a);
    });

    it("the 410 road: the delta answered 410, then the full list carrying the raised field: a stop, nothing applied", async () => {
      const a = await synced(ALICE);
      const elsewhere = await browser(a.server, a.b.person, [], { again: a.b.profile });
      await elsewhere.store.save(null, login("remote"));
      const remoteId = elsewhere.store.list().find((i) => i.doc.name === "remote")!.itemId;
      a.server.oldest = a.server.rev; // the cursor is below what the server keeps: 410, then the full list
      a.server.tamper = (r: SyncResponse, since: number) => (since === 0 ? { ...r, lastJumpRev: a.cursor + 1 } : r);
      const syncsBefore = a.server.syncs;
      await stopsAtNextSync(a);
      expect(a.server.syncs - syncsBefore).toBe(2);
      expect(names(a.b)).toEqual(["one", "two"]);
      expect((await a.cache.envelopes()).map((e) => e.itemId)).not.toContain(remoteId);
    });
  });

  describe("after a stop by the field alone, a server that lies or replays: the copy stays stopped, and nothing is asked or sent", () => {
    for (const [lie, serve] of LIES) {
      it(`${lie}: in this tab, in a second tab and after a reload; its twin, not stopped, asks and takes the same answer`, async () => {
        const a = await synced(ALICE, new CallsServer());
        const t = await synced(BOB, new CallsServer());
        expect(t.cursor).toBe(a.cursor);

        // The twin, in the state Alice's browser was in before its stop, is served the same answer: asked and taken.
        await remoteSave(t);
        serve(t.server);
        const twinSyncs = t.server.syncs;
        expect(await outcomeOf(t.b.store.sync())).toBe("resolved");
        expect(t.server.syncs).toBeGreaterThan(twinSyncs);
        expect(await t.cache.cursor()).toBe(t.server.rev);
        expect(names(t.b)).toEqual(["one", "remote", "two"]);
        expect(t.b.store.isReadOnlyCopy()).toBe(false);

        // Alice's browser stops by the field alone (the counter one step on, as the twin's), then is served the lie.
        await remoteSave(a);
        expect(a.server.rev).toBe(a.cursor + 1);
        a.server.lastJumpRev = a.cursor + 1;
        await stopsAtNextSync(a);
        serve(a.server);
        const server = a.server as CallsServer;
        const syncs = server.syncs;
        const writes = server.writes.length;

        const stillStopped = async (store: Browser["store"]): Promise<void> => {
          const calls = server.calls.length;
          expect(await outcomeOf(store.sync())).toBe("resolved");
          const saved = await outcomeOf(store.save(null, login("after")));
          expect(saved).toBeInstanceOf(ReadOnlyCopyError);
          expect((saved as ReadOnlyCopyError).reason).toBe("restored");
          expect(server.calls.slice(calls)).toEqual([]);
          expect(server.syncs).toBe(syncs);
          expect(server.writes.length).toBe(writes);
          expect(store.readOnlyCopyReason()).toBe("restored");
          expect(store.list().map((i) => i.doc.name).sort()).toEqual(["one", "two"]);
          expect(restoreStopped(ALICE)).toBe(true);
          const copy = await openVaultCache(ALICE);
          expect(await copy.cursor()).toBe(a.cursor);
          expect(await copy.restoreStop()).toMatchObject({ cursor: a.cursor, served: a.cursor + 1 });
        };

        await stillStopped(a.b.store);
        const second = await browser(a.server, a.b.person, [], { cache: await openVaultCache(ALICE), again: a.b.profile, sync: false });
        expect(server.syncs).toBe(syncs);
        await stillStopped(second.store);
        a.b.store.close();
        second.store.close();
        const reloaded = await browser(a.server, a.b.person, [], { cache: await openVaultCache(ALICE), again: a.b.profile, sync: false });
        expect(server.syncs).toBe(syncs);
        expect(server.writes.length).toBe(writes);
        await stillStopped(reloaded.store);
      });
    }
  });

  describe("values the store's wire may hand it that are not a served number", () => {
    // The store's wire may be a fake that never passed decodeSync: the test itself reads only a safe whole number.
    for (const [label, value] of [
      ["a string", "99999999999"],
      ["a fraction", 0.5],
      ["a negative number", -1],
      ["2^53", Number.MAX_SAFE_INTEGER + 1],
      ["Infinity", Infinity],
      ["NaN", NaN],
      ["null", null],
      ["undefined", undefined],
      ["an object", { rev: 99_999_999_999 }],
      ["a boolean", true],
    ] as const) {
      it(`${label}: an ordinary step; its twin, served a number above its cursor, stops`, async () => {
        const { a, t } = await twins();
        t.server.lastJumpRev = t.cursor + 1;
        await stopsAtNextSync(t);

        a.server.tamper = (r: SyncResponse) => ({ ...r, lastJumpRev: label === "a fraction" ? a.cursor + (value as number) : value }) as unknown as SyncResponse;
        expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
        expect(a.b.store.isReadOnlyCopy()).toBe(false);
        expect(restoreStopped(ALICE)).toBe(false);
      });
    }
  });

  describe("where the field is read nowhere", () => {
    it("a browser without its offline copy never stops, whatever the field says; its twin with a copy stops", async () => {
      const t = await synced(BOB);
      t.server.lastJumpRev = Number.MAX_SAFE_INTEGER;
      await stopsAtNextSync(t);

      const server = new FakeSyncServer();
      const alice = await browser(server, person(ALICE), []); // no copy: a NullCache store
      await alice.store.save(null, login("one"));
      await alice.store.sync();
      server.lastJumpRev = Number.MAX_SAFE_INTEGER;
      expect(await outcomeOf(alice.store.sync())).toBe("resolved");
      expect(alice.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
    });

    it("the field in a push answer: no stop; its twin, served it in the sync answer, stops", async () => {
      const t = await synced(BOB);
      t.server.lastJumpRev = t.cursor + 1;
      await stopsAtNextSync(t);

      const a = await synced(ALICE, new PushCarriesFieldServer());
      await a.b.store.save(null, login("three"));
      expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
      expect(names(a.b)).toEqual(["one", "three", "two"]);
    });

    it("a bell at a number far above the cursor: no stop; its twin, served the field, stops", async () => {
      const { a, t } = await twins();
      t.server.lastJumpRev = t.cursor + 1;
      await stopsAtNextSync(t);

      a.b.store.noteRev(Number.MAX_SAFE_INTEGER);
      expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
    });
  });

  describe("over the real ApiClient and WireApi, the answers as raw JSON text", () => {
    afterEach(() => {
      vi.unstubAllGlobals();
    });

    it('a full list at 5 with "lastJumpRev":0, then a delta at 6 with "lastJumpRev":1000000006: a stop, both marks, the cursor at 5', async () => {
      const a = await overTheRealWire(ALICE, [FIRST, deltaAt6(',"lastJumpRev":1000000006')]);
      await a.store.sync();
      expect(await a.cache.cursor()).toBe(5);
      expect(a.store.isReadOnlyCopy()).toBe(false);
      expect(await outcomeOf(a.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
      expect(a.store.readOnlyCopyReason()).toBe("restored");
      expect(restoreStopped(ALICE)).toBe(true);
      expect(await a.cache.restoreStop()).toMatchObject({ cursor: 5, served: 6 });
      expect(await a.cache.cursor()).toBe(5);
      expect(a.asked).toEqual(["/api/v1/sync?since=0", "/api/v1/sync?since=5"]);
    });

    for (const [label, field] of [
      ["the field at the cursor, 5", ',"lastJumpRev":5'],
      ['the field as a string, "1000000006"', ',"lastJumpRev":"1000000006"'],
      ["the field absent", ""],
    ] as const) {
      it(`${label}: an ordinary step to 6; its twin, served 1000000006, stops`, async () => {
        const t = await overTheRealWire(BOB, [FIRST, deltaAt6(',"lastJumpRev":1000000006')]);
        await t.store.sync();
        expect(await outcomeOf(t.store.sync())).toBeInstanceOf(ServerCounterJumpedError);
        expect(await t.cache.cursor()).toBe(5);

        const a = await overTheRealWire(ALICE, [FIRST, deltaAt6(field)]);
        await a.store.sync();
        expect(await outcomeOf(a.store.sync())).toBe("resolved");
        expect(a.store.isReadOnlyCopy()).toBe(false);
        expect(await a.cache.cursor()).toBe(6);
        expect(restoreStopped(ALICE)).toBe(false);
        expect(await a.cache.restoreStop()).toBeNull();
        expect(a.asked).toEqual(["/api/v1/sync?since=0", "/api/v1/sync?since=5"]);
      });
    }
  });

  describe("the long absence on the 410 road: the counter 3 x 10^9 on, the fence above the cursor", () => {
    /** [s]'s server far on, with every cursor at or below the new place answered 410, and the field [field]. */
    const farOn = (s: Synced, field: number): void => {
      s.server.rev = s.cursor + 3 * RESTORE_JUMP;
      s.server.oldest = s.cursor + RESTORE_JUMP;
      s.server.lastJumpRev = field;
    };

    for (const [label, fieldOf] of [
      ["the field 0", () => 0],
      ["the field one below the cursor", (c: number) => c - 1],
      ["the field at the cursor", (c: number) => c],
    ] as const) {
      for (const where of ["in this tab", "after a reload", "in a second tab"] as const) {
        it(`${label}, ${where}: two requests, an ordinary step, the cursor at the new rev, no mark; its twin, served one above the cursor, stops`, async () => {
          const { a, t } = await twins();
          farOn(t, t.cursor + 1);
          const twinSyncs = t.server.syncs;
          await stopsAtNextSync(t);
          expect(t.server.syncs - twinSyncs).toBe(2);

          farOn(a, fieldOf(a.cursor));
          let store = a.b.store;
          if (where !== "in this tab") {
            if (where === "after a reload") a.b.store.close();
            store = (await browser(a.server, a.b.person, [], { cache: await openVaultCache(ALICE), again: a.b.profile, sync: false })).store;
          }
          const syncs = a.server.syncs;
          expect(await outcomeOf(store.sync())).toBe("resolved");
          expect(a.server.syncs - syncs).toBe(2);
          expect(store.isReadOnlyCopy()).toBe(false);
          expect(await (await openVaultCache(ALICE)).cursor()).toBe(a.cursor + 3 * RESTORE_JUMP);
          expect(restoreStopped(ALICE)).toBe(false);
          expect(await (await openVaultCache(ALICE)).restoreStop()).toBeNull();
          expect(store.list().map((i) => i.doc.name).sort()).toEqual(["one", "two"]);
        });
      }
    }
  });

  describe("the fake server's snapshot keeps the field, as a backup of the database keeps it", () => {
    /**
     * A server on which the command ran once before [userId]'s browser first synced (so the browser starts above the
     * field); a snapshot taken then; the browser saves and syncs past it; the command runs again, and the browser does
     * not sync. Returns the browser, the snapshot and the field of the first run.
     */
    async function afterARun(userId: string) {
      const server = new FakeSyncServer();
      server.jumpCounter(RESTORE_JUMP);
      const first = server.lastJumpRev;
      const s = await synced(userId, server);
      expect(s.b.store.isReadOnlyCopy()).toBe(false);
      const snap = server.snapshot();
      await s.b.store.save(null, login("three"));
      await s.b.store.sync();
      const cursor = await s.cache.cursor();
      expect(cursor).toBeGreaterThan(snap.rev);
      server.jumpCounter(RESTORE_JUMP);
      expect(server.lastJumpRev).toBeGreaterThan(cursor);
      return { ...s, snap, first, cursor };
    }

    it("put back with no run, it serves the first run's number: the rollback guard, no stop; the same put back with a run stops", async () => {
      const t = await afterARun(BOB);
      t.server.restoreTo(t.snap, RESTORE_JUMP);
      expect(await outcomeOf(t.b.store.sync())).toBeInstanceOf(ServerCounterJumpedError);

      const a = await afterARun(ALICE);
      a.server.restoreTo(a.snap, 0);
      expect(a.server.lastJumpRev).toBe(a.first);
      const served: unknown[] = [];
      a.server.tamper = (r) => {
        served.push(r.lastJumpRev);
        return r;
      };
      const outcome = await outcomeOf(a.b.store.sync());
      expect(served).toEqual([a.first]);
      expect(outcome).toBeInstanceOf(SyncIntegrityError);
      expect(outcome).not.toBeInstanceOf(ServerCounterJumpedError);
      expect(a.b.store.isReadOnlyCopy()).toBe(false);
      expect(restoreStopped(ALICE)).toBe(false);
      expect(await a.cache.restoreStop()).toBeNull();
      expect(await a.cache.cursor()).toBe(a.cursor);
    });
  });

  describe("values that compare above the cursor and are not a number", () => {
    for (const [label, valueOf] of [
      ["an array holding the cursor + 1", (c: number) => [c + 1]],
      ["an object whose valueOf is the cursor + 1", (c: number) => ({ valueOf: () => c + 1 })],
    ] as const) {
      it(`${label}: it compares above the cursor, and still an ordinary step; its twin, served the number, stops`, async () => {
        const { a, t } = await twins();
        t.server.lastJumpRev = t.cursor + 1;
        await stopsAtNextSync(t);

        const value = valueOf(a.cursor);
        expect((value as unknown as number) > a.cursor).toBe(true);
        a.server.tamper = (r) => ({ ...r, lastJumpRev: value }) as unknown as SyncResponse;
        expect(await outcomeOf(a.b.store.sync())).toBe("resolved");
        expect(a.b.store.isReadOnlyCopy()).toBe(false);
        expect(restoreStopped(ALICE)).toBe(false);
      });
    }
  });

  describe("a stopped answer's quota is taken by nobody", () => {
    it("after a stop at an answer carrying a quota, the store's quota is what it was; its twin, served the same quota in an ordinary answer, takes it", async () => {
      const { a, t } = await twins();
      for (const s of [a, t]) {
        s.server.tamper = (r) => ({ ...r, quota: QUOTA(1) }) as SyncResponse;
        await s.b.store.sync();
        expect(s.b.store.quota()).toEqual(QUOTA(1));
        s.server.tamper = (r) => ({ ...r, quota: QUOTA(2) }) as SyncResponse;
      }
      expect(await outcomeOf(t.b.store.sync())).toBe("resolved");
      expect(t.b.store.quota()).toEqual(QUOTA(2));

      a.cursor = await a.cache.cursor();
      a.server.lastJumpRev = a.cursor + 1;
      await stopsAtNextSync(a);
      expect(a.b.store.quota()).toEqual(QUOTA(1));
    });
  });
});
