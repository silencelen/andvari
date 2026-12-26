// node --test. A lock takes every caught login out of the worker's memory, its password with it, also where the browser
// refused the write that a settled Save waits for (lockedsave.onway.harness.test.ts). The one case of this file, since the
// workers of other cases stay loaded in their process with what they hold. The real background.ts, driven through
// testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, settle } from "./testing/bgharness.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { captureWhileLocked, offerOnPage, SHOP, TAB } from "./testing/lockedsavekit.ts";
import { keepsItems, lockAgain, lockedWorld, loginsInMemory, pressedWhileLocked, refuseTabsWrite, STALE_PRESS, unlock } from "./testing/lockedtoldkit.ts";

test("a Save lands while the browser refuses the write of the tabs' record, then andvari locks: no caught login is left in the worker's memory", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  passTime(STALE_PRESS);
  await unlock(made);
  const again = await offerOnPage(made.w, SHOP);
  const writes = refuseTabsWrite();
  assert.equal((await made.w.page(pressOf(again), TAB, SHOP))?.ok, true, "rig: saved");
  await settle(80);
  await lockAgain(made);
  await settle(200);
  assert.equal(await loginsInMemory(), 0, "none after the lock");
  await captureWhileLocked(made.w, SHOP, "kim", "Alice-second-pw-9");
  assert.equal(await loginsInMemory(), 1, "rig: one that is held is found");
  writes.release();
});
