// node --test. A login caught on a page while the vault is locked belongs to the account known when it was caught (the
// account the lock screen or the sign-in form was for), whether or not Save was pressed on its banner, and however long
// ago. Two people can share one browser profile, each with an account: when ANOTHER account opens the vault or signs
// in, it is never offered that capture. Nothing is written to any vault of that account, no banner, offer or toast about
// it is shown to that account, the captured password is gone from the worker and from session storage, and it does not
// come back for the first account later either. A capture made when no account was known at all is dropped at the
// first sign-in, never offered. The same account opening the vault within ten minutes of a Save lands a new login as
// before, once; past ten minutes nothing is written at the unlock. The real background.ts, driven through
// testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { pressOf, updatesLogin } from "./testing/lockedsaveseam.ts";
import {
  answerRefresh,
  APPROVED_TTL_MS,
  captureWhileLocked,
  offerOnPage,
  offersSince,
  placesHolding,
  pressSaveWhileLocked,
  putsSince,
  SHOP,
  shownSince,
  storedAtServer,
  TAB,
  toastsSince,
  twoAccounts,
  unlockAs,
} from "./testing/lockedsavekit.ts";

const PIN = "Tq7#kw2pZ";
/** Alice's password for the shop, typed on the page while her vault was locked. */
const ALICE_PW = "Alice-new-shop-pw-7";

/**
 * After an account the capture does not belong to opened the vault (or, with no account known at the capture, after the
 * first sign-in): nothing of alice's capture was written anywhere, nothing about it is shown, and it is gone from the
 * worker, from storage (only sealed copies were ever allowed) and from a new worker life.
 */
async function assertDroppedFor(made: any, n: number, from: number): Promise<any> {
  const { world, server } = made;
  let w = made.w;
  assert.deepEqual(putsSince(server, n), [], "nothing was sent to any vault");
  assert.deepEqual(shownSince(world, from), [], "no banner, offer or toast was shown about it");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws nothing");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "the worker holds no capture");
  assert.deepEqual(await placesHolding(world, ALICE_PW), [], "the password is in no storage area");
  w = await world.start(); // the browser starts a new worker life: it reads what storage.session kept
  await settle(40);
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "storage.session kept no capture either");
  assert.equal(await offerOnPage(w, SHOP), null);
  return w;
}

test("a Save pressed while alice's vault was locked, and bob opens the vault: dropped, nothing written, nothing shown, and it does not come back for alice", async () => {
  const made = await twoAccounts();
  const { world, server, acct, bob } = made;
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, bob);
  const w = await assertDroppedFor(made, n, from);
  // Bob locks; alice opens the vault within the ten minutes: the dropped save stays dropped.
  await w.popup({ type: "lock" });
  await unlockAs(w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing is written for alice later either");
  assert.deepEqual(toastsSince(world, from), [], "and no saved toast");
});

test("bob's own vault holds a login for that shop under the same username: bob's login is not changed and he is offered no Update", async () => {
  const made = await twoAccounts({ bobHasShop: true });
  const { world, server, bob } = made;
  const bobsRow = storedAtServer(bob, bob.shopId);
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, bob);
  assert.equal(storedAtServer(bob, bob.shopId), bobsRow, "bob's stored login is as it was");
  assert.deepEqual(offersSince(world, from).filter((p: any) => updatesLogin(p) === bob.shopId), [], "no Update of bob's login is offered");
  await assertDroppedFor(made, n, from);
});

test("quick unlock armed for alice, and bob signs in with his password: dropped, nothing written, nothing shown", async () => {
  const made = await twoAccounts({ setup: ({ server }: any) => answerRefresh(server) });
  const { world, server, bob } = made;
  assert.equal((await made.w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
  await made.w.popup({ type: "lock" });
  assert.equal((await made.w.popup({ type: "status" })).quickUnlock.armed, true, "rig: alice's PIN is armed");
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, bob);
  await assertDroppedFor(made, n, from);
});

test("alice signed out, her address on the sign-in form: a Save pressed there, and bob signs in: dropped, nothing written, nothing shown", async () => {
  const made = await twoAccounts();
  const { world, server, bob } = made;
  await made.w.popup({ type: "signOut" });
  await settle(40);
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, bob);
  await assertDroppedFor(made, n, from);
});

test("a capture alice did NOT press Save on, and bob opens the vault: dropped, nothing offered to bob, and it does not come back for alice", async () => {
  const made = await twoAccounts();
  const { world, server, acct, bob } = made;
  await made.w.popup({ type: "lock" });
  await captureWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, bob);
  const w = await assertDroppedFor(made, n, from);
  await w.popup({ type: "lock" });
  await unlockAs(w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing is written for alice later");
  assert.deepEqual(shownSince(world, from), [], "and nothing is offered to her: the capture is gone");
});

test("no account has signed in on this browser yet: a capture with Save pressed is dropped at the first sign-in, never offered", async () => {
  const made = await twoAccounts({ signIn: false });
  const { world, server, acct } = made;
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW, { mustOffer: false });
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, acct);
  await assertDroppedFor(made, n, from);
});

test("no account has signed in on this browser yet: a capture with no press is dropped at the first sign-in, never offered", async () => {
  const made = await twoAccounts({ signIn: false });
  const { world, server, acct } = made;
  await captureWhileLocked(made.w, SHOP, "sam", ALICE_PW, { mustOffer: false });
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, acct);
  await assertDroppedFor(made, n, from);
});

test("past the ten minutes, the same account opens the vault: nothing is written at the unlock", async () => {
  const made = await twoAccounts();
  const { world, server, acct } = made;
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  passTime(APPROVED_TTL_MS + 1_000);
  await unlockAs(made.w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing was sent at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
});

test("a Save pressed while locked, past the ten minutes, and bob opens the vault: dropped, nothing written, nothing offered to bob", async () => {
  const made = await twoAccounts();
  const { world, server, bob } = made;
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  passTime(APPROVED_TTL_MS + 1_000);
  await unlockAs(made.w, bob);
  await assertDroppedFor(made, n, from);
});

test("control: a capture alice did not press Save on, and alice opens the vault: offered to her as a new login, written only on her press", async () => {
  const made = await twoAccounts();
  const { world, server, acct } = made;
  await made.w.popup({ type: "lock" });
  await captureWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing is written at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  const offer = offersSince(world, from).at(-1);
  assert.ok(offer, "the banner is offered again");
  assert.equal(updatesLogin(offer), null, "as a new login");
  const r = await made.w.page(pressOf(offer), TAB, SHOP);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "one put, on her press");
  assert.equal(sent[0]!.owner, acct.userId);
  assert.equal(sent[0]!.doc.login.password, ALICE_PW);
});

/** The new login alice approved while locked, landed once in her personal vault, with one saved toast and no offer. */
function assertLandedForAlice(made: any, n: number, from: number): void {
  const { world, server, acct } = made;
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "one put");
  assert.equal(sent[0]!.owner, acct.userId, "into alice's account");
  assert.equal(sent[0]!.vaultId, acct.personalVaultId, "her personal vault");
  assert.deepEqual({ username: sent[0]!.doc.login.username, password: sent[0]!.doc.login.password }, { username: "sam", password: ALICE_PW });
  assert.equal(toastsSince(world, from).length, 1, "one saved toast");
  assert.deepEqual(offersSince(world, from), [], "no second banner asks again");
}

test("control: a new login saved while locked, and the same account opens the vault within the ten minutes: written once, as before", async () => {
  const made = await twoAccounts();
  const { world, server, acct } = made;
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  passTime(APPROVED_TTL_MS - 60_000);
  await unlockAs(made.w, acct);
  assertLandedForAlice(made, n, from);
});

test("control: alice's quick unlock opens the vault after her locked Save: written once, as before", async () => {
  const made = await twoAccounts({ setup: ({ server }: any) => answerRefresh(server) });
  const { world, server } = made;
  assert.equal((await made.w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  assert.equal((await made.w.popup({ type: "unlockWithPin", pin: PIN })).ok, true);
  await settle(200);
  assertLandedForAlice(made, n, from);
});

test("control: alice signed out, a Save pressed on her sign-in form, and alice signs in again: written once, as before", async () => {
  const made = await twoAccounts();
  const { world, server, acct } = made;
  await made.w.popup({ type: "signOut" });
  await settle(40);
  await pressSaveWhileLocked(made.w, SHOP, "sam", ALICE_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(made.w, acct);
  assertLandedForAlice(made, n, from);
});
