// node --test. A provider frame's choice of a card field, reported the way content.ts reports it (testing/choiceframe.ts),
// to the real background.ts (testing/bgharness.ts): a report that failed, or that found the worker not yet started, is
// sent again and the choice arrives; a frame the person never tapped is never chosen by any report or retry, and the
// worker's fill refuses it.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { CHOICE_REPORT_FIRST_WAIT_MS, CHOICE_REPORT_WINDOW_MS } from "./choicereport.ts";
import { signedInWorld } from "./testing/bgharness.ts";
import { Clock, Frame, settle, type Report } from "./testing/choiceframe.ts";

const SHOP = "https://shop.example";
const PROVIDER = "https://js.stripe.com";
const CARD = { type: "card", name: "Visa", card: { number: "4242424242424242", expMonth: "01", expYear: "2030", cardholderName: "ALICE A" } };

type Worker = Awaited<ReturnType<typeof signedInWorld>>["w"];

async function shop(tabId: number) {
  let itemId = "";
  const s = await signedInWorld({
    setup: ({ acct }) => {
      itemId = acct.addItem(acct.personalVaultId, CARD, 2);
    },
  });
  s.world.tabs.set(tabId, { id: tabId, url: `${SHOP}/checkout`, active: true });
  return { ...s, itemId };
}

/** The frame [frameId] of [tabId] at the provider's origin, sending to [worker()] (none: the send fails). */
function providerFrame(clock: Clock, worker: () => Worker | null, tabId: number, frameId: number, kind: string): Frame {
  return new Frame(
    clock,
    async (r: Report) => {
      const w = worker();
      if (w === null) throw new Error("Could not establish connection. Receiving end does not exist.");
      return w.page(r, tabId, PROVIDER, frameId);
    },
    [[kind]],
    [SHOP],
  );
}

type World = Awaited<ReturnType<typeof signedInWorld>>["world"];

/** The tab's content scripts: a message to [tabId] goes to the frame its frameId names, or to every frame without one;
 *  each frame takes dropCardChoice as content.ts does. */
function framesOf(world: World, tabId: number, frames: Map<number, Frame>): void {
  world.tabAnswer = async (t: number, msg: { type?: string }, opts?: { frameId?: number }) => {
    if (t !== tabId) return undefined;
    const to = opts?.frameId === undefined ? [...frames.values()] : [frames.get(opts.frameId)].filter((f): f is Frame => f !== undefined);
    if (to.length === 0) throw new Error("Could not establish connection. Receiving end does not exist.");
    if (msg.type === "dropCardChoice") for (const f of to) f.drop();
    return { ok: true };
  };
}

const chosenFrames = async (w: Worker): Promise<number[]> => ((await w.popup({ type: "cardFillOffers" })).frames as { frameId: number }[]).map((f) => f.frameId);

test("a choice whose report failed once is sent again and the worker offers the fill into that frame", async () => {
  const { w } = await shop(3);
  const clock = new Clock();
  let up = false;
  const number = providerFrame(clock, () => (up ? w : null), 3, 5, "cardnumber");
  number.choose();
  await settle();
  up = true;
  assert.deepEqual(await chosenFrames(w), [], "the failed report left the worker without the choice");
  await clock.pass(CHOICE_REPORT_FIRST_WAIT_MS);
  assert.deepEqual(await chosenFrames(w), [5], "the retry brought it");
  assert.equal(number.sent.filter((s) => s.choseNow).length, 2);
});

test("a worker that starts cold while the frame reports gets the choice", async () => {
  const { world, w } = await shop(3);
  const clock = new Clock();
  let live: Worker | null = null; // the worker has stopped; the browser starts a new one on the next message
  const number = providerFrame(clock, () => live, 3, 5, "cardnumber");
  number.choose();
  await settle();
  live = await world.start();
  assert.equal((await live.popup({ type: "status" })).unlocked, true);
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.deepEqual(await chosenFrames(live), [5]);
  assert.ok(w !== live);
});

test("a frame never tapped is never chosen, by any report or retry, and the fill refuses it", async () => {
  const { w, itemId } = await shop(4);
  const clock = new Clock();
  let fails = 2;
  const flaky = (): Worker | null => (fails-- > 0 ? null : w);
  // The split form: the number frame tapped (its first report fails), the security code frame never tapped.
  const number = providerFrame(clock, flaky, 4, 5, "cardnumber");
  const code = providerFrame(clock, () => w, 4, 6, "cardcvv");
  code.send();
  number.choose();
  for (let i = 0; i < 6; i++) {
    code.send(); // rescans and page changes
    await clock.pass(CHOICE_REPORT_FIRST_WAIT_MS);
  }
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.ok(code.sent.every((s) => !s.choseNow), "the untapped frame never told a choice");
  assert.deepEqual(await chosenFrames(w), [5], "only the tapped frame is chosen");
  // The worker's guard: a fill toward the untapped frame alone is refused, shown or not.
  const onlyCode = await shop(8);
  const c2 = new Clock();
  const alone = providerFrame(c2, () => onlyCode.w, 8, 6, "cardcvv");
  for (let i = 0; i < 4; i++) {
    alone.send();
    await c2.pass(CHOICE_REPORT_WINDOW_MS);
  }
  assert.deepEqual(await chosenFrames(onlyCode.w), []);
  for (const frames of [[], [{ frameId: 6, origin: PROVIDER, kinds: ["cardcvv"], ancestors: [SHOP] }]]) {
    const r = await onlyCode.w.popup({ type: "fillCardFromPopup", itemId: onlyCode.itemId, frames });
    assert.equal(r.ok, false);
    assert.equal(r.code, "no_focus", JSON.stringify(r));
  }
  assert.ok(itemId !== "");
});

test("Start over while a frame's report is still being sent again: that frame lets its choice go and it never comes back", async () => {
  const { world, w } = await shop(3);
  const clock = new Clock();
  let up = false;
  const number = providerFrame(clock, () => (up ? w : null), 3, 5, "cardnumber");
  const code = providerFrame(clock, () => w, 3, 6, "cardcvv");
  framesOf(world, 3, new Map([[5, number], [6, code]]));
  code.send();
  number.choose(); // its report fails; a retry is due
  await settle();
  up = true;
  assert.deepEqual(await chosenFrames(w), [], "the worker has not heard of the choice yet");
  assert.ok(clock.pending() > 0, "a retry is waiting");
  const from = number.sent.length;
  assert.deepEqual(await w.popup({ type: "clearCardChoices" }), { ok: true });
  await settle();
  assert.equal(number.drops, 1, "the frame whose choice the worker never had was told");
  assert.equal(number.anchor, null);
  for (let i = 0; i < 4; i++) {
    code.send(); // rescans and page changes
    await clock.pass(CHOICE_REPORT_WINDOW_MS);
  }
  assert.ok(number.sent.slice(from).every((s) => !s.choseNow), "no report after Start over carried the choice");
  assert.deepEqual(await chosenFrames(w), [], "no choice came back after Start over");
});

test("Start over tells a frame never tapped to let go, and nothing else happens to it", async () => {
  const { world, w } = await shop(4);
  const clock = new Clock();
  const code = providerFrame(clock, () => w, 4, 6, "cardcvv");
  const unheard = providerFrame(clock, () => w, 4, 7, "cardexp"); // never reported to the worker
  framesOf(world, 4, new Map([[6, code], [7, unheard]]));
  code.send();
  await settle();
  const offers = await w.popup({ type: "cardFillOffers" });
  const sent = [code.sent.length, unheard.sent.length];
  const from = world.tabMessages.length;
  assert.deepEqual(await w.popup({ type: "clearCardChoices" }), { ok: true });
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.deepEqual([code.drops, unheard.drops], [1, 1], "every frame of the tab was told");
  assert.deepEqual([code.sent.length, unheard.sent.length], sent, "neither frame reported anything");
  assert.deepEqual([code.anchor, unheard.anchor], [null, null]);
  assert.deepEqual(world.tabMessages.slice(from).map((m: { msg: { type: string } }) => m.msg.type), ["dropCardChoice"], "one message, to every frame");
  assert.deepEqual(await w.popup({ type: "cardFillOffers" }), offers, "the worker's state is as it was");
  assert.deepEqual(await chosenFrames(w), []);
});

test("Start over on a tab with no card frames is no error and leaves the worker as it was", async () => {
  const { world, w } = await shop(9);
  framesOf(world, 9, new Map()); // nothing in the tab answers
  const offers = await w.popup({ type: "cardFillOffers" });
  const from = world.tabMessages.length;
  assert.deepEqual(await w.popup({ type: "clearCardChoices" }), { ok: true });
  await settle();
  const told = world.tabMessages.slice(from) as { tabId: number; msg: { type: string }; frameId?: number }[];
  assert.deepEqual(told.map((m) => [m.tabId, m.msg.type, m.frameId]), [[9, "dropCardChoice", undefined]], "the tab was still told");
  assert.deepEqual(await w.popup({ type: "cardFillOffers" }), offers);
  assert.deepEqual(await chosenFrames(w), []);
});
