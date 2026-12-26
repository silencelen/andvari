// node --test. Which frame of a tab may take a card is decided by the sender the browser reports for each message
// (cardrelease.ts frameOriginOf), never by what the message says. One shop tab with a payment provider's card frame, run
// through the real background.ts (testing/bgharness.ts): the provider frame's choice is offered, filled and redeems; the
// shop's own documents, and a shop frame whose message claims to be the provider's frame, have their reports filed under
// the shop's origin and are never offered, never a fill target and never redeem.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import type { Req } from "./messages.ts";
import { signedInWorld } from "./testing/bgharness.ts";

const SHOP = "https://shop.example";
const PROVIDER = "https://js.stripe.com";
const CARD = { type: "card", name: "Visa", card: { number: "4242424242424242", expMonth: "01", expYear: "2030", cardholderName: "ALICE A" } };
const FORM = ["cardnumber", "cardexpiry", "cardcvv", "cardname"];
const TAB = 3;

type CardFormInfo = Extract<Req, { type: "cardFormInfo" }>;
type Sent = { tabId: number; msg: { type: string; itemId?: string; sig?: string }; frameId?: number };
type Reveal = { ok: boolean; fields?: { number?: string }; error?: string };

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

/** A full card form with its first field chosen just now, as content.ts reports it. */
const choice = (extra: Partial<CardFormInfo> = {}): CardFormInfo => ({ type: "cardFormInfo", forms: [FORM] as CardFormInfo["forms"], anchor: 0, choseNow: true, shown: true, ...extra });

/** What a shop frame's script can put in its own message to pass for the provider's card frame. The message type has no
 *  such fields; only the browser's sender says which frame and origin a message came from. */
const CLAIMS = { origin: PROVIDER, url: `${PROVIDER}/v3/elements-inner-card.html`, frameId: 5, sender: { origin: PROVIDER, frameId: 5 } };

/** The claiming shop frame's report: a full card form chosen just now, claiming the provider's frame 5 (no
 *  providerOrigins). Its ancestors are not the provider frame's own ([SHOP]), so a report taken as frame 5's would change
 *  what is offered. */
const lie = (): CardFormInfo => ({ ...choice({ ancestors: [SHOP, "https://evil.example"] }), ...CLAIMS }) as unknown as CardFormInfo;

test("the card gate goes by the browser's sender, not the message: the provider frame is offered, filled and redeems; the shop's own frames, and a shop frame whose message claims to be the provider's, are filed under the shop and never offered, filled or redeemed", async () => {
  const { world, w, itemId } = await shop(TAB);
  const reveals: Record<string, Reveal> = {};
  // The tab's content scripts: every frame is there and answers the worker's probes; the frame a fill reaches first lets
  // the shop's senders try to redeem its grant, then redeems it itself, and says what it filled.
  world.tabAnswer = async (t: number, msg: { type?: string }, opts?: { frameId?: number }) => {
    if (t !== TAB) return undefined;
    if (msg.type !== "fillCard") return { ok: true };
    if (opts?.frameId !== 5) return { filled: "nothing", filledKinds: [], missedKinds: [] };
    reveals["shop frame 3, message claims the provider"] = await w.page({ type: "revealCardForFill", itemId, ...CLAIMS }, TAB, SHOP, 3);
    // Frame 5 holds a grant, so here only the sender's origin refuses: a redeem that took the origin from the message
    // would release the card and use the grant up.
    reveals["shop frame 5, message claims the provider"] = await w.page({ type: "revealCardForFill", itemId, ...CLAIMS }, TAB, SHOP, 5);
    reveals["shop frame 5"] = await w.page({ type: "revealCardForFill", itemId }, TAB, SHOP, 5);
    const own: Reveal = await w.page({ type: "revealCardForFill", itemId }, TAB, PROVIDER, 5);
    reveals["provider frame 5"] = own;
    return own.ok ? { filled: "card", filledKinds: FORM, missedKinds: [] } : { filled: "nothing", filledKinds: [], missedKinds: FORM };
  };

  // The provider's card frame, as the browser names it.
  assert.deepEqual(await w.page(choice({ ancestors: [SHOP] }), TAB, PROVIDER, 5), { ok: true }, "provider frame filed");
  // The same choice from the shop's top document and from a frame of the shop's own origin.
  assert.deepEqual(await w.page(choice(), TAB, SHOP, 0), { ok: true }, "shop top page filed");
  assert.deepEqual(await w.page(choice({ ancestors: [SHOP] }), TAB, SHOP, 2), { ok: true }, "shop frame filed");
  // Last, so the newest choice: a shop frame whose message says it is the provider's frame 5.
  assert.deepEqual(await w.page(lie(), TAB, SHOP, 3), { ok: true }, "the claiming shop frame filed");

  // Offered: frame 5 alone, as the provider frame reported it (its kinds, ancestors [SHOP]); not frame 3, and not the
  // claiming report, though that is the newest choice and names frame 5 (its ancestors differ).
  const offers = await w.popup({ type: "cardFillOffers" });
  assert.deepEqual(offers, { fillable: true, origin: PROVIDER, frames: [{ frameId: 5, origin: PROVIDER, kinds: FORM, ancestors: [SHOP] }], pageFormOnly: false });

  // A fill toward a shop document, shown as the provider's, or with the shop frame added, is refused.
  const before = world.tabMessages.length;
  for (const shown of [
    [{ frameId: 0, origin: PROVIDER, kinds: FORM, ancestors: null }],
    [{ frameId: 3, origin: PROVIDER, kinds: FORM, ancestors: [SHOP] }],
    [{ frameId: 3, origin: SHOP, kinds: FORM, ancestors: [SHOP] }],
    [...offers.frames, { frameId: 3, origin: PROVIDER, kinds: FORM, ancestors: [SHOP] }],
  ]) {
    const r = await w.popup({ type: "fillCardFromPopup", itemId, frames: shown });
    assert.equal(r.ok, false, JSON.stringify(shown));
    assert.equal(r.code, "changed", JSON.stringify(r));
  }
  const fills = (from: number): Sent[] => (world.tabMessages.slice(from) as Sent[]).filter((m) => m.msg.type === "fillCard");
  assert.deepEqual(fills(before), [], "no refused fill sent anything to fill");
  assert.deepEqual(reveals, {}, "and no frame was asked to redeem");

  // The fill as offered reaches frame 5 only, and only the provider frame's own sender redeems its grant.
  const done = await w.popup({ type: "fillCardFromPopup", itemId, frames: offers.frames });
  assert.deepEqual(done, { ok: true, outcome: { filled: "card", filledKinds: FORM, missedKinds: [] } });
  assert.deepEqual(fills(before).map((m) => [m.tabId, m.frameId, m.msg.itemId, m.msg.sig]), [[TAB, 5, itemId, FORM.join(",")]]);
  assert.deepEqual(reveals["shop frame 3, message claims the provider"], { ok: false, error: "no card grant" });
  assert.deepEqual(reveals["shop frame 5, message claims the provider"], { ok: false, error: "no card grant" });
  assert.deepEqual(reveals["shop frame 5"], { ok: false, error: "no card grant" });
  assert.equal(reveals["provider frame 5"]?.ok, true, JSON.stringify(reveals["provider frame 5"]));
  assert.equal(reveals["provider frame 5"]?.fields?.number, CARD.card.number);
  // The shop's documents were only ever probed for a fresh report (which carries nothing), never sent a fill.
  const toShop = (world.tabMessages as Sent[]).filter((m) => m.frameId === 0 || m.frameId === 2 || m.frameId === 3);
  assert.ok(toShop.length > 0, "the worker did probe the shop's frames");
  assert.deepEqual([...new Set(toShop.map((m) => m.msg.type))], ["rescanCardForms"]);

  // Not vacuous: the claiming shop frame's report alone, in a tab of its own, was received and filed under the shop's
  // origin. Had it been dropped, nothing would be said; had its claim been taken, it would be offered. The shop's own
  // form is said instead.
  const alone = await shop(TAB);
  assert.deepEqual(await alone.w.page(lie(), TAB, SHOP, 3), { ok: true }, "the claiming shop frame alone filed");
  assert.deepEqual(await alone.w.popup({ type: "cardFillOffers" }), { fillable: false, origin: null, frames: [], pageFormOnly: true });
  const r = await alone.w.popup({ type: "fillCardFromPopup", itemId: alone.itemId, frames: [{ frameId: 5, origin: PROVIDER, kinds: FORM, ancestors: [SHOP] }] });
  assert.equal(r.ok, false);
  assert.equal(r.code, "page_form", JSON.stringify(r));
  assert.deepEqual((alone.world.tabMessages as Sent[]).filter((m) => m.msg.type === "fillCard"), []);
});
