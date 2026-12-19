import "fake-indexeddb/auto"; // the browser's IndexedDB, where the course's offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { WireApi } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { PinStore } from "../vault/pinstore";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { MASTER_PASSWORD, SIGN_IN } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { browserStorages, ORIGIN, pinnedStore } from "./forget-earlier.testkit";
import { QuietLines } from "./QuietLines";
import { type Course, copyWithItems, INSTANCE_READ, ORIGIN as COURSE_ORIGIN, POLICY_READ, rules, start } from "./restorestop-course.testkit";
import { FreshStart, shownName } from "./Welcome";

/**
 * Who and where, on the web's sign-in and unlock: above a master-password field, the account
 * (a person icon, the email) and the server (a server icon, its full address in the fixed-width face), quiet, with no
 * visible label; a screen reader hears "Account, {email}" and "Server, {origin}". Where the email is a field of its own
 * (the first-run screens, the sign-in) the server line stands alone, above it; on the unlock both stand. The field is
 * labelled "Master password" and described by one hidden element: "Account, {email}, Server, {origin}", or the server
 * alone while no email is typed. The server is named by the address this page sends to, never by the name it gives
 * itself; the email is shown without direction controls, zero-width characters or line breaks; neither line is cut, and
 * each breaks only after a "/" or a ".".
 */

const RLO = String.fromCharCode(0x202e);
const ZWSP = String.fromCharCode(0x200b);
const LF = String.fromCharCode(0x0a);

const quietLines = (page: ParentNode): string[] => [...page.querySelectorAll(".quiet-line")].map((l) => l.textContent ?? "");
/** The text a field's aria-describedby names. */
function described(page: HTMLElement, field: HTMLInputElement): string {
  const id = field.getAttribute("aria-describedby");
  expect(id, "the field is described").not.toBeNull();
  return page.ownerDocument.getElementById(id!)?.textContent ?? "";
}
/** The label that names [field]. */
const labelOf = (page: HTMLElement, field: HTMLInputElement): string => page.querySelector(`label[for="${field.id}"]`)?.textContent ?? "";

beforeAll(async () => {
  await initSodium();
  openPage();
});
afterAll(async () => {
  await closePage();
});

describe("the first-run screens and the sign-in: the server line alone", () => {
  let st: ReturnType<typeof browserStorages>;
  let drawn: Drawn | null = null;
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.unstubAllGlobals();
    st.restore();
  });

  async function drawFreshStart(): Promise<{ page: HTMLElement; name: string }> {
    st = browserStorages();
    vi.stubGlobal("fetch", vi.fn(() => Promise.reject(new Error("nothing may be sent"))));
    const pins = await pinnedStore();
    const pin = pins.pinFor(ORIGIN);
    if (pin === null) throw new Error("no pin");
    const ctx = { client: new ApiClient(ORIGIN, null), wire: {} as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: memoryStorage() };
    drawn = await draw(createElement(FreshStart, { ctx, policy: null, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin, cardNotice: null }));
    return { page: drawn.page, name: shownName(pin) };
  }

  it("the first screen names the server by its address alone, quiet and in the fixed-width face, never by its name", async () => {
    const { page, name } = await drawFreshStart();
    expect(name, "the pin has a name to leave out").not.toBe("");
    expect(quietLines(page)).toEqual([`Server, ${ORIGIN}`]);
    const line = page.querySelector(".quiet-line")!;
    expect(line.classList.contains("quiet-address")).toBe(true);
    expect(line.querySelector(".visually-hidden")?.textContent, "the label is heard, not shown").toBe("Server, ");
    expect(line.querySelector("svg")?.getAttribute("aria-hidden"), "the icon is not read").toBe("true");
    expect(line.textContent, "no name in the server line").not.toContain(name);
    expect(page.textContent, "the old line, the name before the address, is gone").not.toContain(`${name} · ${ORIGIN}`);
  }, 60_000);

  it("the sign-in: the server line once, above the email field; the field is Master password, described by the server, then by the account and the server", async () => {
    const { page } = await drawFreshStart();
    await click(buttonNamed(page, SIGN_IN));
    expect(quietLines(page), "the server line once, no account line").toEqual([`Server, ${ORIGIN}`]);
    const email = page.querySelector("input[type=email]") as HTMLInputElement;
    const password = page.querySelector("input[type=password]") as HTMLInputElement;
    const lines = page.querySelector(".quiet-lines")!;
    expect(lines.compareDocumentPosition(email) & 4, "the server line stands above the email field").toBe(4);
    expect(labelOf(page, password)).toBe(MASTER_PASSWORD);
    expect(described(page, password), "no email yet: the server alone").toBe(`Server, ${ORIGIN}`);
    await type(email, `${RLO}ali${ZWSP}ce@example.org${LF}`);
    await settle();
    expect(described(page, password), "the email as typed, cleaned").toBe(`Account, alice@example.org, Server, ${ORIGIN}`);
  }, 60_000);

  it("the sign-in's links stand on one row under the form: Forgot your master password? first, then Back", async () => {
    const { page } = await drawFreshStart();
    await click(buttonNamed(page, SIGN_IN));
    const row = page.querySelector(".signin-links");
    expect(row, "the links' row").not.toBeNull();
    expect([...row!.querySelectorAll("button.link")].map((b) => b.textContent)).toEqual(["Forgot your master password?", "Back"]);
  }, 60_000);
});

describe("the unlock: both lines", () => {
  const cards = vector("instancecard.json");
  const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
  let course: Course | null = null;
  let drawn: Drawn[] = [];
  afterEach(async () => {
    for (const d of drawn) await d.unmount();
    drawn = [];
    course = null;
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    resetRestoreStopHoldsForTest();
  });

  it("the account and the server above the Master password field, which is described by both", async () => {
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url, COURSE_ORIGIN).pathname}`;
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
      if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
      if (route === POLICY_READ) return json(rules(undefined, true));
      if (route === "GET /api/v1/account/keys") return json(course!.keys);
      return json({});
    });
    vi.stubGlobal("WebSocket", class { send(): void {} close(): void {} });
    course = await copyWithItems(false);
    const app = await start(drawn);
    await vi.waitFor(() => expect(app.page.textContent).toContain("Welcome back"), { timeout: 30_000, interval: 20 });
    expect(quietLines(app.page)).toEqual(["Account, alice@example.org", `Server, ${COURSE_ORIGIN}`]);
    const [account, server] = [...app.page.querySelectorAll(".quiet-line")];
    expect(account!.classList.contains("quiet-address"), "the email in the normal face").toBe(false);
    expect(server!.classList.contains("quiet-address"), "the address in the fixed-width face").toBe(true);
    const password = app.page.querySelector("input[type=password]") as HTMLInputElement;
    expect(labelOf(app.page, password)).toBe(MASTER_PASSWORD);
    expect(described(app.page, password)).toBe(`Account, alice@example.org, Server, ${COURSE_ORIGIN}`);
    expect(app.page.querySelector(".quiet-lines")!.compareDocumentPosition(password) & 4, "above the field").toBe(4);
  }, 120_000);
});

describe("where an address may break", () => {
  it("a lookalike origin: a break point only after a / or a ., each . held to the character before it, each - to the one after it", async () => {
    const d = await draw(createElement(QuietLines, { origin: "https://andvari-pass.com.evil.example" }));
    try {
      const value = d.page.querySelector(".quiet-value")!;
      expect(value.innerHTML).toBe(
        '<span class="visually-hidden">Server, </span>https<span class="addr-hold">://</span><wbr>andvari<span class="addr-hold">-p</span>as<span class="addr-hold">s.</span><wbr>co<span class="addr-hold">m.</span><wbr>evi<span class="addr-hold">l.</span><wbr>example',
      );
      expect(value.textContent, "shown, read and copied as it is").toBe("Server, https://andvari-pass.com.evil.example");
    } finally {
      await d.unmount();
    }
  });

  it("the stylesheet: never cut, never break-all; an over-long piece breaks inside only then; held pairs never part", () => {
    const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
    const rule = (sel: string): string => {
      const at = css.indexOf(`${sel} {`);
      expect(at, sel).toBeGreaterThan(-1);
      return css.slice(at, css.indexOf("}", at));
    };
    expect(rule(".quiet-line")).toMatch(/font-size: 13px;[^}]*color: var\(--ink-dim\);/);
    expect(rule(".quiet-value")).toContain("overflow-wrap: anywhere;");
    expect(rule(".quiet-address .quiet-value")).toContain("font-family: var(--mono);");
    expect(rule(".addr-hold")).toContain("white-space: nowrap;");
    // The rules alone: their comments may name what they never do.
    const quiet = css.slice(css.indexOf("/* ---- who and where"), css.indexOf(".addr-hold {") + 40).replace(/\/\*[\s\S]*?\*\//g, "");
    expect(quiet).toContain(".quiet-value");
    expect(quiet).not.toMatch(/break-all|text-overflow|ellipsis|line-clamp/);
  });

  it("a disabled main button is the gold at half strength, not desaturated", () => {
    const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
    const at = css.indexOf("button.primary:disabled {");
    const body = css.slice(at, css.indexOf("}", at));
    expect(body).toContain("opacity: 0.5;");
    expect(body).not.toContain("saturate");
  });
});
