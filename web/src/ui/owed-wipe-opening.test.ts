import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, type VaultCache } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { ServerCounterJumpedError, type VaultStore } from "../vault/store";
import { copyAtUnlock, createWebContext, endRestoreStopAtSignOut, enterVault, type WebContext } from "./opensession";
import { login, RESTORE_JUMP, webStorage } from "./restorestop.testkit";
import { clearSession, finishOwedWipes, offlineCopyExists, offlineCopyStopped, saveSession, wipeIsOwed, wipeVaultCache } from "./session";

/**
 * A copy whose wipe is owed, at its next opening (ui/opensession.ts copyHere): the wipe is made first, and where it fails
 * again (the browser refuses the deletion once more) the copy that should be gone is not opened. The vault then opens
 * without a copy, as where the copy is switched off, so that a later start of the app, in any tab, deletes the copy
 * while nothing uses it. Over the real IndexedDB copy, the real opening (enterVault) and the real wipe, with a server
 * double that answers every request and counts it.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const EMAIL = "alice@example.org";
const PUSH = "POST /api/v1/sync/push";

let traffic: string[] = [];
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
    // A push does not get through (the person is offline for it), so a save is either sent or refused out loud.
    if (route === PUSH) throw new TypeError("offline");
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (url.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
    return json({});
  });
  vi.stubGlobal("WebSocket", class {
    send(): void {}
    close(): void {}
  });
}

/**
 * Alice's browser with her copy on and her session kept: two items saved and sent. [course] "stopped": a third item
 * saved and sent, the server put back to a backup that has the first two, and a sync stops the copy (vault/restorestop.ts).
 */
async function alicesCopy(course: "kept" | "stopped") {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const userId = reg.userId;
  localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  const tokens = { accessToken: "a", refreshToken: "r" };
  saveSession({ baseUrl: ORIGIN, userId, personalVaultId: reg.personalVaultId, email: EMAIL, tokens });
  ctx.client.setTokens(tokens);
  ctx.client.boundUserId = userId;
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const a = unsealed.opened;
  const fake = new FakeSyncServer();
  fake.seedState(userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(userId, a.uvk, keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  await before.store.save(null, login("one"));
  await before.store.save(null, login("two"));
  await before.store.sync();
  if (course === "stopped") {
    const backup = fake.snapshot();
    await before.store.save(null, login("three"));
    await before.store.sync();
    fake.restoreTo(backup, RESTORE_JUMP);
    expect(await before.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    expect(restoreStopped(userId)).toBe(true);
  }
  before.store.close();
  expect(await offlineCopyExists(userId)).toBe(true);
  traffic = [];
  return { ctx, userId, keys };
}

/** The browser refuses every deletion of a database until the returned function is called. */
function refuseDeletions(): () => void {
  const f = globalThis.indexedDB as unknown as { deleteDatabase: (n: string) => unknown };
  const del = f.deleteDatabase.bind(f);
  f.deleteDatabase = () => {
    throw new Error("refused");
  };
  return () => {
    f.deleteDatabase = del;
  };
}

/** The person's own sign-out, in App.signOut's order: the record and the pair go, the copy's wipe, then the stop's end. */
async function signOut(ctx: WebContext, userId: string): Promise<void> {
  clearSession();
  ctx.client.setTokens(null);
  const wiping = wipeVaultCache(userId);
  endRestoreStopAtSignOut(userId, "user");
  await wiping.catch(() => {});
}

const storeCache = (store: VaultStore): VaultCache => (store as unknown as { cache: VaultCache }).cache;
const closedUnder = (store: VaultStore): boolean => (store as unknown as { closedUnderStore: boolean }).closedUnderStore;
const names = (store: VaultStore): string[] => store.list().map((i) => (i.doc as { name?: string }).name ?? "");

/**
 * A sign-in of the account in this browser, as Welcome makes one once the server answered: the copy held here is read
 * for the comparison (the sign-in's `heldCopy`), then the vault is opened online. What the opening answered: `held`, the
 * copy the sign-in compared with; `from`, how the vault opened; `copy`, whether it opened a copy (a durable one).
 */
async function signIn(ctx: WebContext, userId: string, keys: AccountKeysV2) {
  ctx.client.setTokens({ accessToken: "n", refreshToken: "rn" });
  const held = await copyAtUnlock(userId);
  const u = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId, password: PASSWORD, knownIdentityPub: null });
  if (u.kind !== "opened") throw new Error(u.kind);
  const r = await enterVault(ctx, { opened: u.opened, keys, wrap: u.wrap, email: EMAIL, pin: u.pin, cardNotice: null, mode: "online" });
  opened.push(r.store);
  return { held: held.kind, store: r.store, from: r.meta.openedFrom, copy: storeCache(r.store).durable, readOnly: r.store.isReadOnlyCopy() };
}

/** What a vault opened without a copy answers, as where the copy is switched off. */
const WITHOUT_COPY = { from: "online", copy: false, readOnly: false };

let opened: VaultStore[] = [];

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  traffic = [];
  install();
});
afterEach(() => {
  for (const s of opened) s.close();
  opened = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

describe("a copy whose owed wipe fails again is not opened", () => {
  it("the sign-out that ends a stop meets a refused deletion; the next sign-in does not open the copy, and a later start deletes it while no tab holds it open", async () => {
    const s = await alicesCopy("stopped");
    const allow = refuseDeletions();
    let i: Awaited<ReturnType<typeof signIn>>;
    try {
      await signOut(s.ctx, s.userId);
      expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId), stop: restoreStopped(s.userId) }).toEqual({ copy: true, owed: true, stop: false });
      i = await signIn(s.ctx, s.userId, s.keys);
    } finally {
      allow();
    }
    expect(i.held).not.toBe("copy");
    expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual(WITHOUT_COPY);
    expect(names(i.store)).toEqual([]);
    // The wipe stays owed: the copy is still there, and nothing of it is in use.
    expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: true, owed: true });
    await finishOwedWipes(); // a later start of the app in this browser, in another tab
    expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: false, owed: false });
    expect(closedUnder(i.store)).toBe(false);
    expect(storeCache(i.store).durable).toBe(false);
  }, 180_000);

  it("what the person has after that sign-in: the vault opens as where the copy is switched off, and a save is sent or refused out loud, never kept only in the copy the later start deletes", async () => {
    const s = await alicesCopy("stopped");
    const allow = refuseDeletions();
    let i: Awaited<ReturnType<typeof signIn>>;
    try {
      await signOut(s.ctx, s.userId);
      i = await signIn(s.ctx, s.userId, s.keys);
    } finally {
      allow();
    }
    expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual(WITHOUT_COPY);
    traffic = [];
    const saved = await i.store.save(null, login("four")).then(
      () => "sent",
      () => "refused",
    );
    // The save went to the server (it did not get through, so the person is told), and nothing waits in the copy.
    expect(traffic).toContain(PUSH);
    expect(saved).toBe("refused");
    expect(await i.store.unsentChangeCount()).toBe(0);
    await finishOwedWipes();
    expect(await offlineCopyExists(s.userId)).toBe(false);
    expect(closedUnder(i.store)).toBe(false);
    // The same sign-in with the copy switched off here opens the same way.
    i.store.close();
    localStorage.removeItem(`andvari.cacheOptIn.${s.userId}`);
    const off = await signIn(s.ctx, s.userId, s.keys);
    expect({ from: off.from, copy: off.copy, readOnly: off.readOnly }).toEqual(WITHOUT_COPY);
  }, 180_000);

  it("the wipe succeeds at a later start: the sign-in after it opens a fresh copy, and nothing of the old copy is in it", async () => {
    const s = await alicesCopy("stopped");
    const before = await readWaiting(s.userId);
    const oldCursor = before.kind === "read" ? before.cursor : null;
    expect(oldCursor).toBeGreaterThan(0);
    const allow = refuseDeletions();
    try {
      await signOut(s.ctx, s.userId);
    } finally {
      allow();
    }
    expect(wipeIsOwed(s.userId)).toBe(true);
    await finishOwedWipes();
    expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: false, owed: false });
    const i = await signIn(s.ctx, s.userId, s.keys);
    expect(i.held).toBe("none");
    expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual({ from: "online", copy: true, readOnly: false });
    expect(names(i.store)).toEqual([]);
    expect(await offlineCopyStopped(s.userId)).toBe(false);
    const w = await readWaiting(s.userId);
    expect(w.kind === "read" ? { pending: w.pending.length, oldCursor: w.cursor === oldCursor } : w.kind).toEqual({ pending: 0, oldCursor: false });
  }, 180_000);
});

describe("the opening of a copy as before, where no wipe is owed or the owed wipe is made at once", () => {
  it("no wipe owed: the copy opens (its items are there)", async () => {
    const s = await alicesCopy("kept");
    const i = await signIn(s.ctx, s.userId, s.keys);
    expect(i.held).toBe("copy");
    expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual({ from: "online", copy: true, readOnly: false });
    expect(names(i.store).sort()).toEqual(["one", "two"]);
  }, 180_000);

  it("a wipe owed that is made at once: a fresh copy opens, with nothing of the old one", async () => {
    const s = await alicesCopy("kept");
    const allow = refuseDeletions();
    try {
      await wipeVaultCache(s.userId); // Settings' removal, its deletion refused
    } finally {
      allow();
    }
    expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: true, owed: true });
    const i = await signIn(s.ctx, s.userId, s.keys);
    expect(i.held).toBe("none");
    expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual({ from: "online", copy: true, readOnly: false });
    expect(names(i.store)).toEqual([]);
    expect(wipeIsOwed(s.userId)).toBe(false);
  }, 180_000);

  for (const gate of ["the server's rule", "this account not opted in"] as const) {
    const close = (userId: string) => (gate === "the server's rule" ? localStorage.setItem(ORG_CACHE_OFF_KEY, "1") : localStorage.removeItem(`andvari.cacheOptIn.${userId}`));

    it(`under ${gate}, a stopped copy with no wipe owed opens as the stopped copy`, async () => {
      const s = await alicesCopy("stopped");
      close(s.userId);
      const i = await signIn(s.ctx, s.userId, s.keys);
      expect({ from: i.from, copy: i.copy, readOnly: i.readOnly }).toEqual({ from: "restored_copy", copy: true, readOnly: true });
      expect(await offlineCopyExists(s.userId)).toBe(true);
    }, 180_000);

    it(`under ${gate}, a stopped copy whose owed wipe is made at once is gone, and no copy is opened or made`, async () => {
      const s = await alicesCopy("stopped");
      close(s.userId);
      const allow = refuseDeletions();
      try {
        await wipeVaultCache(s.userId);
      } finally {
        allow();
      }
      expect(wipeIsOwed(s.userId)).toBe(true);
      const i = await signIn(s.ctx, s.userId, s.keys);
      expect({ copy: i.copy, readOnly: i.readOnly }).toEqual({ copy: false, readOnly: true });
      expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: false, owed: false });
    }, 180_000);

    it(`under ${gate}, a stopped copy whose owed wipe fails again is not opened either, and a later start deletes it while no tab holds it open`, async () => {
      const s = await alicesCopy("stopped");
      close(s.userId);
      const allow = refuseDeletions();
      let i: Awaited<ReturnType<typeof signIn>>;
      try {
        await wipeVaultCache(s.userId);
        i = await signIn(s.ctx, s.userId, s.keys);
      } finally {
        allow();
      }
      expect({ copy: i.copy, readOnly: i.readOnly }).toEqual({ copy: false, readOnly: true });
      expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: true, owed: true });
      await finishOwedWipes();
      expect({ copy: await offlineCopyExists(s.userId), owed: wipeIsOwed(s.userId) }).toEqual({ copy: false, owed: false });
      expect(closedUnder(i.store)).toBe(false);
    }, 180_000);
  }
});
