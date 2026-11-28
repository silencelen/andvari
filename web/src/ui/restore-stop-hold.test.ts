import "fake-indexeddb/auto";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, TrafficStoppedError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ALICE, browser, FakeSyncServer, freshDb, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { clearRestoreStop, RESTORE_STOP, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import type { VaultStore } from "../vault/store";
import { createWebContext, ENDED_COPY_STOP, endedCopyHold, type WebContext } from "./opensession";
import { aliceAfterBackup, login, RESTORE_JUMP, stoppedByMarks, webStorage } from "./restorestop.testkit";

/**
 * The hold App asks of its current screen (opensession.ts endedCopyHold), for a vault screen whose store is the copy
 * stopped after a jump of the server's counter (vault/restorestop.ts; decided on 24 November 2026): where the browser's
 * storage refused the localStorage mark, the transport's gate does not see the stop, and the hold is what keeps that
 * tab's calls from leaving once its store froze, Settings' calls included. Over the real transport and its gate, with
 * a server double that counts every request. A server that serves another page is out of reach of every case here.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";

let requests: string[] = [];

/** App's context for its current [screen]: the pin settled, the transport bound to Alice's session, the hold on the screen. */
async function appContext(screen: () => { kind: string; store?: VaultStore }): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, memoryStorage(), null, undefined, () => endedCopyHold(screen()));
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
  ctx.client.boundUserId = ALICE;
  requests = [];
  return ctx;
}

/** What Settings asks of the server when it is drawn or used: two-step sign-in and the account's devices. */
const settingsCalls = (ctx: WebContext) => [() => ctx.client.totpStatus(), () => ctx.wire.devices()];

const outcomeOf = (p: Promise<unknown>): Promise<unknown> =>
  p.then(
    () => "resolved",
    (e: unknown) => e,
  );

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  requests = [];
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    requests.push(`${init?.method ?? "GET"} ${url.replace(ORIGIN, "")}`);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (url.endsWith("/instance")) return json({ cards: BASE.slice(0, 2), rotations: [] });
    return json({ enabled: false, devices: [] });
  });
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});

describe("App's hold for a vault screen whose store stopped after a jump of the server's counter", () => {
  it("is the stop's reason for a store frozen as restored, and as before for the others", () => {
    expect(endedCopyHold({ kind: "vault", store: { readOnlyCopyReason: () => "restored" as const } })).toBe(RESTORE_STOP);
    expect(endedCopyHold({ kind: "vault", store: { readOnlyCopyReason: () => "ended" as const } })).toBe(ENDED_COPY_STOP);
    expect(endedCopyHold({ kind: "vault", store: { readOnlyCopyReason: () => "forked" as const } })).toBeNull();
    expect(endedCopyHold({ kind: "vault", store: { readOnlyCopyReason: () => null } })).toBeNull();
    expect(endedCopyHold({ kind: "unlock" })).toBeNull();
  });

  it("a tab frozen by the copy's own mark (the storage refused the localStorage mark): Settings' calls are refused before they leave (the same calls of a store that is not stopped leave)", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.sync();
    let screen: { kind: string; store?: VaultStore } = { kind: "vault", store: alice.store };
    const ctx = await appContext(() => screen);
    for (const call of settingsCalls(ctx)) expect(await outcomeOf(call())).not.toBeInstanceOf(TrafficStoppedError);
    expect(requests).toEqual(["GET /api/v1/account/totp", "GET /api/v1/account/devices"]);

    const stopped = await stoppedByMarks(server, alice, { localMark: false });
    expect(restoreStopped(ALICE), "the browser refused the localStorage mark: held for the tab").toBe(true);
    expect(stopped.store.readOnlyCopyReason()).toBe("restored");
    screen = { kind: "vault", store: stopped.store };
    requests = [];
    for (const call of settingsCalls(ctx)) expect(await outcomeOf(call())).toBeInstanceOf(TrafficStoppedError);
    expect(requests).toEqual([]);
  });

  it("one tab whose copy stopped at its own sync, the storage refusing the localStorage mark: Settings' calls are refused before they leave", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    await alice.store.sync().catch(() => {});
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(ALICE), "held for the tab").toBe(true);
    let screen: { kind: string; store?: VaultStore } = { kind: "unlock" }; // the pin settled before the vault opened
    const ctx = await appContext(() => screen);
    screen = { kind: "vault", store: alice.store };
    for (const call of settingsCalls(ctx)) expect(await outcomeOf(call())).toBeInstanceOf(TrafficStoppedError);
    expect(requests).toEqual([]);
  });

  it("a lock and an unlock in the same tab after the copy stopped at its own sync, the storage refusing the localStorage mark: the unlock's policy read and instance read are refused (an account not stopped sends both)", async () => {
    /** The screen after the lock (the unlock card), then the reads App's unlock makes (App.loadPolicy). */
    const lockThenUnlock = async (ctx: WebContext, show: (s: { kind: string; store?: VaultStore }) => void) => {
      show({ kind: "unlock" });
      requests = [];
      await outcomeOf(ctx.wire.clientPolicy());
      await outcomeOf(ctx.pins.refresh(ORIGIN));
      return requests;
    };
    const control = await aliceAfterBackup();
    await control.alice.store.sync();
    let open: { kind: string; store?: VaultStore } = { kind: "vault", store: control.alice.store };
    const notStopped = await appContext(() => open);
    expect(await lockThenUnlock(notStopped, (s) => (open = s)), "an account not stopped").toEqual(["GET /api/v1/client-policy", "GET /api/v1/instance"]);

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { server, alice, backup } = await aliceAfterBackup();
    let screen: { kind: string; store?: VaultStore } = { kind: "unlock" };
    const ctx = await appContext(() => screen);
    screen = { kind: "vault", store: alice.store };
    server.restoreTo(backup, RESTORE_JUMP);
    await alice.store.sync().catch(() => {});
    expect(alice.store.readOnlyCopyReason(), "stopped at its own sync").toBe("restored");
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + ALICE), "the browser refused the localStorage mark").toBeNull();
    expect(await lockThenUnlock(ctx, (s) => (screen = s))).toEqual([]);
    clearRestoreStop(ALICE);
  });

  it("the reset of the tab's holds is reached only from tests: no file of the app names it (the test files that end each case with it do)", () => {
    const src = fileURLToPath(new URL("..", import.meta.url));
    const files = (dir: string): string[] =>
      readdirSync(dir).flatMap((n) => {
        const p = join(dir, n);
        return statSync(p).isDirectory() ? files(p) : /\.tsx?$/.test(n) ? [p] : [];
      });
    const naming = files(src)
      .filter((p) => readFileSync(p, "utf8").includes("resetRestoreStopHoldsForTest"))
      .map((p) => relative(src, p).split(sep).join("/"));
    expect(naming, "the test files that end each case with it").toEqual(expect.arrayContaining(["ui/restore-stop-hold.test.ts", "vault/store.restore-stop-second-tab.test.ts"]));
    expect(naming.filter((p) => !/\.test\.tsx?$/.test(p) && p !== "vault/restorestop.ts")).toEqual([]);
  });
});
