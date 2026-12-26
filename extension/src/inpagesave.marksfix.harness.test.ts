// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop, Safari on iOS): the
// worker's plain per-tab marks of toolbarOnly captures ("toolbarMarks" in storage.session), kept kind by kind. Here:
// - a tab that holds both a login and a card, and a stop of the worker that loses one or both: each lost kind is told
//   to the tab and said once by the popup's read of that kind, and a kind that came back is still offered;
// - an idle lock that runs at the wake deletes the capture: the lost-captures count tells it, and nothing says notKept;
// - a capture made before the stored marks are read still gets its mark, and a later stop that loses it tells it;
// - a read of the stored marks that fails keeps them, and once a read succeeds the lost capture is told.
// The real background.ts, driven through testing/bgharness.ts, with made-up values; a stop and wake of the worker is
// world.start() again (a new worker life on the same storage).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle, signedInWorld, World } from "./testing/bgharness.ts";

const SITE = "https://pay.example";
const WINDOW = 1;
const TAB = 4;
const OTHER_TAB = 6;
// Made-up card values: a Luhn-valid number that is no real card, and the rest invented.
const FIELDS = { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill", cvv: "592" };
// A made-up login.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";

// ---- run-time patches of every worker life of this file (the harness file is unchanged) ----
// The action calls: recorders in place of the harness's stand-ins, which keep nothing and have no setTitle.
// tabs.query honors active and windowId; windows.getCurrent and getLastFocused answer the world's window.
// storage.session's read of the marks key can be held (world.marksReadHold, a promise) or made to fail
// (world.marksReadFails), as a slow or failing browser store would; every other key reads as the harness has it.
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const isMarksKey = (k: unknown): boolean => typeof k === "string" && (k === "toolbarMarks" || k.endsWith(".toolbarMarks"));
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
      return true;
    });
  c.windows.getCurrent = async () => ({ id: WINDOW, focused: true });
  c.windows.getLastFocused = async () => ({ id: WINDOW, focused: true });
  c.windows.WINDOW_ID_CURRENT = -2;
  c.windows.WINDOW_ID_NONE = -1;
  const area = c.storage.session;
  const harnessGet = area.get;
  area.get = async (keys: unknown) => {
    const asked = typeof keys === "string" ? [keys] : Array.isArray(keys) ? keys : [];
    if (asked.some(isMarksKey)) {
      if (world.marksReadHold) await world.marksReadHold;
      if (world.marksReadFails === true) throw new Error("storage.session: the read failed");
    }
    return harnessGet(keys);
  };
};

/** The key store of the session seal does not answer (Firefox "Never remember history"): a login is held in memory only. */
function noKeyStore({ world }: any): void {
  world.idbFault = (db: string, _op: string, key: unknown) => db === "andvari-session-seal" && key === "sealKey";
}

// ---- reading the world ----
function marksOf(world: any): unknown {
  for (const [k, v] of world.session as Map<string, unknown>) if (isMarksKey(k)) return v;
  return undefined;
}
function markOf(world: any, tabId: number): unknown {
  const m = marksOf(world);
  return m !== null && typeof m === "object" ? (m as Record<string, unknown>)[String(tabId)] : undefined;
}
const markHolds = (world: any, tabId: number): boolean => markOf(world, tabId) !== undefined;
/** The kinds the stored mark of [tabId] holds, sorted. */
const markKinds = (world: any, tabId: number): string[] => {
  const m = markOf(world, tabId);
  return m !== null && typeof m === "object" ? Object.keys(m).sort() : [];
};
const shownMarks = (world: any): string => JSON.stringify(marksOf(world)) ?? "none";
/** Every toolbarCaptureNotKept the worker sent, from message number [from] on, as [tabId, kind] pairs. */
const notKeptFrom = (world: any, from: number): [number, string][] =>
  world.tabMessages
    .slice(from)
    .filter((m: any) => m.msg?.type === "toolbarCaptureNotKept")
    .map((m: any) => [m.tabId, m.msg.kind]);
const sortedPairs = (l: [number, string][]): string[] => l.map(([t, k]) => `${t}:${k}`).sort();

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
function setActive(world: any, tabId: number): void {
  for (const t of world.tabs.values()) t.active = t.id === tabId;
}
const read = (w: any, type: "pendingSave" | "pendingCardSaveView"): Promise<any> => w.popup({ type, windowId: WINDOW });

async function captureLogin(w: any): Promise<void> {
  const r = await w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD, toolbarOnly: true }, TAB, SITE);
  assert.equal(r?.ok, true, `rig: the login was captured (${JSON.stringify(r)})`);
  assert.ok(r.pending, "rig: the worker holds it as a pending save");
  await settle(40);
}
async function captureCard(w: any, tabId = TAB): Promise<void> {
  const r = await w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, tabId, SITE);
  assert.equal(r?.ok, true, `rig: the card was captured (${JSON.stringify(r)})`);
  assert.ok(r.pending, "rig: the worker holds it as a pending card save");
  await settle(40);
}

async function make(keyStore: boolean): Promise<any> {
  const made: any = await signedInWorld(keyStore ? {} : { setup: noKeyStore });
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, windowId: WINDOW, url: `${SITE}/checkout`, active: true });
  return made;
}

// ---- one tab, a login and a card: each kind is told and said on its own ----
test("a tab holding a toolbarOnly login and a toolbarOnly card, with a key store: a restart loses only the card; the tab is told the card, the popup still offers the login, and its card read says the card once", async () => {
  const made = await make(true);
  const { world } = made;
  await captureLogin(made.w);
  await captureCard(made.w);
  assert.ok(markHolds(world, TAB), `rig: the captures set the tab's mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  const w2 = await restart(made);
  assert.deepEqual(notKeptFrom(world, from), [[TAB, "card"]], "the wake told the tab the card was not kept, and nothing of the login");
  const login = await read(w2, "pendingSave");
  assert.equal(login?.pending?.username, USERNAME, `the popup still offers the login that came back (${JSON.stringify(login)})`);
  assert.equal("notKept" in (login ?? {}), false, `the login read says nothing lost (${JSON.stringify(login)})`);
  assert.deepEqual(await read(w2, "pendingCardSaveView"), { pending: null, notKept: "card" }, "the popup's card read says the card was not kept");
  noNotKept(await read(w2, "pendingCardSaveView"), "a second card read");
  assert.equal((await read(w2, "pendingSave"))?.pending?.username, USERNAME, "the login is still offered after the card was said");
  assert.deepEqual(markKinds(world, TAB), ["login"], `the tab's mark now holds the login only (marks: ${shownMarks(world)})`);
});

test("a tab holding a toolbarOnly login and a toolbarOnly card, with no key store: a restart loses both; the tab is told both kinds, and each popup read says its own kind once", async () => {
  const made = await make(false);
  const { world } = made;
  await captureLogin(made.w);
  await captureCard(made.w);
  assert.ok(markHolds(world, TAB), `rig: the captures set the tab's mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  const w2 = await restart(made);
  assert.deepEqual(sortedPairs(notKeptFrom(world, from)), [`${TAB}:card`, `${TAB}:login`], "the wake told the tab both kinds");
  assert.deepEqual(await read(w2, "pendingSave"), { pending: null, notKept: "login" }, "the popup's login read says the login was not kept");
  assert.deepEqual(await read(w2, "pendingCardSaveView"), { pending: null, notKept: "card" }, "the popup's card read says the card was not kept");
  noNotKept(await read(w2, "pendingSave"), "a second login read");
  noNotKept(await read(w2, "pendingCardSaveView"), "a second card read");
  assert.equal(markHolds(world, TAB), false, `once both were said the tab's mark is gone (marks: ${shownMarks(world)})`);
});

// ---- an idle lock that runs at the wake ----
test("a toolbarOnly login held with a key store, and a stop of the worker past the idle-lock deadline: the lock at the wake deletes it, the lost-captures count tells it once, and neither the tab nor any popup read is told notKept", async () => {
  const made = await make(true);
  const { world } = made;
  await captureLogin(made.w);
  assert.ok(markHolds(world, TAB), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  passTime(60 * 60 * 1000); // the browser sleeps an hour, far past the idle lock
  const w2 = await restart(made);
  const st = await w2.popup({ type: "status", takeLost: true });
  assert.equal(st?.unlocked, false, "rig: the idle lock ran at the wake");
  assert.equal(st?.capturesLost, 1, "the popup's render is told of the login by the lost-captures count");
  noNotKept(await read(w2, "pendingSave"), "the popup's login read");
  noNotKept(await read(w2, "pendingCardSaveView"), "the popup's card read");
  await settle(20);
  assert.deepEqual(notKeptFrom(world, from), [], "no toolbarCaptureNotKept was sent");
  assert.equal(markHolds(world, TAB), false, `the lock left no mark (marks: ${shownMarks(world)})`);

  const w3 = await restart(made);
  noNotKept(await read(w3, "pendingSave"), "after a later restart, the popup's login read");
  assert.equal((await w3.popup({ type: "status", takeLost: true }))?.capturesLost, 0, "the count told it once");
  await settle(20);
  assert.deepEqual(notKeptFrom(world, from), [], "the later restart sent no toolbarCaptureNotKept either");
});

// ---- a capture before the stored marks are read ----
test("a toolbarOnly card captured at a wake before the stored marks are read gets its mark once they are, and a later restart that loses it tells it", async () => {
  const made = await make(true);
  const { world } = made;
  let release: () => void = () => {};
  world.marksReadHold = new Promise<void>((r) => (release = r));
  const w2 = await world.start(); // no settle: the capture below comes while the wake's read of the marks waits
  await captureCard(w2);
  world.marksReadHold = null;
  release();
  await settle(40);
  assert.ok(markHolds(world, TAB), `once the marks are read, the card captured before has its mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  const w3 = await restart(made);
  assert.deepEqual(notKeptFrom(world, from), [[TAB, "card"]], "the wake told the tab the card was not kept");
  assert.deepEqual(await read(w3, "pendingCardSaveView"), { pending: null, notKept: "card" }, "the popup's card read says it once");
  noNotKept(await read(w3, "pendingCardSaveView"), "a second card read");
});

test("a read of the stored marks that fails keeps them: a card captured after it does not write over them, and once a read succeeds the lost card is said and the new card has its mark", async () => {
  const made = await make(true);
  const { world } = made;
  world.tabs.set(OTHER_TAB, { id: OTHER_TAB, windowId: WINDOW, url: `${SITE}/basket`, active: false });
  await captureCard(made.w);
  assert.ok(markHolds(world, TAB), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  world.marksReadFails = true;
  const w2 = await restart(made);
  assert.ok(markHolds(world, TAB), `the failed read left the stored mark of the lost card (marks: ${shownMarks(world)})`);
  setActive(world, OTHER_TAB);
  await captureCard(w2, OTHER_TAB);
  assert.ok(markHolds(world, TAB), `a capture after the failed read did not write over the mark it could not read (marks: ${shownMarks(world)})`);

  world.marksReadFails = false;
  setActive(world, TAB);
  assert.deepEqual(await read(w2, "pendingCardSaveView"), { pending: null, notKept: "card" }, "once a read succeeds, the popup says the lost card");
  await settle(40);
  assert.ok(sortedPairs(notKeptFrom(world, from)).includes(`${TAB}:card`), "the lost card's tab was told");
  assert.ok(markHolds(world, OTHER_TAB), `the card captured after the failed read has its mark (marks: ${shownMarks(world)})`);
  assert.equal(markHolds(world, TAB), false, `once said, the lost card's mark is dropped (marks: ${shownMarks(world)})`);
});
