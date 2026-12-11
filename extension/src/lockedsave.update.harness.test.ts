// node --test. A Save pressed on a "Save this login" banner while the vault is locked is kept as the person's
// approval, and the next unlock lands it with no second press. It lands so ONLY when, at that unlock, it is what the
// banner said: a new login. When the vault holds a login for that site under that username (the same registrable
// domain, any password), the locked banner could not know it (the browser had just started), so nothing is written at
// the unlock: no push, no new revision, the stored login byte for byte as it was at the server, and no "saved" toast.
// The page is offered the Update of that login instead, naming the saved login's own host, and only a press of THAT
// offer changes it; a press of the banner drawn while locked changes nothing. A password equal to the stored one
// never writes a revision, whatever the road. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import * as T from "./copy.ts";
import { bannerLine, offerLoginHost, pressOf, updatesLogin } from "./testing/lockedsaveseam.ts";
import {
  changedElsewhere,
  FORUM,
  FORUM_HOST,
  newestUpdateOffer,
  offerOnPage,
  offersSince,
  captureWhileLocked,
  pressSaveWhileLocked,
  putsSince,
  restartedWithShop,
  SHOP,
  SHOP_DOC,
  SHOP_HOST,
  SHOP_NOTES,
  STORED_PW,
  storedAtServer,
  TAB,
  toastsSince,
  unlockAs,
  withShop,
} from "./testing/lockedsavekit.ts";

const TYPO_PW = "Stored-shop-pw-l";
const FORUM_PW = "forum-only-pw-9";

/** The Update offer of the shop login: it names the saved login's own host, in what it carries and in its words. */
function assertNamesTheShop(offer: any, shopId: string): void {
  assert.equal(updatesLogin(offer), shopId, "an Update of the stored shop login");
  assert.equal(offerLoginHost(offer), SHOP_HOST, "the offer names the saved login's exact host");
  const line = bannerLine(offer);
  assert.ok(line.text.includes(SHOP_HOST), `the banner names ${SHOP_HOST}: ${line.text}`);
  assert.equal(line.primary, T.UPDATE, "its button says Update");
}

/** Nothing of the shop login changed: no put of it was sent, and the server's row is the one stored before. */
function assertShopUntouched(made: any, from: number, what: string): void {
  assert.deepEqual(putsSince(made.server, from), [], `${what}: nothing was sent`);
  assert.equal(storedAtServer(made.acct, made.shopId), made.storedBlob, `${what}: the stored login is byte for byte as it was`);
}

test("a mistyped password saved while locked over a known login: nothing written at the unlock, the Update is offered naming the login's host, and only that offer's press writes", async () => {
  const made = await restartedWithShop();
  const { world, server, acct, w, shopId } = made;
  const lockedBanner = await pressSaveWhileLocked(w, SHOP, "alice", TYPO_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(w, acct);

  assertShopUntouched(made, n, "at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  const offer = newestUpdateOffer(world, from, shopId);
  assert.ok(offer, "the page is offered the Update of the stored login");
  assertNamesTheShop(offer, shopId);
  const onLoad = await offerOnPage(w, SHOP);
  assert.ok(onLoad, "a page load draws it again");
  assertNamesTheShop(onLoad, shopId);

  // The banner drawn while locked is pressed again after the unlock (a late click on it): it changes nothing.
  const late = await w.page(pressOf(lockedBanner), TAB, SHOP);
  await settle(80);
  assertShopUntouched(made, n, "a press of the banner drawn while locked");
  assert.deepEqual(toastsSince(world, from), [], "and no saved toast");

  // The person presses Update on the offer the unlock showed: now, and only now, the login's password changes.
  const fresh = newestUpdateOffer(world, from, shopId, late);
  assert.ok(fresh, "an Update offer stands");
  const r = await w.page(pressOf(fresh), TAB, SHOP);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "one put");
  assert.equal(sent[0]!.itemId, shopId, "of the stored login, not a new one");
  assert.equal(sent[0]!.doc.login.password, TYPO_PW);
  assert.deepEqual(
    { name: sent[0]!.doc.name, notes: sent[0]!.doc.notes, username: sent[0]!.doc.login.username },
    { name: SHOP_DOC.name, notes: SHOP_NOTES, username: "alice" },
    "every other field kept",
  );
});

test("a capture over a known login made while locked and never approved: at the unlock it is offered as the Update naming the login's host, never as a new login, and nothing is written before that press", async () => {
  const made = await restartedWithShop();
  const { world, server, acct, w, shopId } = made;
  await captureWhileLocked(w, SHOP, "alice", TYPO_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(w, acct);

  assertShopUntouched(made, n, "at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  for (const o of offersSince(world, from)) {
    assert.notEqual(updatesLogin(o), null, "no offer of a new login over the known one: " + JSON.stringify(o));
  }
  const onLoad = await offerOnPage(w, SHOP);
  assert.ok(onLoad, "a page load draws the offer");
  assertNamesTheShop(onLoad, shopId);
});

test("a capture on a sibling host saved while locked: the shop's login is not changed at the unlock; the Update offer names shop.example.com", async () => {
  const made = await restartedWithShop();
  const { world, server, acct, w, shopId } = made;
  world.tabs.set(TAB, { id: TAB, url: `${FORUM}/login`, active: true });
  await pressSaveWhileLocked(w, FORUM, "alice", FORUM_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(w, acct);

  assertShopUntouched(made, n, "at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  const offer = newestUpdateOffer(world, from, shopId);
  assert.ok(offer, "the page is offered the Update of the shop's login");
  assertNamesTheShop(offer, shopId);
  assert.notEqual(offerLoginHost(offer), FORUM_HOST, "the login it would change is not named as the page's host");

  const r = await w.page(pressOf(offer), TAB, FORUM);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "the press writes once");
  assert.equal(sent[0]!.itemId, shopId);
  assert.equal(sent[0]!.doc.login.password, FORUM_PW);
  assert.ok((sent[0]!.doc.login.uris as string[]).includes(`${SHOP}/`), "the shop's own address is kept");
});

test("a capture on a sibling host while unlocked: the Update offer names shop.example.com, and nothing is written before its press", async () => {
  const made = await withShop();
  const { world, server, w, shopId } = made;
  world.tabs.set(TAB, { id: TAB, url: `${FORUM}/login`, active: true });
  const n = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: FORUM_PW }, TAB, FORUM);
  assert.ok(caught?.pending, "an offer is drawn");
  assertNamesTheShop(caught.pending, shopId);
  await settle(80);
  assertShopUntouched(made, n, "before any press");
  const r = await w.page(pressOf(caught.pending), TAB, FORUM);
  assert.equal(r?.ok, true, JSON.stringify(r));
  assert.deepEqual(putsSince(server, n).map((s) => s.itemId), [shopId], "its own press writes once");
});

test("Save pressed while locked on a known login with its UNCHANGED password: nothing written at the unlock, nor by pressing what is offered after it", async () => {
  const made = await restartedWithShop();
  const { world, server, acct, w, shopId } = made;
  await pressSaveWhileLocked(w, SHOP, "alice", STORED_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  await unlockAs(w, acct);

  assertShopUntouched(made, n, "at the unlock");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  const shown = offersSince(world, from);
  const onLoad = await offerOnPage(w, SHOP);
  if (onLoad) shown.push(onLoad);
  assert.deepEqual(shown.filter((p: any) => updatesLogin(p) === null), [], "never offered as a new login (a duplicate)");
  // Whatever Update offer stands (none is needed), its press writes no revision.
  for (const p of shown) await w.page(pressOf(p), TAB, SHOP);
  await settle(80);
  assertShopUntouched(made, n, "after every offer shown was pressed");
  assert.ok(shown.every((p: any) => updatesLogin(p) === shopId), "an offer, if any, is the Update of the stored login");
});

test("an Update offered while unlocked, the stored password changed elsewhere to the very same one: its press writes no revision", async () => {
  const made = await withShop();
  const { world, server, acct, w, shopId } = made;
  const NEW_PW = "Changed-shop-pw-2";
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: NEW_PW }, TAB, SHOP);
  assert.equal(caught?.pending && updatesLogin(caught.pending), shopId, "offered as the Update of the stored login");
  // Another device sets the same new password; this browser pulls it before the person presses Update.
  changedElsewhere(acct, shopId, { ...SHOP_DOC, login: { ...SHOP_DOC.login, password: NEW_PW } });
  const changedBlob = storedAtServer(acct, shopId);
  const pulls = () => world.dialed().filter((d: string) => d.startsWith("GET /api/v1/sync")).length;
  const before = pulls();
  await w.alarm("resync");
  await settle(80);
  assert.ok(pulls() > before, "rig: the change was pulled");
  const n = server.pushes.length;
  await w.page(pressOf(caught.pending), TAB, SHOP);
  await settle(80);
  assert.deepEqual(putsSince(server, n), [], "an unchanged password writes no revision");
  assert.equal(storedAtServer(acct, shopId), changedBlob, "the stored row is the one the other device wrote");
});

test("control: a re-login with the stored password while unlocked is offered nothing and writes nothing", async () => {
  const made = await withShop();
  const { server, w } = made;
  const n = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: STORED_PW }, TAB, SHOP);
  assert.equal(caught?.ok, true);
  assert.equal(caught.pending ?? null, null, "no banner");
  await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SHOP);
  await settle(80);
  assertShopUntouched(made, n, "a re-login");
});

test("control: a new login saved while unlocked is written once", async () => {
  const made = await withShop();
  const { server, w, acct } = made;
  const n = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "carol", password: "c-pw" }, TAB, SHOP);
  assert.equal(caught?.pending && updatesLogin(caught.pending), null, "offered as a new login");
  const r = await w.page(pressOf(caught.pending), TAB, SHOP);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "one put");
  assert.notEqual(sent[0]!.itemId, made.shopId, "a new item");
  assert.equal(sent[0]!.vaultId, acct.personalVaultId);
  assert.deepEqual({ username: sent[0]!.doc.login.username, password: sent[0]!.doc.login.password }, { username: "carol", password: "c-pw" });
});
