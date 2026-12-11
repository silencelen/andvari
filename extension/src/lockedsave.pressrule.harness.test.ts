// node --test. Only a press of the Update offer standing now changes a saved login. A press that does not carry that
// offer's own number, or that was made on a banner that named no saved login (the "Save this login" drawn while
// locked), writes nothing: the page is handed the Update offer of that login, under a new number, and only a press of
// it changes the login. This holds in the moment after an unlock opened the vault and before the unlock's own re-offer
// ran, for the page's own host and for a sibling host of the same site. The real background.ts, driven through
// testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import * as T from "./copy.ts";
import { bannerLine, offerLoginHost, pressOf, updatesLogin } from "./testing/lockedsaveseam.ts";
import {
  FORUM,
  newestUpdateOffer,
  pressSaveWhileLocked,
  putsSince,
  restartedWithShop,
  SHOP,
  SHOP_HOST,
  storedAtServer,
  TAB,
  toastsSince,
  withShop,
} from "./testing/lockedsavekit.ts";

const TYPO_PW = "Stored-shop-pw-l";
const FORUM_PW = "forum-only-pw-9";

/** The Update offer of the shop login: it names the saved login's own host, in what it carries and in its words. */
function assertNamesTheShop(offer: any, shopId: string): void {
  assert.ok(offer, "an offer came back");
  assert.equal(updatesLogin(offer), shopId, "an Update of the stored shop login");
  assert.equal(offerLoginHost(offer), SHOP_HOST, "the offer names the saved login's exact host");
  const line = bannerLine(offer);
  assert.ok(line.text.includes(SHOP_HOST), `the banner names ${SHOP_HOST}: ${line.text}`);
  assert.equal(line.primary, T.UPDATE, "its button says Update");
}

/** Nothing of the shop login changed: no put was sent, and the server's row is the one stored before. */
function assertShopUntouched(made: any, from: number, what: string): void {
  assert.deepEqual(putsSince(made.server, from), [], `${what}: nothing was sent`);
  assert.equal(storedAtServer(made.acct, made.shopId), made.storedBlob, `${what}: the stored login is byte for byte as it was`);
}

/**
 * The server holds back its answer to the next client-policy read until [release]. A password unlock reads the policy
 * right after it opens the vault and before it re-offers what was caught while locked: while held, the vault is open
 * and the unlock's re-offer has not run.
 */
function holdPolicy(server: any): { asked: () => boolean; release: () => void } {
  let asked = false;
  let release: () => void = () => {};
  const gate = new Promise<void>((r) => (release = r));
  const before = server.override;
  server.override = (method: string, path: string, body: unknown, headers: unknown) => {
    if (!asked && method === "GET" && path === "/api/v1/client-policy") {
      asked = true;
      return gate.then(
        () =>
          new Response(JSON.stringify({ serverTime: Date.now(), autoLockSeconds: 900, clipboardClearSeconds: 30 }), {
            status: 200,
            headers: { "content-type": "application/json" },
          }),
      );
    }
    return before ? before(method, path, body, headers) : null;
  };
  return { asked: () => asked, release: () => release() };
}

/** A password unlock started and stopped at its policy read: the vault is open, the unlock's re-offer has not run. */
async function unlockHeldBeforeReoffer(made: any): Promise<{ release: () => Promise<void> }> {
  const held = holdPolicy(made.server);
  const unlocking = made.w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password });
  for (let i = 0; i < 2000 && !held.asked(); i++) await settle(1);
  assert.ok(held.asked(), "rig: the unlock reached its policy read");
  assert.equal((await made.w.popup({ type: "status" })).unlocked, true, "rig: the vault is open while the policy read is held");
  return {
    release: async () => {
      held.release();
      const r = await unlocking;
      assert.equal(r?.ok, true, `rig: the unlock finished: ${JSON.stringify(r)}`);
      await settle(200);
    },
  };
}

test("the locked banner pressed after the vault opened and before the unlock re-offered it: nothing written, the Update offer naming the saved host comes back, and a press of that offer writes once", async () => {
  const made = await restartedWithShop();
  const { world, server, w, shopId } = made;
  const lockedBanner = await pressSaveWhileLocked(w, SHOP, "alice", TYPO_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  const unlock = await unlockHeldBeforeReoffer(made);

  const late = await w.page(pressOf(lockedBanner), TAB, SHOP);
  await settle(80);
  assertShopUntouched(made, n, "a press of the banner drawn while locked");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  assertNamesTheShop(late?.pending, shopId);

  await unlock.release();
  assertShopUntouched(made, n, "after the unlock finished");
  assert.deepEqual(toastsSince(world, from), [], "and no saved toast");

  const fresh = newestUpdateOffer(world, from, shopId, late);
  assertNamesTheShop(fresh, shopId);
  const r = await w.page(pressOf(fresh), TAB, SHOP);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "the press of the Update offer writes once");
  assert.equal(sent[0]!.itemId, shopId, "of the stored login, not a new one");
  assert.equal(sent[0]!.doc.login.password, TYPO_PW);
});

test("a press of an Update offer that carries no offer number writes nothing; the Update offer comes back", async () => {
  const made = await withShop();
  const { world, server, w, shopId } = made;
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: TYPO_PW }, TAB, SHOP);
  assertNamesTheShop(caught?.pending, shopId);
  const n = server.pushes.length;
  const from = world.tabMessages.length;

  const bare = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SHOP);
  await settle(80);
  assertShopUntouched(made, n, "a press with no offer number");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  assertNamesTheShop(bare?.pending, shopId);

  const r = await w.page(pressOf(bare.pending), TAB, SHOP);
  assert.equal(r?.ok, true, JSON.stringify(r));
  assert.deepEqual(putsSince(server, n).map((s) => s.itemId), [shopId], "a press of the offer that came back writes once");
});

test("a sibling host: the locked banner pressed after the vault opened and before the unlock re-offered it writes nothing; the offer names shop.example.com", async () => {
  const made = await restartedWithShop();
  const { world, server, w, shopId } = made;
  world.tabs.set(TAB, { id: TAB, url: `${FORUM}/login`, active: true });
  const lockedBanner = await pressSaveWhileLocked(w, FORUM, "alice", FORUM_PW);
  const n = server.pushes.length;
  const from = world.tabMessages.length;
  const unlock = await unlockHeldBeforeReoffer(made);

  const late = await w.page(pressOf(lockedBanner), TAB, FORUM);
  await settle(80);
  assertShopUntouched(made, n, "a press of the banner drawn while locked on the sibling host");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  assertNamesTheShop(late?.pending, shopId);

  await unlock.release();
  assertShopUntouched(made, n, "after the unlock finished");
  assert.deepEqual(toastsSince(world, from), [], "and no saved toast");

  const fresh = newestUpdateOffer(world, from, shopId, late);
  assertNamesTheShop(fresh, shopId);
  const r = await w.page(pressOf(fresh), TAB, FORUM);
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = putsSince(server, n);
  assert.equal(sent.length, 1, "the press of the Update offer writes once");
  assert.equal(sent[0]!.itemId, shopId);
  assert.equal(sent[0]!.doc.login.password, FORUM_PW);
});
