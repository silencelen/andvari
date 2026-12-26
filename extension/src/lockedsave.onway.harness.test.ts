// node --test. Saves that are still on the way when something else happens: andvari locks, the person signs in on the site
// again, another account opens, the tab is closed, the browser refuses a write. The rule is the one of
// lockedsave.told.harness.test.ts: a login whose Save was pressed lands once, or its account is told once; and nobody is
// told that a login wasn't saved which a vault holds. The stand-in server keeps what it is sent, as a real one does.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { captureWhileLocked, offerOnPage, offersSince, putsSince, SHOP, TAB, toastsSince, twoAccounts } from "./testing/lockedsavekit.ts";
import {
  assertNothingTold,
  assertToldUntilDismissed,
  atRest,
  closeTab,
  held,
  holdCount,
  holdSave,
  holdSaveOnItsWay,
  holdVaultAnswer,
  holdVaultRead,
  keepsItems,
  lockAgain,
  lockedWorld,
  loseAnswer,
  MIN,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  NOT_KEPT,
  pressKept,
  pressedWhileLocked,
  PW,
  RECORD,
  refuseTabsWrite,
  restart,
  STALE_PRESS,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

const SECOND = "Alice-second-pw-9";
/** What the page is answered when Save is pressed on the banner [offer] drew. */
const press = async (made: any, offer: any, tab = TAB, origin = SHOP): Promise<string | undefined> => (await made.w.page(pressOf(offer), tab, origin))?.code;
/** The logins sent to the server since [n], as [user name, password]. */
const sent = (made: any, n: number): string[][] => putsSince(made.server, n).map((p: any) => [p.doc.login.username, p.doc.login.password]);
/** A Save pressed while locked, the vault opened, and that save not answered yet; then locked again. */
async function firstOnTheWay(hold: (made: any) => { came: boolean; release: () => void }): Promise<{ made: any; n: number; first: { release: () => void } }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  const first = hold(made);
  await unlock(made);
  assert.equal(first.came, true, "rig: the first save is on the way");
  await lockAgain(made);
  return { made, n, first };
}
async function secondPressed(made: any, username: string, password: string): Promise<any> {
  const caught = await made.w.page({ type: "capturedCredential", username, password }, TAB, SHOP);
  assert.ok(caught?.pending, `rig: a banner for the second login: ${JSON.stringify(caught)}`);
  await pressKept(made, caught.pending);
  return caught.pending;
}

// ---- a second Save in the same tab, while the first one is on the way ----

test("another login of that site pressed meanwhile: the unlock saves it too, right after the first", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSave(m, true));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  assert.deepEqual(sent(made, n), [["sam", PW]], "rig: it waits for the first");
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW], ["kim", SECOND]], "both are saved, with no page load and no second press");
  await assertNothingTold(made, "both landed");
});

test("the same user name pressed meanwhile with another password: nothing is written over the first by itself, and the page is offered the update", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "sam", SECOND);
  const from = made.world.tabMessages.length;
  await unlock(made);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]], "one login saved");
  const offer = offersSince(made.world, from).at(-1);
  assert.ok(offer?.updatesItemId, "the second password is that login's Update now, and only a press writes it");
  assert.equal(await toldCount(made), 0, "it is held, so it isn't told as lost");
  assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true);
  await settle(80);
  assert.equal(made.acct.items.length, 1, "still one item in the vault");
  await assertNothingTold(made, "both were saved");
});

test("the same login pressed again meanwhile: one item in the vault, and nothing told", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "sam", PW);
  await unlock(made);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
  assert.equal(await held(made), 0, "nothing is left on offer");
  await assertNothingTold(made, "the vault holds it");
});

test("the same login pressed again meanwhile, and Save pressed on its banner once more after the first landed: one item in the vault, and the popup offers nothing", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  const offer = await secondPressed(made, "sam", PW);
  await unlock(made);
  first.release();
  await settle(60);
  assert.equal((await made.w.popup({ type: "pendingSave" }))?.pending ?? null, null, "the vault holds it");
  await press(made, offer);
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
  assert.equal(made.acct.items.length, 1);
  await assertNothingTold(made, "the vault holds it");
});

for (const by of ["page", "popup"] as const) {
  test(`the same user name with another password, and Save pressed on it once more in the ${by} while the vault is read after the first landed: one item in the vault`, async () => {
    const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
    await secondPressed(made, "sam", SECOND);
    await unlock(made);
    const read = holdVaultRead(made);
    first.release();
    await settle(120);
    assert.equal(read.asked, true, "rig: the vault is being read");
    const offer = by === "page" ? await offerOnPage(made.w, SHOP) : (await made.w.popup({ type: "pendingSave" }))?.pending;
    assert.ok(offer, "rig: it stands on offer meanwhile");
    if (by === "page") await press(made, offer);
    else await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: offer.offerSeq });
    await settle(60);
    read.release();
    await settle(300);
    assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
    assert.equal(made.acct.items.length, 1);
    assert.equal(await held(made), 1, "the second one is still held");
    assert.ok((await made.w.popup({ type: "pendingSave" }))?.pending?.updatesItemId, "and offered as an update of the first");
    assert.equal(await toldCount(made), 0, "so nothing is told");
  });
}

test("control: a lock while the vault is read after the first landed, another login pressed then, and the vault opened before that read ends: it is saved too", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  const read = holdVaultRead(made);
  first.release();
  await settle(120);
  assert.equal(read.asked, true, "rig: the vault is being read");
  await lockAgain(made);
  await secondPressed(made, "lee", "Alice-third-pw-5");
  await unlock(made);
  read.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW], ["lee", "Alice-third-pw-5"]], "saved with no page load and no second press");
  await assertToldUntilDismissed(made, 1, "the lock took the second one");
});

for (const same of [true, false]) {
  test(`the first save reaches the server and its answer is lost, and ${same ? "the same login" : "another one"} was pressed meanwhile: the vault holds the first, so ${same ? "it isn't sent a second time" : "the other is saved too"}, the page is asked nothing, and nobody is told that the first wasn't saved`, async () => {
    const { made, n, first } = await firstOnTheWay((m) => loseAnswer(m));
    await secondPressed(made, same ? "sam" : "kim", same ? PW : SECOND);
    await unlock(made);
    const from = made.world.tabMessages.length;
    first.release();
    await settle(300);
    assert.deepEqual(sent(made, n), same ? [["sam", PW]] : [["sam", PW], ["kim", SECOND]]);
    assert.equal(made.acct.items.length, same ? 1 : 2);
    assert.equal(await held(made), 0, "nothing is left on offer");
    assert.deepEqual(offersSince(made.world, from), [], "and no banner names a login that is no longer held");
    await assertNothingTold(made, "the vault holds what was pressed");
  });
}

test("the server refuses the first save, and the same login was pressed again meanwhile: it is saved, and nobody is told that it wasn't", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSave(m, false));
  await secondPressed(made, "sam", PW);
  await unlock(made);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]], "the second press landed");
  await assertNothingTold(made, "it is one login, and the vault holds it");
});

for (const lands of [true, false]) {
  test(`the site sends the same login again meanwhile, and nobody presses Save a second time: the first press stands for it, so ${lands ? "the page isn't asked about a login that the vault holds" : "it is saved although the server refused the first save"}`, async () => {
    const { made, n, first } = await firstOnTheWay((m) => (lands ? holdSaveOnItsWay(m) : holdSave(m, false)));
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(again?.pending, "rig: caught again while locked");
    const from = made.world.tabMessages.length;
    await unlock(made);
    first.release();
    await settle(300);
    assert.deepEqual(sent(made, n), [["sam", PW]], "saved once");
    assert.equal(made.acct.items.length, 1);
    assert.deepEqual(offersSince(made.world, from), [], "the page isn't asked");
    assert.equal(await held(made), 0, "nothing is left on offer");
    await assertNothingTold(made, "the vault holds it");
  });
}

test("the vault can't be read once the first save has landed: the second login is not written by itself, and the page is asked again", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  const from = made.world.tabMessages.length;
  let refused = 0;
  made.server.override = (method: string, path: string) => (method === "GET" && path.startsWith("/api/v1/sync") ? (refused++, new Response("", { status: 503 })) : null);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]], "no save without knowing the vault");
  assert.ok(refused > 0, "rig: the vault was asked for, in vain");
  const offer = offersSince(made.world, from).at(-1);
  assert.ok(offer, "the page is asked");
  made.server.override = null;
  assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true);
  await settle(80);
  await assertNothingTold(made, "both landed");
});

test("the same login pressed meanwhile, and the vault can't be read once the first landed: it isn't saved twice, the page is asked nothing, and nothing is told", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "sam", PW);
  await unlock(made);
  const from = made.world.tabMessages.length;
  made.server.override = (method: string, path: string) => (method === "GET" && path.startsWith("/api/v1/sync") ? new Response("", { status: 503 }) : null);
  first.release();
  await settle(300);
  assert.deepEqual(offersSince(made.world, from), [], "the first one landed, so the vault holds this login");
  assert.equal(await held(made), 0, "nothing is left on offer");
  made.server.override = null;
  assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
  await assertNothingTold(made, "the vault holds it");
});

test("the vault's read once the first landed is never answered: after a few seconds the page is asked about the login that waits, and a press saves it; so is a login caught there later", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  const read = holdVaultRead(made);
  const from = made.world.tabMessages.length;
  first.release();
  await settle(120);
  assert.equal(read.asked, true, "rig: the vault is being read");
  await settle(5_100);
  const offer = offersSince(made.world, from).at(-1);
  assert.equal(offer?.username, "kim", "the page is asked");
  assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true, "and the press saves it");
  const later = await made.w.page({ type: "capturedCredential", username: "lee", password: "Alice-third-pw-5" }, TAB, SHOP);
  assert.equal((await made.w.page(pressOf(later.pending), TAB, SHOP))?.ok, true, "as any login of that tab");
  read.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW], ["kim", SECOND], ["lee", "Alice-third-pw-5"]], "each one once");
  await assertNothingTold(made, "all landed");
});

for (const by of ["the unlock", "the page's press"] as const) {
  test(`${by} is saving a login, a lock comes, the site sends it again, and the first save lands after the next unlock has read the vault but before that vault is open: one item, and the page isn't asked`, async () => {
    const made = by === "the unlock" ? await lockedWorld() : await twoAccounts();
    keepsItems(made.server, made.acct);
    const n = made.server.pushes.length;
    const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    if (by === "the unlock") await pressKept(made, caught.pending);
    const first = holdSaveOnItsWay(made);
    const saving = by === "the unlock" ? unlock(made) : made.w.page(pressOf(caught.pending), TAB, SHOP);
    await settle(by === "the unlock" ? 300 : 40);
    assert.equal(first.came, true, "rig: the first save is on the way");
    await lockAgain(made);
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(again?.pending, "rig: caught again while locked");
    if (by !== "the unlock") await pressKept(made, again.pending);
    const read = holdVaultAnswer(made);
    const from = made.world.tabMessages.length;
    const opening = unlock(made);
    for (let i = 0; i < 100 && !read.asked; i++) await settle(20);
    assert.equal(read.asked, true, "rig: the unlock has read the vault");
    first.release();
    await saving;
    await settle(100);
    read.release();
    await opening;
    await settle(200);
    assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
    assert.equal(made.acct.items.length, 1);
    assert.deepEqual(offersSince(made.world, from), [], "nothing to ask");
    await assertNothingTold(made, "the vault holds it");
  });
}

test("the press is older than ten minutes at the next unlock, and the first save is still on the way: the page is asked, that save lands, and nothing is left on offer", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(again?.pending, "rig: caught again while locked");
  passTime(11 * MIN);
  const from = made.world.tabMessages.length;
  await unlock(made);
  const asked = offersSince(made.world, from).at(-1) ?? (await offerOnPage(made.w, SHOP));
  assert.ok(asked, "rig: the page is asked");
  first.release();
  await settle(200);
  assert.equal(await held(made), 0, "nothing of it is left to save");
  assert.equal(toastsSince(made.world, from).length, 1, "the page hears that it is saved");
  await press(made, asked);
  await settle(100);
  assert.deepEqual(sent(made, n), [["sam", PW]], "sent once");
});

test("the vault's answer is slower than the page is kept waiting: the login saved meanwhile stays known, and the site can send it again without a second item", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSaveOnItsWay(m));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  const read = holdVaultAnswer(made);
  const from = made.world.tabMessages.length;
  first.release();
  await settle(5_300);
  assert.equal(read.asked, true, "rig: the vault is being read");
  const asked = offersSince(made.world, from).at(-1);
  assert.equal(asked?.username, "kim", "rig: the page is asked meanwhile");
  assert.equal((await made.w.page(pressOf(asked), TAB, SHOP))?.ok, true, "rig: saved");
  read.release();
  await settle(400);
  const again = await made.w.page({ type: "capturedCredential", username: "kim", password: SECOND }, TAB, SHOP);
  assert.equal(again?.pending, undefined, "the vault holds it, so the page isn't asked");
  assert.deepEqual(sent(made, n), [["sam", PW], ["kim", SECOND]]);
  assert.equal(made.acct.items.length, 2);
});

for (const drawnAgain of [false, true]) {
  test(`Not now on the first login's banner${drawnAgain ? ", drawn again by a page load," : ""} after a lock, the site sends that login again, and the server refuses the first save: nothing is saved without a press, and the page is asked`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    const n = made.server.pushes.length;
    const first = holdSave(made, false);
    await unlock(made);
    if (drawnAgain) await offerOnPage(made.w, SHOP);
    await lockAgain(made);
    await made.w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, SHOP);
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(again?.pending, "rig: caught again while locked");
    first.release();
    await settle(200);
    const from = made.world.tabMessages.length;
    await unlock(made);
    await settle(200);
    assert.deepEqual(sent(made, n), [], "nobody pressed Save after that Not now");
    assert.ok(offersSince(made.world, from).length > 0, "so the page is asked");
    assert.equal(await held(made), 1, "and the login still waits");
  });
}

// Would catch: a frame of another site in the tab taking back the press on a login that the tab's own page caught.
test("Not now from a frame that neither caught the login nor is the tab's page, while its first save is on the way after a lock: the press still stands for the same login caught again, and the unlock saves it", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  const first = holdSave(made, false);
  await unlock(made);
  assert.equal(first.came, true, "rig: the first save is on the way");
  await lockAgain(made);
  await made.w.page({ type: "resolvePendingSave", action: "dismiss" }, TAB, "https://frame.example", 7);
  const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(again?.pending, "rig: caught again while locked");
  first.release();
  await settle(200);
  await unlock(made);
  await settle(200);
  assert.deepEqual(sent(made, n), [["sam", PW]], "saved with no second press");
  await assertNothingTold(made, "it landed");
});

test("Save pressed with the vault open, a lock, and the server refuses the whole request: the page is told that the login wasn't saved, never to try again", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const hold = holdSave(made, false);
  const saving = made.w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(40);
  assert.equal(hold.came, true, "rig: on the way");
  await lockAgain(made);
  hold.release();
  assert.equal((await saving)?.code, NOT_KEPT, "the lock took the login, so no second press can save it");
});

test("the server refuses the first save, and no other login waits in its tab: the page isn't asked about a login that is no longer held, and its account is told", async () => {
  const { made, first } = await firstOnTheWay((m) => holdSave(m, false));
  await unlock(made);
  const from = made.world.tabMessages.length;
  first.release();
  await settle(300);
  assert.equal(await held(made), 0, "rig: the lock took it from its tab");
  assert.deepEqual(offersSince(made.world, from), [], "no press could save it");
  await assertToldUntilDismissed(made, 1, "it was refused");
});

test("the server refuses the first save: its login is told, and the second is saved", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSave(m, false));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["kim", SECOND]], "the second landed");
  await assertToldUntilDismissed(made, 1, "the first was refused, and a lock had taken it from its tab");
});

test("another account is opened before the first save ends: nothing of the second login reaches it, and its own account is told", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSave(m, true));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  await lockAgain(made);
  await unlock(made, made.bob);
  first.release();
  await settle(300);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => [p.owner === made.acct.userId, p.doc.login.password]), [[true, PW]], "only the first, in its own account");
  assert.equal(await toldCount(made), 0, "the other account is told nothing");
  await lockAgain(made);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "the second went with the lock");
});

test("the tab is closed before the first save ends: the second login is told", async () => {
  const { made, n, first } = await firstOnTheWay((m) => holdSave(m, true));
  await secondPressed(made, "kim", SECOND);
  await unlock(made);
  closeTab(made.world, TAB);
  await settle(40);
  first.release();
  await settle(300);
  assert.deepEqual(sent(made, n), [["sam", PW]]);
  await assertToldUntilDismissed(made, 1, "it went with its tab");
});

// ---- what a banner that still stands is answered ----

test("saved from the popup, and locked while that save is on the way: the page's banner isn't told that the login wasn't saved, before it lands or after", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const shown = await made.w.popup({ type: "pendingSave" });
  const hold = holdSave(made, true);
  const saving = made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: shown?.pending?.offerSeq });
  await settle(40);
  assert.equal(hold.came, true, "rig: on the way");
  await lockAgain(made);
  assert.notEqual(await press(made, caught.pending), NOT_KEPT, "on the way");
  hold.release();
  await saving;
  await settle(100);
  assert.notEqual(await press(made, caught.pending), NOT_KEPT, "landed");
});

for (const landed of [false, true]) {
  test(`a newer login caught while the page's own save is on the way, then a lock${landed ? ", and that save lands after it" : ""}: the newer banner is told that its login wasn't saved, and the older one isn't`, async () => {
    const made = await twoAccounts();
    const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    const hold = holdSave(made, true);
    const saving = made.w.page(pressOf(caught.pending), TAB, SHOP);
    await settle(40);
    const newer = await made.w.page({ type: "capturedCredential", username: "kim", password: SECOND }, TAB, SHOP);
    assert.ok(newer?.pending, "rig: a banner for the newer one");
    await lockAgain(made);
    if (landed) {
      hold.release();
      await saving;
      await settle(60);
    }
    assert.equal(await press(made, newer.pending), NOT_KEPT, "no vault holds it, and no second press can save it");
    assert.notEqual(await press(made, caught.pending), NOT_KEPT, landed ? "a vault holds this one" : "this one is on its way");
    hold.release();
    await saving;
  });
}

test("a newer login caught while the page's own save is on the way, and a lock once that save has landed: the newer banner is told that its login wasn't saved", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const hold = holdSave(made, true);
  const saving = made.w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(40);
  const newer = await made.w.page({ type: "capturedCredential", username: "kim", password: SECOND }, TAB, SHOP);
  assert.ok(newer?.pending, "rig: a banner for the newer one");
  hold.release();
  await saving;
  await settle(60);
  await lockAgain(made);
  assert.equal(await press(made, newer.pending), NOT_KEPT, "no vault holds it");
});

for (const by of ["the page's press", "the popup's press", "the unlock"] as const) {
  test(`the site sends the same login again while ${by} is saving it, then a lock: no banner of that login says that it wasn't saved, before it lands or after`, async () => {
    const made = by === "the unlock" ? await lockedWorld() : await twoAccounts();
    keepsItems(made.server, made.acct);
    const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    if (by === "the unlock") await pressKept(made, caught.pending);
    const hold = holdSave(made, true);
    const saving =
      by === "the unlock" ? unlock(made) : by === "the page's press" ? made.w.page(pressOf(caught.pending), TAB, SHOP) : made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq });
    await settle(by === "the unlock" ? 300 : 40);
    assert.equal(hold.came, true, "rig: on the way");
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    await lockAgain(made);
    const banners = [caught.pending, again?.pending].filter((offer) => offer !== undefined);
    for (const offer of banners) assert.notEqual(await press(made, offer), NOT_KEPT, "on the way");
    hold.release();
    await saving;
    await settle(100);
    for (const offer of banners) assert.notEqual(await press(made, offer), NOT_KEPT, "landed");
    assert.equal(again?.pending, undefined, "the site sent nothing new, so the page isn't asked a second time");
    await unlock(made);
    assert.equal(made.acct.items.length, 1);
    await assertNothingTold(made, "the vault holds it");
  });
}

test("the site sends the same login again while the popup's press is saving it: once it lands, nothing is left on offer", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const hold = holdSave(made, true);
  const saving = made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq });
  await settle(40);
  await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  hold.release();
  assert.equal((await saving)?.ok, true, "rig: saved");
  await settle(60);
  assert.equal(await held(made), 0);
});

test("control: the site sends the same login again while the page's press is saving it, and the server refuses that save: it stands on offer, and the next press saves it", async () => {
  const made = await twoAccounts();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const n = made.server.pushes.length;
  const hold = holdSave(made, false);
  const saving = made.w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(40);
  await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  hold.release();
  assert.notEqual((await saving)?.ok, true, "rig: refused");
  const now = await offerOnPage(made.w, SHOP);
  assert.ok(now, "still on offer");
  assert.equal((await made.w.page(pressOf(now), TAB, SHOP))?.ok, true);
  assert.deepEqual(sent(made, n), [["sam", PW]]);
});

test("the same login caught again while its press is being counted, and the vault opened meanwhile: saved once, nothing told", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const count = holdCount(made);
  const pressing = press(made, offer);
  await settle(30);
  await captureWhileLocked(made.w, SHOP, "sam", PW, { mustOffer: false });
  const n = made.server.pushes.length;
  await unlock(made);
  count.release();
  await pressing;
  await settle(80);
  const again = await offerOnPage(made.w, SHOP);
  if (again !== null) await press(made, again);
  await settle(100);
  assert.deepEqual(sent(made, n), [["sam", PW]]);
  await assertNothingTold(made, "the vault holds it");
});

// Would catch: a login that the vault holds said not to be saved, since it went from the tab while its press was counted.
test("Save pressed with the vault open, a lock, the site sends that login again, and the first save lands while the second press is being counted: the page isn't told that the login wasn't saved", async () => {
  const made = await twoAccounts();
  keepsItems(made.server, made.acct);
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  const first = holdSave(made, true);
  const saving = made.w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(40);
  assert.equal(first.came, true, "rig: the first save is on the way");
  await lockAgain(made);
  const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(again?.pending, "rig: a banner for the login sent again");
  const count = holdCount(made);
  const pressing = press(made, again.pending);
  await settle(40);
  assert.equal(count.hit(), true, "rig: that press is being counted");
  first.release();
  await saving;
  await settle(40);
  count.release();
  assert.notEqual(await pressing, NOT_KEPT);
  await unlock(made);
  assert.equal(made.acct.items.length, 1);
  await assertNothingTold(made, "the vault holds it");
});

// ---- a store that refuses, or does not answer ----

/** Two Saves pressed while locked; one is lost with its tab and told, the other is saved while the browser's session storage
 *  refuses the write of the tabs' record: at rest that record still holds the saved login. */
async function savedWhileWritesFail(): Promise<{ made: any; writes: { release: () => void } }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  passTime(STALE_PRESS);
  await unlock(made);
  assert.equal(await toldCount(made), 1, "rig: the closed tab's login is told");
  const again = await offerOnPage(made.w, SHOP);
  const writes = refuseTabsWrite();
  assert.equal((await made.w.page(pressOf(again), TAB, SHOP))?.ok, true, "rig: the other one is saved");
  await settle(80);
  return { made, writes };
}

test("the browser refuses the tab record's write as a save lands, then stops the worker: the other, lost login is still told", async () => {
  const { made, writes } = await savedWhileWritesFail();
  assert.equal(await toldCount(made), 1, "told");
  await restart(made);
  writes.release();
  assert.equal(await toldCount(made), 1, "also by a worker that reads the older record");
  const again = await offerOnPage(made.w, SHOP);
  if (again !== null) await press(made, again);
  await settle(80);
  assert.equal(await toldCount(made), 1, "and once that record's login is answered again");
});

test("the browser refuses that write and takes the next one: the count goes down then", async () => {
  const { made, writes } = await savedWhileWritesFail();
  assert.deepEqual(atRest(made), { [made.acct.userId]: 2 }, "while the older record stands, both are counted");
  writes.release();
  const caught = await made.w.page({ type: "capturedCredential", username: "kim", password: SECOND }, TAB, SHOP); // any change of a tab's record
  assert.ok(caught?.pending, "rig");
  await settle(80);
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "the saved one is settled");
  assert.equal(await toldCount(made), 1);
});

test("the browser refuses that write, then a lock takes the tabs' record away, and the worker stops: only the lost login is told", async () => {
  const { made, writes } = await savedWhileWritesFail();
  writes.release();
  await lockAgain(made);
  await restart(made);
  await unlock(made);
  assert.equal(await toldCount(made), 1, "the saved one isn't");
});

test("the store that keeps the number doesn't answer: the open vault's popup is given its status all the same, after a short wait", async () => {
  const made = await twoAccounts();
  made.world.idbHold = (db: string, _op: string, key: unknown) => (db === "andvari-trusted" && String(key).includes(RECORD) ? new Promise(() => {}) : null);
  const answer = await Promise.race([made.w.popup({ type: "status", takeLost: true }), settle(1500).then(() => "no answer")]);
  made.world.idbHold = null;
  assert.equal(answer?.unlocked, true, "the popup draws the vault; a later opening asks for the number again");
});
