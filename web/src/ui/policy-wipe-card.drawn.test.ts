import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ORG_CACHE_OFF_KEY, serverNameOf } from "../vault/policywipe";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { policyWipeText } from "./copy";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { copyAsLeft, copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";

/**
 * A server's rule that forbids the offline copy, read while this page load has not verified the server's card: the
 * rule's read carries no credential and so goes around the card's check. App is drawn whole over the real transport, its
 * gate, the pin store and the real IndexedDB copy of a kept session whose copy holds a change that waits. The rule does
 * not act until the card verifies in this page load; it is then read again, and the one try sends what waits.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);

/** Every request: its route, and whether it carried a credential (a bearer, or an `/auth/` route). */
let traffic: { route: string; credentialed: boolean }[] = [];
/** The mutations each push carried. */
let pushed: string[][] = [];
/** Whether the card's read is answered with no card (withheld), or with the chain the pin was made from. */
let cardWithheld = true;
let served: Record<string, unknown> = rules(undefined, false);
let course: Course | null = null;

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const path = new URL(url, ORIGIN).pathname;
    const route = `${init?.method ?? "GET"} ${path}`;
    const bearer = new Headers(init?.headers).get("Authorization") !== null;
    traffic.push({ route, credentialed: bearer || path.startsWith("/api/v1/auth/") });
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: cardWithheld ? [] : BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(served);
    if (route === "GET /api/v1/account/keys") return json(course!.keys);
    if (route === "GET /api/v1/sync") return json({ rev: course!.cursor, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: 0 });
    if (route === PUSH) {
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
      pushed.push(body.mutations.map((m) => m.mutationId));
      return json({ rev: course!.cursor + 1, results: body.mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" })) });
    }
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      send(): void {}
      close(): void {}
    },
  );
}

let drawn: Drawn[] = [];

/** The kept session and its copy, made while the card was served (its pin made then); the card is withheld from here on. */
async function keptCourse(): Promise<Course> {
  cardWithheld = false;
  const c = await copyWithItems(false);
  course = c;
  cardWithheld = true;
  return c;
}

/** The page's start with the card withheld and the rule forbidding copies: what the start did, once it settled. */
async function startWithTheCardWithheld(c: Course): Promise<Drawn> {
  traffic = [];
  const app = await start(drawn);
  await vi.waitFor(() => expect(traffic.filter((t) => t.route === POLICY_READ).length).toBeGreaterThan(0), { timeout: 15_000, interval: 10 });
  await vi.waitFor(() => expect(traffic.filter((t) => t.route === INSTANCE_READ).length).toBeGreaterThan(0), { timeout: 15_000, interval: 10 });
  await settle(300);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the forbidding bit is not pinned").toBeNull();
  expect(await copyAsLeft(c.userId), "nothing is wiped and the change still waits").toEqual({ stop: false, waiting: 1 });
  expect(traffic.filter((t) => t.credentialed).map((t) => t.route), "nothing credentialed left").toEqual([]);
  expect(pushed, "nothing was pushed").toEqual([]);
  return app;
}

/** The person's unlock with the master password, the card now served. */
async function unlockWithTheCardServed(app: Drawn): Promise<void> {
  cardWithheld = false;
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  traffic = [];
  pushed = [];
  cardWithheld = true;
  served = rules(undefined, false);
  course = null;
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

describe("a rule that forbids the copy waits for the server's card in this page load", () => {
  it("a start with the card withheld: nothing is wiped, the change still waits, nothing credentialed leaves, and the bit is not pinned", async () => {
    const c = await keptCourse();
    await startWithTheCardWithheld(c);
  }, 180_000);

  it("then the card verifies in the same page load: the rule is read again, the one try sends the change, and the copy goes with nothing lost", async () => {
    const c = await keptCourse();
    const app = await startWithTheCardWithheld(c);
    const readsBefore = traffic.filter((t) => t.route === POLICY_READ).length;
    await unlockWithTheCardServed(app);
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId), "the copy is gone").toBeNull(), { timeout: 60_000, interval: 50 });
    await settle(300);
    expect(traffic.filter((t) => t.route === POLICY_READ).length, "the rule was read again").toBeGreaterThan(readsBefore);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule acts now").not.toBeNull();
    expect(pushed.flat().length, "the change that waited was sent").toBe(1);
    const name = serverNameOf(createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null).pins, ORIGIN);
    expect(app.page.textContent ?? "", "nothing is counted lost").toContain(policyWipeText({ server: name, unsent: 0, unsure: 0 }));
  }, 180_000);

  it("then the card verifies and the rule now allows the copy: no wipe", async () => {
    const c = await keptCourse();
    const app = await startWithTheCardWithheld(c);
    served = rules(undefined, true);
    await unlockWithTheCardServed(app);
    await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(WAITING), { timeout: 60_000, interval: 50 });
    await settle(500);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no bit").toBeNull();
    expect(await copyAsLeft(c.userId), "the copy stays").not.toBeNull();
  }, 180_000);
});
