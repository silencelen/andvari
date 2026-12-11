// node --test. A login caught while the vault is locked is bound to an account only when every source that names one
// agrees: the armed quick unlock, the remembered address's account, and the account whose session this worker last held.
// Here the remembered address still names alice (a stale record) while bob's session was the last one: they disagree,
// so the capture belongs to no one. Neither bob's nor alice's unlock is offered it, nothing is written, and its password
// is gone. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { offerOnPage, placesHolding, pressSaveWhileLocked, putsSince, SHOP, shownSince, twoAccounts, unlockAs } from "./testing/lockedsavekit.ts";

/** The password typed on the page while the vault was locked. */
const CAUGHT_PW = "Caught-shop-pw-3";

test("the remembered address names alice, the worker's last session was bob's: a Save pressed while locked is offered to neither, nothing written, the password wiped", async () => {
  const made = await twoAccounts();
  const { world, server, acct, bob, w } = made;
  await w.popup({ type: "lock" });
  await unlockAs(w, bob); // bob's session is now the worker's last one
  // The remembered address still names alice, as a record left from her earlier sign-in would.
  world.trusted().set("lastEmail", acct.email);
  await w.popup({ type: "lock" });
  await settle(40);
  assert.equal(world.trusted().get("lastEmail"), acct.email, "rig: the remembered address names alice");
  assert.equal((await w.popup({ type: "status" })).quickUnlock.armed, false, "rig: no quick unlock is armed");
  await pressSaveWhileLocked(w, SHOP, "sam", CAUGHT_PW, { mustOffer: false });
  const n = server.pushes.length;
  const from = world.tabMessages.length;

  await unlockAs(w, bob);
  assert.deepEqual(putsSince(server, n), [], "nothing was written for bob");
  assert.deepEqual(shownSince(world, from), [], "no banner, offer or toast was shown to bob");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws nothing for bob");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "the worker holds no capture");
  assert.deepEqual(await placesHolding(world, CAUGHT_PW), [], "the password is in no storage area");

  await w.popup({ type: "lock" });
  await unlockAs(w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing was written for alice either");
  assert.deepEqual(shownSince(world, from), [], "and nothing was shown to her");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws nothing for alice");
  assert.deepEqual(await placesHolding(world, CAUGHT_PW), [], "the password is still in no storage area");
});
