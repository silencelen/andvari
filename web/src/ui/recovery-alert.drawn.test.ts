import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import {
  fill,
  FORKED_COPY_OPEN,
  RECOVERY_ALERT,
  RECOVERY_ALERT_CANCEL,
  RECOVERY_ALERT_STOPPED,
  RECOVERY_CANCEL_REFUSED,
  RECOVERY_CANCEL_REQUEST_UNKNOWN,
  RECOVERY_CANCEL_UPDATE_REQUIRED,
  RECOVERY_REQUEST_ANSWERED,
  RECOVERY_REQUEST_CANCEL_NOT_TAKEN,
  RECOVERY_REQUEST_DETAILS,
  RECOVERY_REQUEST_HOLD_CUT_SHORT,
  RECOVERY_REQUEST_UNREADABLE_HERE,
  RECOVERY_REQUEST_WAS_ME,
  RECOVERY_REQUESTS_NOT_READ,
} from "./copy";
import { buttonsNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { UNREACHABLE } from "./errors";
import { fmtDate } from "./format";
import { HOLD_MS, wasMeKey } from "./recoveryalert";
import { cardReadsCarriedNothing, markAt, watchCardReads } from "./restorestop.testkit";
import { copyAsLeft, copyWithItems, type Course, INSTANCE_READ, install, LINES, net, ORIGIN, PASSWORD, POLICY_READ, PUSH, REFRESH, start, stopBlock, SYNC, TAKEN } from "./restorestop-course.testkit";
import { saveSession } from "./session";
import { friendlyError } from "./Sharing";

/**
 * The alert of a request for the operator's help (design §9.3 step 2) with its Cancel, drawn by the vault above every view,
 * with App drawn whole over its own transport, its gate and the real IndexedDB copy. A copy stopped after a jump of the
 * server's counter still reads the account's list of requests and still sends the Cancel of one, and nothing else more.
 */
const LIST = "GET /api/v1/account/recovery-requests";
const KEYS = "GET /api/v1/account/keys";
const A = "AAECAwQFBgcICQoLDA0ODw";
const B = "EBESExQVFhcYGRobHB0eHw";
const VETO = (id: string) => `POST /api/v1/recovery/requests/${id}/veto`;
const NOW = Date.now();
const row = (requestId: string, over: Record<string, unknown> = {}) => ({
  requestId, state: "holding", createdAt: NOW - 3_600_000, verifiedAt: NOW - 3_000_000, holdEndsAt: NOW - 3_000_000 + HOLD_MS, platform: "android", ...over,
});
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
/** A refusal in the server's envelope (spec 03 §0.1). */
const refusal = (code: string, status: number) => json({ error: code, message: code }, status);

/** What the server double answers this case's routes with: the list, the veto, and the keys (the course's own). */
const served = {
  list: (): Response => json([row(A)]),
  veto: (): Response => new Response(null, { status: 204 }),
  refresh: (): Response | undefined => undefined,
};

let drawn: Drawn[] = [];
beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  install();
  served.list = () => json([row(A)]);
  served.veto = () => new Response(null, { status: 204 });
  served.refresh = () => undefined;
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

/** The course's copy, with this case's routes answered; the keys' read gets the course's keys. */
async function course(): Promise<Course> {
  const c = await copyWithItems(false);
  net.answer = (route) => {
    if (route === LIST) return served.list();
    if (route.startsWith("POST /api/v1/recovery/requests/")) return served.veto();
    if (route === REFRESH) return served.refresh();
    if (route === KEYS) return json(c.keys);
    return undefined;
  };
  return c;
}

const alertOn = (page: HTMLElement): HTMLElement | null => page.querySelector('[data-testid="recovery-alert"]');
/** The alert's lines and buttons, in order: what a person reads there. */
const alertText = (page: HTMLElement): string[] => [...(alertOn(page)?.querySelectorAll("p, button") ?? [])].map((e) => e.textContent ?? "");
const since = (from: number): string[] => net.traffic.slice(from);
/** Nothing of a sync, a push, the rules or the socket. */
const others = (routes: string[]): string[] => routes.filter((r) => r === SYNC || r === PUSH || r === POLICY_READ || r.startsWith("WS "));

/** The stopped card's open form: the password, then "Open the copy"; until the copy's items are read. */
async function openStopped(app: Drawn): Promise<void> {
  await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
  const fields = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(fields[0]!, PASSWORD);
  await click(buttonsNamed(app.page, FORKED_COPY_OPEN)[0]!);
  await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(TAKEN), { timeout: 60_000, interval: 20 });
  await settle(100);
}

/** The ordinary card's sign-in: the password and Enter; until the vault is open. */
async function openOnline(app: Drawn): Promise<void> {
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(TAKEN), { timeout: 60_000, interval: 20 });
  await settle(200);
}

/** Cancel pressed under the [i]th request of the alert; until its buttons are enabled again (or the alert is gone). */
async function cancelAt(app: Drawn, i = 0): Promise<void> {
  const b = buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL)[i]!;
  await click(b);
  await vi.waitFor(() => expect(alertOn(app.page) === null || buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL).every((x) => !x.disabled)).toBe(true), { timeout: 15_000, interval: 20 });
  await settle(50);
}

async function stoppedOpen(): Promise<{ c: Course; app: Drawn; opening: string[] }> {
  const c = await course();
  expect(markRestoreStop(c.userId, markAt(c.cursor))).toBe(true);
  const app = await start(drawn);
  const from = net.traffic.length;
  await openStopped(app);
  await vi.waitFor(() => expect(alertOn(app.page)).not.toBeNull(), { timeout: 10_000, interval: 20 });
  return { c, app, opening: since(from) };
}

describe("over a copy stopped after a jump of the server's counter", () => {
  it("a copy with one request opens: of the routes allowed, only the list's read leaves (the copy holds its keys, so the keys' read is not needed); the alert says so, with the line that it can still be cancelled; Cancel: exactly the veto and the list's read leave, and the alert goes; nothing else is sent", async () => {
    const reads = watchCardReads();
    const { c, app, opening } = await stoppedOpen();
    expect(opening, "the opening").toEqual([INSTANCE_READ, LIST]);
    cardReadsCarriedNothing(reads);
    const lines = alertText(app.page);
    expect(lines[0]).toBe(RECOVERY_ALERT);
    expect(lines[1], "directly under the alert's line").toBe(RECOVERY_ALERT_STOPPED);
    expect(lines.slice(3)).toEqual([RECOVERY_ALERT_CANCEL, RECOVERY_REQUEST_WAS_ME]);
    expect(stopBlock(app.page), "the stop's own block stays").toEqual(LINES);

    served.list = () => json([]);
    const from = net.traffic.length;
    await cancelAt(app);
    await settle(300);
    expect(since(from), "the Cancel").toEqual([VETO(A), LIST]);
    expect(alertOn(app.page), "the request is no longer listed: the alert goes").toBeNull();
    expect(others(net.traffic)).toEqual([]);
    expect(await copyAsLeft(c.userId), "the copy keeps its stop and its change").toEqual({ stop: true, waiting: 1 });
    expect(restoreStopped(c.userId)).toBe(true);
  }, 180_000);

  it("each failure of the Cancel says the browser's own line for it, and what was shown stays: still listed, the list not read, refused (404, the frame's 400), 429, no answer, 426", async () => {
    const { app } = await stoppedOpen();
    const failureLine = () => [...(alertOn(app.page)?.querySelectorAll("p[role=status]") ?? [])].map((e) => e.textContent ?? "");
    const rows = () => alertOn(app.page)?.querySelectorAll('[data-testid="recovery-alert-row"]').length ?? 0;
    const step = async (veto: () => Response, list: () => Response, line: string[], label: string, routes = [VETO(A), LIST]) => {
      served.veto = veto;
      served.list = list;
      const from = net.traffic.length;
      await cancelAt(app);
      expect(since(from), label).toEqual(routes);
      expect(rows(), `${label}: the row stays`).toBe(1);
      expect(failureLine(), label).toEqual(line);
    };
    await step(() => new Response(null, { status: 204 }), () => json([row(A)]), [], "still listed");
    expect(alertText(app.page), "the line under its row").toContain(RECOVERY_REQUEST_CANCEL_NOT_TAKEN);
    await step(() => new Response(null, { status: 204 }), () => refusal("internal", 500), [UNREACHABLE], "answered as done, the list not read");
    await step(() => refusal("request_unknown", 404), () => json([row(A)]), [RECOVERY_CANCEL_REQUEST_UNKNOWN], "404 request_unknown");
    await step(() => refusal("bad_statement", 400), () => json([row(A)]), [RECOVERY_CANCEL_REFUSED], "the frame's 400");
    await step(() => refusal("internal", 503), () => json([row(A)]), [friendlyError(new ApiError(503, "internal", ""))], "a 5xx");
    await step(() => refusal("rate_limited", 429), () => json([row(A)]), [friendlyError(new ApiError(429, "rate_limited", ""))], "429");
    await step(() => {
      throw new TypeError("Failed to fetch");
    }, () => json([row(A)]), [UNREACHABLE], "no answer");
    await step(() => refusal("upgrade_required", 426), () => json([row(A)]), [RECOVERY_CANCEL_UPDATE_REQUIRED], "426");
    expect(others(net.traffic)).toEqual([]);
  }, 180_000);

  it("a Cancel answered as done whose read of the list fails: the line that the list could not be read, above the request with its Cancel, and not the line that a request could not be read", async () => {
    const { app } = await stoppedOpen();
    served.list = () => refusal("internal", 500);
    await cancelAt(app);
    const lines = alertText(app.page);
    expect(lines.slice(0, 3)).toEqual([RECOVERY_ALERT, RECOVERY_ALERT_STOPPED, RECOVERY_REQUESTS_NOT_READ]);
    expect(lines, "the line of a request this browser could not read").not.toContain(RECOVERY_REQUEST_UNREADABLE_HERE);
    expect(buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL).length, "the request keeps its Cancel").toBe(1);
  }, 180_000);

  it("\"This was me\" sends nothing: the alert goes, and the request is kept as the person's own in this browser", async () => {
    const { c, app } = await stoppedOpen();
    const from = net.traffic.length;
    await click(buttonsNamed(alertOn(app.page)!, RECOVERY_REQUEST_WAS_ME)[0]!);
    await settle(100);
    expect(since(from)).toEqual([]);
    expect(alertOn(app.page)).toBeNull();
    expect(localStorage.getItem(wasMeKey(c.userId, ORIGIN)), "kept by account and server").toBe(A);
  }, 180_000);

  it("every line the alert box draws names the admin one way: the server's admin, or its admin and the admin once the line names the server; never the operator, never your admin", async () => {
    served.list = () => json([row(A.slice(0, 21)), row(A, { state: "ready" }), row(B)]);
    const { app } = await stoppedOpen();
    const seen = new Set<string>(alertText(app.page));
    const failAt = async (veto: () => Response, list: () => Response) => {
      served.veto = veto;
      served.list = list;
      await cancelAt(app, 1);
      for (const t of alertText(app.page)) seen.add(t);
    };
    await failAt(() => refusal("request_unknown", 404), () => json([row(A, { state: "ready" }), row(B)]));
    await failAt(() => refusal("bad_statement", 400), () => json([row(A, { state: "ready" }), row(B)]));
    await failAt(() => new Response(null, { status: 204 }), () => refusal("internal", 500));
    const drawnLines = [...seen];
    for (const line of [
      RECOVERY_ALERT,
      fill(RECOVERY_REQUEST_DETAILS, fmtDate(NOW - 3_600_000), "android", fmtDate(NOW - 3_000_000 + HOLD_MS)),
      RECOVERY_REQUEST_ANSWERED,
      RECOVERY_REQUEST_HOLD_CUT_SHORT,
      RECOVERY_REQUEST_UNREADABLE_HERE,
      RECOVERY_CANCEL_REQUEST_UNKNOWN,
      RECOVERY_CANCEL_REFUSED,
      RECOVERY_REQUESTS_NOT_READ,
    ]) {
      expect(drawnLines, "drawn in the box").toContain(line);
    }
    for (const line of drawnLines) {
      expect(line, "no other name for the admin").not.toMatch(/operator/i);
      expect(line, "no other name for the admin").not.toMatch(/your admin/i);
      for (const m of line.matchAll(/(\S+) admin\b/g)) expect(["server's", "its", "the"], line).toContain(m[1]);
    }
  }, 180_000);

  it("a request this browser cannot read: the line that says so, with no button; beside a request it can read, that request's Cancel", async () => {
    served.list = () => json([row(A, { platform: "toaster" })]);
    const { app } = await stoppedOpen();
    expect(alertText(app.page)).toEqual([RECOVERY_ALERT, RECOVERY_ALERT_STOPPED, RECOVERY_REQUEST_UNREADABLE_HERE]);
  }, 180_000);

  it("two requests, one with an id this browser cannot read: the line that says so, and the other request with its details and its Cancel; only the list's read leaves", async () => {
    served.list = () => json([row(A.slice(0, 21)), row(B)]);
    const reads = watchCardReads();
    const { app, opening } = await stoppedOpen();
    expect(opening, "the opening").toEqual([INSTANCE_READ, LIST]);
    cardReadsCarriedNothing(reads);
    expect(alertText(app.page)).toEqual([
      RECOVERY_ALERT,
      RECOVERY_ALERT_STOPPED,
      RECOVERY_REQUEST_UNREADABLE_HERE,
      fill(RECOVERY_REQUEST_DETAILS, fmtDate(NOW - 3_600_000), "android", fmtDate(NOW - 3_000_000 + HOLD_MS)),
      RECOVERY_ALERT_CANCEL,
      RECOVERY_REQUEST_WAS_ME,
    ]);
    expect(others(net.traffic)).toEqual([]);
  }, 180_000);

  it("a Cancel whose session the server ended: the veto and the renewing behind it leave, then nothing; the card of the kept session; opened from that card, the copy holds no pair, and nothing of the alert leaves", async () => {
    const { c, app } = await stoppedOpen();
    served.veto = () => refusal("unauthorized", 401);
    served.refresh = () => refusal("invalid_token", 401);
    const from = net.traffic.length;
    await click(buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL)[0]!);
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 20 });
    await settle(300);
    expect(since(from), "the veto and the renewing behind it, and no list's read").toEqual([VETO(A), REFRESH]);
    expect(alertOn(app.page)).toBeNull();
    expect(stopBlock(app.page), "the stopped card").toEqual(LINES);

    const again = net.traffic.length;
    await openStopped(app);
    await settle(300);
    expect(since(again), "the list is not read over a copy with no pair").not.toContain(LIST);
    expect(alertOn(app.page)).toBeNull();
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
  }, 180_000);

  it("two requests, and a Cancel whose veto waits: the clicks a person makes meanwhile, each a task of its own, send nothing more, and every Cancel and \"This was me\" stays disabled; then the veto is answered and the list holds the other request only: the cancelled request goes, the other stays with its Cancel, and no line is said", async () => {
    served.list = () => json([row(A), row(B)]);
    const { app } = await stoppedOpen();
    const cancels = () => buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL);
    const mine = () => buttonsNamed(alertOn(app.page)!, RECOVERY_REQUEST_WAS_ME);
    expect(cancels().length).toBe(2);
    // The double's fetch is async, so the promise it returns for the veto is awaited: the case answers it when it chooses.
    let answer: (r: Response) => void = () => {};
    const waiting = new Promise<Response>((r) => (answer = r));
    served.veto = () => waiting as unknown as Response;
    const from = net.traffic.length;
    const [first, second] = cancels();
    // Each click a task of its own, as a browser dispatches a person's clicks: React then draws between them as in a browser.
    const task = () => new Promise((r) => setTimeout(r, 0));
    const g = globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean };
    g.IS_REACT_ACT_ENVIRONMENT = false;
    try {
      first!.click();
      await task();
      first!.click();
      await task();
      second!.click();
      await task();
    } finally {
      g.IS_REACT_ACT_ENVIRONMENT = true;
    }
    await settle(50);
    expect(since(from), "one veto, the first request's").toEqual([VETO(A)]);
    expect(cancels().map((b) => b.disabled), "every Cancel while it runs").toEqual([true, true]);
    expect(mine().map((b) => b.disabled), "and \"This was me\"").toEqual([true]);
    await click(second!);
    await settle(50);
    expect(since(from), "a second Cancel sends nothing").toEqual([VETO(A)]);

    served.list = () => json([row(B)]);
    served.veto = () => new Response(null, { status: 204 });
    await act(async () => answer(new Response(null, { status: 204 })));
    await vi.waitFor(() => expect(cancels().every((b) => !b.disabled)).toBe(true), { timeout: 15_000, interval: 20 });
    await settle(50);
    expect(since(from), "the veto, then the list's read").toEqual([VETO(A), LIST]);
    expect(alertOn(app.page)!.querySelectorAll('[data-testid="recovery-alert-row"]').length, "the cancelled request goes").toBe(1);
    expect(alertText(app.page), "no line of a Cancel not taken").not.toContain(RECOVERY_REQUEST_CANCEL_NOT_TAKEN);
    expect([...alertOn(app.page)!.querySelectorAll("p[role=status]")].map((e) => e.textContent ?? ""), "no line is said").toEqual([]);
    // The request that stays is the other one: its Cancel sends its own veto.
    served.list = () => json([]);
    const again = net.traffic.length;
    await cancelAt(app);
    expect(since(again)).toEqual([VETO(B), LIST]);
    expect(others(net.traffic)).toEqual([]);
  }, 180_000);

  it("a copy whose session the server ended before the opening (its record holds no pair): nothing of the alert leaves, and none is drawn", async () => {
    const c = await course();
    saveSession({ baseUrl: "https://vault.example.org", userId: c.userId, personalVaultId: c.personalVaultId, email: "alice@example.org", tokens: null });
    expect(markRestoreStop(c.userId, markAt(c.cursor))).toBe(true);
    const app = await start(drawn);
    const from = net.traffic.length;
    await openStopped(app);
    await settle(300);
    expect(since(from)).not.toContain(LIST);
    expect(alertOn(app.page)).toBeNull();
  }, 180_000);
});

describe("under a forked pin", () => {
  it("a copy opened read-only under a forked pin, its session still holding its pair: the alert never asks the transport for the list, so the gate is never asked about the list's route", async () => {
    const c = await course();
    // The server's identity changes: a refresh of the pin meets another chain of cards, and the pin is forked.
    const other: string[] = vector("instancecard.json").chains.find((x: { name: string }) => x.name === "public").cards.map((x: { frameB64: string }) => x.frameB64);
    const ours = net.answer;
    net.answer = (route) => (route === INSTANCE_READ ? json({ cards: other, rotations: [] }) : ours(route));
    expect((await c.ctx.pins.refresh(ORIGIN)).kind).toBe("fork");
    // App's own transport, found by its hook of a refused renewing among the clients whose requests the fork refused at the
    // start; the routes its stop's gate is asked about are then recorded.
    const seen = new Set<ApiClient>();
    const allowed = ApiClient.prototype.assertTrafficAllowed;
    vi.spyOn(ApiClient.prototype, "assertTrafficAllowed").mockImplementation(function (this: ApiClient, credentialed: boolean, sent: boolean) {
      seen.add(this);
      return allowed.call(this, credentialed, sent);
    });
    const getT = ApiClient.prototype.getTokens;
    const app = await start(drawn);
    const client = [...seen].find((x) => x.onRefreshRefused !== undefined)!;
    expect(client, "App's transport").toBeDefined();
    const asked: string[] = [];
    const gate = client.stoppedCopyGate!;
    client.stoppedCopyGate = (sent) => {
      asked.push(sent.route);
      return gate(sent);
    };
    const from = net.traffic.length;
    const fields = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
    await type(fields[0]!, PASSWORD);
    await click(buttonsNamed(app.page, FORKED_COPY_OPEN)[0]!);
    await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(TAKEN), { timeout: 60_000, interval: 20 });
    await settle(500);
    expect(getT.call(client), "the session holds its pair").not.toBeNull();
    expect(asked, "the list's route is never asked about").not.toContain("GET /account/recovery-requests");
    expect(since(from), "nothing leaves").toEqual([]);
    expect(alertOn(app.page)).toBeNull();
  }, 180_000);
});

describe("its twin over a copy that is not stopped", () => {
  it("the alert without the line of a stopped copy; the list is read again after a sync whose count differs from what the last read stands for, and only then", async () => {
    const c = await course();
    let counted = 1;
    let rev = c.cursor;
    net.sync = () => ({ rev, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], recoveryRequests: counted });
    // The change bell, rung by the case: a socket that records itself and hands its frames to the page.
    const sockets: { onmessage: ((e: { data: string }) => void) | null }[] = [];
    vi.stubGlobal(
      "WebSocket",
      class {
        onopen: (() => void) | null = null;
        onmessage: ((e: { data: string }) => void) | null = null;
        onclose: (() => void) | null = null;
        constructor(url: string) {
          net.traffic.push(`WS ${new URL(url, "https://vault.example.org").pathname}`);
          sockets.push(this);
        }
        send(): void {}
        close(): void {}
      },
    );
    const app = await start(drawn);
    await openOnline(app);
    await vi.waitFor(() => expect(alertOn(app.page)).not.toBeNull(), { timeout: 10_000, interval: 20 });
    const lines = alertText(app.page);
    expect(lines[0]).toBe(RECOVERY_ALERT);
    expect(lines, "no line of a stopped copy").not.toContain(RECOVERY_ALERT_STOPPED);
    expect(net.traffic.filter((r) => r === LIST), "the opening's read; the sync's count agrees with it").toEqual([LIST]);

    const bell = async () => {
      rev += 1;
      await vi.waitFor(() => expect(sockets.length).toBeGreaterThan(0), { timeout: 10_000, interval: 20 });
      await act(async () => sockets[sockets.length - 1]!.onmessage?.({ data: JSON.stringify({ type: "rev", rev }) }));
      await settle(300);
    };
    const reads = (routes: string[]) => routes.filter((r) => r === SYNC || r === LIST);
    let from = net.traffic.length;
    await bell();
    expect(reads(since(from)), "the same count: the list is not read").toEqual([SYNC]);
    counted = 2;
    served.list = () => json([row(A), row(B)]);
    from = net.traffic.length;
    await bell();
    expect(reads(since(from)), "the count changed: read again").toEqual([SYNC, LIST]);
    from = net.traffic.length;
    await bell();
    expect(reads(since(from)), "the count agrees with the list read: not read again").toEqual([SYNC]);
    expect(buttonsNamed(alertOn(app.page)!, RECOVERY_ALERT_CANCEL).length).toBe(2);
  }, 180_000);
});
