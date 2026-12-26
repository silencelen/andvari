// node --test. The less common ways an answered Save meets the rule of lockedsave.told.harness.test.ts: a press past the
// time the login is held, a login the vault holds, the same login caught again, a save on the way, and what each end keeps.
// The rule is the same on all of them: a page is told that an unlock finishes a save only where one can; a Save so answered
// lands, or its account is told, once; and nobody is told of a login that a vault holds.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { captureWhileLocked, offerOnPage, putsSince, SHOP, shownSince, TAB, twoAccounts } from "./testing/lockedsavekit.ts";
import {
  assertNothingTold,
  assertToldUntilDismissed,
  atRest,
  closeTab,
  held,
  holdCount,
  holdTabsWrite,
  holdSave,
  keepsItems,
  lockAgain,
  lockedWorld,
  MIN,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  NOT_KEPT,
  pressedWhileLocked,
  PW,
  restart,
  STALE_PRESS,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

/** What the page is answered when Save is pressed on the banner [offer] drew. */
const press = async (made: any, offer: any, tab = TAB, origin = SHOP): Promise<string | undefined> => (await made.w.page(pressOf(offer), tab, origin))?.code;

// ---- the time a login is held ----

for (const [what, again] of [["31 minutes after the sign-in, with no page load in between", false], ["at 30:10, on the banner a page load drew again at 29:50", true]] as const) {
  test(`Save pressed ${what}: the page is told it can't be kept, and the login is dropped`, async () => {
    const made = await lockedWorld();
    let offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    passTime(again ? 29 * MIN + 50_000 : 31 * MIN);
    if (again) {
      offer = await offerOnPage(made.w, SHOP);
      assert.ok(offer, "rig: a page load offers it again");
      passTime(20_000);
    }
    assert.equal(await held(made), 1, "rig: nothing has dropped it yet");
    assert.equal(await press(made, offer), NOT_KEPT, "no unlock can finish it any more");
    assert.equal(await held(made), 0, "it is dropped at once");
    const n = made.server.pushes.length;
    await unlock(made);
    assert.deepEqual(putsSince(made.server, n), [], "nothing is written at the unlock");
    await assertNothingTold(made, "the press itself said it");
  });
}

// ---- a login a vault holds ----

test("saved from the popup, then locked, then Save pressed on the page's own banner: the page isn't told that the login wasn't saved", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(caught?.pending, "rig: a banner is drawn");
  const shown = await made.w.popup({ type: "pendingSave" });
  const n = made.server.pushes.length;
  assert.equal((await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: shown?.pending?.offerSeq }))?.ok, true, "rig: saved from the popup");
  assert.equal(putsSince(made.server, n).length, 1, "rig: the vault holds it");
  await lockAgain(made);
  assert.equal(await press(made, caught.pending), undefined, "the answer is the one it was before");
});

test("a newer login in that tab, dropped by its bound: its own banner is told again", async () => {
  const made = await twoAccounts();
  const first = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.equal((await made.w.page(pressOf(first.pending), TAB, SHOP))?.ok, true, "rig: the first login is saved");
  await lockAgain(made);
  const offer = await captureWhileLocked(made.w, SHOP, "kim", "Kim-shop-pw-2");
  passTime(31 * MIN);
  assert.equal(await press(made, offer), NOT_KEPT, "that one is in no vault");
});

// ---- the same login caught more than once ----

test("the same login caught again keeps the first press's time: 12 minutes after that press the unlock asks, and writes nothing by itself", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(8 * MIN);
  await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
  passTime(4 * MIN);
  const n = made.server.pushes.length;
  const from = made.world.tabMessages.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n), [], "the press is older than the time it counts by itself");
  assert.equal(shownSince(made.world, from).length, 1, "so the page is asked again");
  assert.equal(await toldCount(made), 0, "and the login is still held");
});

for (const both of [false, true]) {
  test(`the same login caught again while its press is being counted${both ? ", and Save pressed on the second banner too" : ""}: the press is kept for it, it is saved once, and nothing is told`, async () => {
    const made = await lockedWorld();
    const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    const count = holdCount(made);
    const first = press(made, offer);
    await settle(30);
    assert.equal(count.hit(), true, "rig: the count is being written");
    const again = await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
    assert.ok(again, "rig: a second banner was drawn");
    const second = both ? press(made, again) : Promise.resolve("locked");
    await settle(30);
    count.release();
    assert.deepEqual([await first, await second], ["locked", "locked"], "an unlock finishes the save");
    await settle(40);
    assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "one login, counted once");
    const n = made.server.pushes.length;
    await unlock(made);
    assert.equal(putsSince(made.server, n).length, 1, "it is saved once");
    await assertNothingTold(made, "it landed");
  });
}

test("a Save that landed is settled for good: a newer capture of that login never hides another login that was lost, not even after the worker stopped", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  passTime(STALE_PRESS);
  await unlock(made);
  assert.equal(await toldCount(made), 1, "rig: the closed tab's login is told");
  const shown = await made.w.popup({ type: "pendingSave" });
  const hold = holdSave(made, true);
  const saving = made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: shown?.pending?.offerSeq });
  await settle(40);
  assert.equal(hold.came, true, "rig: the popup's save is on the way");
  await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP); // the site asks to sign in again
  hold.release();
  assert.equal((await saving)?.ok, true, "rig: it landed");
  assert.equal(await toldCount(made), 1, "the lost one is still told");
  await restart(made);
  assert.equal(await toldCount(made), 1, "also by a worker started later");
  const again = await offerOnPage(made.w, SHOP);
  if (again !== null) await press(made, again);
  await settle(80);
  assert.equal(await toldCount(made), 1, "and once the newer capture is answered");
});

for (const same of [true, false]) {
  test(`the vault open, ${same ? "the pressed login caught again, and the vault holds it: settled, nothing told" : "another login the vault holds caught in its tab: the pressed one is told"}`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    passTime(STALE_PRESS);
    await unlock(made);
    const [username, password] = same ? ["sam", PW] : ["kim", "Kim-shop-pw-2"];
    made.acct.addItem(made.acct.personalVaultId, { type: "login", name: "shop", login: { username, password, uris: [SHOP] } });
    await made.w.alarm("resync");
    await settle(150);
    await made.w.page({ type: "capturedCredential", username, password }, TAB, SHOP);
    await settle(80);
    if (same) await assertNothingTold(made, "the vault holds it");
    else await assertToldUntilDismissed(made, 1, "the other login took its place");
  });
}

// ---- what comes while the press is being counted ----

test("the vault is opened while the press is being counted: saved once, nothing told", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const count = holdCount(made);
  const pressing = made.w.page(pressOf(offer), TAB, SHOP);
  await settle(30);
  const n = made.server.pushes.length;
  await unlock(made);
  count.release();
  await pressing;
  await settle(120);
  assert.equal(putsSince(made.server, n).length, 1);
  await assertNothingTold(made, "it landed");
});

test("the tab is closed while the press is being counted: told at the unlock", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const count = holdCount(made);
  const pressing = made.w.page(pressOf(offer), TAB, SHOP);
  await settle(30);
  closeTab(made.world, TAB);
  await settle(30);
  count.release();
  await pressing;
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the login went with its tab");
});

test("a Save that landed leaves its tab's record before the count goes down: a stop in between tells one too many, never one too few", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  const tabs = holdTabsWrite();
  const opening = made.w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password });
  await settle(300);
  assert.equal(putsSince(made.server, n).length, 1, "rig: it landed, and the tab's record still has it");
  assert.deepEqual(Object.values(atRest(made)), [1], "the count stands until the tab's record is written without it");
  tabs.release();
  assert.equal((await opening)?.ok, true, "rig: the vault is open");
  await settle(200);
  await assertNothingTold(made, "it landed");
});

// ---- locks and sign-outs ----

for (const shown of [true, false]) {
  test(`Sign out pressed in the popup ${shown ? "after it showed the unsaved count: the person let that login go, and nothing is told" : "with no unsaved count shown: the count outlives the sign-out, and the erased login is told"}`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    passTime(STALE_PRESS);
    await unlock(made);
    assert.ok(await offerOnPage(made.w, SHOP), "rig: its banner asks again");
    await made.w.popup({ type: "signOut", ...(shown ? { unsavedShown: true } : {}) });
    await settle(40);
    await unlock(made);
    if (shown) await assertNothingTold(made, "the person was shown the count and signed out");
    else await assertToldUntilDismissed(made, 1, "nobody was shown the count");
  });
}

test("an idle lock in a worker that has just started leaves the pressed login out of the locked popup's number, and it is told once", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(STALE_PRESS);
  await unlock(made);
  assert.ok(await offerOnPage(made.w, SHOP), "rig: its banner asks again");
  await restart(made);
  await made.w.alarm("autolock");
  await settle(80);
  assert.equal((await made.w.popup({ type: "status", takeLost: true })).capturesLost, 0, "the locked popup's number names none");
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the lock erased it");
});

test("a login caught with the vault open, the lock's deadline passed, then Save pressed: said once, at the press", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(caught?.pending, "rig: a banner is drawn");
  passTime(24 * 60 * MIN);
  assert.equal(await press(made, caught.pending), NOT_KEPT);
  await settle(80);
  await unlock(made);
  await assertNothingTold(made, "the press itself said it");
});

// ---- a save the server refuses, and an answer that never came ----

test("control: the answer of the save made at the unlock is lost (the server had taken it): the second press sends the same ids, one item, nothing told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  let lostOnce = false;
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (lostOnce || method !== "POST" || !path.endsWith("/sync/push")) return null;
    lostOnce = true;
    made.server.handle(method, path, body, headers, raw, at);
    return new Response("", { status: 503 });
  };
  const n = made.server.pushes.length;
  await unlock(made);
  assert.equal(lostOnce, true, "rig: the answer was lost");
  const again = await offerOnPage(made.w, SHOP);
  assert.ok(again, "its banner asks again");
  await made.w.page(pressOf(again), TAB, SHOP);
  await settle(80);
  assert.equal(new Set(putsSince(made.server, n).map((p: any) => p.itemId)).size, 1, "both tries name one item");
  await assertNothingTold(made, "it landed");
});

test("the server refuses this version of the extension (426) at the unlock and at the banner's press: held, not told; its tab closed: told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  made.server.override = (method: string, path: string) =>
    method === "POST" && path.endsWith("/sync/push") ? new Response(JSON.stringify({ error: "update_required" }), { status: 426, headers: { "content-type": "application/json" } }) : null;
  await unlock(made);
  const again = await offerOnPage(made.w, SHOP);
  assert.ok(again, "its banner asks again");
  await made.w.page(pressOf(again), TAB, SHOP).catch(() => {});
  assert.equal(await toldCount(made), 0, "the login is still held");
  closeTab(made.world, TAB);
  await settle(40);
  await assertToldUntilDismissed(made, 1, "its tab was closed");
});

test("a login that only the toolbar can save, caught while locked, and the vault holds it already: at the unlock its line on the page closes", async () => {
  const made = await twoAccounts();
  keepsItems(made.server, made.acct);
  const saved = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.equal((await made.w.page(pressOf(saved.pending), TAB, SHOP))?.ok, true, "rig: the vault holds it");
  await lockAgain(made);
  await made.w.page({ type: "capturedCredential", username: "sam", password: PW, toolbarOnly: true }, TAB, SHOP);
  assert.equal(await held(made), 1, "rig: held while locked");
  const from = made.world.tabMessages.length;
  await unlock(made);
  assert.equal(await held(made), 0, "nothing is left to save");
  assert.deepEqual(
    made.world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && m.msg?.type === "toolbarCaptureDone").map((m: any) => m.msg.kind),
    ["login"],
  );
});

// ---- forgetting ----

test("'Forget the earlier account': a login caught for it goes at once, though nobody pressed Save on it", async () => {
  const made = await lockedWorld();
  await captureWhileLocked(made.w, SHOP, "sam", PW);
  const { email, password } = made.acct;
  made.server.accounts.length = 0; // the account deleted, and made again under the same address
  made.server.addAccount({ email, password });
  assert.equal((await made.w.popup({ type: "unlock", email, password })).code, "remade_account");
  assert.equal(await held(made), 1, "rig: still held");
  assert.deepEqual(await made.w.popup({ type: "forgetEarlierAccount", email }), { ok: true });
  assert.equal(await held(made), 0, "no unlock can save it from here on");
});

test("'Forget the earlier account' while a Not now is being written, and Save pressed on another of its logins before the removal's turn: no count is left at rest", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  const MAIL = "https://mail.example";
  const MAIL_TAB = 6;
  made.world.tabs.set(MAIL_TAB, { id: MAIL_TAB, url: `${MAIL}/login`, active: false });
  const third = await made.w.page({ type: "capturedCredential", username: "sam", password: "Mail-new-pw-4" }, MAIL_TAB, MAIL);
  assert.ok(third?.pending, "rig: a third login, and nobody pressed Save on it");
  const { email, password } = made.acct;
  made.server.accounts.length = 0;
  made.server.addAccount({ email, password });
  assert.equal((await made.w.popup({ type: "unlock", email, password })).code, "remade_account");
  const count = holdCount(made);
  await made.w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, SHOP);
  await settle(40);
  assert.equal(count.hit(), true, "rig: a count is being written");
  const forgetting = made.w.popup({ type: "forgetEarlierAccount", email });
  await settle(100);
  const pressing = made.w.page(pressOf(third.pending), MAIL_TAB, MAIL);
  await settle(100);
  count.release();
  assert.deepEqual(await forgetting, { ok: true });
  await pressing;
  await settle(200);
  assert.deepEqual(atRest(made), {}, "nothing names the forgotten account");
  assert.equal(await held(made), 0);
});

test("'Forget the earlier account' while a Not now on one of its two logins is being written: no count is left at rest", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  const { email, password } = made.acct;
  assert.deepEqual(atRest(made), { [made.acct.userId]: 2 }, "rig: both are counted");
  made.server.accounts.length = 0; // the account deleted, and made again under the same address
  made.server.addAccount({ email, password });
  assert.equal((await made.w.popup({ type: "unlock", email, password })).code, "remade_account");
  const count = holdCount(made);
  await made.w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, SHOP);
  await settle(40);
  assert.equal(count.hit(), true, "rig: being written");
  const forgetting = made.w.popup({ type: "forgetEarlierAccount", email });
  await settle(200);
  count.release();
  assert.deepEqual(await forgetting, { ok: true });
  await settle(100);
  assert.deepEqual(atRest(made), {});
});
