// node --test. In-page Save where the engine has no IntersectionObserver v2: the popup's road to the active tab's
// capture. Only our own pages read the active tab's capture, and the popup reads the one of its own window; what the
// popup shows is what it saves (a login's offerSeq, a card view's seq); and the "+" badge comes back after a
// navigation. The real background.ts, driven through testing/bgharness.ts, with made-up values.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, World } from "./testing/bgharness.ts";
import { putsSince, SHOP, TAB, withShop } from "./testing/lockedsavekit.ts";

const SITE = "https://pay.example";
const GARDEN = "https://garden.example";
const OTHER_TAB = 6;
const W1_TAB = 11;
const W2_TAB = 12;
// Made-up values: a Luhn-valid card number that is no real card, and the rest invented.
const PAN = "4111222233334448";
const CVC = "592";
const HOLDER = "Morgan Quill";
const FIELDS = { number: PAN, expMonth: "07", expYear: "2034", cardholderName: HOLDER, cvv: CVC };
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";
const CHANGED_PW = "Shop-changed-pw-9";
const NOTHING = { ok: false, error: "nothing pending" };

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
const mark = (world: any): number => world.actionLog.length;
const textsSince = (world: any, from: number, tabId: number): unknown[] =>
  (world.actionLog as ActionCall[]).slice(from).filter((x) => x.kind === "text" && x.tabId === tabId).map((x) => x.value);

// ---- rigs ----
async function worldOn(tabId: number, url: string): Promise<any> {
  const made: any = await signedInWorld();
  await settle(40);
  made.world.tabs.set(tabId, { id: tabId, url, active: true });
  return made;
}
async function captureLogin(made: any, tabId: number, origin: string, username = USERNAME, password = PASSWORD): Promise<void> {
  const r = await made.w.page({ type: "capturedCredential", username, password, toolbarOnly: true }, tabId, origin);
  assert.equal(r?.ok, true, "rig: the login was captured");
  assert.ok(r.pending, "rig: the worker holds it as a pending save");
  await settle(40);
}
async function captureCard(made: any, tabId: number, origin: string): Promise<void> {
  const r = await made.w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, tabId, origin);
  assert.equal(r?.ok, true, "rig: the card was captured");
  assert.ok(r.pending, "rig: the worker holds it as a pending card save");
  await settle(40);
}
const popupPending = async (made: any): Promise<any> => (await made.w.popup({ type: "pendingSave" }))?.pending ?? null;
const view = (made: any): Promise<any> => made.w.popup({ type: "pendingCardSaveView" });
/** The seq pendingCardSaveView's answer carries: in the pending, or beside it (either is accepted). */
const seqOf = (v: any): unknown => (typeof v?.pending?.seq === "number" ? v.pending.seq : v?.seq);
const digits = (s: unknown): string => String(s ?? "").replace(/\D/g, "");
function navigate(tabId: number, status: "loading" | "complete", url: string): void {
  for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(tabId, { status }, { id: tabId, url, status });
}

// ---- a tabless sender that is not one of our pages ----
const FOREIGN_SENDERS: [string, Record<string, unknown>][] = [
  ["a web URL and no tab", { url: "https://evil.example/", origin: "https://evil.example", id: "harness" }],
  ["no URL and no tab", { id: "harness" }],
  ["another extension's page", { url: "chrome-extension://otherextensionidotherextension/popup.html", origin: "chrome-extension://otherextensionidotherextension", id: "otherextensionidotherextension" }],
];
for (const [what, sender] of FOREIGN_SENDERS) {
  test(`a tabless sender that is not our page (${what}) reads no capture and resolves none; nothing is saved and both captures stay held`, async () => {
    const made = await worldOn(TAB, `${SITE}/checkout`);
    await captureLogin(made, TAB, SITE);
    await captureCard(made, TAB, SITE);
    const shown = await popupPending(made);
    assert.equal(shown?.username, USERNAME, "rig: our popup reads the login");
    const n = made.server.pushes.length;
    const send = (msg: unknown): Promise<any> => made.w.send(msg, { ...sender });

    assert.deepEqual(await send({ type: "pendingSave" }), { pending: null }, "pendingSave answers no pending");
    assert.deepEqual(await send({ type: "pendingCardSaveView" }), { pending: null }, "pendingCardSaveView answers no pending");
    assert.deepEqual(await send({ type: "resolvePendingSave", action: "save", offerSeq: shown.offerSeq }), NOTHING, "a login Save is refused");
    assert.deepEqual(await send({ type: "resolvePendingCardSave", action: "save" }), NOTHING, "a card Save is refused");
    assert.deepEqual(await send({ type: "resolvePendingSave", action: "dismiss", offerSeq: shown.offerSeq }), NOTHING, "a login Not now is refused");
    assert.deepEqual(await send({ type: "resolvePendingCardSave", action: "dismiss" }), NOTHING, "a card Not now is refused");
    await settle(40);
    assert.deepEqual(putsSince(made.server, n), [], "nothing was written");
    assert.equal((await popupPending(made))?.username, USERNAME, "our popup still reads the login");
    assert.equal((await view(made))?.pending?.last4, PAN.slice(-4), "our popup still reads the card");
  });
}

// ---- the popup's own window ----
for (const focused of [1, 2]) {
  test(`with window ${focused} last focused: the popup's reads carrying windowId 2 see window 2's active tab's captures, and those carrying windowId 1 do not`, async () => {
    const made: any = await signedInWorld();
    await settle(40);
    made.world.focusedWindow = focused;
    made.world.tabs.set(W1_TAB, { id: W1_TAB, windowId: 1, url: `${SITE}/basket`, active: true });
    made.world.tabs.set(W2_TAB, { id: W2_TAB, windowId: 2, url: `${SITE}/checkout`, active: true });
    await captureLogin(made, W2_TAB, SITE);
    await captureCard(made, W2_TAB, SITE);

    const login2 = await made.w.popup({ type: "pendingSave", windowId: 2 });
    assert.equal(login2?.pending?.username, USERNAME, `windowId 2: the login of window 2's active tab (${JSON.stringify(login2)})`);
    assert.deepEqual(await made.w.popup({ type: "pendingSave", windowId: 1 }), { pending: null }, "windowId 1: window 1's active tab holds no login");
    const card2 = await made.w.popup({ type: "pendingCardSaveView", windowId: 2 });
    assert.equal(card2?.pending?.last4, PAN.slice(-4), `windowId 2: the card of window 2's active tab (${JSON.stringify(card2)})`);
    assert.deepEqual(await made.w.popup({ type: "pendingCardSaveView", windowId: 1 }), { pending: null }, "windowId 1: window 1's active tab holds no card");
  });
}

// ---- what the popup shows is what it saves ----
test("a new login: the popup's resolvePendingSave with an offerSeq that is not the held pending's saves nothing and is refused; re-read, its Save with the shown offerSeq writes it", async () => {
  const made = await worldOn(TAB, `${GARDEN}/login`);
  await captureLogin(made, TAB, GARDEN);
  const p = await popupPending(made);
  assert.equal(typeof p?.offerSeq, "number", "rig: the popup's read carries the offer's offerSeq");
  const n = made.server.pushes.length;

  const wrong = await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: p.offerSeq + 1 });
  assert.equal(wrong?.ok, false, `a Save of another offer is refused: ${JSON.stringify(wrong)}`);
  await settle(40);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written");
  const again = await popupPending(made);
  assert.equal(again?.username, USERNAME, "the capture is still held, for the popup to show again");

  const right = await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: again.offerSeq });
  assert.equal(right?.ok, true, `the Save of the shown offer: ${JSON.stringify(right)}`);
  await settle(40);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "it writes once");
  assert.equal(sent[0]!.doc.login.username, USERNAME);
  assert.equal(sent[0]!.doc.login.password, PASSWORD);
});

test("a login update: a popup Update with another offerSeq writes nothing; re-read, the shown offerSeq updates the stored login (kept as before)", async () => {
  const made = await withShop();
  await captureLogin(made, TAB, SHOP, "alice", CHANGED_PW);
  const p = await popupPending(made);
  assert.equal(p?.updatesItemId, made.shopId, "rig: an update of the stored shop login");
  const n = made.server.pushes.length;

  const wrong = await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: p.offerSeq + 1 });
  assert.equal(wrong?.ok, false, `an Update of another offer is refused: ${JSON.stringify(wrong)}`);
  await settle(40);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written");

  const again = await popupPending(made);
  assert.equal(again?.updatesItemId, made.shopId, "the update is still held");
  const right = await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: again.offerSeq });
  assert.equal(right?.ok, true, `the Update of the shown offer: ${JSON.stringify(right)}`);
  await settle(40);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "it writes once");
  assert.equal(sent[0]!.itemId, made.shopId);
  assert.equal(sent[0]!.doc.login.password, CHANGED_PW);
});

test("a card: pendingCardSaveView's answer carries seq; resolvePendingCardSave with another seq saves nothing and is refused (ok: false); with the view's seq it saves the held card", async () => {
  const made = await worldOn(TAB, `${SITE}/pay`);
  await captureCard(made, TAB, SITE);
  const v = await view(made);
  const seq = seqOf(v);
  assert.equal(typeof seq, "number", `the card view carries seq: ${JSON.stringify(v)}`);
  const n = made.server.pushes.length;

  const wrong = await made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: (seq as number) + 1 });
  assert.equal(wrong?.ok, false, `a Save of another view is refused: ${JSON.stringify(wrong)}`);
  // The view's number comes from the clock, so its digits can hold the made-up code by chance: it is read by itself.
  assert.equal(seqOf(wrong), seq, "the refusal shows the view that stands");
  const said = JSON.stringify(wrong, (k, v) => (k === "seq" ? undefined : v));
  for (const secret of [PAN, PAN.slice(0, 12), CVC, HOLDER]) assert.equal(said.includes(secret), false, "the refusal carries no card secret");
  await settle(40);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written");
  const again = await view(made);
  assert.equal(again?.pending?.last4, PAN.slice(-4), "the card is still held, for the popup to show again");

  const right = await made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: seqOf(again) });
  assert.equal(right?.ok, true, `the Save of the shown view: ${JSON.stringify(right)}`);
  await settle(40);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "it writes once");
  assert.equal(digits(sent[0]!.doc?.card?.number), PAN, "the held card");
});

// ---- the badge after a navigation ----
test("while a toolbarOnly login is held, a top-level navigation of its tab (loading, then complete) is followed by a fresh \"+\" for that tab", async () => {
  const made = await worldOn(TAB, `${GARDEN}/login`);
  const { world } = made;
  await captureLogin(made, TAB, GARDEN);
  const from = mark(world);

  world.tabs.set(TAB, { id: TAB, url: `${GARDEN}/welcome`, active: true });
  navigate(TAB, "loading", `${GARDEN}/welcome`);
  await settle(20);
  navigate(TAB, "complete", `${GARDEN}/welcome`);
  await settle(40);
  const texts = textsSince(world, from, TAB);
  assert.ok(texts.includes("+"), `the worker set "+" for the tab after the navigation (texts set: ${JSON.stringify(texts)})`);
  assert.equal(texts.at(-1), "+", "the tab's badge is \"+\" after the navigation");
  assert.equal((await popupPending(made))?.username, USERNAME, "rig: the login outlived the navigation");
});

test("a tab holding no capture gets no \"+\" at its navigation, while another tab holds one (kept as before)", async () => {
  const made = await worldOn(TAB, `${GARDEN}/login`);
  const { world } = made;
  await captureLogin(made, TAB, GARDEN);
  world.tabs.set(OTHER_TAB, { id: OTHER_TAB, url: `${SITE}/home`, active: false });
  const from = mark(world);
  navigate(OTHER_TAB, "loading", `${SITE}/home`);
  await settle(20);
  navigate(OTHER_TAB, "complete", `${SITE}/home`);
  await settle(40);
  assert.equal(textsSince(world, from, OTHER_TAB).includes("+"), false, "no \"+\" for a tab that holds no capture");
});
