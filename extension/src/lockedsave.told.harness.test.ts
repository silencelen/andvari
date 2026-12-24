// node --test. A Save pressed on a banner while the vault is locked is a promise: the unlock lands it. Whatever keeps it
// from landing, the person is told. The Save is counted at rest when it is pressed, for the account the login belongs to
// and as a number only (no site, no username, no password), and the count goes down only when that Save is settled: it
// landed, the vault already held it, the person said Not now, the person locked or signed out after the popup had shown how
// many logins that deletes, or the person was told and dismissed the line. A Save still
// counted and no longer held was lost, however it was lost: the bound on a password captured while locked, a closed tab, a
// newer login caught in the same tab, another account's unlock, a stopped worker, a closed browser. The popup of that
// account's open vault is given the number; no page is, no locked popup, and no other account.
// A login that can't wait for the unlock (it belongs to no known account, or the count can't be kept) is not kept at all,
// and the answer to the press says so at once.
// The bounds themselves do not change, and a login nobody pressed Save on is still dropped with nothing told.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { PENDING_READ, pendingIn, pressOf } from "./testing/lockedsaveseam.ts";
import { captureWhileLocked, offerOnPage, putsSince, SHOP, shownSince, TAB, toastsSince, twoAccounts } from "./testing/lockedsavekit.ts";
import {
  assertNothingTold,
  assertToldUntilDismissed,
  atRest,
  closeTab,
  dismissOf,
  held,
  holdSave,
  lockAgain,
  lockedWorld,
  MIN,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  noKeyStore,
  NOT_KEPT,
  pressedWhileLocked,
  pressKept,
  PW,
  RECORD,
  restart,
  STALE_PRESS,
  told,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

const PIN = "Tq7#kw2pZ";

// ---- the ways an answered Save is lost ----

for (const [pressAt, openAt] of [[25, 31], [1, 31]] as const) {
  test(`Save pressed ${pressAt === 1 ? "1 minute" : `${pressAt} minutes`} after the sign-in, the vault opened at ${openAt}: the login is dropped by its bound, and its account is told until the line is dismissed`, async () => {
    const made = await lockedWorld();
    const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    passTime(pressAt * MIN);
    await pressKept(made, offer);
    const n = made.server.pushes.length;
    passTime((openAt - pressAt) * MIN);
    await unlock(made);
    assert.deepEqual(putsSince(made.server, n), [], "nothing was written: the bound on the captured password stands");
    assert.equal(await held(made), 0, "and the login is held no more");
    await assertToldUntilDismissed(made, 1, "the bound dropped the login at the unlock");
  });
}

test("the bound drops an answered Save at a page load while still locked: the locked popup is given no number, and the account is told at its unlock", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(31 * MIN);
  assert.equal(await offerOnPage(made.w, SHOP), null, "rig: the page load drops the login");
  await settle(40);
  const locked = await made.w.popup({ type: "status", takeLost: true });
  assert.equal(locked.heldSavesLost ?? null, null, "a locked popup is given no number");
  assert.equal(locked.capturesLost, 0, "and the count any locked popup shows is not raised");
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "dropped at the page load");
});

test("an answered Save of one account and another account's unlock: that account is told nothing, and the login's own account is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  await unlock(made, made.bob);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written to any vault");
  assert.equal(await toldCount(made), 0, "the account that opened the vault is told nothing");
  assert.deepEqual(Object.keys(atRest(made)), [made.acct.userId], "the count is kept for the login's own account alone");
  await lockAgain(made);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "another account's unlock dropped it");
});

test("the tab is closed after the press: its account is told at the unlock", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the login went with its tab");
});

for (const [what, origin, password] of [["another site's login", NEWS, NEWS_PW], ["the same username with another password", SHOP, "Alice-typed-again-8"]] as const) {
  test(`${what} caught in the same tab before the unlock: the later one is offered, and the answered Save it replaced is told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    made.world.tabs.set(TAB, { id: TAB, url: `${origin}/login`, active: true });
    await captureWhileLocked(made.w, origin, "sam", password, { mustOffer: false });
    const n = made.server.pushes.length;
    await unlock(made);
    assert.deepEqual(putsSince(made.server, n), [], "nothing is written by itself: nobody pressed Save on the later one");
    assert.ok(await offerOnPage(made.w, origin), "the later one is offered");
    await assertToldUntilDismissed(made, 1, "the later login took the answered one's place");
  });
}

test("a stopped worker that could hold the login in memory only: its account is told at the unlock", async () => {
  const made = await lockedWorld({ setup: noKeyStore });
  await pressedWhileLocked(made);
  await restart(made);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the login went with the worker's memory");
});

test("the browser was closed after the press: its account is told at the first unlock after", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await restart(made, true);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the login went with the browser's session storage");
});

test("a PIN unlock tells it as a password unlock does", async () => {
  const json = (body: unknown, status: number) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
  const made = await lockedWorld({
    setup: ({ server }) => {
      // The fake server has no refresh route of its own: a refresh is answered with the account's usual pair.
      server.override = (method: string, path: string, body: { refreshToken?: string } | undefined) =>
        method === "POST" && path === "/api/v1/auth/refresh" ? json({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }, 200) : null;
    },
    before: async ({ w }) => assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true, "rig: a PIN is set"),
  });
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  const r = await made.w.popup({ type: "unlockWithPin", pin: PIN });
  assert.equal(r?.ok, true, `rig: the PIN opened the vault: ${JSON.stringify(r)}`);
  await settle(200);
  assert.equal(await toldCount(made), 1, "the open popup is told 1");
});

for (const lands of [true, false]) {
  test(`the tab is closed while its save is on the way: nothing is told meanwhile, and ${lands ? "nothing once it has landed" : "it is told once the server has refused it"}`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const n = made.server.pushes.length;
    const hold = holdSave(made, lands);
    await unlock(made);
    assert.equal(hold.came, true, "rig: the save has reached the server");
    closeTab(made.world, TAB);
    await settle(40);
    assert.equal(await toldCount(made), 0, "it is on its way, so nobody is told that it was lost");
    hold.release();
    await settle(80);
    assert.equal(putsSince(made.server, n).length, lands ? 1 : 0, "rig: what the server took");
    if (lands) await assertNothingTold(made, "it landed");
    else await assertToldUntilDismissed(made, 1, "the server refused it, and its tab is gone");
  });
}

test("the server refuses the save made at the unlock: the page's banner asks again, and nothing is told while it does", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  const from = made.world.tabMessages.length;
  const hold = holdSave(made, false);
  await unlock(made);
  assert.equal(hold.came, true, "rig: the save has reached the server");
  hold.release();
  await settle(80);
  assert.deepEqual(putsSince(made.server, n), [], "rig: the server took nothing");
  assert.deepEqual(shownSince(made.world, from).length, 1, "the page is asked again, once");
  assert.equal(await toldCount(made), 0, "the login is still held, so nothing is told");
  await made.w.page(pressOf((await offerOnPage(made.w, SHOP))!), TAB, SHOP);
  assert.deepEqual(putsSince(made.server, n).map((p) => p.doc.login.password), [PW], "and Save on that banner saves it");
  await assertNothingTold(made, "it landed");
});

// ---- counting ----

test("two Saves pressed in two tabs at once are both counted", async () => {
  const made = await lockedWorld();
  const shop = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const news = await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS);
  await Promise.all([pressKept(made, shop), pressKept(made, news.pending, NEWS_TAB, NEWS)]);
  assert.deepEqual(atRest(made), { [made.acct.userId]: 2 }, "both at rest, as a number for the account");
  closeTab(made.world, TAB);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  await unlock(made);
  await assertToldUntilDismissed(made, 2, "both tabs were closed");
});

test("a second press on the same login does not count it twice", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  await pressKept(made, offer);
  await pressKept(made, offer);
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "one login, counted once");
  const other = await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS);
  await Promise.all([pressKept(made, other.pending, NEWS_TAB, NEWS), pressKept(made, other.pending, NEWS_TAB, NEWS)]);
  assert.deepEqual(atRest(made), { [made.acct.userId]: 2 }, "and once more for a second login, though both its presses came at once");
});

test("the record at rest holds a number and a random mark, nothing of the login", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const rows = [...(made.world.trusted() as Map<string, any>)].filter(([k]) => k.includes(RECORD));
  assert.equal(rows.length, 1, "one record, for the one account");
  assert.deepEqual(Object.keys(rows[0]![1]).sort(), ["count", "tell"], "a number and a mark");
  const text = JSON.stringify(rows);
  for (const secret of [PW, "sam", new URL(SHOP).hostname]) assert.equal(text.includes(secret), false, `it does not hold ${secret === PW ? "the password" : secret}`);
});

test("a login lost after the line was drawn survives its Dismiss, and one Dismiss sent twice counts once", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, TAB);
  passTime(STALE_PRESS);
  await unlock(made); // the second login is still held, and its banner asks again
  const first = await told(made);
  assert.equal(first?.count, 1, "the closed tab's login is told; the one still held is not");
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  await made.w.popup(dismissOf(first!));
  assert.equal(await toldCount(made), 1, "the login lost after the line was drawn is still told");
  await made.w.popup(dismissOf(first!));
  assert.equal(await toldCount(made), 1, "the same Dismiss again takes nothing more off");
  await made.w.popup(dismissOf((await told(made))!));
  await assertNothingTold(made, "both were dismissed");
});

// ---- locks ----

test("an idle lock erases an answered Save whose banner asked again: told once, by its own line, and not in the locked popup's count", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(STALE_PRESS);
  await unlock(made);
  assert.ok(await offerOnPage(made.w, SHOP), "rig: its banner asks again");
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS);
  assert.ok(caught?.pending, "rig: and a login nobody answered is held beside it");
  await made.w.alarm("autolock");
  assert.equal((await made.w.popup({ type: "status", takeLost: true })).capturesLost, 1, "the locked popup's count names the unanswered one only");
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the lock erased the answered one");
});

for (const shown of [true, false]) {
  test(`Lock pressed in the popup ${shown ? "after it showed the unsaved count: the person let that login go, and nothing is told" : "with no unsaved count shown: the erased login is told"}`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    passTime(STALE_PRESS);
    await unlock(made);
    assert.ok(await offerOnPage(made.w, SHOP), "rig: its banner asks again");
    await made.w.popup({ type: "lock", ...(shown ? { unsavedShown: true } : {}) });
    await settle(40);
    await unlock(made);
    if (shown) await assertNothingTold(made, "the person was shown the count and locked");
    else await assertToldUntilDismissed(made, 1, "nobody was shown the count");
  });
}

// ---- logins that can't wait for the unlock ----

test("a login that belongs to no known account: the press says at once it can't be kept, the login is dropped, and the first sign-in saves nothing", async () => {
  const made = await twoAccounts({ signIn: false });
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
  assert.ok(offer, "rig: a banner was drawn");
  assert.equal(await held(made), 1, "rig: the login is held");
  const pressed = await made.w.page(pressOf(offer), TAB, SHOP);
  assert.deepEqual({ ok: pressed?.ok, code: pressed?.code }, { ok: false, code: NOT_KEPT }, "the answer sends nobody to an unlock that can't finish the save");
  assert.equal(await held(made), 0, "the login is dropped at once");
  assert.equal(pendingIn(await made.w.page(PENDING_READ, TAB, SHOP)), null, "and nothing is offered again");
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n), [], "nothing is written at the first sign-in");
  await assertNothingTold(made, "the press itself said it");
});

test("the count can't be kept: the press says at once the login can't be kept, and it is dropped", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes(RECORD);
  const pressed = await made.w.page(pressOf(offer), TAB, SHOP);
  made.world.idbFault = null;
  assert.deepEqual({ ok: pressed?.ok, code: pressed?.code }, { ok: false, code: NOT_KEPT }, "the press is not kept, and says so");
  assert.equal(await held(made), 0, "the login is dropped at once");
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n), [], "nothing is saved at the unlock");
  await assertNothingTold(made, "the press itself said it");
});

test("a lock that lands during a press erases the login: the page is not told that an unlock finishes the save", async () => {
  const made = await twoAccounts();
  await restart(made); // a new worker life has not read the save switch yet, so the first save waits for that read
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(caught?.pending, `rig: a login caught with the vault open: ${JSON.stringify(caught)}`);
  let release: () => void = () => {};
  let waited = false;
  const freed = new Promise<void>((r) => (release = r));
  made.world.idbHold = (db: string, op: string) => {
    if (db !== "andvari-trusted" || op === "put" || waited) return null;
    waited = true;
    return freed;
  };
  const pressing = made.w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(40);
  assert.equal(waited, true, "rig: the press waits for a read");
  made.world.idbHold = null;
  const locking = made.w.popup({ type: "lock" });
  await settle(40);
  release();
  await locking;
  const pressed = await pressing;
  await settle(40);
  assert.equal(pressed?.ok, false, `rig: nothing was saved: ${JSON.stringify(pressed)}`);
  assert.equal(pressed?.code, NOT_KEPT, "the login is gone, so no unlock can finish it");
});

test("a press on a banner whose login is no longer held, while locked: the page is told it can't be kept, not to try again; with the vault open, as before", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  passTime(31 * MIN);
  assert.equal(await offerOnPage(made.w, SHOP), null, "rig: its bound took it at a page load");
  const pressed = await made.w.page(pressOf(offer), TAB, SHOP);
  assert.deepEqual({ ok: pressed?.ok, code: pressed?.code }, { ok: false, code: NOT_KEPT }, "neither another press nor an unlock can save it");
  await unlock(made);
  assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.code, undefined, "with the vault open the answer is the one it was");
  await assertNothingTold(made, "the press itself said it");
});

// ---- forgetting ----

test("forgetting the earlier account on this device, and forgetting the server, each clear the count", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  await pressKept(made, offer);
  const { email, password } = made.acct;
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "rig: counted");
  made.server.accounts.length = 0; // the account deleted, and made again under the same address
  made.server.addAccount({ email, password });
  assert.equal((await made.w.popup({ type: "unlock", email, password })).code, "remade_account");
  assert.deepEqual(await made.w.popup({ type: "forgetEarlierAccount", email }), { ok: true });
  assert.deepEqual(atRest(made), {}, "the earlier account's count goes with it");
  assert.equal(await held(made), 0, "and so does the login");
  assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.code, NOT_KEPT, "a press on its banner is told so");
  assert.deepEqual(atRest(made), {}, "and counts nothing for the forgotten account");

  const other = await lockedWorld();
  await pressedWhileLocked(other);
  assert.deepEqual(atRest(other), { [other.acct.userId]: 1 }, "rig: counted");
  assert.deepEqual(await other.w.popup({ type: "forgetServer" }), { ok: true });
  assert.deepEqual(atRest(other), {}, "and the server's accounts' counts go with the server");
});

// ---- controls: what must stay as it is ----

test("control: logins nobody pressed Save on are dropped by the bound with nothing counted and nothing told", async () => {
  const made = await lockedWorld();
  await captureWhileLocked(made.w, SHOP, "sam", PW);
  await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS);
  passTime(31 * MIN);
  assert.equal(pendingIn(await made.w.page(PENDING_READ, NEWS_TAB, NEWS)), null, "rig: the page load drops the second one");
  const from = made.world.tabMessages.length;
  await unlock(made);
  assert.deepEqual(shownSince(made.world, from), [], "nothing is offered on the shop's tab");
  await assertNothingTold(made, "nobody pressed Save");
});

test("control: Save pressed at 5 minutes and the vault opened at 10: written once, said on the page, nothing told", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  passTime(5 * MIN);
  await pressKept(made, offer);
  const n = made.server.pushes.length;
  const from = made.world.tabMessages.length;
  passTime(5 * MIN);
  await unlock(made);
  const sent = putsSince(made.server, n);
  assert.deepEqual(sent.map((p) => [p.vaultId, p.doc.login.username, p.doc.login.password]), [[made.acct.personalVaultId, "sam", PW]], "one login, in the personal vault");
  assert.equal(toastsSince(made.world, from).length, 1, "one saved toast");
  await assertNothingTold(made, "the Save landed");
});

test("control: the browser stops the worker and starts it again between the press and the unlock: the Save still lands, and nothing is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await restart(made);
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n).map((p) => p.doc.login.password), [PW], "it is saved by the unlock");
  await assertNothingTold(made, "it landed");
});

test("the same login caught again before the unlock (the site asked to sign in again): the pressed Save still lands", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(3 * MIN);
  await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
  const n = made.server.pushes.length;
  passTime(3 * MIN);
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n).map((p) => p.doc.login.password), [PW], "it is saved by the unlock, with no second press");
  await assertNothingTold(made, "the Save landed");
});

test("control: the same login caught again is held from the newer sign-in, as today: still offered 35 minutes after the first", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  passTime(20 * MIN);
  await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
  passTime(15 * MIN);
  await unlock(made);
  assert.ok(await offerOnPage(made.w, SHOP), "it is offered: 15 minutes have passed since the newer sign-in");
  assert.equal(await toldCount(made), 0, "and it is still held, so nothing is told");
});

for (const [what, settleIt] of [
  ["Not now on the banner that asked again", async (made: any) => void (await made.w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, SHOP))],
  ["Save on the banner that asked again", async (made: any) => void (await made.w.page(pressOf((await offerOnPage(made.w, SHOP))!), TAB, SHOP))],
] as const) {
  test(`control: ${what} settles it: nothing is told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    passTime(STALE_PRESS);
    await unlock(made);
    assert.ok(await offerOnPage(made.w, SHOP), "rig: the banner asks again");
    await settleIt(made);
    await settle(80);
    await assertNothingTold(made, "the person answered it");
  });
}

for (const [when, wait] of [["while the press still counts", 1 * MIN], ["after the press stopped counting", STALE_PRESS]] as const) {
  test(`control: the vault already holds that login at the unlock (saved on another device), ${when}: nothing is written or told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    made.acct.addItem(made.acct.personalVaultId, { type: "login", name: "shop", login: { username: "sam", password: PW, uris: [SHOP] } });
    const n = made.server.pushes.length;
    passTime(wait);
    await unlock(made);
    assert.deepEqual(putsSince(made.server, n), [], "nothing is written: the vault holds it");
    await assertNothingTold(made, "the login is in the vault");
  });
}

test("control: a page's own status read never carries the number", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, NEWS_TAB);
  passTime(31 * MIN);
  await unlock(made);
  const fromPage = await made.w.page({ type: "status", takeLost: true }, TAB, SHOP);
  assert.equal(fromPage?.heldSavesLost ?? null, null, `a page is given no number: ${JSON.stringify(fromPage)}`);
});
