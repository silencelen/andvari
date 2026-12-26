// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop): the popup's road to a
// capture the page could not offer as a press. Here:
// - a login caught on a sign-on site, whose tab then shows the app's site, is offered and saved for the sign-on host;
// - a capture of another tab, or of a tab of another window, is never offered, saved or dismissed by the popup;
// - a login caught in a cross-origin sign-in frame is offered and saved for that frame's own host;
// - a resolve acts on the record it checked: a capture replaced meanwhile, or a switch of the active tab during the
//   call, never lets it act on a capture the popup did not show;
// - two Saves of one offer write once;
// - the page is told when the popup saved or dismissed a capture of its toolbar line;
// - a lock never ends the mark of a capture already lost;
// - the toolbar mark of a held login stands after a navigation, whatever the badge read answers late.
// The real background.ts, driven through testing/bgharness.ts, with made-up values.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle, signedInWorld, World } from "./testing/bgharness.ts";
import { adItem, fromB64, open } from "./crypto.ts";

const WINDOW = 1;
const OTHER_WINDOW = 2;
const TAB = 4;
const OTHER_TAB = 6;
const FAR_TAB = 8;
const SITE = "https://site.example";
const IDP = "https://idp.example";
const APP = "https://app.example";
const FRAME = "https://auth.provider.example";
const ELSEWHERE = "https://elsewhere.example";
// Made-up logins.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";
const OTHER_USER = "ash.marlow";
const OTHER_PASSWORD = "Cove-lamp-pw-26";
// Made-up cards: Luhn-valid numbers that are no real card, and the rest invented.
const FIELDS = { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill", cvv: "592" };
const NEWER_FIELDS = { number: "4111111111111111", expMonth: "11", expYear: "2033", cardholderName: "Morgan Quill", cvv: "318" };
const THIRD_FIELDS = { number: "5555555555554444", expMonth: "03", expYear: "2032", cardholderName: "Morgan Quill", cvv: "741" };

// ---- run-time patches of every worker life of this file (the harness file is unchanged) ----
// The action calls: recorders in place of the harness's stand-ins. A badge read answers the text set when it was asked,
// and can be held (world.badgeReadHold) as a slow browser would answer it.
// tabs.query honors active and windowId, counts its calls and calls world.afterQuery(n) after answering the n-th;
// windows.getCurrent and getLastFocused answer the world's window.
// tabs.get can be held once (world.tabsGetHold: the next call waits for it).
// storage.session's read of the vault switch can be held once (world.choiceReadHold); every other read is the harness's.
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const isChoiceKey = (k: unknown): boolean => typeof k === "string" && (k === "saveVault" || k.endsWith(".saveVault"));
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
  c.action.getBadgeText = async (d: any) => {
    const now = (last("text", d?.tabId) as string | undefined) ?? "";
    if (world.badgeReadHold) await world.badgeReadHold;
    return now;
  };
  c.action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  c.action.getTitle = async (d: any) => (last("title", d?.tabId) as string | undefined) ?? "";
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
  const harnessTabsGet = c.tabs.get;
  c.tabs.get = async (id: number) => {
    const hold = world.tabsGetHold;
    if (hold) {
      world.tabsGetHold = null;
      world.tabsGetReached = true;
      await hold;
    }
    return harnessTabsGet.call(c.tabs, id);
  };
  c.windows.getCurrent = async () => ({ id: WINDOW, focused: true });
  c.windows.getLastFocused = async () => ({ id: WINDOW, focused: true });
  c.windows.WINDOW_ID_CURRENT = -2;
  c.windows.WINDOW_ID_NONE = -1;
  const area = c.storage.session;
  const harnessGet = area.get;
  area.get = async (keys: unknown) => {
    const asked = typeof keys === "string" ? [keys] : Array.isArray(keys) ? keys : [];
    const hold = world.choiceReadHold;
    if (hold && asked.some(isChoiceKey)) {
      world.choiceReadHold = null;
      world.choiceReadReached = true;
      await hold;
    }
    return harnessGet(keys);
  };
};

// ---- the rig ----
async function make(opts: any = {}): Promise<any> {
  const made: any = await signedInWorld(opts);
  await settle(40);
  putTab(made.world, TAB, WINDOW, `${SITE}/login`, true);
  return made;
}
function putTab(world: any, id: number, windowId: number, url: string, active: boolean): void {
  world.tabs.set(id, { id, windowId, url, active });
}
function setActive(world: any, windowId: number, tabId: number): void {
  for (const t of world.tabs.values()) if (t.windowId === windowId) t.active = t.id === tabId;
}
/** A top-level navigation of [tabId] to [url], as the browser reports it to the worker. */
function navigate(world: any, tabId: number, url: string, status: "loading" | "complete"): void {
  const t = world.tabs.get(tabId);
  t.url = url;
  for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(tabId, { status }, t);
}
const readLogin = (w: any, windowId = WINDOW): Promise<any> => w.popup({ type: "pendingSave", windowId });
const readCard = (w: any, windowId = WINDOW): Promise<any> => w.popup({ type: "pendingCardSaveView", windowId });
const pressLogin = (w: any, action: string, offerSeq: unknown, windowId = WINDOW): Promise<any> => w.popup({ type: "resolvePendingSave", action, offerSeq, windowId });
const pressCard = (w: any, action: string, seq: unknown, windowId = WINDOW): Promise<any> => w.popup({ type: "resolvePendingCardSave", action, seq, windowId });

async function catchLogin(w: any, tabId: number, origin: string, username: string, password: string, frameId = 0): Promise<any> {
  const r = await w.page({ type: "capturedCredential", username, password, toolbarOnly: true }, tabId, origin, frameId);
  assert.ok(r?.pending, `rig: the worker holds the login as a pending save (${JSON.stringify(r)})`);
  await settle(20);
  return r;
}
async function catchCard(w: any, tabId: number, origin: string, fields: object): Promise<any> {
  const r = await w.page({ type: "captureCard", fields, toolbarOnly: true }, tabId, origin);
  assert.ok(r?.pending, `rig: the worker holds the card as a pending card save (${JSON.stringify(r)})`);
  await settle(20);
  return r;
}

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
const messagesFrom = (world: any, from: number, type: string): [number, string][] =>
  world.tabMessages
    .slice(from)
    .filter((m: any) => m.msg?.type === type)
    .map((m: any) => [m.tabId, m.msg.kind]);
function lastText(world: any, tabId: number): unknown {
  const log: ActionCall[] = world.actionLog ?? [];
  for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === "text" && log[i]!.tabId === tabId) return log[i]!.value;
  return undefined;
}
function noNotKept(r: any, what: string): void {
  assert.equal(r !== null && typeof r === "object" && "notKept" in r, false, `${what} answers no notKept (${JSON.stringify(r)})`);
  assert.equal(r?.pending ?? null, null, `${what} answers nothing pending (${JSON.stringify(r)})`);
}

// ---- a login caught on a sign-on site, then the app's site in the same tab ----
test("a toolbarOnly login caught on the sign-on site, its tab then on the app's site: the popup offers it for the sign-on host, and its Save stores it for that host, never the app's", async () => {
  const made = await make();
  const { world, w } = made;
  putTab(world, TAB, WINDOW, `${IDP}/signin`, true);
  await catchLogin(w, TAB, IDP, USERNAME, PASSWORD);
  navigate(world, TAB, `${APP}/home`, "loading");
  await settle(20);
  navigate(world, TAB, `${APP}/home`, "complete");
  await settle(20);

  const offer = await readLogin(w);
  assert.equal(offer?.pending?.host, "idp.example", `the popup offers the login for the host it was caught on (${JSON.stringify(offer)})`);
  assert.equal(offer.pending.username, USERNAME);
  assert.equal("otherSite" in offer, false, "no other-site answer");
  const from = made.server.pushes.length;
  const r = await pressLogin(w, "save", offer.pending.offerSeq);
  assert.equal(r?.ok, true, `the popup's Save is taken (${JSON.stringify(r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one login was written");
  assert.deepEqual(docs[0].login.uris, [IDP], "it is stored for the sign-on site's address");
  assert.equal(docs[0].login.username, USERNAME);
});

// ---- a capture never crosses tabs or windows ----
test("a capture of another tab, while the popup's window shows a tab that holds none, is never offered, saved or dismissed; nor is one of a tab of another window", async () => {
  const made = await make();
  const { world, w } = made;
  putTab(world, OTHER_TAB, WINDOW, `${SITE}/account`, false);
  putTab(world, FAR_TAB, OTHER_WINDOW, `${ELSEWHERE}/login`, true);
  const caught = await catchLogin(w, OTHER_TAB, SITE, USERNAME, PASSWORD);
  await catchLogin(w, FAR_TAB, ELSEWHERE, OTHER_USER, OTHER_PASSWORD);
  const from = made.server.pushes.length;

  assert.equal((await readLogin(w))?.pending ?? null, null, "the popup's window shows a tab that holds nothing: nothing is offered");
  for (const action of ["save", "dismiss"]) {
    const r = await pressLogin(w, action, caught.pending.offerSeq);
    assert.equal(r?.ok, false, `a ${action} with the other tab's offer number is refused (${JSON.stringify(r)})`);
  }
  assert.equal(pushedDocs(made, from).length, 0, "nothing was written");
  setActive(world, WINDOW, OTHER_TAB);
  assert.equal((await readLogin(w))?.pending?.username, USERNAME, "the capture is still held for its own tab");
  setActive(world, WINDOW, TAB);
  assert.equal((await readLogin(w))?.pending ?? null, null, "a tab of another window is never offered to this window's popup");
  assert.equal((await readLogin(w, OTHER_WINDOW))?.pending?.username, OTHER_USER, "rig: that window's own popup reads its tab's capture");
});

// ---- a login caught in a cross-origin sign-in frame ----
test("a toolbarOnly login caught in a cross-origin sign-in frame of the tab is offered by the popup and saved for the frame's own host, as the page would save it", async () => {
  const made = await make();
  const { w } = made;
  await catchLogin(w, TAB, FRAME, USERNAME, PASSWORD, 3);
  const offer = await readLogin(w);
  assert.equal(offer?.pending?.host, "auth.provider.example", `the popup offers the login for the frame's host (${JSON.stringify(offer)})`);
  const from = made.server.pushes.length;
  const r = await pressLogin(w, "save", offer.pending.offerSeq);
  assert.equal(r?.ok, true, `the popup's Save is taken (${JSON.stringify(r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one login was written");
  assert.deepEqual(docs[0].login.uris, [FRAME], "it is stored for the frame's own address");
});

// ---- a resolve acts on the record it checked ----
test("a popup Save whose offer number matched, but whose capture is replaced before the save is written, writes nothing and keeps the newer capture", async () => {
  const made = await make({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, { type: "login", name: "site", login: { username: OTHER_USER, password: "Old-cove-pw-19", uris: [SITE] } }) });
  const { world } = made;
  await catchLogin(made.w, TAB, SITE, USERNAME, PASSWORD);
  const w2 = await world.start(); // a new worker life: the vault switch is read again at the first save
  await settle(80);
  const offer = await readLogin(w2);
  assert.equal(offer?.pending?.username, USERNAME, `rig: the login came back and is offered (${JSON.stringify(offer)})`);
  const from = made.server.pushes.length;

  let release: () => void = () => {};
  world.choiceReadHold = new Promise<void>((r) => (release = r));
  world.choiceReadReached = false;
  const pressed = pressLogin(w2, "save", offer.pending.offerSeq);
  await settle(40);
  const held = world.choiceReadReached === true;
  // An update of the saved login of the same site: taken with no wait of its own, while the Save waits.
  const newer = held ? await w2.page({ type: "capturedCredential", username: OTHER_USER, password: OTHER_PASSWORD, toolbarOnly: true }, TAB, SITE) : null;
  world.choiceReadHold = null;
  release();
  const r = await pressed;
  await settle(20);
  assert.ok(held, "rig: the Save reached the held read of the vault switch before it wrote");
  assert.equal(newer?.ok, true, `rig: the newer capture was taken meanwhile (${JSON.stringify(newer)})`);
  assert.equal(r?.ok, false, `the Save of the replaced capture is refused (${JSON.stringify(r)})`);
  assert.equal(pushedDocs(made, from).length, 0, "nothing was written");
  assert.equal((await readLogin(w2))?.pending?.username, OTHER_USER, "the newer capture is kept and offered");
});

test("a popup login Save acts on the tab it checked, even when the window's active tab changes during the call", async () => {
  const made = await make();
  const { world, w } = made;
  putTab(world, OTHER_TAB, WINDOW, `${SITE}/account`, false);
  await catchLogin(w, TAB, SITE, USERNAME, PASSWORD);
  await catchLogin(w, OTHER_TAB, SITE, OTHER_USER, OTHER_PASSWORD);
  const offer = await readLogin(w);
  assert.equal(offer?.pending?.username, USERNAME, "rig: the popup shows the active tab's login");
  const from = made.server.pushes.length;

  world.queryCalls = 0;
  world.afterQuery = (n: number) => {
    if (n === 1) setActive(world, WINDOW, OTHER_TAB);
  };
  const r = await pressLogin(w, "save", offer.pending.offerSeq);
  world.afterQuery = null;
  assert.equal(r?.ok, true, `the Save is taken (${JSON.stringify(r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one login was written");
  assert.equal(docs[0].login.username, USERNAME, "the login written is the one the popup showed");
  assert.equal((await readLogin(w))?.pending?.username, OTHER_USER, "the other tab's capture is still held");
});

test("a popup card Save whose seq matched, but whose card is replaced by a newer capture before the save, writes nothing and keeps the newer card", async () => {
  const made = await make();
  const { world, w } = made;
  await catchCard(w, TAB, SITE, FIELDS);
  const view = await readCard(w);
  assert.equal(typeof view?.pending?.seq, "number", `rig: the popup reads the card (${JSON.stringify(view)})`);
  const from = made.server.pushes.length;

  let release: () => void = () => {};
  world.tabsGetHold = new Promise<void>((r) => (release = r));
  world.tabsGetReached = false;
  const pressed = pressCard(w, "save", view.pending.seq);
  await settle(40);
  const held = world.tabsGetReached === true;
  world.tabsGetHold = null;
  const newer = held ? await w.page({ type: "captureCard", fields: NEWER_FIELDS, toolbarOnly: true }, TAB, SITE) : null;
  release();
  const r = await pressed;
  await settle(20);
  assert.ok(held, "rig: the Save reached the held read of the tab");
  assert.equal(newer?.ok, true, `rig: the newer card was taken meanwhile (${JSON.stringify(newer)})`);
  assert.equal(r?.ok, false, `the Save of the replaced card is refused (${JSON.stringify(r)})`);
  assert.equal(pushedDocs(made, from).length, 0, "nothing was written");
  assert.equal((await readCard(w))?.pending?.last4, "1111", "the newer card is kept and offered");
});

test("a popup card Save acts on the tab it checked, even when the window's active tab changes during the call", async () => {
  const made = await make();
  const { world, w } = made;
  putTab(world, OTHER_TAB, WINDOW, `${SITE}/account`, false);
  await catchCard(w, TAB, SITE, FIELDS);
  await catchCard(w, OTHER_TAB, SITE, NEWER_FIELDS);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", "rig: the popup shows the active tab's card");
  const from = made.server.pushes.length;

  world.queryCalls = 0;
  world.afterQuery = (n: number) => {
    if (n === 1) setActive(world, WINDOW, OTHER_TAB);
  };
  const r = await pressCard(w, "save", view.pending.seq);
  world.afterQuery = null;
  assert.equal(r?.ok, true, `the Save is taken (${JSON.stringify(r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one card was written");
  assert.equal(docs[0].card?.number, FIELDS.number, "the card written is the one the popup showed");
  assert.equal((await readCard(w))?.pending?.last4, "1111", "the other tab's card is still held");
});

// ---- two Saves of one offer ----
test("two popup Saves with the same offer number, the second sent before the first answers, write the login once: one is taken, the other refused", async () => {
  const made = await make();
  const { w } = made;
  await catchLogin(w, TAB, SITE, USERNAME, PASSWORD);
  const offer = await readLogin(w);
  const from = made.server.pushes.length;
  const answers = await Promise.all([pressLogin(w, "save", offer.pending.offerSeq), pressLogin(w, "save", offer.pending.offerSeq)]);
  await settle(20);
  assert.equal(answers.filter((r) => r?.ok === true).length, 1, `one Save is taken (${JSON.stringify(answers)})`);
  assert.equal(answers.filter((r) => r?.ok === false).length, 1, `the other is refused (${JSON.stringify(answers)})`);
  assert.equal(pushedDocs(made, from).length, 1, "the login is written exactly once");
});

// ---- the page is told what the popup did ----
test("after a popup Save or Not now of a toolbarOnly login or card the tab is told toolbarCaptureDone of that kind; a press on the page tells it nothing new", async () => {
  const made = await make();
  const { world, w } = made;
  const done = (from: number) => messagesFrom(world, from, "toolbarCaptureDone");

  await catchLogin(w, TAB, SITE, USERNAME, PASSWORD);
  let from = world.tabMessages.length;
  let offer = await readLogin(w);
  assert.equal((await pressLogin(w, "save", offer.pending.offerSeq))?.ok, true, "rig: the popup saved the login");
  await settle(20);
  assert.deepEqual(done(from), [[TAB, "login"]], "a popup Save of the login tells the tab");

  await catchLogin(w, TAB, SITE, OTHER_USER, OTHER_PASSWORD);
  from = world.tabMessages.length;
  offer = await readLogin(w);
  assert.equal((await pressLogin(w, "dismiss", offer.pending.offerSeq))?.ok, true, "rig: the popup dismissed the login");
  await settle(20);
  assert.deepEqual(done(from), [[TAB, "login"]], "a popup Not now of the login tells the tab");

  await catchCard(w, TAB, SITE, FIELDS);
  from = world.tabMessages.length;
  let view = await readCard(w);
  assert.equal((await pressCard(w, "save", view.pending.seq))?.ok, true, "rig: the popup saved the card");
  await settle(20);
  assert.deepEqual(done(from), [[TAB, "card"]], "a popup Save of the card tells the tab");

  await catchCard(w, TAB, SITE, NEWER_FIELDS);
  from = world.tabMessages.length;
  view = await readCard(w);
  assert.equal((await pressCard(w, "dismiss", view.pending.seq))?.ok, true, "rig: the popup dismissed the card");
  await settle(20);
  assert.deepEqual(done(from), [[TAB, "card"]], "a popup Not now of the card tells the tab");

  await catchLogin(w, TAB, SITE, "third.user", "Third-hill-pw-40");
  await catchCard(w, TAB, SITE, THIRD_FIELDS);
  from = world.tabMessages.length;
  assert.equal((await w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, SITE))?.ok, true, "rig: the page dismissed the login");
  assert.equal((await w.page({ type: "resolvePendingCardSave", action: "dismiss" }, TAB, SITE))?.ok, true, "rig: the page dismissed the card");
  await settle(20);
  assert.deepEqual(done(from), [], "a press on the page sends nothing new");
});

// ---- a lock never ends the mark of a capture already lost ----
test("a toolbarOnly card lost in a stop of the worker, then an idle lock at the same wake: the count tells nothing of it, the tab is told and the popup's card read says it once", async () => {
  const made = await make();
  const { world } = made;
  await catchCard(made.w, TAB, SITE, FIELDS);
  const from = world.tabMessages.length;

  passTime(60 * 60 * 1000); // the browser sleeps an hour, far past the idle lock
  const w2 = await world.start();
  await settle(80);
  const st = await w2.popup({ type: "status", takeLost: true });
  assert.equal(st?.unlocked, false, "rig: the idle lock ran at the wake");
  assert.equal(st?.capturesLost, 0, `the lost card is not counted (${JSON.stringify(st)})`);
  await settle(20);
  assert.deepEqual(messagesFrom(world, from, "toolbarCaptureNotKept"), [[TAB, "card"]], "the card's tab was told");
  assert.deepEqual(await readCard(w2), { pending: null, notKept: "card" }, "the popup's card read says it");
  noNotKept(await readCard(w2), "a second card read");
  noNotKept(await readLogin(w2), "the popup's login read");
  assert.equal((await w2.popup({ type: "status", takeLost: true }))?.capturesLost, 0, "nothing is counted later");
});

test("a toolbarOnly card found lost at a wake and not yet said by the popup, then an idle lock: the count tells nothing of it, and the popup's card read still says it once", async () => {
  const made = await make();
  const { world } = made;
  await catchCard(made.w, TAB, SITE, FIELDS);
  const w2 = await world.start();
  await settle(80);
  assert.deepEqual(messagesFrom(world, 0, "toolbarCaptureNotKept"), [[TAB, "card"]], "rig: the wake found the card lost and told the tab");

  passTime(60 * 60 * 1000);
  await w2.alarm("autolock");
  await settle(40);
  const st = await w2.popup({ type: "status", takeLost: true });
  assert.equal(st?.unlocked, false, "rig: the idle lock ran");
  assert.equal(st?.capturesLost, 0, `the lost card is not counted (${JSON.stringify(st)})`);
  assert.deepEqual(await readCard(w2), { pending: null, notKept: "card" }, "the popup's card read says it");
  noNotKept(await readCard(w2), "a second card read");
  assert.equal((await w2.popup({ type: "status", takeLost: true }))?.capturesLost, 0, "nothing is counted later");
});

// ---- the toolbar mark after a navigation ----
test("after a top-level navigation of a tab holding a toolbarOnly login, a badge read answered late never leaves the badge without the capture mark", async () => {
  const REUSED = "Reused-gate-pw-64";
  const made = await make({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, { type: "login", name: "elsewhere", login: { username: "quill", password: REUSED, uris: [ELSEWHERE] } }) });
  const { world, w } = made;
  await catchLogin(w, TAB, SITE, USERNAME, REUSED);
  const mark = lastText(world, TAB);
  assert.ok(typeof mark === "string" && mark !== "", `rig: the capture painted its mark (${JSON.stringify(mark)})`);
  assert.equal((await w.page({ type: "passwordReuse", password: REUSED }, TAB, SITE))?.ok, true, "rig: the reuse was recorded");
  await settle(20);
  assert.notEqual(lastText(world, TAB), mark, "rig: the reuse warning shows on the badge");

  let release: () => void = () => {};
  world.badgeReadHold = new Promise<void>((r) => (release = r));
  navigate(world, TAB, `${SITE}/next`, "loading");
  await settle(20);
  navigate(world, TAB, `${SITE}/next`, "complete");
  await settle(20);
  world.badgeReadHold = null;
  release();
  await settle(40);
  assert.equal(lastText(world, TAB), mark, "the badge ends with the capture mark");
  assert.equal((await readLogin(w))?.pending?.username, USERNAME, "rig: the login outlived the navigation");
});
