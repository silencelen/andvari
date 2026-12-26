// The desktop popup (popup.ts as the Chrome bundle) drawn against a stand-in DOM, driven as a person drives it: its
// buttons pressed (a pointer down, a key down, a click), its fields filled, and its worker a function of the test's. The
// stand-in keeps what the popup sets on each element (text, hidden, focus and its options, attributes) so a test reads
// the screen as drawn.
import vm from "node:vm";
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import * as esbuild from "esbuild";
import { addRigCheck, errorText, JS_ERROR_CLASSES } from "./rigchecks.ts";

export type Answer = (msg: { type: string; [k: string]: unknown }) => unknown;

// ---- No error a page's kit caught goes unnoticed ----
// A kit catches a throw while the page loads, and every promise rejection nobody handled while it was drawn, into its
// `errors`. A test that never reads them passed with a page that failed to load. So after each test every kit drawn so
// far is read, in the rigs' shared afterEach and after (rigchecks.ts): an error it caught since the last read fails the
// test, unless the test declared it for that kit first, by its JavaScript error class, with a count and a reason:
// p.allowErrors("TypeError", 1, "why"), once per class (a second declaration of it throws at once). A count that
// differs from what the kit caught fails the test too, an allowed
// error that never came included, and every allowance ends at the next read. The check keeps its own list of what
// each kit caught, so a test that empties or cuts p.errors hides nothing from it. takeUnexpectedPageErrors() is what
// the hooks read: it says what no test declared, and each caught error is read only once.
type Watched = { page: string; fresh: unknown[]; allowed: Map<string, { count: number; why: string }>; disposed: boolean };
const watched = new Set<Watched>();

/** The name an error is allowed by: its class's name (a page's errors come from its own realm), or what it is. */
function errorName(e: unknown): string {
  try {
    const name = e !== null && typeof e === "object" ? (e as { name?: unknown }).name : undefined;
    return typeof name === "string" && name !== "" ? name : typeof e;
  } catch {
    return typeof e; // a getter that throws, or a revoked proxy
  }
}

/** What a kit caught [e], under its [name], as text; it never throws (errorText describes what cannot be shown). */
function caughtText(e: unknown, name: string): string {
  try {
    const message = e !== null && typeof e === "object" ? (e as { message?: unknown }).message : undefined;
    if (typeof message === "string") return `${name}: ${message}`;
  } catch {
    // told by errorText, below
  }
  return errorText(e);
}

/** Every error a kit caught since the last read that no test allowed, and every allowed count not met, as text; the
 *  allowances then end, and disposed kits are let go. */
export function takeUnexpectedPageErrors(): string[] {
  const found: string[] = [];
  const told = new Set<unknown>(); // a rejection seen by two live kits is told once
  for (const w of watched) {
    const caught = new Map<string, number>(); // allowed name -> how many this kit caught
    // Every step below is total; the finally still ends the allowances, so none is ever charged to the next test.
    try {
      for (const e of w.fresh.splice(0)) {
        const name = errorName(e);
        if (w.allowed.has(name)) {
          caught.set(name, (caught.get(name) ?? 0) + 1);
          continue;
        }
        if (told.has(e)) continue;
        told.add(e);
        found.push(`${w.page}: ${caughtText(e, name).slice(0, 600)}`);
      }
      for (const [name, { count }] of w.allowed) {
        const seen = caught.get(name) ?? 0;
        if (seen !== count) found.push(`${w.page}: ${name}: ${seen} caught, ${count} allowed`);
      }
    } finally {
      w.allowed.clear();
      if (w.disposed) watched.delete(w);
    }
  }
  return found;
}
addRigCheck({ headline: "a page drawn in this test caught an error the test did not allow", take: takeUnexpectedPageErrors });

/** What the stand-in page keeps: the focus, the elements placed beside another, and the document's own listeners. */
type Page = { active: unknown; placed: Set<unknown>; docListeners: Record<string, ((e: unknown) => unknown)[]> };

/** An element stand-in: it keeps what is set on it, its listeners, and the text of what is put in it. */
function fakeElement(page: Page, id = ""): Record<string, unknown> {
  const listeners: Record<string, ((e: unknown) => unknown)[]> = {};
  const noop = (): undefined => undefined;
  const kids: Record<string, unknown>[] = [];
  const attrs = new Map<string, string>();
  const base: Record<string, unknown> = {
    id,
    hidden: true,
    textContent: "",
    value: "",
    disabled: false,
    className: "",
    title: "",
    tabIndex: 0,
    dataset: {},
    children: kids,
    style: new Proxy({ cssText: "" } as Record<string, unknown>, { get: (t, p) => (p === "setProperty" || p === "removeProperty" ? noop : t[p as string]), set: (t, p, v) => ((t[p as string] = v), true) }),
    classList: { add: noop, remove: noop, toggle: noop, contains: () => false },
    addEventListener: (type: string, fn: (e: unknown) => unknown) => void (listeners[type] ??= []).push(fn),
    removeEventListener: noop,
    /** Fires [type] with [props] on the event (`repeat`, `key`), as the browser would. */
    fire: (type: string, props: Record<string, unknown> = {}) => Promise.all((listeners[type] ?? []).map((fn) => fn({ preventDefault: noop, stopPropagation: noop, target: proxy, ...props }))),
    /**
     * Fires [type] on this element and then, unless a listener stopped it, on the document, as a key press bubbles up
     * in the browser. Says whether a listener prevented its default and whether one stopped it.
     */
    bubble: async (type: string, props: Record<string, unknown> = {}) => {
      const said = { prevented: false, stopped: false };
      const event = { target: proxy, ...props, preventDefault: () => void (said.prevented = true), stopPropagation: () => void (said.stopped = true) };
      for (const fn of listeners[type] ?? []) await fn(event);
      if (!said.stopped) for (const fn of page.docListeners[type] ?? []) await fn(event);
      return said;
    },
    insertAdjacentElement: (_where: string, n: Record<string, unknown>) => (page.placed.add(n), n),
    remove: () => void page.placed.delete(proxy),
    /** Takes the focus, keeping the options of the call (`preventScroll`) as [focusOptions]. */
    focus: (options?: unknown) => {
      page.active = proxy;
      base.focusOptions = options ?? null;
    },
    blur: () => void (page.active === proxy ? (page.active = null) : undefined),
    append: (...n: Record<string, unknown>[]) => void kids.push(...n),
    appendChild: (n: Record<string, unknown>) => (kids.push(n), n),
    replaceChildren: (...n: Record<string, unknown>[]) => void kids.splice(0, kids.length, ...n),
    ownerDocument: { createElement: () => fakeElement(page) },
    getAttribute: (name: string) => attrs.get(name) ?? null,
    setAttribute: (name: string, value: unknown) => void attrs.set(name, String(value)),
    removeAttribute: (name: string) => void attrs.delete(name),
    querySelector: () => null,
    querySelectorAll: () => [],
    closest: () => null,
    contains: () => false,
    matches: () => false,
    getBoundingClientRect: () => ({ top: 0, left: 0, width: 0, height: 0, bottom: 0, right: 0 }),
  };
  const proxy: Record<string, unknown> = new Proxy(base, { get: (t, p) => (p in t ? t[p as string] : typeof p === "string" ? noop : undefined), set: (t, p, v) => ((t[p as string] = v), true) });
  return proxy;
}

/** Every text in [e] and what was put in it, in order. */
export function textOf(e: Record<string, unknown>): string {
  const own = String(e.textContent ?? "");
  const kids = (e.children as Record<string, unknown>[] | undefined) ?? [];
  return [own, ...kids.map(textOf)].filter(Boolean).join(" ");
}

/** How long drawnWhen() waits for a drawn state before it fails: a bound for a broken test, never a pace. */
export const DRAWN_BOUND_MS = 10_000;

/**
 * Loads the desktop popup (or another page of the extension, [entry]) into a fresh page whose worker answers with
 * [answer]. The page's clock is [clock].now. [build] adds build defines (as build.mjs sets them) and gives the manifest
 * the page reads; [manifestReads] counts its reads. [build].source is a page a test wrote itself, bundled in place of
 * [entry]'s file (its imports resolve from this folder).
 */
export async function drawPopup(answer: Answer, entry = "../popup.ts", build: { define?: Record<string, string>; manifest?: Record<string, unknown>; source?: string } = {}) {
  const here = dirname(fileURLToPath(import.meta.url));
  const out = await esbuild.build({
    ...(build.source === undefined ? { entryPoints: [new URL(entry, import.meta.url).pathname] } : { stdin: { contents: build.source, loader: "ts" as const, resolveDir: here, sourcefile: "test-page.ts" } }),
    bundle: true,
    format: "iife",
    target: "es2022",
    write: false,
    logLevel: "silent",
    define: { __ANDVARI_TARGET__: JSON.stringify("chrome"), ...build.define },
  });
  let manifestReads = 0;
  const page: Page = { active: null, placed: new Set(), docListeners: {} };
  const clock = { now: 1_000 };
  const elements = new Map<string, Record<string, unknown>>();
  /** Every element the page made, in order, also those it places where the stand-in keeps no tree. */
  const created: Record<string, unknown>[] = [];
  const byId = (id: string): Record<string, unknown> => {
    if (!elements.has(id)) elements.set(id, fakeElement(page, id));
    return elements.get(id)!;
  };
  const sent: { type: string; [k: string]: unknown }[] = [];
  const errors: unknown[] = [];
  const watch: Watched = { page: build.source === undefined ? entry : "a page the test wrote", fresh: [], allowed: new Map(), disposed: false };
  watched.add(watch);
  /** An error the kit caught: into the test's `errors`, and into the check's own list (what the test does to `errors`
   *  does not reach it). */
  const caught = (e: unknown) => {
    errors.push(e);
    watch.fresh.push(e);
  };
  const timers = new Set<ReturnType<typeof setTimeout>>();
  const pageTimeout = (fn: () => void, ms?: number) => {
    const t = setTimeout(fn, ms);
    timers.add(t);
    return t;
  };
  /** Every interval the page set, with its period and its function, and whether it was cleared since. */
  const intervals: { t: ReturnType<typeof setInterval>; ms: number | undefined; fn: () => void; cleared: boolean }[] = [];
  const pageInterval = (fn: () => void, ms?: number) => {
    const t = setInterval(fn, ms);
    timers.add(t);
    intervals.push({ t, ms, fn, cleared: false });
    return t;
  };
  const pageClearInterval = (t: ReturnType<typeof setInterval> | undefined) => {
    for (const i of intervals) if (i.t === t) i.cleared = true;
    clearInterval(t);
  };
  const dispose = (): void => {
    for (const t of timers) {
      clearTimeout(t);
      clearInterval(t);
    }
  };
  const document = {
    getElementById: (id: string) =>
      id === "server-details" ? null : id === "other-site-confirm" ? ([...page.placed].find((n) => (n as { id?: string }).id === id) ?? null) : byId(id),
    createElement: () => {
      const made = fakeElement(page);
      created.push(made);
      return made;
    },
    createElementNS: () => fakeElement(page),
    createTextNode: (t: string) => Object.assign(fakeElement(page), { textContent: t }),
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: (type: string, fn: (e: unknown) => unknown) => void (page.docListeners[type] ??= []).push(fn),
    removeEventListener: () => undefined,
    visibilityState: "visible",
    body: fakeElement(page, "body"),
    head: fakeElement(page, "head"),
    documentElement: fakeElement(page, "html"),
    get activeElement() {
      return page.active;
    },
  };
  const chrome = {
    runtime: {
      sendMessage: async (msg: { type: string }) => {
        sent.push(msg);
        return answer(msg);
      },
      getURL: (p: string) => `chrome-extension://x/${p}`,
      getManifest: () => {
        manifestReads++;
        return build.manifest ?? { version: "0.0.0" };
      },
      onMessage: { addListener: () => undefined },
      openOptionsPage: () => undefined,
      connect: () => ({ onMessage: { addListener: () => undefined }, onDisconnect: { addListener: () => undefined }, postMessage: () => undefined, disconnect: () => undefined }),
    },
    tabs: { query: async () => [{ id: 1, url: "https://login.example.com/x" }], create: async () => ({}) },
    permissions: { contains: async () => true, request: async () => true },
  };
  const window: Record<string, unknown> = {
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    setTimeout: pageTimeout,
    clearTimeout,
    setInterval: pageInterval,
    clearInterval: pageClearInterval,
    close: () => undefined,
    matchMedia: () => ({ matches: false, addEventListener: () => undefined }),
    location: { href: "chrome-extension://x/popup.html", search: "" },
  };
  const context = vm.createContext({
    window, document, chrome, console, setTimeout: pageTimeout, clearTimeout, setInterval: pageInterval, clearInterval: pageClearInterval, URL, TextEncoder, TextDecoder, crypto: globalThis.crypto,
    performance: { now: () => clock.now },
    navigator: { clipboard: { writeText: async () => undefined }, userAgent: "drawn", credentials: undefined },
    requestAnimationFrame: (fn: () => void) => pageTimeout(fn, 0),
    location: window.location,
    PublicKeyCredential: undefined,
  });
  const onRejection = (e: unknown) => caught(e);
  process.on("unhandledRejection", onRejection);
  try {
    vm.runInContext(out.outputFiles[0]!.text, context, { filename: "popup.js" });
  } catch (e) {
    caught(e);
  }
  const settle = (ms = 60): Promise<void> => new Promise((r) => setTimeout(r, ms));
  /** Waits until the page has drawn what [drawn] looks for; fails with [what] if it has not within DRAWN_BOUND_MS. */
  const drawnWhen = async (drawn: () => boolean, what: string): Promise<void> => {
    const end = performance.now() + DRAWN_BOUND_MS;
    while (!drawn()) {
      if (performance.now() > end) throw new Error(`not drawn within ${DRAWN_BOUND_MS} ms: ${what}`);
      await new Promise((r) => setTimeout(r, 5));
    }
  };
  return {
    byId,
    sent,
    errors,
    settle,
    drawnWhen,
    clock,
    page,
    /** How many times the page read its manifest. */
    manifestReads: () => manifestReads,
    /** Every element the page reached by its id, by id. */
    reached: () => [...elements.keys()],
    /** Every element the page made, in order. */
    created: () => [...created],
    /** The elements the page placed beside another and has not removed since. */
    placed: () => [...page.placed] as Record<string, unknown>[],
    /** The page's intervals still running. */
    liveIntervals: () => intervals.filter((i) => !i.cleared),
    /** The test expects this page to catch [count] errors of the JavaScript error class [name], for [why]: exactly
     *  that many do not fail it, and the allowance ends at the next read (the test's afterEach). */
    allowErrors: (name: string, count: number, why: string) => {
      if (!JS_ERROR_CLASSES.includes(name)) throw new Error(`allowErrors: ${name} is not one of ${JS_ERROR_CLASSES.join(", ")}`);
      if (!Number.isInteger(count) || count < 1) throw new Error(`allowErrors: say how many ${name} the test expects (1 or more)`);
      if (typeof why !== "string" || why.trim() === "") throw new Error(`allowErrors: say why the test expects ${name}`);
      // One declaration per class for a page in a test, with the whole count: a second is refused, never merged.
      if (watch.allowed.has(name)) throw new Error(`allowErrors: ${name} is already declared in this test for this page`);
      watch.allowed.set(name, { count, why });
    },
    dispose: () => {
      dispose();
      process.off("unhandledRejection", onRejection);
      watch.disposed = true;
    },
  };
}

/** The worker's answers for a locked popup at a server in force, with nothing else under way. */
export const lockedStatus = { unlocked: false, count: 0, email: null, mustChangePassword: false, lockNotice: null, quickUnlock: { enrolled: false, armed: false, attemptsRemaining: 0, offerDismissed: true, kind: null }, totpPending: null, personalChange: false, personalChangeText: null, personalProposal: false, waitingGrants: 0, wrongVault: 0, rememberedEmail: null };
