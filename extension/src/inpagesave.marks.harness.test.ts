// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop, Safari on iOS): while a tab
// holds a toolbarOnly capture, the worker keeps a plain per-tab mark of it in storage.session ("toolbarMarks"), so that a
// capture lost in a stop of the worker is told. Here:
// - the mark ends with the capture (the popup's Save, the popup's Not now, the page's Not now, a lock, the tab's close),
//   and after that a restart tells nothing;
// - what a lock deletes is told once, by the existing lost-captures count, and never also as notKept;
// - a lost capture is said by the popup on its own tab only;
// - a mark whose tab closed while the worker was stopped is dropped at the wake with no word.
// The real background.ts, driven through testing/bgharness.ts, with made-up values; a stop and wake of the worker is
// world.start() again (a new worker life on the same storage).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, World } from "./testing/bgharness.ts";

const SITE = "https://pay.example";
const GARDEN = "https://garden.example";
const OTHER = "https://news.example";
const WINDOW = 1;
const CARD_TAB = 3;
const LOGIN_TAB = 5;
const TAB_B = 8;
const TAB_C = 9;
// Made-up card values: a Luhn-valid number that is no real card, and the rest invented.
const FIELDS = { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill", cvv: "592" };
// A made-up login.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";

// ---- run-time patches of every worker life of this file (the harness file is unchanged) ----
// The action calls: recorders in place of the harness's stand-ins, which keep nothing and have no setTitle.
// tabs.query: the harness answers every active tab whatever was asked; here it honors active, windowId, and
// currentWindow / lastFocusedWindow (the world's focusedWindow, when a test sets one). windows.getCurrent and
// getLastFocused answer that window.
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const harnessInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  harnessInstall.call(this, life);
  const world = this;
  world.actionLog ??= [];
  const log: ActionCall[] = world.actionLog;
  const last = (kind: "text" | "title", tabId: number | undefined): unknown => {
    for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === kind && log[i]!.tabId === tabId) return log[i]!.value;
    return undefined;
  };
  const c = (globalThis as any).chrome;
  c.action.setBadgeText = async (d: any) => void log.push({ kind: "text", tabId: d?.tabId, value: d?.text });
  c.action.getBadgeText = async (d: any) => (last("text", d?.tabId) as string | undefined) ?? "";
  c.action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  c.action.getTitle = async (d: any) => (last("title", d?.tabId) as string | undefined) ?? "";
  c.tabs.query = async (info: any = {}) =>
    [...world.tabs.values()].filter((t: any) => {
      if (info.active !== undefined && t.active !== info.active) return false;
      if (typeof info.windowId === "number" && info.windowId >= 0 && t.windowId !== info.windowId) return false;
      const focusedAsked = info.currentWindow === true || info.lastFocusedWindow === true || info.windowId === -2;
      if (focusedAsked && world.focusedWindow !== undefined && t.windowId !== world.focusedWindow) return false;
      return true;
    });
  c.windows.getCurrent = async () => ({ id: world.focusedWindow ?? 1, focused: true });
  c.windows.getLastFocused = async () => ({ id: world.focusedWindow ?? 1, focused: true });
  c.windows.WINDOW_ID_CURRENT = -2;
  c.windows.WINDOW_ID_NONE = -1;
};

/** The key store of the session seal does not answer (Firefox "Never remember history"): the seal key record can be
 *  neither read nor written, so sessionseal.ts persists nothing secret and a login is held in memory only. */
function noKeyStore({ world }: any): void {
  world.idbFault = (db: string, _op: string, key: unknown) => db === "andvari-session-seal" && key === "sealKey";
}

// ---- reading the world ----
/** The plain per-tab marks as storage.session holds them: key "toolbarMarks", or that key under an origin's namespace. */
function marksOf(world: any): unknown {
  for (const [k, v] of world.session as Map<string, unknown>) if (k === "toolbarMarks" || k.endsWith(".toolbarMarks")) return v;
  return undefined;
}
/** Whether storage.session's marks hold [tabId]. */
function markHolds(world: any, tabId: number): boolean {
  const m = marksOf(world);
  return m !== null && typeof m === "object" && Object.prototype.hasOwnProperty.call(m, String(tabId));
}
const shownMarks = (world: any): string => JSON.stringify(marksOf(world)) ?? "none";
/** Every toolbarCaptureNotKept the worker sent, to any tab (the harness records tabs.sendMessage). */
const notKeptSent = (world: any): any[] => world.tabMessages.filter((m: any) => m.msg?.type === "toolbarCaptureNotKept");
/** Every message the worker sent to [tabId] from message number [from] on. */
const sentTo = (world: any, tabId: number, from = 0): any[] => world.tabMessages.slice(from).filter((m: any) => m.tabId === tabId);

/** An answer of the popup's read that says nothing waits and nothing was lost. */
function noNotKept(r: any, what: string): void {
  assert.equal(r !== null && typeof r === "object" && "notKept" in r, false, `${what} answers no notKept (${JSON.stringify(r)})`);
  assert.equal(r?.pending ?? null, null, `${what} answers nothing pending (${JSON.stringify(r)})`);
}

async function restart(made: any): Promise<any> {
  const w = await made.world.start(); // a new worker life: module state is new, storage is not
  await settle(80);
  return w;
}

/** Makes [tabId] the one active tab of the harness's tabs. */
function setActive(world: any, tabId: number): void {
  for (const t of world.tabs.values()) t.active = t.id === tabId;
}

type ReadType = "pendingSave" | "pendingCardSaveView";
/** The popup's read, as the popup sends it: with its own window's id. */
const read = (w: any, type: ReadType): Promise<any> => w.popup({ type, windowId: WINDOW });

type Case = {
  kind: "card" | "login";
  what: string;
  tab: number;
  origin: string;
  keyStore: boolean;
  /** The popup's read of this kind, and of the other kind. */
  own: ReadType;
  other: ReadType;
  /** Captures on the case's tab; answers the offerSeq the page was given (a login), if any. */
  capture: (made: any) => Promise<number | undefined>;
  popupResolve: (made: any, action: "save" | "dismiss") => Promise<void>;
  pageDismiss: (made: any, offerSeq: number | undefined) => Promise<void>;
};

const CARD: Case = {
  kind: "card",
  what: "card",
  tab: CARD_TAB,
  origin: SITE,
  keyStore: true,
  own: "pendingCardSaveView",
  other: "pendingSave",
  capture: async (made) => {
    const r = await made.w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, CARD_TAB, SITE);
    assert.equal(r?.ok, true, "rig: the card was captured");
    assert.ok(r.pending, "rig: the worker holds it as a pending card save");
    await settle(40);
    return undefined;
  },
  popupResolve: async (made, action) => {
    const v = await read(made.w, "pendingCardSaveView");
    assert.ok(v?.pending, `rig: the popup shows the card: ${JSON.stringify(v)}`);
    const seq = typeof v.pending.seq === "number" ? v.pending.seq : undefined;
    const r = await made.w.popup({ type: "resolvePendingCardSave", action, windowId: WINDOW, ...(seq !== undefined ? { seq } : {}) });
    assert.equal(r?.ok, true, `rig: the popup's card ${action} of the view it showed: ${JSON.stringify(r)}`);
  },
  pageDismiss: async (made) => {
    const r = await made.w.page({ type: "resolvePendingCardSave", action: "dismiss" }, CARD_TAB, SITE);
    assert.equal(r?.ok, true, `rig: the page's card Not now: ${JSON.stringify(r)}`);
  },
};

function loginCase(keyStore: boolean): Case {
  return {
    kind: "login",
    what: keyStore ? "login with a key store" : "login with no key store",
    tab: LOGIN_TAB,
    origin: GARDEN,
    keyStore,
    own: "pendingSave",
    other: "pendingCardSaveView",
    capture: async (made) => {
      const r = await made.w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD, toolbarOnly: true }, LOGIN_TAB, GARDEN);
      assert.equal(r?.ok, true, "rig: the login was captured");
      assert.ok(r.pending, "rig: the worker holds it as a pending save");
      await settle(40);
      if (!keyStore) assert.equal(made.world.session.has("tabs"), false, "rig: with no key store no tab record is written");
      return typeof r.pending?.offerSeq === "number" ? r.pending.offerSeq : undefined;
    },
    popupResolve: async (made, action) => {
      const p = (await read(made.w, "pendingSave"))?.pending;
      assert.equal(p?.username, USERNAME, `rig: the popup shows the login: ${JSON.stringify(p)}`);
      const r = await made.w.popup({ type: "resolvePendingSave", action, windowId: WINDOW, ...(typeof p?.offerSeq === "number" ? { offerSeq: p.offerSeq } : {}) });
      assert.equal(r?.ok, true, `rig: the popup's ${action} of the offer it showed: ${JSON.stringify(r)}`);
    },
    pageDismiss: async (made, offerSeq) => {
      const r = await made.w.page({ type: "resolvePendingSave", action: "dismiss", ...(offerSeq !== undefined ? { offerSeq } : {}) }, LOGIN_TAB, GARDEN);
      assert.equal(r?.ok, true, `rig: the page's Not now: ${JSON.stringify(r)}`);
    },
  };
}
const LOGIN_NO_STORE = loginCase(false);
const LOGIN_WITH_STORE = loginCase(true);

async function make(c: Case): Promise<any> {
  const made: any = await signedInWorld(c.keyStore ? {} : { setup: noKeyStore });
  await settle(40);
  made.world.tabs.set(c.tab, { id: c.tab, windowId: WINDOW, url: `${c.origin}/form`, active: true });
  return made;
}

async function idleLock(made: any): Promise<void> {
  await made.w.alarm("autolock");
  assert.equal((await made.w.popup({ type: "status" }))?.unlocked, false, "rig: the idle lock locked the vault");
}

// ---- each end of the capture clears the mark, and a restart after it tells nothing ----
type Drop = [string, (made: any, c: Case, offerSeq: number | undefined) => Promise<void>];
const DROPS: Drop[] = [
  ["the popup's Save", (made, c) => c.popupResolve(made, "save")],
  ["the popup's Not now (of the offer it showed)", (made, c) => c.popupResolve(made, "dismiss")],
  ["the page's Not now", (made, c, offerSeq) => c.pageDismiss(made, offerSeq)],
  ["the popup's Lock", async (made) => void (await made.w.popup({ type: "lock" }))],
  ["the idle lock", (made) => idleLock(made)],
  // The tab stays in the harness's tab list (and active): a mark the close left behind would then be told at the wake
  // and said by the popup, so what is seen is the close's own work, not the wake's dropping of a closed tab.
  [
    "the tab's close (tabs.onRemoved)",
    async (_made, c) => {
      for (const l of (globalThis as any).chrome.tabs.onRemoved.listeners) l(c.tab, { windowId: WINDOW, isWindowClosing: false });
    },
  ],
];

for (const c of [CARD, LOGIN_NO_STORE, LOGIN_WITH_STORE]) {
  for (const [what, drop] of DROPS) {
    test(`${what} of a toolbarOnly ${c.what} clears the tab's mark in storage.session; after a restart no read answers notKept and no toolbarCaptureNotKept is sent`, async () => {
      const made = await make(c);
      const { world } = made;
      const offerSeq = await c.capture(made);
      assert.ok(markHolds(world, c.tab), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
      const told = notKeptSent(world).length;

      await drop(made, c, offerSeq);
      await settle(40);
      assert.equal(markHolds(world, c.tab), false, `after ${what} storage.session's mark no longer holds the tab (marks: ${shownMarks(world)})`);

      const w2 = await restart(made);
      assert.equal(markHolds(world, c.tab), false, `after the restart the mark still does not hold the tab (marks: ${shownMarks(world)})`);
      assert.deepEqual(notKeptSent(world).slice(told), [], "no toolbarCaptureNotKept was sent, at the end of the capture or at the wake");
      noNotKept(await read(w2, c.own), `after the restart the popup's ${c.own}`);
      noNotKept(await read(w2, c.other), `after the restart the popup's ${c.other}`);
      await settle(20);
      assert.deepEqual(notKeptSent(world).slice(told), [], "the popup's reads sent no toolbarCaptureNotKept either");
    });
  }
}

// ---- a lock: told once, by the lost-captures count, never also as notKept ----
for (const c of [CARD, LOGIN_NO_STORE]) {
  for (const opensBefore of [true, false]) {
    test(`the idle lock deletes a toolbarOnly ${c.what}: the lost-captures count tells it once (the popup ${opensBefore ? "opens before" : "first opens after"} a restart), and no read and no tab message also says notKept`, async () => {
      const made = await make(c);
      const { world } = made;
      await c.capture(made);
      assert.ok(markHolds(world, c.tab), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
      const told = notKeptSent(world).length;

      await idleLock(made);
      await settle(40);
      // The popup's render reads the count the way popup.ts does: status with takeLost, which takes it.
      if (opensBefore) {
        assert.equal((await made.w.popup({ type: "status", takeLost: true }))?.capturesLost, 1, "the popup's render is told of the capture by the lost-captures count");
        noNotKept(await read(made.w, c.own), `before the restart the popup's ${c.own}`);
        noNotKept(await read(made.w, c.other), `before the restart the popup's ${c.other}`);
      }
      const w2 = await restart(made);
      if (!opensBefore) assert.equal((await w2.popup({ type: "status", takeLost: true }))?.capturesLost, 1, "the popup's render after the restart is told of the capture by the lost-captures count");
      noNotKept(await read(w2, c.own), `after the restart the popup's ${c.own}`);
      noNotKept(await read(w2, c.other), `after the restart the popup's ${c.other}`);
      await settle(20);
      assert.deepEqual(notKeptSent(world).slice(told), [], "no tab message says notKept for it");
      assert.equal((await w2.popup({ type: "status", takeLost: true }))?.capturesLost, 0, "the count tells it once");
      assert.equal(markHolds(world, c.tab), false, `the lock left no mark (marks: ${shownMarks(world)})`);
    });
  }
}

// ---- a lost capture is said by the popup on its own tab only ----
for (const c of [CARD, LOGIN_NO_STORE]) {
  for (const [where, url] of [
    ["on the same site", `${c.origin}/other`],
    ["on another site", `${OTHER}/home`],
  ] as const) {
    test(`a toolbarOnly ${c.what} lost in a restart on one tab is never said by the popup on another tab ${where}; on its own tab it is said once`, async () => {
      const made = await make(c);
      const { world } = made;
      await c.capture(made);
      assert.ok(markHolds(world, c.tab), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
      world.tabs.set(TAB_B, { id: TAB_B, windowId: WINDOW, url, active: false });
      setActive(world, TAB_B);
      const fromB = world.tabMessages.length;

      const w2 = await restart(made);
      for (const round of ["first", "second"]) {
        noNotKept(await read(w2, "pendingCardSaveView"), `on the other tab, the popup's ${round} pendingCardSaveView`);
        noNotKept(await read(w2, "pendingSave"), `on the other tab, the popup's ${round} pendingSave`);
      }
      assert.ok(markHolds(world, c.tab), `the lost mark is still held for its own tab (marks: ${shownMarks(world)})`);

      setActive(world, c.tab);
      noNotKept(await read(w2, c.other), `on its own tab, the popup's ${c.other} (the other kind)`);
      assert.deepEqual(await read(w2, c.own), { pending: null, notKept: c.kind }, `on its own tab the popup's ${c.own} says the capture was not kept`);
      noNotKept(await read(w2, c.own), `a second ${c.own} on its own tab`);
      assert.equal(markHolds(world, c.tab), false, `once said, the mark is dropped (marks: ${shownMarks(world)})`);
      await settle(20);
      assert.deepEqual(sentTo(world, TAB_B, fromB), [], "the other tab's page was told nothing");
    });
  }
}

// ---- a mark whose tab closed while the worker was stopped ----
for (const c of [CARD, LOGIN_NO_STORE]) {
  test(`a toolbarOnly ${c.what} whose tab closed while the worker was stopped: the wake drops its mark with no word, and no popup read on any tab answers notKept`, async () => {
    const made = await make(c);
    const { world } = made;
    world.tabs.set(TAB_B, { id: TAB_B, windowId: WINDOW, url: `${c.origin}/other`, active: false });
    world.tabs.set(TAB_C, { id: TAB_C, windowId: WINDOW, url: `${OTHER}/home`, active: false });
    await c.capture(made);
    assert.ok(markHolds(world, c.tab), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
    const sent = world.tabMessages.length;
    const told = notKeptSent(world).length;

    // The worker stops; the tab is closed while no worker runs (so no tabs.onRemoved reaches one); the worker starts.
    world.tabs.delete(c.tab);
    setActive(world, TAB_B);
    const w2 = await restart(made);
    assert.deepEqual(world.tabMessages.slice(sent), [], "the wake sent no message");
    assert.equal(markHolds(world, c.tab), false, `the wake dropped the closed tab's mark (marks: ${shownMarks(world)})`);

    for (const id of [TAB_B, TAB_C]) {
      setActive(world, id);
      noNotKept(await read(w2, "pendingSave"), `on tab ${id}, the popup's pendingSave`);
      noNotKept(await read(w2, "pendingCardSaveView"), `on tab ${id}, the popup's pendingCardSaveView`);
    }
    await settle(20);
    assert.deepEqual(notKeptSent(world).slice(told), [], "no toolbarCaptureNotKept was sent to any tab");
    assert.deepEqual(sentTo(world, c.tab, sent), [], "nothing was sent to the closed tab");
  });
}
