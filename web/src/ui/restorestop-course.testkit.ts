import { createElement } from "react";
import { expect, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { vector } from "../crypto/trust/vectors";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { RESTORE_STOP_PREFIX, restoreStopped } from "../vault/restorestop";
import { App } from "./App";
import { RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED } from "./copy";
import { draw, type Drawn, openPage, settle } from "./dom.testkit";
import { createWebContext, type WebContext } from "./opensession";
import { login, RESTORE_JUMP, webStorage } from "./restorestop.testkit";
import { applyOrgOfflineCachePolicy, saveSession } from "./session";

/**
 * The course of a kept session whose copy holds items, for App drawn whole over the real transport, its gate, the pin
 * store and the real IndexedDB copy, with a server double that records every request ([net.traffic]) and answers the
 * rules ([net.served]) with a body the decoder takes. For the cases of a copy stopped after a jump of the server's counter.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
export const ORIGIN = "https://vault.example.org";
export const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
export const PASSWORD = "correct horse battery";
export const JUMP = 1_000_000_010;
export const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
export const POLICY_READ = "GET /api/v1/client-policy";
export const INSTANCE_READ = "GET /api/v1/instance";
export const SYNC = "GET /api/v1/sync";
export const PUSH = "POST /api/v1/sync/push";
export const REFRESH = "POST /api/v1/auth/refresh";
/** The copy's items: two synced, one the server took last, one that waits in the copy (saved with the server out of reach). */
export const SYNCED = ["alpha-login", "beta-login"];
export const TAKEN = "taken-last-login";
export const WAITING = "waiting-change-login";
export const ALL = [...SYNCED, TAKEN, WAITING].sort();
/** The routes a stopped copy may send (nothing else may leave over it): the read of the reset requests and a Cancel of one among them. */
export const ALLOWED = new Set(["GET /api/v1/account/keys", "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout", "POST /api/v1/auth/end-session", "GET /api/v1/account/recovery-requests"]);
export const notAllowed = (routes: string[]): string[] => routes.filter((r) => !ALLOWED.has(r) && !/^POST \/api\/v1\/recovery\/requests\/[A-Za-z0-9_-]{22}\/veto$/.test(r));

/** The rules' answer, with every field the decoder requires; [lastJumpRev] is served where it is given. */
export function rules(lastJumpRev?: unknown, offlineCacheAllowed = false): Record<string, unknown> {
  return {
    minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
    attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
    ...(lastJumpRev === undefined ? {} : { lastJumpRev }),
  };
}

/**
 * The server double's state: what it was asked ([traffic]), the rules it serves ([served]), what the sync's answer waits
 * for ([syncHeld]), what the policy's answer waits for ([policyHeld]), and the sync's answer ([sync]).
 */
export const net = {
  traffic: [] as string[],
  served: rules(undefined, true),
  syncHeld: Promise.resolve() as Promise<void>,
  policyHeld: Promise.resolve() as Promise<void>,
  sync: (): Record<string, unknown> => ({ rev: JUMP, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: JUMP }),
  /** An answer of the case's own for a route (a refusal, say), before the double's; undefined: the double's. */
  answer: (_route: string): Response | undefined => undefined,
};

/** Puts the server double in place: `fetch` and `WebSocket` stubbed, every request recorded in [net.traffic]. */
export function install(): void {
  net.traffic = [];
  net.served = rules(undefined, true);
  net.syncHeld = Promise.resolve();
  net.policyHeld = Promise.resolve();
  net.answer = () => undefined;
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    net.traffic.push(route);
    const own = net.answer(route);
    if (own !== undefined) return own;
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) {
      await net.policyHeld;
      return json(net.served);
    }
    if (route === SYNC) {
      await net.syncHeld;
      return json(net.sync());
    }
    if (route === PUSH) return json({ rev: JUMP + 1, results: [] });
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      constructor(url: string) {
        net.traffic.push(`WS ${new URL(url, ORIGIN).pathname}`);
      }
      send(): void {}
      close(): void {}
    },
  );
}

export type Course = { ctx: WebContext; userId: string; personalVaultId: string; keys: AccountKeysV2; cursor: number };

/**
 * Alice's kept session and her copy holding items, sealed under her own keys by a store that synced with a server double
 * ([SYNCED] and [TAKEN] taken by the server, [WAITING] left waiting in the copy), closed as at a start, the copy chosen
 * here. [refuseMark]: the browser's storage refuses the stop's localStorage mark. [net.traffic] is empty afterwards.
 */
export async function copyWithItems(refuseMark: boolean): Promise<Course> {
  vi.stubGlobal("localStorage", webStorage(refuseMark ? (k) => k.startsWith(RESTORE_STOP_PREFIX) : () => false));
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
  // The own vault's row, served as a real server serves it (a backup lists the vaults the copy holds a row of).
  fake.tamper = (s, _since, uid) => {
    const own = [...fake.personals].filter(([, u]) => u === uid).map(([vaultId]) => ({ vaultId, type: "personal", rev: s.rev, metaBlob: "", createdAt: 0 }) as (typeof s.vaults)[number]);
    return { ...s, vaults: [...s.vaults.filter((v) => !own.some((o) => o.vaultId === v.vaultId)), ...own] };
  };
  fake.seedState(reg.userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId: reg.userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(reg.userId, a.uvk, keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  for (const name of [...SYNCED, TAKEN]) await before.store.save(null, login(name));
  await before.store.sync();
  const wire = (before.store as unknown as { wire: { pushMutations: (...a: never[]) => Promise<unknown> } }).wire;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  const nav = globalThis.navigator;
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } }); // a change is kept offline only in a lasting store
  await before.store.save(null, login(WAITING));
  vi.stubGlobal("navigator", nav);
  expect(await before.store.queuedMutationCount()).toBe(1);
  before.store.close();
  const w = await readWaiting(reg.userId);
  if (w.kind !== "read" || w.cursor === null) throw new Error(w.kind);
  expect(w.cursor).toBeGreaterThan(0);
  expect(restoreStopped(reg.userId)).toBe(false);
  net.traffic = [];
  return { ctx, userId: reg.userId, personalVaultId: reg.personalVaultId, keys, cursor: w.cursor };
}

/** What [userId]'s copy holds now: its own stop, and how many changes wait in it (null: no copy). */
export async function copyAsLeft(userId: string): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, waiting: w.pending.length };
}

/**
 * The server's rule that forbids copies, read from a `GET /client-policy` answer the decoder takes (its number above the
 * copy's cursor) and applied as App.loadPolicy applies it where no live session sends. The case checks here that the
 * rule was applied, and that the stopped copy was left with its change.
 */
export async function ruleApplied(c: Course): Promise<void> {
  net.served = rules(c.cursor + RESTORE_JUMP);
  const before = net.traffic.length;
  const p = await createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null).wire.clientPolicy();
  expect(net.traffic.slice(before), "the rules were read from the server").toEqual([POLICY_READ]);
  expect(p.offlineCacheAllowed).toBe(false);
  expect(await applyOrgOfflineCachePolicy(p.offlineCacheAllowed !== false, c.userId, null, {}, p.lastJumpRev)).toBeNull();
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
  expect((await copyAsLeft(c.userId))?.waiting, "the copy is left with its change").toBe(1);
}

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
export function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/** App drawn as the page's start (kept in [drawn]), until the card of the kept session or the first screen is drawn. */
export async function start(drawn: Drawn[], path = "/"): Promise<Drawn> {
  openPage().history.replaceState(null, "", path);
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 30_000, interval: 10 });
  await settle(20);
  return app;
}
