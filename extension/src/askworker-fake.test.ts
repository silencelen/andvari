/**
 * The extension's stand-in worker for the ask, as the popup will be built against it: the askState answer carries the
 * lock notice, a state version the popup polls, and whether the next unlock is by master password only; after the
 * lock of five wrong answers the extension's own quick unlock (PIN and biometric) is refused until a master-password
 * unlock, over a restart of the worker too.
 */
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { type AskNotice, type AskRes, type AskStateAnswer, askStubAnswer, quickUnlockAllowedAfterAsk } from "./askagain.ts";
import { ASK_LOCK_AFTER, FakeAskBrowser, FakeAskWorker } from "./askworker-fake.testkit.ts";

const MASTER = "pw-a1";
const STORED = "pw-b2";

function worker(browser = new FakeAskBrowser(), account = "acc-a"): FakeAskWorker {
  return new FakeAskWorker({
    browser,
    master: MASTER,
    now: () => 1_000,
    reveal: (itemId, field) => (itemId === "item-1" && field === "password" ? STORED : null),
    account,
  });
}

async function lockByWrongAnswers(w: FakeAskWorker): Promise<void> {
  const p = w.answer({ type: "requestSecret", itemId: "item-1", field: "password", use: "show" });
  for (let i = 0; i < ASK_LOCK_AFTER; i++) await w.answer({ type: "answerAsk", password: "pw-bad" });
  assert.deepEqual(await p, { value: null }, "the lock dropped the waiting request");
}

test("the askState answer's full form fits the declared answer, and the stub's still reads as before", () => {
  const full: AskStateAnswer = { ask: null, askAgainOn: true, notice: null, version: 0, masterPasswordOnly: false };
  const declared: AskRes<"askState"> = full;
  assert.equal(declared.ask, null);
  const notice: AskNotice = "ask-locked-after-wrong-answers";
  assert.equal(notice, "ask-locked-after-wrong-answers");
  assert.deepEqual(askStubAnswer({ type: "askState" }), { ask: null, askAgainOn: true });
});

test("the rule: no quick unlock of either kind while the account is master password only", () => {
  assert.equal(quickUnlockAllowedAfterAsk(true, "pin"), false);
  assert.equal(quickUnlockAllowedAfterAsk(true, "biometric"), false);
  assert.equal(quickUnlockAllowedAfterAsk(false, "pin"), true);
  assert.equal(quickUnlockAllowedAfterAsk(false, "biometric"), true);
});

test("the version rises at every change the popup draws", async () => {
  const w = worker();
  const v0 = (await w.state()).version;
  const p = w.answer({ type: "requestSecret", itemId: "item-1", field: "password", use: "show" });
  const v1 = (await w.state()).version;
  assert.ok(v1 > v0, "an ask went on show");
  assert.equal((await w.state()).version, v1, "reading changes nothing");
  await w.answer({ type: "answerAsk", password: "pw-bad" });
  const v2 = (await w.state()).version;
  assert.ok(v2 > v1, "a wrong answer counted");
  await w.answer({ type: "answerAsk", password: MASTER });
  assert.deepEqual(await p, { value: STORED });
  assert.ok((await w.state()).version > v2, "the yes took the ask away");
});

test("after five wrong answers: locked, the notice, and master password only; PIN and biometric are refused", async () => {
  const browser = new FakeAskBrowser();
  const w = worker(browser);
  await lockByWrongAnswers(w);
  const s = await w.state();
  assert.equal(w.locked, true);
  assert.equal(s.notice, "ask-locked-after-wrong-answers");
  assert.equal(s.masterPasswordOnly, true);
  assert.equal(s.ask, null);
  assert.equal(w.quickUnlock("pin"), false);
  assert.equal(w.quickUnlock("biometric"), false);
  assert.equal(w.locked, true);

  const restarted = worker(browser);
  restarted.lock();
  assert.equal((await restarted.state()).masterPasswordOnly, true, "over a restart of the worker");
  assert.equal(restarted.quickUnlock("pin"), false);
  assert.equal(restarted.unlockWithPassword("pw-bad"), false);
  assert.equal((await restarted.state()).notice, "ask-locked-after-wrong-answers", "a wrong unlock clears nothing");
  assert.equal(restarted.unlockWithPassword(MASTER), true);
  const after = await restarted.state();
  assert.equal(after.masterPasswordOnly, false);
  restarted.lock();
  assert.equal((await restarted.state()).notice, null, "the master-password unlock took the notice away");
  assert.equal(restarted.quickUnlock("biometric"), true, "quick unlock is allowed again");
});

test("a quick unlock before the lock leaves the count of wrong answers", async () => {
  const w = worker();
  const p = w.answer({ type: "requestSecret", itemId: "item-1", field: "password", use: "show" });
  for (let i = 0; i < 3; i++) await w.answer({ type: "answerAsk", password: "pw-bad" });
  w.lock();
  assert.deepEqual(await p, { value: null });
  assert.equal(w.quickUnlock("pin"), true);
  void w.answer({ type: "requestSecret", itemId: "item-1", field: "password", use: "copy" });
  assert.equal((await w.state()).ask?.wrongTries, 3);
});

test("the notice and master-password-only belong to the account the ask locked", async () => {
  const browser = new FakeAskBrowser();
  await lockByWrongAnswers(worker(browser, "acc-a"));
  const b = worker(browser, "acc-b");
  b.lock();
  const s = await b.state();
  assert.equal(s.notice, null);
  assert.equal(s.masterPasswordOnly, false);
  assert.equal(b.quickUnlock("pin"), true);
});

test("turning the setting on while it is on leaves a waiting ask alone", async () => {
  const w = worker();
  const p = w.answer({ type: "requestSecret", itemId: "item-1", field: "password", use: "show" });
  assert.deepEqual(await w.answer({ type: "setAskAgain", on: true }), { ok: true });
  assert.equal((await w.state()).ask?.use, "show");
  await w.answer({ type: "answerAsk", password: MASTER });
  assert.deepEqual(await p, { value: STORED });
});
