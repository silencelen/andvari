import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import vm from "node:vm";
import * as esbuild from "esbuild";
import * as T from "./copy.ts";

// The popup's foot keeps Lock, Sign out and Open web vault only. The vault's login count sits right after the
// All logins heading (" . 7" drawn and hidden from screen readers, "7 logins" spoken), and the connection test
// lives on the options page. The page is driven the way popup.safari.smoke.test.ts drives it: popup.ts itself, as
// the Safari bundle, against a stand-in DOM.

const read = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const DOT = String.fromCharCode(0xb7); // the middle dot of the drawn count

/** An element stand-in: it keeps what is set on it and accepts every DOM call the popup makes. */
function fakeElement(id = ""): Record<string, unknown> {
  const listeners: Record<string, ((e: unknown) => unknown)[]> = {};
  const noop = (): undefined => undefined;
  const base: Record<string, unknown> = {
    id,
    hidden: true,
    textContent: "",
    value: "",
    disabled: false,
    className: "",
    title: "",
    dataset: {},
    children: [],
    style: new Proxy({ cssText: "" } as Record<string, unknown>, { get: (t, p) => (p === "setProperty" || p === "removeProperty" ? noop : t[p as string]), set: (t, p, v) => ((t[p as string] = v), true) }),
    classList: { add: noop, remove: noop, toggle: noop, contains: () => false },
    addEventListener: (type: string, fn: (e: unknown) => unknown) => void (listeners[type] ??= []).push(fn),
    removeEventListener: noop,
    dispatch: (type: string) => Promise.all((listeners[type] ?? []).map((fn) => fn({ preventDefault: noop, stopPropagation: noop, target: base }))),
    getAttribute: () => null,
    querySelector: () => null,
    querySelectorAll: () => [],
    closest: () => null,
    contains: () => false,
    matches: () => false,
    getBoundingClientRect: () => ({ top: 0, left: 0, width: 0, height: 0, bottom: 0, right: 0 }),
  };
  return new Proxy(base, { get: (t, p) => (p in t ? t[p as string] : typeof p === "string" ? noop : undefined), set: (t, p, v) => ((t[p as string] = v), true) });
}

type Answer = (msg: { type: string; query?: unknown }) => unknown;

/** Every page loaded here, stopped when the file ends: also those whose test failed before its own dispose. */
const opened: (() => void)[] = [];
after(() => { for (const d of opened) d(); });

/** Load the Safari popup bundle into a fresh page whose worker answers with [answer]. */
async function loadPopup(answer: Answer) {
  const out = await esbuild.build({
    entryPoints: [new URL("./popup.ts", import.meta.url).pathname],
    bundle: true,
    format: "iife",
    target: "es2022",
    write: false,
    logLevel: "silent",
    define: { __ANDVARI_TARGET__: JSON.stringify("safari") },
  });
  const elements = new Map<string, Record<string, unknown>>();
  const byId = (id: string): Record<string, unknown> => {
    if (!elements.has(id)) elements.set(id, fakeElement(id));
    return elements.get(id)!;
  };
  const sent: string[] = [];
  const relayed: { type: string; query?: unknown }[] = [];
  const errors: unknown[] = [];
  const timers = new Set<ReturnType<typeof setTimeout>>();
  const pageTimeout = (fn: () => void, ms?: number) => { const t = setTimeout(fn, ms); timers.add(t); return t; };
  const pageInterval = (fn: () => void, ms?: number) => { const t = setInterval(fn, ms); timers.add(t); return t; };
  const dispose = (): void => { for (const t of timers) { clearTimeout(t); clearInterval(t); } };
  opened.push(dispose);
  const document = {
    getElementById: (id: string) => (id === "server-details" || id === "other-site-confirm" ? null : byId(id)),
    createElement: () => fakeElement(),
    createElementNS: () => fakeElement(),
    createTextNode: () => fakeElement(),
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    visibilityState: "visible",
    body: fakeElement("body"),
    head: fakeElement("head"),
    documentElement: fakeElement("html"),
    activeElement: null,
  };
  const chrome = {
    runtime: {
      sendMessage: async (msg: { type: string; query?: unknown }) => {
        sent.push(msg.type);
        relayed.push(msg);
        return answer(msg);
      },
      sendNativeMessage: async () => ({ ok: true, type: "appServer", url: null }),
      getURL: (p: string) => `safari-web-extension://x/${p}`,
      getManifest: () => ({ version: "0.0.0" }),
      onMessage: { addListener: () => undefined },
      openOptionsPage: () => undefined,
      connect: () => {
        throw new Error("the popup opens no port");
      },
    },
    tabs: { query: async () => [{ id: 1, url: "https://login.example.com/x" }], create: async () => ({}) },
    permissions: { contains: async () => true, request: async () => true },
  };
  const browser = { runtime: { sendNativeMessage: async () => ({ ok: true, type: "appServer", url: null }) } };
  const window: Record<string, unknown> = {
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    setTimeout: pageTimeout,
    clearTimeout,
    setInterval: pageInterval,
    clearInterval,
    close: () => undefined,
    matchMedia: () => ({ matches: false, addEventListener: () => undefined }),
    location: { href: "safari-web-extension://x/popup.html", search: "" },
  };
  const context = vm.createContext({
    window, document, chrome, browser, console, setTimeout: pageTimeout, clearTimeout, setInterval: pageInterval, clearInterval, URL, TextEncoder, TextDecoder, crypto: globalThis.crypto,
    navigator: { clipboard: { writeText: async () => undefined }, userAgent: "smoke", credentials: undefined },
    requestAnimationFrame: (fn: () => void) => pageTimeout(fn, 0),
    location: window.location,
    PublicKeyCredential: undefined,
  });
  process.on("unhandledRejection", (e) => errors.push(e));
  try {
    vm.runInContext(out.outputFiles[0]!.text, context, { filename: "popup.safari.js" });
  } catch (e) {
    errors.push(e);
  }
  const settle = (ms = 60): Promise<void> => new Promise((r) => setTimeout(r, ms));
  return { byId, sent, relayed, errors, settle, dispose };
}

const lockedStatus = { unlocked: false, count: 0, email: null, mustChangePassword: false, lockNotice: null, quickUnlock: { enrolled: false, armed: false, attemptsRemaining: 0, offerDismissed: true, kind: null }, totpPending: null, personalChange: false, personalChangeText: null, personalProposal: false, waitingGrants: 0, wrongVault: 0, rememberedEmail: null };

const logins = (n: number) => Array.from({ length: n }, (_, i) => ({ itemId: `i${i}`, name: `Site ${i}`, username: "fam", uris: [`https://s${i}.example/`], siteMatch: false, hasTotp: false, readOnly: true }));

/** A worker whose vault is open with [world.n] logins; a search answers 2 of them; Lock locks it. */
function openVault(world: { unlocked: boolean; n: number }): Answer {
  return (msg) => {
    switch (msg.type) {
      case "appServer": return { app: "set" };
      case "serverInfo": return { url: "https://home.example", trustedStore: true, block: null };
      case "status": return { ...lockedStatus, unlocked: world.unlocked, count: world.unlocked ? world.n : 0 };
      case "appUnlock": return new Promise(() => {}); // no Face ID answer: a lock stays a lock
      case "matches": return { locked: !world.unlocked, matches: [] };
      case "allItems": return { locked: !world.unlocked, items: world.unlocked ? logins(msg.query ? 2 : world.n) : [] };
      case "cardItems": return { locked: !world.unlocked, items: [] };
      case "cardFillOffers": return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "lock": world.unlocked = false; return { ok: true };
      default: return undefined;
    }
  };
}

const dispatch = (e: Record<string, unknown>, type: string) => (e.dispatch as (type: string) => Promise<unknown[]>)(type);

test("the popup's foot holds Lock, Sign out and Open web vault, and no connection test or count line", () => {
  const html = read("../popup.html");
  const foot = html.slice(html.indexOf('<footer class="pop-foot">'), html.indexOf("</footer>"));
  assert.deepEqual([...foot.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]), ["qu-settings", "qu-settings-state", "qu-toggle", "lock", "sign-out", "open-vault"]);
  assert.ok(!/\bid="ping"/.test(html), "no element with the id \"ping\" anywhere in the popup");
  assert.ok(!/\bid="count"/.test(html), "no count line anywhere in the popup");
  assert.ok(!html.includes("Test server connection"), "the connection test is on the options page");
  const css = read("../popup.css");
  assert.ok(!/#count\b/.test(css), "popup.css styles no #count");
  assert.match(css, /#open-vault \{ margin-left: auto; \}/);
});

test("the All logins heading carries the count right after its words, the drawn count hidden from screen readers", () => {
  const html = read("../popup.html");
  const label = /<div id="all-label" class="section-label">([\s\S]*?)<\/div>/.exec(html);
  assert.ok(label, "the heading is #all-label");
  const inner = label[1]!;
  assert.ok(inner.startsWith('All logins<span id="all-count" hidden>'), "the count follows the words, hidden until it is known");
  const shown = inner.indexOf('<span id="all-count-shown" aria-hidden="true"></span>');
  const spoken = inner.indexOf('<span id="all-count-spoken" class="visually-hidden"></span>');
  assert.ok(shown > 0 && spoken > shown, "the drawn count, then the spoken one");
  assert.equal(T.ALL_LOGINS_COUNT, ` ${DOT} {0}`);
  assert.equal(T.ALL_LOGINS_COUNT_SPOKEN, "{0} logins");
  assert.equal(T.ALL_LOGINS_COUNT_SPOKEN_ONE, "{0} login");
});

test("the heading shows the vault's count after the words, says it in words, and a search leaves it as it is", async () => {
  const page = await loadPopup(openVault({ unlocked: true, n: 7 }));
  await page.settle(900);
  assert.deepEqual(page.errors, []);
  assert.equal(page.byId("unlocked").hidden, false, "the list is up");
  assert.equal(page.byId("all-count").hidden, false, "the count shows");
  assert.equal(page.byId("all-count-shown").textContent, ` ${DOT} 7`);
  assert.equal(page.byId("all-count-spoken").textContent, "7 logins");
  page.byId("search").value = "site";
  await dispatch(page.byId("search"), "input");
  await page.settle(600);
  assert.ok(page.relayed.some((m) => m.type === "allItems" && m.query === "site"), "the search ran");
  assert.equal(page.byId("all-count").hidden, false);
  assert.equal(page.byId("all-count-shown").textContent, ` ${DOT} 7`, "the vault's count, not the search's hits");
  assert.equal(page.byId("all-count-spoken").textContent, "7 logins");
  page.dispose();
});

test("one login is said as one, and an empty vault shows no count at all", async () => {
  const one = await loadPopup(openVault({ unlocked: true, n: 1 }));
  await one.settle(900);
  assert.deepEqual(one.errors, []);
  assert.equal(one.byId("all-count").hidden, false);
  assert.equal(one.byId("all-count-shown").textContent, ` ${DOT} 1`);
  assert.equal(one.byId("all-count-spoken").textContent, "1 login");
  one.dispose();
  const none = await loadPopup(openVault({ unlocked: true, n: 0 }));
  await none.settle(900);
  assert.deepEqual(none.errors, []);
  assert.equal(none.byId("unlocked").hidden, false, "the list is up");
  assert.ok(none.sent.includes("allItems"), "the list was asked for");
  assert.equal(none.byId("all-count").hidden, true, "no count at zero");
  assert.equal(none.byId("all-count-shown").textContent, "");
  assert.equal(none.byId("all-count-spoken").textContent, "");
  none.dispose();
});

test("on lock the count is gone", async () => {
  const world = { unlocked: true, n: 7 };
  const page = await loadPopup(openVault(world));
  await page.settle(900);
  assert.equal(page.byId("all-count-shown").textContent, ` ${DOT} 7`, "the count showed while open");
  world.unlocked = false;
  await dispatch(page.byId("lock"), "click");
  await page.settle(1500);
  assert.deepEqual(page.errors, []);
  assert.equal(page.byId("unlocked").hidden, true, "locked");
  assert.equal(page.byId("all-count").hidden, true, "no count on a locked popup");
  assert.equal(page.byId("all-count-shown").textContent, "");
  assert.equal(page.byId("all-count-spoken").textContent, "");
  page.dispose();
});

test("the popup has no connection test: nothing on it answers to #ping, and this build never pings", async () => {
  const page = await loadPopup(openVault({ unlocked: true, n: 7 }));
  await page.settle(300);
  assert.deepEqual(page.errors, []);
  assert.ok(!page.sent.includes("ping"), "the server is never pinged from this build");
  assert.equal((await (page.byId("ping").dispatch as (type: string) => Promise<unknown[]>)("click")).length, 0, "the popup has no element with the id \"ping\": nothing answers to it");
  page.dispose();
});
