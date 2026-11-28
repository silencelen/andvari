import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { copyIsBeingRemoved, ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { App } from "./App";
import { RESTORED_STOPPED } from "./copy";
import { closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { login, RESTORE_JUMP, webStorage } from "./restorestop.testkit";

/** Each application of the server's rules that App makes, as it was handed (the case reads the road it took). */
type RuleApplied = { allowed: boolean; userId: string | null; withSender: boolean; jump: number | null };
let applied: RuleApplied[] = [];
/** Where set, an application of the rules waits for [before] first and hands its run's end to [after]. */
let ruleHold: { before: () => Promise<void>; after: (run: Promise<unknown>) => void } | null = null;
vi.mock("./session", async (real) => {
  const r = await real<typeof import("./session")>();
  return {
    ...r,
    applyOrgOfflineCachePolicy: async (...a: Parameters<typeof r.applyOrgOfflineCachePolicy>) => {
      applied.push({ allowed: a[0], userId: a[1], withSender: (a[2] ?? null) !== null, jump: a[4] ?? null });
      const hold = ruleHold;
      if (hold === null) return r.applyOrgOfflineCachePolicy(...a);
      await hold.before();
      const run = r.applyOrgOfflineCachePolicy(...a);
      hold.after(run);
      return run;
    },
  };
});
import { saveSession } from "./session";

/**
 * The race at an unlock after the server was put back from a backup (decided on 23 November 2026: "the stop comes
 * first: no copy goes without its person"). Before the unlock the server's rules allowed copies; at the unlock they
 * forbid them and carry the number of the server's last jump, above the copy's cursor, and its sync answer carries the
 * same number. Two things then start beside each other: the first cycle of the unlocked store (the pin's refresh, the
 * changes that wait, then the pull) and the application of the rules App reads at the unlock. App is drawn whole, over
 * the real transport, its gate, the pin store and the real IndexedDB copy, with a server double that records every
 * request. Each case orders the two by holding one answer of the server until the other has run, and says which.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const POLICY_READ = "GET /api/v1/client-policy";
const INSTANCE_READ = "GET /api/v1/instance";
const KEYS_READ = "GET /api/v1/account/keys";
const SYNC = "GET /api/v1/sync";
const PUSH = "POST /api/v1/sync/push";
/** The routes a stopped copy may send (nothing else may leave over it): the read of the reset requests and a Cancel of one among them (decided on 26 November 2026). */
const ALLOWED = new Set([KEYS_READ, "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout", "POST /api/v1/auth/end-session", "GET /api/v1/account/recovery-requests"]);
const notAllowed = (routes: string[]): string[] => routes.filter((r) => !ALLOWED.has(r) && !/^POST \/api\/v1\/recovery\/requests\/[A-Za-z0-9_-]{22}\/veto$/.test(r));

/** The rules' answer, with every field the decoder requires; [lastJumpRev] is served where it is given. */
function rules(offlineCacheAllowed: boolean, lastJumpRev?: number): Record<string, unknown> {
  return {
    minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
    attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
    ...(lastJumpRev === undefined ? {} : { lastJumpRev }),
  };
}

let traffic: string[] = [];
/** The account whose stop the server double watches, and every request and socket that reached it while that stop was held. */
let watched: string | null = null;
let sentWhileStopped: string[] = [];
let served: Record<string, unknown> = rules(true);
let keysBody: unknown = {};
/** The number of the server's last jump, served with its sync's answer. */
let jumpRev = 0;
/** Where set, the server's answer to the store's refresh of the pin (an instance read after the keys' read) waits for it. */
let pinRefreshHeld: Promise<void> | null = null;
/** Where set, the server's answer to a pull waits for it. */
let syncHeld: Promise<void> | null = null;
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const afterKeys = traffic.includes(KEYS_READ);
    traffic.push(route);
    if (watched !== null && restoreStopped(watched)) sentWhileStopped.push(route);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ && afterKeys && pinRefreshHeld !== null) await pinRefreshHeld;
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(served);
    if (route === KEYS_READ) return json(keysBody);
    if (route === SYNC && syncHeld !== null) await syncHeld;
    if (route === SYNC) return json({ rev: jumpRev, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: jumpRev });
    if (route === PUSH) return json({ rev: jumpRev + 1, results: [] });
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      constructor(url: string) {
        const route = `WS ${new URL(url, ORIGIN).pathname}`;
        traffic.push(route);
        if (watched !== null && restoreStopped(watched)) sentWhileStopped.push(route);
      }
      send(): void {}
      close(): void {}
    },
  );
}

/** A promise with its resolver outside it. */
function deferred(): { promise: Promise<void>; resolve: () => void } {
  let resolve!: () => void;
  const promise = new Promise<void>((r) => (resolve = r));
  return { promise, resolve };
}

/** Resolves once [userId]'s copy is stopped in this browser (the mark outside the copy, or the tab's hold of it). */
async function stopIsHeld(userId: string): Promise<void> {
  await vi.waitFor(() => expect(restoreStopped(userId)).toBe(true), { timeout: 60_000, interval: 5 });
}

let drawn: Drawn[] = [];
type Course = { userId: string; cursor: number };

/**
 * Alice's kept session and her copy holding items, sealed under her own keys by a store that synced with a server double
 * (two items taken by the server, one change left waiting in the copy), closed as at a start. The copy is not stopped.
 */
async function copyWithAWaitingChange(): Promise<Course> {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: "alice@example.org", displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  saveSession({ baseUrl: ORIGIN, userId: reg.userId, personalVaultId: reg.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId: reg.userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const a = unsealed.opened;
  const fake = new FakeSyncServer();
  fake.tamper = (s, _since, uid) => {
    const own = [...fake.personals].filter(([, u]) => u === uid).map(([vaultId]) => ({ vaultId, type: "personal", rev: s.rev, metaBlob: "", createdAt: 0 }) as (typeof s.vaults)[number]);
    return { ...s, vaults: [...s.vaults.filter((v) => !own.some((o) => o.vaultId === v.vaultId)), ...own] };
  };
  fake.seedState(reg.userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId: reg.userId, uvk: a.uvk, identity: a.identity, signing: a.signing }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  for (const name of ["alpha-login", "beta-login"]) await before.store.save(null, login(name));
  await before.store.sync();
  const wire = (before.store as unknown as { wire: { pushMutations: (...a: never[]) => Promise<unknown> } }).wire;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  const nav = globalThis.navigator;
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } }); // a change is kept offline only in a lasting store
  await before.store.save(null, login("waiting-change-login"));
  vi.stubGlobal("navigator", nav);
  expect(await before.store.queuedMutationCount()).toBe(1);
  before.store.close();
  const w = await readWaiting(reg.userId);
  if (w.kind !== "read" || w.cursor === null) throw new Error(w.kind);
  expect(w.cursor).toBeGreaterThan(0);
  expect(restoreStopped(reg.userId)).toBe(false);
  keysBody = keys;
  return { userId: reg.userId, cursor: w.cursor };
}

/** What [userId]'s copy holds now: its stop, and how many changes wait in it (null: no copy). */
async function copyAsLeft(userId: string): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, waiting: w.pending.length };
}

/**
 * App drawn as the page's start over the kept session, while the server's rules still allow copies (no number): the
 * ordinary unlock card, the rule not applied. Then the server is put back: its rules forbid copies and carry the jump's
 * number above the copy's cursor, and so does its sync's answer.
 */
async function cardBeforeTheRestore(c: Course): Promise<Drawn> {
  traffic = [];
  served = rules(true);
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
  await vi.waitFor(() => expect(applied.length).toBe(1), { timeout: 15_000, interval: 10 });
  await settle(50);
  expect(applied, "the start's rules allow copies").toEqual([{ allowed: true, userId: c.userId, withSender: false, jump: null }]);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no rule applied before the unlock").toBeNull();
  expect(app.page.textContent ?? "", "the ordinary unlock card").not.toContain(RESTORED_STOPPED);
  jumpRev = c.cursor + RESTORE_JUMP;
  served = rules(false, jumpRev);
  traffic = [];
  watched = c.userId;
  return app;
}

/** The person's unlock: the master password typed into the ordinary card and submitted. */
async function unlock(app: Drawn): Promise<void> {
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
}

/** The application of the rules App made at the unlock (its second, after the start's). */
function ruleAtUnlock(c: Course): RuleApplied {
  expect(applied.length, "the start's application and the unlock's").toBe(2);
  expect(applied[1], "the unlock's: copies forbidden, the number handed in, the one attempt's sender handed in").toEqual({ allowed: false, userId: c.userId, withSender: true, jump: jumpRev });
  return applied[1]!;
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  applied = [];
  ruleHold = null;
  pinRefreshHeld = null;
  syncHeld = null;
  jumpRev = 0;
  watched = null;
  sentWhileStopped = [];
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

describe("the race at an unlock between the store's first cycle and the rules read at it, the server put back", () => {
  it("the rules' answer first (the store's refresh of the pin, which comes before the changes that wait leave, answered only once the rule's run has ended): the copy stops before anything of it is sent, and it stays with its change", async () => {
    const c = await copyWithAWaitingChange();
    const app = await cardBeforeTheRestore(c);
    const runEnded = deferred();
    ruleHold = { before: async () => {}, after: (run) => void run.finally(runEnded.resolve) };
    pinRefreshHeld = runEnded.promise;
    await unlock(app);
    await runEnded.promise;
    expect(restoreStopped(c.userId), "the rule's run stopped the copy").toBe(true);
    const atRunEnd = traffic.length;
    await settle(300);
    ruleAtUnlock(c);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(traffic.slice(traffic.indexOf(KEYS_READ), atRunEnd), "the store's refresh of the pin was asked before the run ended").toContain(INSTANCE_READ);
    expect(traffic, "nothing of the copy left").not.toContain(PUSH);
    expect(traffic, "no pull was sent").not.toContain(SYNC);
    expect(notAllowed(sentWhileStopped), "nothing outside the list once the stop was held").toEqual([]);
    expect(await copyAsLeft(c.userId), "the copy stays with its change and takes its stop").toEqual({ stop: true, waiting: 1 });
    expect(copyIsBeingRemoved(c.userId), "no removal left owed").toBe(false);
  }, 180_000);

  it("the first cycle first (the rules' application held until the pull met the jump, the pull held until the rules were read): the change that waits leaves once, as today, the pull meets the jump and stops the copy, and the rule's run then leaves the stopped copy as it is", async () => {
    const c = await copyWithAWaitingChange();
    const app = await cardBeforeTheRestore(c);
    const ruleRead = deferred();
    const runEnded = deferred();
    let atStop = -1;
    ruleHold = {
      before: async () => {
        ruleRead.resolve();
        await stopIsHeld(c.userId);
        atStop = traffic.length;
      },
      after: (run) => void run.finally(runEnded.resolve),
    };
    syncHeld = ruleRead.promise;
    await unlock(app);
    await runEnded.promise;
    await settle(300);
    ruleAtUnlock(c);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(atStop,"the stop came before the rule's run").toBeGreaterThan(0);
    expect(traffic.slice(0, atStop).filter((r) => r === PUSH).length, "the change that waits left once, before the stop").toBe(1);
    expect(traffic.slice(0, atStop).filter((r) => r === SYNC).length, "the pull that met the jump").toBe(1);
    expect(traffic.indexOf(PUSH), "the change left before the pull").toBeLessThan(traffic.indexOf(SYNC));
    expect(notAllowed(traffic.slice(atStop)), "nothing outside the list after the stop, the rule's run included").toEqual([]);
    expect((await copyAsLeft(c.userId))?.stop, "the rule's run left the stopped copy").toBe(true);
    expect(copyIsBeingRemoved(c.userId), "no removal left owed").toBe(false);
  }, 180_000);
});
