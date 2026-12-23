// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop, Safari on iOS): the page
// builds no Save press, so a login it captures carries `toolbarOnly` and the worker holds it for the popup's road. The
// real background.ts, driven through testing/bgharness.ts. The worker keeps the toolbarOnly mark, reads and resolves
// only the active tab's capture, keeps it across a worker restart, and while it is held sets a "+" badge titled
// TOOLBAR_CAPTURE_TITLE; an engine with the in-page press gets none of it.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, World } from "./testing/bgharness.ts";
import * as T from "./copy.ts";
import { putsSince, SHOP, TAB, withShop } from "./testing/lockedsavekit.ts";

/** The approved title, read from copy.ts by name, so a badge test fails where copy.ts has no such string. */
const TOOLBAR_CAPTURE_TITLE = (T as unknown as Record<string, unknown>)["TOOLBAR_CAPTURE_TITLE"];

const GARDEN = "https://garden.example";
const GARDEN_HOST = "garden.example";
const ELSEWHERE = "https://elsewhere.example";
const OTHER_TAB = 6;
// Made-up passwords.
const NEW_PW = "Garden-new-pw-7";
const CHANGED_PW = "Shop-changed-pw-3";

// ---- the action calls. The harness's action stand-ins answer and keep nothing, and it has no setTitle: every worker
// life of this file gets recorders in their place (the harness file itself is unchanged). ----
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
function recordAction(world: any): void {
  world.actionLog ??= [];
  const log: ActionCall[] = world.actionLog;
  const last = (kind: "text" | "title", tabId: number | undefined): unknown => {
    for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === kind && log[i]!.tabId === tabId) return log[i]!.value;
    return undefined;
  };
  const action = (globalThis as any).chrome.action;
  action.setBadgeText = async (d: any) => void log.push({ kind: "text", tabId: d?.tabId, value: d?.text });
  action.getBadgeText = async (d: any) => (last("text", d?.tabId) as string | undefined) ?? "";
  action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  action.getTitle = async (d: any) => (last("title", d?.tabId) as string | undefined) ?? "";
}
const harnessInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  harnessInstall.call(this, life);
  recordAction(this);
};

const mark = (world: any): number => world.actionLog.length;
/** The values of [kind] the worker set for [tabId] since call number [from]. */
function actionSince(world: any, from: number, kind: "text" | "title", tabId: number = TAB): unknown[] {
  return (world.actionLog as ActionCall[]).slice(from).filter((c) => c.kind === kind && c.tabId === tabId).map((c) => c.value);
}

/** While held: the tab's badge text is "+" and its title TOOLBAR_CAPTURE_TITLE; no text or title set since
 *  [from] carried a site or a count. */
function assertCaptureBadge(world: any, from: number, what: string): void {
  const texts = actionSince(world, from, "text");
  assert.equal(texts.at(-1), "+", `${what}: the tab's badge text is "+" (texts set: ${JSON.stringify(texts)})`);
  assert.equal(typeof TOOLBAR_CAPTURE_TITLE, "string", "copy.ts exports TOOLBAR_CAPTURE_TITLE");
  assert.equal(actionSince(world, from, "title").at(-1), TOOLBAR_CAPTURE_TITLE, `${what}: the tab's title is TOOLBAR_CAPTURE_TITLE`);
  for (const t of texts) assert.ok(t === "" || t === "+", `${what}: a badge text is "+" or cleared, never a site or a count: ${JSON.stringify(t)}`);
  for (const t of actionSince(world, from, "title")) {
    if (typeof t !== "string") continue;
    assert.equal(t.includes(GARDEN_HOST) || t.includes("example"), false, `${what}: no title names the site: ${t}`);
    assert.equal(/[0-9]/.test(t), false, `${what}: no title carries a count: ${t}`);
  }
}

/** After a drop: the worker set the tab's badge since [from], and the tab's badge and title are no longer the capture's. */
function assertBadgeCleared(world: any, from: number, what: string): void {
  const since = actionSince(world, from, "text");
  assert.ok(since.length > 0, `${what}: the worker cleared the tab's badge`);
  assert.notEqual(actionSince(world, 0, "text").at(-1), "+", `${what}: the "+" badge is cleared (set since: ${JSON.stringify(since)})`);
  assert.notEqual(actionSince(world, 0, "title").at(-1), TOOLBAR_CAPTURE_TITLE, `${what}: the title is the tab's default again`);
}

/** A login the page captured with toolbarOnly (it drew no Save press), on [origin] in [tabId]. */
async function captureToolbarOnly(made: any, origin: string, username: string, password: string, tabId: number = TAB): Promise<any> {
  const caught = await made.w.page({ type: "capturedCredential", username, password, toolbarOnly: true }, tabId, origin);
  assert.equal(caught?.ok, true, "rig: the capture was taken");
  assert.ok(caught.pending, "rig: the worker holds it as a pending save");
  await settle(40);
  return caught.pending;
}

const popupPending = async (made: any): Promise<any> => (await made.w.popup({ type: "pendingSave" }))?.pending ?? null;
const popupSave = (made: any, p: any): Promise<any> => made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: p.offerSeq });
const unsaved = async (made: any): Promise<number> => (await made.w.popup({ type: "status" })).unsavedCaptures;

/** An unlocked world (the shop's login stored); the active tab is on a site with no stored login. */
async function onGarden(): Promise<any> {
  const made = await withShop();
  made.world.tabs.set(TAB, { id: TAB, url: `${GARDEN}/login`, active: true });
  return made;
}

test("a toolbarOnly capture is kept pending; the popup reads it on the active tab at its origin, and its Save writes it", async () => {
  const made = await onGarden();
  const n = made.server.pushes.length;
  await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
  assert.equal(made.server.pushes.length, n, "the capture wrote nothing");
  assert.equal(await unsaved(made), 1, "it counts as a capture not saved");

  const p = await popupPending(made);
  assert.ok(p, "the popup reads the active tab's capture");
  assert.equal(p.host, GARDEN_HOST);
  assert.equal(p.username, "robin");
  assert.equal(p.updatesItemId, null, "a new login");
  assert.equal(JSON.stringify(p).includes(NEW_PW), false, "the popup's read never carries the password");
  assert.equal(p.toolbarOnly, true, "the pending carries toolbarOnly");

  const r = await popupSave(made, p);
  assert.equal(r?.ok, true, `the popup's Save: ${JSON.stringify(r)}`);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "the popup's Save writes once");
  assert.equal(sent[0]!.doc.login.username, "robin");
  assert.equal(sent[0]!.doc.login.password, NEW_PW);
  assert.equal(await popupPending(made), null, "nothing is pending after the save");
  assert.equal(await unsaved(made), 0);
});

test("a toolbarOnly capture that updates a stored login: the popup reads the update of the named item, and its Save updates that item", async () => {
  const made = await withShop(); // the active tab is on the shop, whose login (alice) is stored
  const n = made.server.pushes.length;
  await captureToolbarOnly(made, SHOP, "alice", CHANGED_PW);
  const p = await popupPending(made);
  assert.ok(p, "the popup reads the active tab's capture");
  assert.equal(p.updatesItemId, made.shopId, "an update of the stored shop login");
  assert.equal(p.toolbarOnly, true, "the pending carries toolbarOnly");

  const r = await popupSave(made, p);
  assert.equal(r?.ok, true, `the popup's Update: ${JSON.stringify(r)}`);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "the popup's Update writes once");
  assert.equal(sent[0]!.itemId, made.shopId, "of the stored login, not a new one");
  assert.equal(sent[0]!.doc.login.password, CHANGED_PW);
});

test("the same tab, now on another site: the popup still offers the login under the host it was captured on, and saves it there", async () => {
  const made = await onGarden();
  const n = made.server.pushes.length;
  await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
  const first = await popupPending(made);
  assert.ok(first, "rig: on its own origin the popup reads it");

  // A sign-on road: the same tab goes on to another site. The login outlives the navigation, as the page's own re-offer
  // does in an engine with the in-page press; the popup names the capture's own host.
  made.world.tabs.set(TAB, { id: TAB, url: `${ELSEWHERE}/welcome`, active: true });
  const moved = await popupPending(made);
  assert.equal(moved?.username, "robin", "the popup still offers the capture of this tab");
  assert.equal(moved?.host, GARDEN_HOST, "under the host it was captured on, never the tab's current one");
  const r = await popupSave(made, moved);
  assert.equal(r?.ok, true, `the popup's Save: ${JSON.stringify(r)}`);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "it writes once");
  assert.equal(sent[0]!.doc.login.username, "robin");
  assert.equal(JSON.stringify(sent[0]!.doc.login.uris ?? sent[0]!.doc.login).includes("elsewhere.example"), false, "and never for the tab's current site");
});

test("a capture on another tab than the active one is not read or resolved by the popup (kept as before)", async () => {
  const made = await withShop();
  made.world.tabs.set(TAB, { id: TAB, url: `${GARDEN}/home`, active: true }); // the same origin as the capture
  made.world.tabs.set(OTHER_TAB, { id: OTHER_TAB, url: `${GARDEN}/login`, active: false });
  const n = made.server.pushes.length;
  await captureToolbarOnly(made, GARDEN, "robin", NEW_PW, OTHER_TAB);

  assert.equal(await popupPending(made), null, "the popup reads only the active tab's capture");
  assert.deepEqual(await made.w.popup({ type: "resolvePendingSave", action: "save" }), { ok: false, error: "nothing pending" }, "a Save is refused");
  assert.deepEqual(await made.w.popup({ type: "resolvePendingSave", action: "dismiss" }), { ok: false, error: "nothing pending" }, "a Not now is refused");
  await settle(40);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written");
  assert.equal(await unsaved(made), 1, "the other tab's capture is still held");
});

test("a toolbarOnly capture survives a worker restart: the popup still reads it, the badge comes from the restored record, and its Save writes it", async () => {
  const made = await onGarden();
  const { world } = made;
  await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
  const from = mark(world);

  const w2 = await world.start(); // a new worker life against the same storage.session and IndexedDB
  await settle(80);
  const after = { ...made, w: w2 };
  assert.equal((await w2.popup({ type: "status" })).unlocked, true, "rig: the session came back from its snapshot");
  const p = await popupPending(after);
  assert.equal(p?.username, "robin", "after the restart the popup reads the capture");
  assert.equal(p.toolbarOnly, true, "toolbarOnly was kept in the sealed tab record");
  assertCaptureBadge(world, from, "after the wake");

  const n = made.server.pushes.length;
  const r = await popupSave(after, p);
  assert.equal(r?.ok, true, `the popup's Save after the restart: ${JSON.stringify(r)}`);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "it writes once");
  assert.equal(sent[0]!.doc.login.password, NEW_PW);
});

test("a tab record that does not open at the restart gives no pending and no badge (the sealed record kept as before)", async () => {
  const made = await onGarden();
  const { world } = made;
  await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
  await settle(40);
  const keys = [...world.session.keys()].filter((k) => String(k).includes("tabs"));
  assert.ok(keys.length > 0, `rig: the sealed tab record is in storage.session (keys: ${[...world.session.keys()].join(", ")})`);
  for (const k of keys) {
    const rec = world.session.get(k);
    assert.equal(typeof rec?.ct, "string", "rig: a sealed record");
    world.session.set(k, { ...rec, ct: (rec.ct[0] === "A" ? "B" : "A") + rec.ct.slice(1) }); // tampered: it no longer opens
  }
  const from = mark(world);

  const w2 = await world.start();
  await settle(80);
  const after = { ...made, w: w2 };
  assert.equal(await popupPending(after), null, "the popup reads no pending");
  assert.equal((await w2.page({ type: "pendingSave" }, TAB, GARDEN))?.pending ?? null, null, "the page is handed no pending, so it draws no line");
  assert.deepEqual(await w2.popup({ type: "resolvePendingSave", action: "save" }), { ok: false, error: "nothing pending" });
  assert.equal(actionSince(world, from, "text").includes("+"), false, "no \"+\" badge from a record that does not open");
});

for (const [what, drop] of [
  ["the popup's Not now", async (made: any) => assert.equal((await made.w.popup({ type: "resolvePendingSave", action: "dismiss", offerSeq: (await popupPending(made))?.offerSeq }))?.ok, true, "rig: Not now, of the offer shown, answered ok")],
  ["a lock", async (made: any) => void (await made.w.popup({ type: "lock" }))],
  [
    "the tab's close",
    async (made: any) => {
      made.world.tabs.delete(TAB);
      for (const l of (globalThis as any).chrome.tabs.onRemoved.listeners) l(TAB, { windowId: 1, isWindowClosing: false });
    },
  ],
] as const) {
  test(`${what} drops the toolbarOnly capture and clears its "+" badge`, async () => {
    const made = await onGarden();
    const { world } = made;
    const from = mark(world);
    await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
    assertCaptureBadge(world, from, "while it is held");
    const held = mark(world);

    await drop(made);
    await settle(40);
    assert.equal(await unsaved(made), 0, `${what}: the capture is gone`);
    assert.equal(await popupPending(made), null, `${what}: the popup reads no pending`);
    assertBadgeCleared(world, held, what);
  });
}

test("while a toolbarOnly capture is held the tab's badge is \"+\" with TOOLBAR_CAPTURE_TITLE, never a site or a count; the popup's Save clears it", async () => {
  const made = await onGarden();
  const { world } = made;
  const from = mark(world);
  const p = await captureToolbarOnly(made, GARDEN, "robin", NEW_PW);
  assertCaptureBadge(world, from, "after the capture");
  const held = mark(world);

  const r = await popupSave(made, (await popupPending(made)) ?? p);
  assert.equal(r?.ok, true, `rig: the popup's Save: ${JSON.stringify(r)}`);
  await settle(40);
  assertBadgeCleared(world, held, "after the Save");
});

for (const [what, extra] of [
  ["with toolbarOnly left out", {}],
  ["with toolbarOnly false", { toolbarOnly: false }],
] as const) {
  test(`a capture ${what} (a supported engine) sets no "+" badge and no capture title (kept as before)`, async () => {
    const made = await onGarden();
    const { world } = made;
    const from = mark(world);
    const caught = await made.w.page({ type: "capturedCredential", username: "robin", password: NEW_PW, ...extra }, TAB, GARDEN);
    assert.ok(caught?.pending, "rig: the worker holds it as a pending save");
    await settle(40);
    assert.equal(actionSince(world, from, "text").includes("+"), false, "no \"+\" badge");
    assert.equal(actionSince(world, from, "title").some((t) => t !== undefined && t === TOOLBAR_CAPTURE_TITLE), false, "no capture title");
  });
}
