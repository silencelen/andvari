// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop): the worker's per-tab
// marks of toolbarOnly captures, and the popup road's writes. Here:
// - a capture lost in a stop of the worker stays lost through a later Lock or Sign out: the popup on its tab still says
//   it once, and a lock's lost-captures count tells only the captures that lock erased;
// - a tab whose mark a lock ended, or whose capture was lost, gets its default title back with its badge;
// - a capture saved by the popup before the stored marks could be read is never said as not kept;
// - a popup Save whose tab closed while the write was on the wire never writes the tab's record back;
// - a card Save answered for an older view never takes another tab's lost mark;
// - the same card caught again while the popup's Save of it was writing is not offered again.
// The real background.ts, driven through testing/bgharness.ts, with made-up values; a stop and wake of the worker is
// world.start() again (a new worker life on the same storage).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle, signedInWorld, World } from "./testing/bgharness.ts";
import { adItem, fromB64, open } from "./crypto.ts";

const WINDOW = 1;
const TAB = 4;
const OTHER_TAB = 6;
const SITE = "https://pay.example";
const OTHER_SITE = "https://shop.example";
// Made-up card values: a Luhn-valid number that is no real card, and the rest invented.
const FIELDS = { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill", cvv: "592" };
// A made-up login.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";
const PUSH_PATH = "/api/v1/sync/push";

// ---- run-time patches of every worker life of this file (the harness file is unchanged) ----
// The action calls: recorders in place of the harness's stand-ins; a badge or title read answers the value last set.
// tabs.query honors active and windowId, counts its calls and calls world.afterQuery(n) after answering the n-th;
// windows.getCurrent and getLastFocused answer the world's window.
// storage.session's read of the marks key can be made to fail (world.marksReadFails).
// The worker's next write to the server can be held (world.pushHold), and then fail (world.pushFails) as a write
// whose answer was lost.
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const isMarksKey = (k: unknown): boolean => typeof k === "string" && (k === "toolbarMarks" || k.endsWith(".toolbarMarks"));
const harnessInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  harnessInstall.call(this, life);
  const world = this;
  world.actionLog ??= [];
  const log: ActionCall[] = world.actionLog;
  const c = (globalThis as any).chrome;
  c.action.setBadgeText = async (d: any) => void log.push({ kind: "text", tabId: d?.tabId, value: d?.text });
  c.action.getBadgeText = async (d: any) => (lastOf(world, "text", d?.tabId) as string | undefined) ?? "";
  c.action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  c.action.getTitle = async (d: any) => (lastOf(world, "title", d?.tabId) as string | undefined) ?? "";
  c.tabs.query = async (info: any = {}) => {
    const found = [...world.tabs.values()].filter((t: any) => {
      if (info.active !== undefined && t.active !== info.active) return false;
      if (typeof info.windowId === "number" && info.windowId >= 0 && t.windowId !== info.windowId) return false;
      return true;
    });
    world.queryCalls = (world.queryCalls ?? 0) + 1;
    world.afterQuery?.(world.queryCalls);
    return found;
  };
  c.windows.getCurrent = async () => ({ id: WINDOW, focused: true });
  c.windows.getLastFocused = async () => ({ id: WINDOW, focused: true });
  c.windows.WINDOW_ID_CURRENT = -2;
  c.windows.WINDOW_ID_NONE = -1;
  const area = c.storage.session;
  const harnessGet = area.get;
  area.get = async (keys: unknown) => {
    const asked = typeof keys === "string" ? [keys] : Array.isArray(keys) ? keys : [];
    if (asked.some(isMarksKey) && world.marksReadFails === true) throw new Error("storage.session: the read failed");
    return harnessGet(keys);
  };
  const g = globalThis as any;
  const harnessFetch = g.fetch;
  g.fetch = async (input: any, init: any = {}) => {
    const url = typeof input === "string" ? input : String(input?.url ?? input);
    const hold = world.pushHold;
    if (hold && url.includes(PUSH_PATH)) {
      world.pushHold = null;
      world.pushReached = true;
      await hold;
      if (world.pushFails === true) throw new TypeError("fetch failed");
    }
    return harnessFetch(input, init);
  };
};

// ---- reading the world ----
function lastOf(world: any, kind: "text" | "title", tabId: number | undefined): unknown {
  const log: ActionCall[] = world.actionLog ?? [];
  for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === kind && log[i]!.tabId === tabId) return log[i]!.value;
  return undefined;
}
const titlesFrom = (world: any, from: number, tabId: number): unknown[] =>
  (world.actionLog as ActionCall[]).slice(from).filter((a) => a.kind === "title" && a.tabId === tabId).map((a) => a.value);
function marksOf(world: any): unknown {
  for (const [k, v] of world.session as Map<string, unknown>) if (isMarksKey(k)) return v;
  return undefined;
}
function markHolds(world: any, tabId: number): boolean {
  const m = marksOf(world);
  return m !== null && typeof m === "object" && (m as Record<string, unknown>)[String(tabId)] !== undefined;
}
const shownMarks = (world: any): string => JSON.stringify(marksOf(world)) ?? "none";
const messagesFrom = (world: any, from: number, type: string): [number, string][] =>
  world.tabMessages
    .slice(from)
    .filter((m: any) => m.msg?.type === type)
    .map((m: any) => [m.tabId, m.msg.kind]);
const notKeptFrom = (world: any, from: number): [number, string][] => messagesFrom(world, from, "toolbarCaptureNotKept");

/** The logins and cards the worker wrote to the server since push number [from], opened with the vault's key. */
function pushedDocs(made: any, from: number): any[] {
  const docs: any[] = [];
  for (const body of made.server.pushes.slice(from)) {
    for (const m of body?.mutations ?? []) {
      if (m?.op !== "put") continue;
      try {
        const vk = made.acct.vaultKeys.get(m.vaultId);
        const doc = JSON.parse(new TextDecoder().decode(open(vk, fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion))));
        if (doc?.type === "login" || doc?.type === "card") docs.push(doc);
      } catch {
        /* not an item of a vault this account holds */
      }
    }
  }
  return docs;
}

/** An answer of the popup's read that says nothing waits and nothing was lost. */
function noNotKept(r: any, what: string): void {
  assert.equal(r !== null && typeof r === "object" && "notKept" in r, false, `${what} answers no notKept (${JSON.stringify(r)})`);
  assert.equal(r?.pending ?? null, null, `${what} answers nothing pending (${JSON.stringify(r)})`);
}

// ---- the rig ----
async function make(): Promise<any> {
  const made: any = await signedInWorld({});
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, windowId: WINDOW, url: `${SITE}/checkout`, active: true });
  made.world.tabs.set(OTHER_TAB, { id: OTHER_TAB, windowId: WINDOW, url: `${OTHER_SITE}/login`, active: false });
  return made;
}
async function restart(made: any): Promise<any> {
  const w = await made.world.start(); // a new worker life: module state is new, storage is not
  await settle(80);
  return w;
}
function setActive(world: any, tabId: number): void {
  for (const t of world.tabs.values()) t.active = t.id === tabId;
}
function closeTab(world: any, tabId: number): void {
  world.tabs.delete(tabId);
  for (const l of (globalThis as any).chrome.tabs.onRemoved.listeners) l(tabId, { windowId: WINDOW, isWindowClosing: false });
}
const readLogin = (w: any): Promise<any> => w.popup({ type: "pendingSave", windowId: WINDOW });
const readCard = (w: any): Promise<any> => w.popup({ type: "pendingCardSaveView", windowId: WINDOW });
const pressLogin = (w: any, action: string, offerSeq: unknown): Promise<any> => w.popup({ type: "resolvePendingSave", action, offerSeq, windowId: WINDOW });
const pressCard = (w: any, action: string, seq: unknown): Promise<any> => w.popup({ type: "resolvePendingCardSave", action, seq, windowId: WINDOW });

async function catchLogin(w: any, tabId: number, site: string): Promise<void> {
  const r = await w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD, toolbarOnly: true }, tabId, site);
  assert.ok(r?.pending, `rig: the worker holds the login (${JSON.stringify(r)})`);
  await settle(40);
}
async function catchCard(w: any, tabId: number, site: string): Promise<void> {
  const r = await w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, tabId, site);
  assert.ok(r?.pending, `rig: the worker holds the card (${JSON.stringify(r)})`);
  await settle(40);
}

/** Presses [press] with the worker's next write to the server held; once that write waits, [during] runs. Then the
 *  write goes on (or fails, with world.pushFails), and the press's answer comes back with what was seen meanwhile. */
async function pressHeld(world: any, press: () => Promise<any>, during: () => Promise<any>): Promise<any> {
  let release: () => void = () => {};
  world.pushHold = new Promise<void>((r) => (release = r));
  world.pushReached = false;
  const pressed = press();
  for (let i = 0; i < 50 && world.pushReached !== true; i++) await settle(20);
  const held = world.pushReached === true;
  const newer = held ? await during() : null;
  await settle(20);
  world.pushHold = null;
  release();
  const r = await pressed;
  await settle(40);
  return { held, newer, r };
}

// ---- a capture lost in a stop outlives a later lock or sign-out ----
for (const [what, end] of [
  [
    "the popup's Lock on another tab, then an unlock",
    async (made: any, w: any) => {
      await w.popup({ type: "lock" });
      await settle(40);
      const un = await w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password });
      assert.equal(un?.ok, true, `rig: the vault was unlocked again (${JSON.stringify(un)})`);
    },
  ],
  [
    "the popup's Sign out on another tab",
    async (_made: any, w: any) => {
      await w.popup({ type: "signOut" });
    },
  ],
] as const) {
  test(`a toolbarOnly card lost in a stop of the worker and told at the wake, then ${what}: the popup on the card's tab still says the card was not kept, once`, async () => {
    const made = await make();
    const { world } = made;
    await catchCard(made.w, TAB, SITE);
    const from = world.tabMessages.length;
    const w2 = await restart(made);
    assert.deepEqual(notKeptFrom(world, from), [[TAB, "card"]], "rig: the wake told the card's tab");

    setActive(world, OTHER_TAB);
    await end(made, w2);
    await settle(40);
    setActive(world, TAB);
    assert.deepEqual(await readCard(w2), { pending: null, notKept: "card" }, "the popup on the card's tab says the card was not kept");
    noNotKept(await readCard(w2), "a second card read");
  });
}

/** A card on TAB lost in a stop, a login held with a key store on OTHER_TAB, and an idle lock at the next wake. */
async function lockAtWake(): Promise<any> {
  const made = await make();
  const { world } = made;
  await catchCard(made.w, TAB, SITE);
  setActive(world, OTHER_TAB);
  await catchLogin(made.w, OTHER_TAB, OTHER_SITE);
  setActive(world, TAB);
  const captureTitle = lastOf(world, "title", TAB);
  assert.ok(captureTitle !== undefined && lastOf(world, "title", OTHER_TAB) === captureTitle, "rig: both tabs show the capture title");
  const from = world.tabMessages.length;
  const titlesAt = world.actionLog.length;
  passTime(60 * 60 * 1000); // the browser sleeps an hour, far past the idle lock
  const w2 = await restart(made);
  const st = await w2.popup({ type: "status", takeLost: true });
  assert.equal(st?.unlocked, false, "rig: the idle lock ran at the wake");
  await settle(40);
  return { made, world, w2, st, from, titlesAt, captureTitle };
}

test("an idle lock at the wake counts only the login it erased, and the card lost in the stop is still told on its own tab and said by the popup there", async () => {
  const { world, w2, st, from } = await lockAtWake();
  assert.equal(st?.capturesLost, 1, `the lost-captures count tells the erased login only (${JSON.stringify(st)})`);
  assert.deepEqual(notKeptFrom(world, from), [[TAB, "card"]], "the card's tab was told, and the login's tab was not");
  assert.deepEqual(await readCard(w2), { pending: null, notKept: "card" }, "the popup on the card's tab says the card was not kept");
  noNotKept(await readCard(w2), "a second card read");
  setActive(world, OTHER_TAB);
  noNotKept(await readLogin(w2), "the popup's login read on the erased login's tab");
});

test("an idle lock at the wake: the tab whose card was lost and the tab whose login the lock erased both get their default title back", async () => {
  const { world, titlesAt, captureTitle } = await lockAtWake();
  for (const tabId of [TAB, OTHER_TAB]) {
    const titles = titlesFrom(world, titlesAt, tabId);
    assert.ok(titles.length > 0, `tab ${tabId} had its title set after the wake`);
    assert.notEqual(titles[titles.length - 1], captureTitle, `tab ${tabId} no longer shows the capture title (${JSON.stringify(titles)})`);
  }
});

// ---- a capture saved before the stored marks could be read ----
test("a toolbarOnly login held with a key store, a read of the stored marks that fails at the wake, the popup's Save of the login, then a read that succeeds: nothing says the login was not kept", async () => {
  const made = await make();
  const { world } = made;
  await catchLogin(made.w, TAB, SITE);
  assert.ok(markHolds(world, TAB), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
  const from = world.tabMessages.length;

  world.marksReadFails = true;
  const w2 = await restart(made);
  const offer = await readLogin(w2);
  assert.equal(offer?.pending?.username, USERNAME, `rig: the popup offers the login that came back (${JSON.stringify(offer)})`);
  const r = await pressLogin(w2, "save", offer.pending.offerSeq);
  assert.equal(r?.ok, true, `rig: the Save is taken (${JSON.stringify(r)})`);
  await settle(40);

  world.marksReadFails = false;
  noNotKept(await readLogin(w2), "the popup's login read once the marks are read");
  await settle(40);
  assert.deepEqual(notKeptFrom(world, from), [], "no toolbarCaptureNotKept was sent");
  assert.equal(markHolds(world, TAB), false, `the saved login left no mark (marks: ${shownMarks(world)})`);
});

// ---- a popup Save whose tab closed meanwhile ----
test("a popup login Save whose write is held, then the tab closes and the write's answer is lost: the closed tab's record is not written back, it has no mark, and it is not counted unsaved", async () => {
  const made = await make();
  const { world, w } = made;
  await catchLogin(w, TAB, SITE);
  const offer = await readLogin(w);
  assert.equal(offer?.pending?.username, USERNAME, `rig: the popup offers the login (${JSON.stringify(offer)})`);
  assert.equal((await w.popup({ type: "status" }))?.unsavedCaptures, 1, "rig: the login is counted unsaved");

  world.pushFails = true;
  const seen = await pressHeld(
    world,
    () => pressLogin(w, "save", offer.pending.offerSeq),
    async () => {
      closeTab(world, TAB);
      await settle(20);
      return true;
    },
  );
  world.pushFails = false;
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.notEqual(seen.r?.ok, true, `rig: the write's answer was lost (${JSON.stringify(seen.r)})`);
  assert.equal(markHolds(world, TAB), false, `the closed tab has no mark (marks: ${shownMarks(world)})`);
  assert.equal((await w.popup({ type: "status" }))?.unsavedCaptures, 0, "the closed tab's login is not counted unsaved");
});

// ---- a card Save answered for an older view ----
test("a popup card Save for a view the worker no longer holds, while the active tab turns to a tab whose card was lost: the answer takes nothing of that tab, and its card read still says not kept", async () => {
  const made = await make();
  const { world } = made;
  setActive(world, OTHER_TAB);
  await catchCard(made.w, OTHER_TAB, OTHER_SITE);
  const w2 = await restart(made);
  setActive(world, TAB);
  await catchCard(w2, TAB, SITE);

  const q = world.queryCalls ?? 0;
  world.afterQuery = (n: number) => {
    if (n === q + 1) setActive(world, OTHER_TAB);
  };
  const r = await pressCard(w2, "save", -1);
  world.afterQuery = null;
  assert.notEqual(r?.ok, true, `rig: the Save of a view not shown is refused (${JSON.stringify(r)})`);
  setActive(world, OTHER_TAB);
  assert.deepEqual(await readCard(w2), { pending: null, notKept: "card" }, "the popup on the lost card's tab still says it");
});

// ---- the same card caught again during the popup's Save ----
test("the same card caught again while the popup's Save of it is still writing: after the Save it is not offered again, and the server gets one card", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  const from = made.server.pushes.length;

  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    () => {
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      return w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, SITE);
    },
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the same card was caught again during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.r?.ok, true, `the Save is taken (${JSON.stringify(seen.r)})`);
  noNotKept(await readCard(w), "the popup's card read after the Save");
  assert.equal(pushedDocs(made, from).filter((d) => d.type === "card").length, 1, "the server got one card");
});

// ---- one more run-time patch: the plain store's read of the marks key can be held (world.marksHold) ----
const markReadInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  markReadInstall.call(this, life);
  const world = this;
  const area = (globalThis as any).chrome.storage.session;
  const patchedGet = area.get;
  area.get = async (keys: unknown) => {
    const asked = typeof keys === "string" ? [keys] : Array.isArray(keys) ? keys : [];
    if (asked.some(isMarksKey) && world.marksHold) await world.marksHold;
    return patchedGet(keys);
  };
};
/** Holds every read of the stored marks from now on; the answer lets them go. */
function holdMarksRead(world: any): () => void {
  let release: () => void = () => {};
  world.marksHold = new Promise<void>((r) => (release = r));
  return () => {
    world.marksHold = null;
    release();
  };
}

/** The popup's card Save held on the wire while the page catches [fields] on the same tab; the Save's answer, and the
 *  popup's card read after it. */
async function saveWhileCaught(made: any, fields: Record<string, string>): Promise<{ view: any; seen: any; after: any; from: number }> {
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  const from = made.server.pushes.length;
  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    () => {
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      return w.page({ type: "captureCard", fields, toolbarOnly: true }, TAB, SITE);
    },
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the newer card was caught during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.r?.ok, true, `the Save is taken (${JSON.stringify(seen.r)})`);
  return { view, seen, after: await readCard(w), from };
}

// ---- a newer card that the Save would write otherwise ----
for (const [what, fields] of [
  ["another holder name", { ...FIELDS, cardholderName: "Morgan R Quill" }],
  ["a postal code the first had not", { ...FIELDS, postalCode: "40219" }],
] as const) {
  test(`a newer card on the same number and expiry but with ${what}, caught while the popup's Save of the first is writing: after the Save it is still held and offered`, async () => {
    const made = await make();
    const { view, after } = await saveWhileCaught(made, fields);
    assert.equal(after?.pending?.last4, "4448", `the newer card is still offered (${JSON.stringify(after)})`);
    assert.notEqual(after?.pending?.seq, view.pending.seq, "it is offered as a capture of its own");
  });
}

test("a newer card that differs from the one the popup is saving only in its CVC, which a capture never keeps and a save never writes: after the Save it is not offered again, and the server gets one card", async () => {
  const made = await make();
  const { after, from } = await saveWhileCaught(made, { ...FIELDS, cvv: "418" });
  noNotKept(after, "the popup's card read after the Save");
  assert.equal(pushedDocs(made, from).filter((d) => d.type === "card").length, 1, "the server got one card");
});

// ---- a lock or a sign-out closes the toolbar line of the capture it erased ----
for (const [what, end] of [
  ["the popup's Lock", (w: any) => w.popup({ type: "lock" })],
  ["the popup's Sign out", (w: any) => w.popup({ type: "signOut" })],
] as const) {
  test(`a toolbarOnly login with its toolbar line up, then ${what}: its tab is told to close that line, once, and told nothing else`, async () => {
    const made = await make();
    const { world, w } = made;
    await catchLogin(w, TAB, SITE);
    const from = world.tabMessages.length;
    await end(w);
    await settle(40);
    assert.deepEqual(messagesFrom(world, from, "toolbarCaptureDone"), [[TAB, "login"]], "the login's tab got toolbarCaptureDone for the login");
    assert.deepEqual(notKeptFrom(world, from), [], "no toolbarCaptureNotKept was sent");
  });
}

test("a login caught on a page that built its own Save press, then the popup's Lock: no toolbarCaptureDone is sent", async () => {
  const made = await make();
  const { world, w } = made;
  const r = await w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD }, TAB, SITE);
  assert.ok(r?.pending, `rig: the worker holds the login (${JSON.stringify(r)})`);
  await settle(40);
  const from = world.tabMessages.length;
  await w.popup({ type: "lock" });
  await settle(40);
  assert.deepEqual(messagesFrom(world, from, "toolbarCaptureDone"), [], "no tab was told to close a toolbar line");
});

// ---- a newer card on the number of the card the popup's Save is making ----
/** The card items the worker wrote to the server since push number [from]: each item id with the last card it got. */
function pushedCards(made: any, from: number): Map<string, any> {
  const cards = new Map<string, any>();
  for (const body of made.server.pushes.slice(from)) {
    for (const m of body?.mutations ?? []) {
      if (m?.op !== "put") continue;
      try {
        const vk = made.acct.vaultKeys.get(m.vaultId);
        const doc = JSON.parse(new TextDecoder().decode(open(vk, fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion))));
        if (doc?.type === "card") cards.set(m.itemId, doc);
      } catch {
        /* not an item of a vault this account holds */
      }
    }
  }
  return cards;
}
/** The card items written since push number [from] that carry the test card's number, as [item id, holder name]. */
const cardsOfNumber = (made: any, from: number): [string, unknown][] =>
  [...pushedCards(made, from).entries()].filter(([, d]) => d?.card?.number === FIELDS.number).map(([id, d]) => [id, d?.card?.cardholderName]);

test("a newer card on the same number with another holder name, caught while the popup's Save of the first is writing: it is then offered as an update of the card just made, and its Save writes over that card, so the server holds one card with that number, with the newer holder name", async () => {
  const made = await make();
  const { w } = made;
  const { after, from } = await saveWhileCaught(made, { ...FIELDS, cardholderName: "Morgan R Quill" });
  assert.equal(after?.pending?.last4, "4448", `rig: the newer card is still offered (${JSON.stringify(after)})`);
  assert.equal(after?.pending?.update, true, `the newer card is offered as an update (${JSON.stringify(after)})`);
  const r = await pressCard(w, "save", after.pending.seq);
  assert.equal(r?.ok, true, `the newer card's Save is taken (${JSON.stringify(r)})`);
  await settle(40);
  const cards = cardsOfNumber(made, from);
  assert.equal(cards.length, 1, `the server holds one card item with that number (${JSON.stringify(cards)})`);
  assert.equal(cards[0]?.[1], "Morgan R Quill", "that card carries the newer holder name");
  noNotKept(await readCard(w), "the popup's card read after the second Save");
});

// ---- a card Save whose write lands after the session or the card's view changed ----
test("the popup's Save of a new card held on the wire, then a Lock and an unlock of the same account, then the same card caught again: once the write lands, the new capture is still held and offered, and its tab is not told its toolbar line is done", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  let from = 0;
  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    async () => {
      await w.popup({ type: "lock" });
      await settle(40);
      const un = await w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password });
      assert.equal(un?.ok, true, `rig: the vault was unlocked again (${JSON.stringify(un)})`);
      await settle(40);
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      const caught = await w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, SITE);
      await settle(20);
      from = world.tabMessages.length;
      return caught;
    },
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the card was caught again under the new session (${JSON.stringify(seen.newer)})`);
  const after = await readCard(w);
  assert.equal(after?.pending?.last4, "4448", `the new capture is still held and offered (${JSON.stringify(after)})`);
  assert.deepEqual(messagesFrom(world, from, "toolbarCaptureDone"), [], "its tab was not told its toolbar line is done");
});

// ---- one more run-time patch: the next chrome.tabs.get can be held once it has its answer (world.tabGetHold) ----
const tabGetInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  tabGetInstall.call(this, life);
  const world = this;
  const tabsApi = (globalThis as any).chrome.tabs;
  const harnessGet = tabsApi.get;
  tabsApi.get = async (...args: unknown[]) => {
    const t = await harnessGet.apply(tabsApi, args);
    const hold = world.tabGetHold;
    if (hold) {
      world.tabGetHold = null;
      world.tabGetReached = true;
      await hold;
    }
    return t;
  };
};

test("the popup reads a newer card as a new card while the Save of the first is writing, and presses Save on that view; the first write lands while the press reads the tab's origin and makes the newer card an update: the press saves nothing, and the server gets no write", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  let landed: () => void = () => {};
  let second: Promise<any> = Promise.resolve(null);
  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    async () => {
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      const caught = await w.page({ type: "captureCard", fields: { ...FIELDS, cardholderName: "Morgan R Quill" }, toolbarOnly: true }, TAB, SITE);
      const newView = await readCard(w);
      assert.notEqual(newView?.pending?.update, true, `rig: the popup reads the newer card as a new card (${JSON.stringify(newView)})`);
      world.tabGetHold = new Promise<void>((r) => (landed = r));
      world.tabGetReached = false;
      second = pressCard(w, "save", newView.pending.seq);
      for (let i = 0; i < 50 && world.tabGetReached !== true; i++) await settle(20);
      assert.ok(world.tabGetReached, "rig: the press's read of the tab's origin waits");
      return caught;
    },
  );
  assert.ok(seen.held, "rig: the first Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the newer card was caught during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.r?.ok, true, `rig: the first Save is taken (${JSON.stringify(seen.r)})`);
  const from = made.server.pushes.length;
  landed();
  const r = await second;
  await settle(40);
  assert.notEqual(r?.ok, true, `the press of the new-card view saves nothing (${JSON.stringify(r)})`);
  assert.equal(pushedCards(made, from).size, 0, "the server gets no write of a card");
});

test("the same card caught again while the popup's Save of the first is writing, and its own popup Save then writing too: the first write's landing leaves that card to its own Save, so when that Save's write fails the card is still held and offered", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  let release2: () => void = () => {};
  let second: Promise<any> = Promise.resolve(null);
  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    async () => {
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      const caught = await w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, SITE);
      const newView = await readCard(w);
      assert.equal(newView?.pending?.last4, "4448", `rig: the popup reads the card caught again (${JSON.stringify(newView)})`);
      world.pushHold = new Promise<void>((r) => (release2 = r));
      world.pushReached = false;
      second = pressCard(w, "save", newView.pending.seq);
      for (let i = 0; i < 50 && world.pushReached !== true; i++) await settle(20);
      assert.ok(world.pushReached, "rig: the second Save reached its write to the server and waits there");
      return caught;
    },
  );
  assert.ok(seen.held, "rig: the first Save reached its write to the server and waited there");
  assert.equal(seen.r?.ok, true, `rig: the first Save is taken (${JSON.stringify(seen.r)})`);
  world.pushFails = true;
  release2();
  const r2 = await second;
  await settle(40);
  world.pushFails = false;
  assert.notEqual(r2?.ok, true, `rig: the second Save's write failed (${JSON.stringify(r2)})`);
  const after = await readCard(w);
  assert.equal(after?.pending?.last4, "4448", `the card is still held and offered (${JSON.stringify(after)})`);
});

test("the same card caught again on the same tab once it shows another site, while the popup's Save of the first is writing: its Save would write nothing new over the card just made, so after the Save it is not offered, and the server holds one card with that number", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  const from = made.server.pushes.length;
  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    () => {
      passTime(60 * 1000); // past the double-submit window, so the card is caught again as a new capture
      world.tabs.get(TAB).url = `${OTHER_SITE}/checkout`;
      return w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, OTHER_SITE);
    },
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the card was caught again on the other site during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.r?.ok, true, `the Save is taken (${JSON.stringify(seen.r)})`);
  noNotKept(await readCard(w), "the popup's card read after the Save");
  assert.equal(cardsOfNumber(made, from).length, 1, "the server holds one card item with that number");
});

// ---- a lock whose marks work ends past its bounded wait ----
test("a Lock whose work on the stored marks outlasts the lock's bounded wait (the marks read held): once that work ends, the tab whose mark it removed gets its default title back and keeps no capture badge", async () => {
  const made = await make();
  const { world } = made;
  await catchLogin(made.w, TAB, SITE);
  assert.ok(markHolds(world, TAB), `rig: the capture set the tab's mark (marks: ${shownMarks(world)})`);
  const captureTitle = lastOf(world, "title", TAB);
  assert.ok(captureTitle !== undefined, "rig: the tab shows the capture title");
  const release = holdMarksRead(world);
  try {
    const w2 = await restart(made);
    await w2.popup({ type: "lock" });
    const at = world.actionLog.length;
    release();
    await settle(80);
    assert.equal(markHolds(world, TAB), false, `the lock removed the tab's stored mark (marks: ${shownMarks(world)})`);
    const titles = titlesFrom(world, at, TAB);
    assert.ok(titles.length > 0, "the tab had its title set once the marks work ended");
    assert.notEqual(titles[titles.length - 1], captureTitle, `the tab no longer shows the capture title (${JSON.stringify(titles)})`);
    assert.notEqual(lastOf(world, "text", TAB), "+", "the tab's badge is not the capture mark");
  } finally {
    release();
  }
});

// ---- the popup's read while the stored marks read is slow ----
test("the popup's login read while the stored marks read is held: it answers the held login from memory within the bound, with no notKept", async () => {
  const made = await make();
  await catchLogin(made.w, TAB, SITE);
  const release = holdMarksRead(made.world);
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    const w2 = await restart(made);
    const r = await Promise.race([readLogin(w2), new Promise((res) => (timer = setTimeout(() => res("no answer within the bound"), 4000)))]);
    assert.equal((r as any)?.pending?.username, USERNAME, `the read answers the held login (${JSON.stringify(r)})`);
    assert.equal(typeof r === "object" && r !== null && "notKept" in r, false, `the read answers no notKept (${JSON.stringify(r)})`);
  } finally {
    clearTimeout(timer);
    release();
    await settle(40);
  }
});
