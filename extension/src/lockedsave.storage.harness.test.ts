// node --test. A password caught on a page and not yet saved is held by the worker, and at rest only sealed in the
// browser's session storage. It is never written to chrome.storage.local or chrome.storage.sync (a content script can
// read the first on Firefox, and the second leaves the device), nor to IndexedDB, and storage.session never holds it
// readable: not while it waits for an unlock, not across a new worker life, and not while an Update it became at the
// unlock waits for its press. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { updatesLogin } from "./testing/lockedsaveseam.ts";
import { newestUpdateOffer, placesHolding, pressSaveWhileLocked, restartedWithShop, SHOP, twoAccounts, unlockAs } from "./testing/lockedsavekit.ts";

const NEW_PW = "Caught-shop-pw-3";
const TYPO_PW = "Stored-shop-pw-l";

test("a login caught and approved while locked is held readable in no storage area, and still none in a new worker life", async () => {
  const made = await twoAccounts();
  const { world } = made;
  await made.w.popup({ type: "lock" });
  await pressSaveWhileLocked(made.w, SHOP, "sam", NEW_PW);
  await settle(40);
  assert.deepEqual(await placesHolding(world, NEW_PW), [], "while it waits for the unlock");
  const w = await world.start();
  await settle(40);
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 1, "rig: the new worker life still holds the capture (sealed)");
  assert.deepEqual(await placesHolding(world, NEW_PW), [], "after a new worker life read it back");
});

test("an approved locked save that became an Update offer at the unlock is held readable in no storage area while it waits for its press", async () => {
  const made = await restartedWithShop();
  const { world, acct, w, shopId } = made;
  await pressSaveWhileLocked(w, SHOP, "alice", TYPO_PW);
  const from = world.tabMessages.length;
  await unlockAs(w, acct);
  const offer = newestUpdateOffer(world, from, shopId);
  assert.ok(offer && updatesLogin(offer) === shopId, "the Update offer waits for its press");
  assert.deepEqual(await placesHolding(world, TYPO_PW), [], "while the offer waits");
  await world.start();
  await settle(40);
  assert.deepEqual(await placesHolding(world, TYPO_PW), [], "after a new worker life");
});
