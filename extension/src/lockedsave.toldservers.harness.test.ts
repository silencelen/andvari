// node --test. A Save pressed while locked, and another server: the one the person changed to, the one they forgot, the
// address their server moved to. While andvari is locked, a login caught at one server is offered and counted there and
// nowhere else; it goes along when the person follows its server's move. Only that server's vault settles its Save.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { captureWhileLocked, offerOnPage, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import {
  assertNothingTold,
  assertToldUntilDismissed,
  atRest,
  chooseServer,
  closeTab,
  followMove,
  held,
  holdCount,
  holdSave,
  keepsItems,
  lockAgain,
  lockedWorld,
  MIN,
  MOVED,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  NOT_KEPT,
  otherServer,
  OTHER,
  pressedWhileLocked,
  pressKept,
  PW,
  refuseTabsWrite,
  restart,
  serverMoves,
  STALE_PRESS,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

/** What the page is answered when Save is pressed on the banner [offer] drew. */
const press = async (made: any, offer: any, tab = TAB, origin = SHOP): Promise<string | undefined> => (await made.w.page(pressOf(offer), tab, origin))?.code;
/** Every name in the worker's store that holds [text]. */
const namesWith = (made: any, text: string): string[] => [...(made.world.trusted() as Map<string, unknown>).keys()].filter((k) => k.includes(text));

test("another server chosen while locked: a login caught before is not offered there, a press on its old banner is told that it can't be kept, and nothing is counted", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const other = otherServer(made);
  await chooseServer(made, OTHER);
  passTime(11 * MIN);
  assert.equal(await offerOnPage(made.w, SHOP), null, "it isn't offered while this server is in force");
  assert.equal(await press(made, offer), NOT_KEPT, "so no unlock here finishes it");
  assert.deepEqual(atRest(made), {}, "and no count waits for an account that isn't here");
  const n = other.server.pushes.length;
  await unlock(made, other.acct);
  assert.deepEqual(putsSince(other.server, n), [], "nothing is written there");
  await assertNothingTold(made, "the press itself said it");
});

test("back at its own server in time, the login is offered again, and a Save pressed then lands", async () => {
  const made = await lockedWorld();
  await captureWhileLocked(made.w, SHOP, "sam", PW);
  otherServer(made);
  await chooseServer(made, OTHER);
  await chooseServer(made, made.server.origin);
  passTime(11 * MIN);
  const again = await offerOnPage(made.w, SHOP);
  assert.ok(again, "its own server's account can save it");
  await pressKept(made, again);
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => p.doc.login.password), [PW], "saved once");
  await assertNothingTold(made, "it landed");
});

test("a Save pressed at one server, then another server's account opened: that account is told nothing, and the login's own account is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const other = otherServer(made);
  await chooseServer(made, OTHER);
  await unlock(made, other.acct);
  assert.equal(await toldCount(made), 0, "the account of the other server is told nothing");
  await lockAgain(made);
  await chooseServer(made, made.server.origin);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "another server's unlock dropped it");
});

test("'Forget this server' while locked: the caught login goes, as its question says; no page load and no press brings it back, and nothing names the account again", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  assert.deepEqual(await made.w.popup({ type: "forgetServer" }), { ok: true });
  assert.equal(await held(made), 0, "it is lost, as the question said");
  passTime(11 * MIN);
  assert.equal(await offerOnPage(made.w, SHOP), null);
  assert.equal(await press(made, offer), NOT_KEPT);
  assert.deepEqual(namesWith(made, made.acct.userId), [], "the forgotten account is named nowhere at rest");
});

for (const pressedFirst of [true, false]) {
  test(`${pressedFirst ? "" : "control: "}the server moved and the person followed it while locked: a Save pressed ${pressedFirst ? "before" : "after"} the move lands at the new address, and nothing is told`, async () => {
    const made = await lockedWorld();
    const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    if (pressedFirst) await pressKept(made, offer);
    await followMove(made);
    if (!pressedFirst) await pressKept(made, offer);
    await restart(made); // what is held is sealed for the new address, so a stopped worker finds it there
    const n = made.server.pushes.length;
    await unlock(made);
    assert.equal(putsSince(made.server, n).length, 1, "it is the same server, and the login lands there");
    await assertNothingTold(made, "it landed");
  });
}

for (const locked of [false, true]) {
  test(`the save is on the way ${locked ? "when andvari locks, and" : "while"} the person follows the server's move: it lands, and nothing is told at the new address`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const n = made.server.pushes.length;
    const hold = holdSave(made, true);
    await unlock(made);
    assert.equal(hold.came, true, "rig: on the way");
    if (locked) await lockAgain(made);
    await followMove(made);
    hold.release();
    await settle(200);
    assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
    await unlock(made);
    await assertNothingTold(made, "the vault holds it");
  });
}

test("the server's new address typed by hand instead: the same account opens there, so the login is saved, and nothing is told there", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  serverMoves(made);
  await chooseServer(made, MOVED);
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => p.doc.login.password), [PW], "saved once");
  assert.equal(await toldCount(made), 0);
});

test("the new address typed by hand, and a login that only the toolbar can save: the popup of the vault opened there offers it, a page load too, and it is saved", async () => {
  const made = await lockedWorld();
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW, toolbarOnly: true }, TAB, SHOP);
  assert.ok(caught?.pending, "rig: held for the toolbar");
  serverMoves(made);
  await chooseServer(made, MOVED);
  await unlock(made);
  assert.ok(await offerOnPage(made.w, SHOP), "the page's own read");
  const shown = (await made.w.popup({ type: "pendingSave" }))?.pending;
  assert.ok(shown, "the popup");
  const n = made.server.pushes.length;
  assert.equal((await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: shown.offerSeq }))?.ok, true);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => p.doc.login.password), [PW]);
});

test("a Save pressed at the old address, the new one typed by hand and opened too late for the unlock to finish it: offered again there, and once an idle lock deletes it the locked popup says so", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  serverMoves(made);
  await chooseServer(made, MOVED);
  passTime(11 * MIN);
  await unlock(made);
  assert.ok(await offerOnPage(made.w, SHOP), "offered at a page load, as any login that is held");
  passTime(61 * MIN);
  await made.w.alarm("autolock");
  await settle(80);
  const locked = await made.w.popup({ type: "status", takeLost: true });
  assert.deepEqual([locked?.unlocked, locked?.capturesLost], [false, 1], "its count is at the old address, which can't be opened any more");
});

test("a copy of the server, with the same account, opened after the press: the login is saved there, and the account at the login's own server, whose vault lacks it, is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const copy = otherServer(made).server;
  const there = copy.addAccount({ email: made.acct.email, password: made.acct.password });
  there.userId = made.acct.userId;
  await chooseServer(made, OTHER);
  const n = copy.pushes.length;
  await unlock(made, there);
  assert.deepEqual(putsSince(copy, n).map((p: any) => p.doc.login.password), [PW], "rig: saved in the copy");
  assert.equal(await toldCount(made), 0, "nothing is told there: that vault holds it");
  await lockAgain(made);
  await chooseServer(made, made.server.origin);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "this vault doesn't hold it");
});

test("the login is on its way to a copy of its server when it is pressed again at its own: what lands in the copy isn't taken for its own server's, it is saved there too, and nothing is told", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  const copy = otherServer(made).server;
  const there = copy.addAccount({ email: made.acct.email, password: made.acct.password });
  there.userId = made.acct.userId;
  await chooseServer(made, OTHER);
  const hold = holdSave({ server: copy }, true);
  await unlock(made, there);
  assert.equal(hold.came, true, "rig: on its way to the copy");
  await lockAgain(made);
  await chooseServer(made, made.server.origin);
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  await unlock(made);
  hold.release();
  await settle(300);
  const offer = await offerOnPage(made.w, SHOP);
  if (offer !== null) assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => p.doc.login.password), [PW], "its own server's vault holds it now");
  await assertNothingTold(made, "both vaults hold it");
});

for (const slow of [false, true]) {
  test(`'Forget this server' while the count of a login that landed is ${slow ? "being written, slowly" : "still to be written"}: the forgotten account is named nowhere at rest`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
    closeTab(made.world, NEWS_TAB);
    await settle(40);
    passTime(STALE_PRESS);
    await unlock(made);
    const again = await offerOnPage(made.w, SHOP);
    const writes = refuseTabsWrite();
    assert.equal((await made.w.page(pressOf(again), TAB, SHOP))?.ok, true, "rig: one of the two is saved");
    await settle(80);
    writes.release();
    assert.deepEqual(atRest(made), { [made.acct.userId]: 2 }, "rig: its count waits for the tab record");
    const count = slow ? holdCount(made) : null;
    const forgetting = made.w.popup({ type: "forgetServer" });
    await settle(200);
    if (count !== null) assert.equal(count.hit(), true, "rig: being written");
    count?.release();
    assert.deepEqual(await forgetting, { ok: true });
    await settle(200);
    assert.deepEqual(namesWith(made, made.acct.userId), []);
  });
}

for (const pressed of [false, true]) {
  test(`another server chosen while locked, and the worker stopped there: back at its own server the login ${pressed ? "whose Save was pressed" : "nobody pressed Save on"} is offered again`, async () => {
    const made = await lockedWorld();
    const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    if (pressed) await pressKept(made, offer);
    otherServer(made);
    await chooseServer(made, OTHER);
    await restart(made);
    assert.equal(await held(made), 1, "still held");
    await chooseServer(made, made.server.origin);
    passTime(11 * MIN);
    const again = await offerOnPage(made.w, SHOP);
    assert.ok(again, "offered again");
    await pressKept(made, again);
    const n = made.server.pushes.length;
    await unlock(made);
    assert.equal(putsSince(made.server, n).length, 1);
    await assertNothingTold(made, "it landed");
  });
}

/** The first save hangs, its server is forgotten and chosen again, and the same account signs in there; then a lock. */
async function forgottenWhileSaving(lands: boolean): Promise<{ made: any; first: { release: () => void } }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  const first = holdSave(made, lands);
  await unlock(made);
  assert.equal(first.came, true, "rig: the first save is on the way");
  await lockAgain(made);
  assert.deepEqual(await made.w.popup({ type: "forgetServer" }), { ok: true });
  await settle(100);
  assert.deepEqual(atRest(made), {}, "rig: the count went with the server");
  await chooseServer(made, made.server.origin);
  await unlock(made);
  await lockAgain(made);
  return { made, first };
}

test("a login's save hangs while its server is forgotten and chosen again: Save pressed on that login once more while locked is counted by itself, and told once it is lost", async () => {
  const { made, first } = await forgottenWhileSaving(false);
  await pressedWhileLocked(made);
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "the page was promised it");
  closeTab(made.world, TAB);
  await settle(60);
  first.release();
  await settle(200);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "no vault holds it");
});

for (const how of ["lands", "is refused, and that login is pressed again and saved"] as const) {
  test(`a login's save hangs while its server is forgotten and chosen again, another login is pressed and lost, and the first save ${how}: the other one is still told`, async () => {
    const { made, first } = await forgottenWhileSaving(how === "lands");
    await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
    if (how !== "lands") await pressedWhileLocked(made);
    closeTab(made.world, NEWS_TAB);
    await settle(60);
    first.release();
    await settle(200);
    await unlock(made);
    await settle(200);
    assert.equal(await toldCount(made), 1);
  });
}

test("the save lands after the person connected to another server: it is settled at its own, and back there nothing is told", async () => {
  const made = await lockedWorld();
  otherServer(made);
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  const hold = holdSave(made, true);
  await unlock(made);
  assert.equal(hold.came, true, "rig: the save is on the way");
  await chooseServer(made, OTHER);
  hold.release();
  await settle(120);
  assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
  await chooseServer(made, made.server.origin);
  await unlock(made);
  await assertNothingTold(made, "it landed");
});

test("this browser's data for the server is removed after the press: the login is still held, so it is still counted, and told when it is lost", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  assert.deepEqual(await made.w.popup({ type: "purgeServerData", origin: made.server.origin }), { ok: true });
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "the count stays with the login it counts");
  closeTab(made.world, TAB);
  await settle(40);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "its tab was closed after the data was removed");
});

test("control: this browser's data for the server is removed after the press, and the vault opened in time: the Save lands, and nothing is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const n = made.server.pushes.length;
  assert.deepEqual(await made.w.popup({ type: "purgeServerData", origin: made.server.origin }), { ok: true });
  await unlock(made);
  assert.equal(putsSince(made.server, n).length, 1, "the login was still held, and is saved once");
  await assertNothingTold(made, "it landed");
});
